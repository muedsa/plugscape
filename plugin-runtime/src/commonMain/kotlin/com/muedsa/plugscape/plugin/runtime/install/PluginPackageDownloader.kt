package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DownloadKind
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import com.muedsa.plugscape.plugin.runtime.copyBoundedBodyTo
import com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareGet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.HashingSource
import okio.Path
import okio.Path.Companion.toPath
import okio.blackholeSink
import okio.buffer
import kotlin.random.Random

sealed interface PackageDownloadResult {
    data class Success(val path: String) : PackageDownloadResult

    data class Failure(val message: String, val code: InstallErrorCode = InstallErrorCode.IO) : PackageDownloadResult
}

/**
 * 把 ZIP 或 tarball 流式写入临时文件，32 MiB 内完整接收后才替换目标文件。
 * 启用加速时可回退到原始地址。解包与内容校验由上层安装服务完成。
 */
class PluginPackageDownloader(
    private val client: HttpClient = createPlatformHttpClient(),
    private val resolver: DownloadUrlResolver = DownloadUrlResolver(AcceleratorSettings()),
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {

    suspend fun download(url: String, targetPath: String): PackageDownloadResult =
        download(url, targetPath, DownloadKind.GITHUB_DOWNLOAD, verify = null)

    /** 在移动临时文件前校验 ZIP 和平台给出的原始文件摘要，校验失败仍可按代理设置直连重试。 */
    internal suspend fun downloadZip(
        url: String,
        targetPath: String,
        kind: DownloadKind,
        expectedSha256: String?,
    ): PackageDownloadResult = download(url, targetPath, kind) { file ->
        val isZip = fileSystem.read(file) { request(4) && readInt() in ZIP_SIGNATURES }
        if (!isZip) throw InstallException(InstallErrorCode.INVALID_PACKAGE, "下载内容不是 ZIP 附件")
        if (expectedSha256 != null) {
            val hashingSource = HashingSource.sha256(fileSystem.source(file))
            hashingSource.buffer().use { it.readAll(blackholeSink()) }
            if (!hashingSource.hash.hex().equals(expectedSha256, ignoreCase = true)) {
                throw InstallException(InstallErrorCode.HASH_MISMATCH, "发布附件 SHA-256 校验失败")
            }
        }
    }

    private suspend fun download(
        url: String,
        targetPath: String,
        kind: DownloadKind,
        verify: ((Path) -> Unit)?,
    ): PackageDownloadResult {
        val resolved = resolver.resolve(url, kind)
        val first = attempt(resolved.primary, targetPath, verify)
        if (first is PackageDownloadResult.Success) return first
        if (resolved.fallback != null) {
            val second = attempt(resolved.fallback, targetPath, verify)
            if (second is PackageDownloadResult.Success) return second
        }
        return first
    }

    private suspend fun attempt(url: String, targetPath: String, verify: ((Path) -> Unit)?): PackageDownloadResult = try {
        client.prepareGet(url) {
            timeout {
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
            }
        }.execute { response ->
            if (response.status.value !in 200..299) {
                logFailure("PluginDownload") {
                    "下载插件包失败，目标 ${httpOriginForLog(response.call.request.url.toString())}，HTTP ${response.status.value}"
                }
                return@execute PackageDownloadResult.Failure("HTTP ${response.status.value} for $url")
            }
            withContext(Dispatchers.IO) {
                val target = targetPath.toPath()
                val partial = "$targetPath.${Random.nextLong().toULong().toString(16)}.part".toPath()
                target.parent?.let { fileSystem.createDirectories(it) }
                val sink = fileSystem.sink(partial, mustCreate = true).buffer()
                try {
                    sink.use { response.copyBoundedBodyTo(it, MAX_PACKAGE_BYTES) }
                    verify?.invoke(partial)
                    ensureActive()
                    fileSystem.atomicMove(partial, target)
                } catch (error: Throwable) {
                    runCatching { fileSystem.delete(partial, mustExist = false) }
                    throw error
                }
                PackageDownloadResult.Success(target.toString())
            }
        }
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
        const val MAX_PACKAGE_BYTES = 32L * 1024 * 1024
        val ZIP_SIGNATURES = setOf(0x504B0304, 0x504B0506)
    }
}
