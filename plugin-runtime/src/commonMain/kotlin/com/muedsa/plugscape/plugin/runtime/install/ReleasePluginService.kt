package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAsset
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleasePage
import com.muedsa.plugscape.core.ReleaseProviderInfo
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DownloadKind
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateState
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem

/** 三端共用的发行版查询和安装入口。保存平台及附件标识，每次安装重新解析下载地址。 */
class ReleasePluginService(
    private val installer: PluginInstaller,
    private val cacheDir: String,
    private val settings: () -> AcceleratorSettings = { AcceleratorSettings() },
    private val client: HttpClient = createPlatformHttpClient(),
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) : PluginReleaseCatalog {

    private val api = ReleaseApiClient(client, settings)
    private val adapters: Map<String, ReleaseProvider> = listOf(
        PublicReleaseProvider(
            info = ReleaseProviderInfo("github", "GitHub"),
            webHost = "github.com",
            repositoryApiBase = "https://api.github.com/repos",
            assetEndpoint = "assets",
            apiKind = DownloadKind.GITHUB_API,
            downloadKind = DownloadKind.GITHUB_DOWNLOAD,
            api = api,
        ),
        PublicReleaseProvider(
            info = ReleaseProviderInfo("gitee", "Gitee"),
            webHost = "gitee.com",
            repositoryApiBase = "https://gitee.com/api/v5/repos",
            assetEndpoint = "attach_files",
            apiKind = DownloadKind.OTHER,
            downloadKind = DownloadKind.OTHER,
            api = api,
        ),
    ).associateBy { it.info.id }

    override val providers: List<ReleaseProviderInfo> = adapters.values.map { it.info }

    override fun parseRepository(providerId: String, input: String): ReleaseRepositoryRef? =
        adapters[providerId]?.parseRepository(input)

    override suspend fun listReleases(repository: ReleaseRepositoryRef, cursor: String?): ReleasePage =
        provider(repository).listReleases(repository, cursor)

    override suspend fun listAssets(release: ReleaseRef): List<ReleaseAsset> =
        provider(release.repository).listAssets(release).map { it.asset }

    /** 重新绑定已有插件时同样走完整安装校验，并要求所选附件属于该插件。 */
    suspend fun install(
        asset: ReleaseAssetRef,
        expectedPluginId: String? = null,
        onProgress: PluginInstallProgressListener = {},
    ): InstallOutcome = installAsset(asset, expectedPluginId, expectedUpdate = null, onProgress = onProgress)

    suspend fun installUpdate(
        state: PluginUpdateState,
        pickedAsset: ReleaseAssetRef? = null,
        onProgress: PluginInstallProgressListener = {},
    ): InstallOutcome {
        val candidate = state.releaseUpdate
        val asset = pickedAsset ?: candidate?.asset
        if (candidate == null || candidate.version != state.latestVersion || asset == null || asset.release != candidate.release ||
            candidate.release.repository != candidate.origin.asset.release.repository
        ) {
            return InstallOutcome.Failure(InstallErrorCode.VERSION_CONFLICT, "发布附件更新候选已变更，请重新检查更新")
        }
        return installAsset(
            asset,
            expectedPluginId = null,
            expectedUpdate = PluginUpdateTarget(state.pluginId, candidate.version, candidate.origin),
            onProgress = onProgress,
        )
    }

    fun close() {
        client.close()
    }

    private suspend fun installAsset(
        asset: ReleaseAssetRef,
        expectedPluginId: String?,
        expectedUpdate: PluginUpdateTarget?,
        onProgress: PluginInstallProgressListener,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        val zip = temporaryInstallPath(cacheDir, "release", ".zip")
        try {
            onProgress(PluginInstallProgress.ResolvingPackage)
            val download = provider(asset.release.repository).listAssets(asset.release)
                .singleOrNull { it.asset.ref == asset }
                ?: throw InstallException(InstallErrorCode.INVALID_PACKAGE, "发布附件已变更，请重新查询后选择")
            val downloader = PluginPackageDownloader(client, DownloadUrlResolver(settings()), fileSystem)
            val result = downloader.downloadZip(download.url, zip.toString(), download.kind, download.sha256, onProgress)
            when (result) {
                is PackageDownloadResult.Failure -> InstallOutcome.Failure(result.code, result.message)
                is PackageDownloadResult.Success -> installer.installZip(
                    zipPath = result.path,
                    expectedUpdate = expectedUpdate,
                    releaseAsset = asset,
                    expectedPluginId = expectedPluginId,
                    onProgress = onProgress,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logFailure("PluginRelease", failure) { "安装 ${asset.release.repository.providerId} 发布附件失败" }
            InstallOutcome.Failure(
                (failure as? InstallException)?.code ?: InstallErrorCode.IO,
                failure.message ?: "安装发布附件失败",
            )
        } finally {
            runCatching { fileSystem.delete(zip, mustExist = false) }
                .onFailure { logFailure("PluginRelease", it) { "清理发布附件临时文件失败" } }
        }
    }

    private fun provider(repository: ReleaseRepositoryRef): ReleaseProvider =
        adapters[repository.providerId] ?: throw InstallException(InstallErrorCode.INVALID_PACKAGE, "不支持该发布平台")
}
