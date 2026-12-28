package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.DownloadKind
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateState
import com.muedsa.plugscape.plugin.runtime.update.legacyNpmOrigin
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem

/** 宿主的安装与更新入口。各来源复用现有校验和激活流程，返回用于展示结果的插件信息。 */
class PluginInstallService(
    private val manager: DefaultPluginManager,
    private val releases: ReleasePluginService,
    private val npmRegistry: NpmRegistryClient,
    private val client: HttpClient,
    private val cacheDir: String,
    private val settings: () -> AcceleratorSettings,
    private val accelerateZipUrls: Boolean = false,
) {
    private val installer = manager.installer()

    /** 从异常卡片发起的重装必须在激活前核对 ID。普通安装及外部打开 ZIP 不绑定目标。 */
    suspend fun installZip(
        path: String,
        expectedPluginId: String? = null,
        onProgress: PluginInstallProgressListener,
    ): InstalledPlugin = install {
        installer.installZip(path, expectedPluginId = expectedPluginId, onProgress = onProgress)
    }

    suspend fun installUrl(
        rawUrl: String,
        expectedPluginId: String? = null,
        onProgress: PluginInstallProgressListener,
    ): InstalledPlugin = install {
        val url = rawUrl.trim()
        if (!url.startsWith("https://")) {
            throw InstallException(InstallErrorCode.IO, "仅支持 HTTPS 的插件 ZIP URL")
        }
        // 各宿主保持原有的直接 ZIP URL 代理策略，发行版和 npm 独立使用各自的设置。
        val downloader = if (accelerateZipUrls) {
            PluginPackageDownloader(client, DownloadUrlResolver(settings()))
        } else {
            PluginPackageDownloader(client)
        }
        val zip = temporaryInstallPath(cacheDir, "url", ".zip")
        try {
            when (val download = downloader.download(url, zip.toString(), onProgress)) {
                is PackageDownloadResult.Success -> installer.installZip(
                    download.path,
                    expectedPluginId = expectedPluginId,
                    // 只把主机信息交给本次确认窗口，不保存带签名的直链，也不将其作为可信更新来源。
                    downloadOrigin = httpOriginForLog(url),
                    onProgress = onProgress,
                )
                is PackageDownloadResult.Failure -> InstallOutcome.Failure(download.code, "下载失败：${download.message}")
            }
        } finally {
            runCatching { FileSystem.SYSTEM.delete(zip, mustExist = false) }
                .onFailure { logFailure("PluginInstall", it) { "清理 URL 安装包临时文件失败" } }
        }
    }

    suspend fun installRelease(
        asset: ReleaseAssetRef,
        expectedPluginId: String?,
        onProgress: PluginInstallProgressListener,
    ): InstalledPlugin = install { releases.install(asset, expectedPluginId, onProgress) }

    /** 安装窗口和请求共用解析结果。镜像关闭或地址无效时，解析器会选用官方 registry。 */
    fun resolveNpmInstallRegistry(): String = DownloadUrlResolver(settings()).resolve(
        AcceleratorSettings.OFFICIAL_NPM_REGISTRY,
        DownloadKind.NPM_REGISTRY,
    ).primary

    suspend fun installNpm(
        packageName: String,
        version: String?,
        expectedPluginId: String? = null,
        onProgress: PluginInstallProgressListener,
    ): InstalledPlugin = install {
        // 直接下载所选 registry 返回的 tarball，避免把 npm 安装请求交给 GitHub 代理。
        npmInstaller(PluginPackageDownloader(client)).install(
            packageName, resolveNpmInstallRegistry(), version, expectedPluginId, onProgress,
        )
    }

    suspend fun installUpdate(
        state: PluginUpdateState?,
        asset: ReleaseAssetRef?,
        onProgress: PluginInstallProgressListener,
    ): InstalledPlugin = install {
        val version = state?.latestVersion
        if (version == null || (asset != null && state.releaseUpdate == null)) {
            throw InstallException(InstallErrorCode.VERSION_CONFLICT, "没有可用的更新信息，请重新检查更新")
        }
        when (state.sourceKind) {
            "RELEASE" -> releases.installUpdate(state, asset, onProgress)
            "NPM" -> {
                val origin = state.npmOrigin ?: legacyNpmOrigin(state.sourceUrl)
                    ?: throw InstallException(InstallErrorCode.VERSION_CONFLICT, "缺少 npm 更新来源，请重新检查更新")
                npmInstaller(PluginPackageDownloader(client, DownloadUrlResolver(settings()))).installResolved(
                    tarballUrl = state.latestUrl ?: throw InstallException(InstallErrorCode.IO, "缺少 NPM tarball 信息"),
                    integrity = state.latestIntegrity,
                    version = version,
                    npmOrigin = origin,
                    expectedUpdate = PluginUpdateTarget(state.pluginId, version, npmOrigin = origin),
                    onProgress = onProgress,
                )
            }
            else -> InstallOutcome.Failure(InstallErrorCode.IO, "缺少发布附件或 npm 更新来源")
        }
    }

    private fun npmInstaller(downloader: PluginPackageDownloader) = NpmPluginInstallService(
        registry = npmRegistry,
        downloader = downloader,
        installer = installer,
        cacheDir = cacheDir,
    )

    private suspend fun install(block: suspend () -> InstallOutcome): InstalledPlugin = withContext(Dispatchers.IO) {
        manager.installedFromOutcome(block())
    }
}
