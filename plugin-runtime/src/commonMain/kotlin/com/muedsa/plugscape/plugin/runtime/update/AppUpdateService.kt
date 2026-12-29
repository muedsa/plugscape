package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.AppUpdateGateway
import com.muedsa.plugscape.core.AppUpdatePhase
import com.muedsa.plugscape.core.AppUpdateRelease
import com.muedsa.plugscape.core.AppUpdateState
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DownloadKind
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.install.AssetItem
import com.muedsa.plugscape.plugin.runtime.install.PackageFileTransfer
import com.muedsa.plugscape.plugin.runtime.install.ReleaseApiClient
import com.muedsa.plugscape.plugin.runtime.install.ReleaseItem
import com.muedsa.plugscape.plugin.runtime.install.packageSha256
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/** 手动上传的 Release 附件须按平台前缀和版本号命名。MANUAL 仍可检查版本和查看发行版。 */
enum class AppUpdateTarget(internal val filePrefix: String?, internal val extension: String?) {
    ANDROID("plugscape-android-", "apk"),
    WINDOWS_X64("plugscape-windows-x64-", "msi"),
    MANUAL(null, null),
}

enum class AppInstallerHandoff {
    PERMISSION_REQUIRED,
    OPENED,
    /** 系统可能在摘要校验完毕后回收临时文件，此时需要重新下载，不能只重试交接。 */
    PACKAGE_MISSING,
}

/** 查询固定的官方仓库。下载和安装只针对本次官方 Release 返回的兼容附件。 */
class AppUpdateService(
    override val currentVersion: String,
    private val target: AppUpdateTarget,
    client: HttpClient,
    cacheDir: String,
    private val accelerator: () -> AcceleratorSettings,
    private val handOff: (suspend (packagePath: String, version: String) -> AppInstallerHandoff)? = null,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) : AppUpdateGateway {
    override val releasesUrl = "https://github.com/muedsa/plugscape/releases"

    private val installedVersion = SemVer.parse(currentVersion) ?: SemVer.parse("$currentVersion.0")
    private val cache = cacheDir.toPath()
    private val api = ReleaseApiClient(client) { AcceleratorSettings() }
    private val transfer = PackageFileTransfer(client, fileSystem)
    private val operation = Mutex()
    private val mutableState = MutableStateFlow(AppUpdateState())
    override val state = mutableState.asStateFlow()
    private var candidate: Candidate? = null
    private var verified: Path? = null
    private var newerCandidate: Candidate? = null

    override suspend fun check() = exclusive {
        val previous = state.value
        mutableState.value = previous.copy(phase = AppUpdatePhase.CHECKING, error = null)
        try {
            val installed = checkNotNull(installedVersion) { "无法识别当前应用版本" }
            cleanupInstalledPackages(installed)
            val file = verified
            val releases = findReleases(installed, candidate?.asset?.takeIf { file != null })
            val retained = releases.retained
            val asset = retained?.asset
            // 官方附件未变且缓存仍在时，继续保留旧包的安装或授权状态。实际交接前仍需校验摘要。
            if (file != null && retained != null && asset != null && withContext(Dispatchers.IO) { matchesSize(file, asset) }) {
                candidate = retained
                val newer = releases.latest?.takeIf { it.version > retained.version }
                newerCandidate = newer
                mutableState.value = previous.copy(release = retained.release, newerVersion = newer?.release?.version, error = null)
            } else {
                select(releases.latest)
            }
        } catch (cancelled: CancellationException) {
            mutableState.value = previous
            throw cancelled
        } catch (failure: Exception) {
            logFailure("AppUpdate", failure) { "检查官方应用更新失败" }
            mutableState.value = previous.copy(error = "检查应用更新失败，请稍后重试。")
        }
    }

    override suspend fun selectNewer(version: String) = exclusive {
        // 后台刷新可能更换弹窗上的新版，按用户看到的版本确认切换。旧文件留给缓存清理。
        val newer = newerCandidate?.takeIf { it.release.version == version } ?: return@exclusive
        select(newer)
    }

    private fun select(update: Candidate?) {
        candidate = update
        verified = null
        newerCandidate = null
        mutableState.value = update?.let { AppUpdateState(AppUpdatePhase.AVAILABLE, it.release) }
            ?: AppUpdateState(AppUpdatePhase.CURRENT)
    }

    override suspend fun download() = exclusive {
        if (verified != null) return@exclusive
        val update = candidate ?: return@exclusive
        val asset = update.asset ?: return@exclusive
        val available = state.value.copy(phase = AppUpdatePhase.AVAILABLE, error = null)
        val working = available.copy(phase = AppUpdatePhase.DOWNLOADING)
        mutableState.value = working
        try {
            val destination = cache / asset.name
            val cached = withContext(Dispatchers.IO) { matches(destination, asset) }
            if (!cached) {
                val resolved = DownloadUrlResolver(accelerator()).resolve(asset.url, DownloadKind.GITHUB_DOWNLOAD)
                suspend fun attempt(url: String) {
                    transfer.download(
                        url = url,
                        target = destination,
                        byteLimit = asset.size,
                        timeoutMs = DOWNLOAD_TIMEOUT_MS,
                        onProgress = { percent -> mutableState.value = working.copy(percent = percent) },
                        verify = { path, bytes ->
                            mutableState.value = working.copy(phase = AppUpdatePhase.VERIFYING)
                            if (bytes != asset.size || fileSystem.packageSha256(path) != asset.sha256) {
                                throw InvalidAppPackage()
                            }
                        },
                    )
                }
                try {
                    attempt(resolved.primary)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val fallback = resolved.fallback ?: throw failure
                    logFailure("AppUpdate", failure) { "代理下载应用安装包失败，尝试直连" }
                    attempt(fallback)
                }
            }
            verified = destination
            mutableState.value = available.copy(phase = AppUpdatePhase.READY)
        } catch (cancelled: CancellationException) {
            mutableState.value = available
            throw cancelled
        } catch (failure: Exception) {
            logFailure("AppUpdate", failure) { "下载应用 ${update.release.version} 失败" }
            mutableState.value = available.copy(error = failure.message.takeIf { failure is InvalidAppPackage }
                ?: "下载安装包失败，请检查网络或存储空间后重试。")
        }
    }

    override suspend fun install() = exclusive {
        val openInstaller = handOff ?: return@exclusive
        val update = candidate ?: return@exclusive
        val asset = update.asset ?: return@exclusive
        val file = verified ?: return@exclusive
        val ready = state.value.copy(phase = AppUpdatePhase.READY, error = null)
        mutableState.value = ready.copy(phase = AppUpdatePhase.OPENING_INSTALLER)
        try {
            // 用户可能在授权界面停留，或者缓存被系统回收。交接前重新校验实际文件。
            if (!withContext(Dispatchers.IO) { matches(file, asset) }) throw InvalidAppPackage()
            val next = when (openInstaller(file.toString(), update.release.version)) {
                AppInstallerHandoff.PERMISSION_REQUIRED -> AppUpdatePhase.PERMISSION_REQUIRED
                AppInstallerHandoff.OPENED -> AppUpdatePhase.INSTALLER_OPENED
                AppInstallerHandoff.PACKAGE_MISSING -> throw InvalidAppPackage()
            }
            mutableState.value = ready.copy(phase = next)
        } catch (cancelled: CancellationException) {
            mutableState.value = ready
            throw cancelled
        } catch (failure: InvalidAppPackage) {
            verified = null
            mutableState.value = ready.copy(phase = AppUpdatePhase.AVAILABLE, error = "安装包已失效，请重新下载。")
        } catch (failure: Exception) {
            logFailure("AppUpdate", failure) { "无法交接应用安装包" }
            mutableState.value = ready.copy(error = failure.message ?: "无法打开系统安装器，请重试。")
        }
    }

    private suspend fun findReleases(installed: SemVer, pendingAsset: PackageAsset?): ReleaseCheck {
        var newest: Candidate? = null
        var newestWithAsset: Candidate? = null
        var retained: Candidate? = null
        val seen = mutableSetOf<Long>()
        var page: Int? = 1
        while (page != null) {
            // 直读官方摘要，文件即使经用户配置的代理下载也按同一份摘要验证。
            val result = api.getPage(RELEASES_API, page, DownloadKind.OTHER, ReleaseItem.serializer())
            val newItems = result.items.filter { seen.add(it.id) }
            for (item in newItems) {
                if (item.draft == true || item.preRelease == true) continue
                val version = SemVer.parse(item.tag.removePrefix(APP_TAG_PREFIX)) ?: continue
                if (item.tag != "$APP_TAG_PREFIX$version" || version.preRelease.isNotEmpty() || version <= installed) continue
                val asset = chooseAsset(item, version)
                val release = AppUpdateRelease(version.toString(), item.body.orEmpty().take(RELEASE_NOTES_LIMIT),
                    "$releasesUrl/tag/${item.tag}", asset?.size)
                val current = Candidate(version, release, asset)
                // 同版本重新上传可能改变摘要。用完整的附件信息识别仍可使用的旧包。
                if (pendingAsset != null && asset == pendingAsset) retained = current
                if (newest == null || version > newest.version) newest = current
                if (asset != null && (newestWithAsset == null || version > newestWithAsset.version)) newestWithAsset = current
            }
            page = result.nextPage.takeIf { newItems.isNotEmpty() }
        }
        return ReleaseCheck(newestWithAsset ?: newest, retained)
    }

    private fun chooseAsset(item: ReleaseItem, version: SemVer): PackageAsset? {
        if (handOff == null) return null
        val name = "${target.filePrefix ?: return null}$version.${target.extension}"
        val expectedUrl = "$releasesUrl/download/${item.tag}/$name"
        val match = item.assets.orEmpty().singleOrNull { asset ->
            asset.name == name && asset.state == "uploaded" && asset.downloadUrl == expectedUrl
        } ?: return null
        return match.toPackageAsset()
    }

    private fun AssetItem.toPackageAsset(): PackageAsset? {
        val bytes = size?.takeIf { it in 1..MAX_PACKAGE_BYTES } ?: return null
        val sha256 = digest?.lowercase()?.removePrefix("sha256:")?.takeIf(SHA256::matches) ?: return null
        return PackageAsset(name, downloadUrl, bytes, sha256)
    }

    private fun matchesSize(path: Path, asset: PackageAsset): Boolean {
        val metadata = fileSystem.metadataOrNull(path) ?: return false
        return metadata.isRegularFile && metadata.size == asset.size
    }

    private suspend fun matches(path: Path, asset: PackageAsset): Boolean =
        matchesSize(path, asset) && fileSystem.packageSha256(path) == asset.sha256

    /** 在新版本运行后回收已安装的包。只处理当前平台约定的文件名，授权中的新版包可继续使用。 */
    private suspend fun cleanupInstalledPackages(installed: SemVer) = withContext(Dispatchers.IO) {
        val prefix = target.filePrefix ?: return@withContext
        val suffix = ".${target.extension}"
        runCatchingCancellable {
            for (file in fileSystem.listOrNull(cache).orEmpty()) {
                if (!file.name.startsWith(prefix) || !file.name.endsWith(suffix)) continue
                val version = SemVer.parse(file.name.removePrefix(prefix).removeSuffix(suffix)) ?: continue
                if (version <= installed) fileSystem.delete(file, mustExist = false)
            }
        }.onFailure { logFailure("AppUpdate", it) { "清理已安装版本的更新缓存失败" } }
    }

    /** 检查、下载与交接单独串行，后台检查不排队覆盖用户刚看到的结果。 */
    private suspend fun exclusive(action: suspend () -> Unit) {
        if (!operation.tryLock()) return
        try {
            action()
        } finally {
            operation.unlock()
        }
    }

    private data class ReleaseCheck(val latest: Candidate?, val retained: Candidate?)
    private data class Candidate(val version: SemVer, val release: AppUpdateRelease, val asset: PackageAsset?)
    private data class PackageAsset(val name: String, val url: String, val size: Long, val sha256: String)
    private class InvalidAppPackage : Exception("安装包大小或 SHA-256 与官方发布信息不符。")

    private companion object {
        const val RELEASES_API = "https://api.github.com/repos/muedsa/plugscape/releases"
        const val APP_TAG_PREFIX = "app-v"
        const val MAX_PACKAGE_BYTES = 512L * 1024 * 1024
        const val DOWNLOAD_TIMEOUT_MS = 15L * 60 * 1000
        const val RELEASE_NOTES_LIMIT = 16_000
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
