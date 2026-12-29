package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DownloadKind
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/** 本地导入和网络下载共用插件压缩包的落盘上限。 */
const val MAX_PLUGIN_PACKAGE_BYTES = 32L * 1024 * 1024

sealed interface PackageDownloadResult {
    data class Success(val path: String) : PackageDownloadResult

    data class Failure(val message: String, val code: InstallErrorCode = InstallErrorCode.IO) : PackageDownloadResult
}

/**
 * 把 ZIP 或 tarball 流式写入临时文件，32 MiB 内完整接收后才替换目标文件。
 * 启用加速时可回退到原始地址。解包与内容校验由上层安装服务完成。
 */
class PluginPackageDownloader(
    client: HttpClient = createPlatformHttpClient(),
    private val resolver: DownloadUrlResolver = DownloadUrlResolver(AcceleratorSettings()),
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {
    private val transfer = PackageFileTransfer(client, fileSystem)

    suspend fun download(
        url: String,
        targetPath: String,
        onProgress: PluginInstallProgressListener = {},
    ): PackageDownloadResult = download(url, targetPath, DownloadKind.GITHUB_DOWNLOAD, onProgress, verify = null)

    /** 代理下载和直连重试必须使用同一份预期大小和摘要，失败的临时文件不交给解包器。 */
    internal suspend fun downloadZip(
        url: String,
        targetPath: String,
        kind: DownloadKind,
        expectedSha256: String?,
        expectedSize: Long?,
        onProgress: PluginInstallProgressListener = {},
    ): PackageDownloadResult = download(url, targetPath, kind, onProgress) { file, bytes ->
        onProgress(PluginInstallProgress.PreparingPackage)
        if (expectedSize != null && bytes != expectedSize) {
            throw InstallException(InstallErrorCode.HASH_MISMATCH, "发布附件大小与平台记录不符")
        }
        val isZip = fileSystem.read(file) { request(4) && readInt() in ZIP_SIGNATURES }
        if (!isZip) throw InstallException(InstallErrorCode.INVALID_PACKAGE, "下载内容不是 ZIP 附件")
        if (expectedSha256 != null && !fileSystem.packageSha256(file).equals(expectedSha256, ignoreCase = true)) {
            throw InstallException(InstallErrorCode.HASH_MISMATCH, "发布附件 SHA-256 校验失败")
        }
    }

    private suspend fun download(
        url: String,
        targetPath: String,
        kind: DownloadKind,
        onProgress: PluginInstallProgressListener,
        verify: (suspend (Path, Long) -> Unit)?,
    ): PackageDownloadResult {
        val resolved = resolver.resolve(url, kind)
        val first = attempt(resolved.primary, targetPath, onProgress, verify)
        if (first is PackageDownloadResult.Success) return first
        if (resolved.fallback != null) {
            val second = attempt(resolved.fallback, targetPath, onProgress, verify)
            // 若先遇到代理网络错误，随后直连拿到了不匹配的包，应明确报告完整性校验失败。
            if (second is PackageDownloadResult.Success ||
                (second is PackageDownloadResult.Failure && second.code == InstallErrorCode.HASH_MISMATCH)
            ) return second
        }
        return first
    }

    private suspend fun attempt(
        url: String,
        targetPath: String,
        onProgress: PluginInstallProgressListener,
        verify: (suspend (Path, Long) -> Unit)?,
    ): PackageDownloadResult = try {
        val target = targetPath.toPath()
        transfer.download(
            url, target, MAX_PLUGIN_PACKAGE_BYTES, REQUEST_TIMEOUT_MS,
            onProgress = { onProgress(PluginInstallProgress.Downloading(it)) },
            verify = verify,
        )
        PackageDownloadResult.Success(target.toString())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        logFailure("PluginDownload", error) { "下载插件包失败，目标 ${httpOriginForLog(url)}" }
        PackageDownloadResult.Failure(
            error.message ?: "download failed",
            (error as? InstallException)?.code ?: InstallErrorCode.IO,
        )
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 60_000L
        val ZIP_SIGNATURES = setOf(0x504B0304, 0x504B0506)
    }
}
