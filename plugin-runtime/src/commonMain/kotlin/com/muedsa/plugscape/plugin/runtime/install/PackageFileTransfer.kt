package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.runtime.copyBoundedBodyTo
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.HashingSource
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import kotlin.random.Random

/** 插件包与应用安装包共用流式写入。调用方各自决定大小上限和移动前的校验。 */
internal class PackageFileTransfer(private val client: HttpClient, private val fileSystem: FileSystem) {

    suspend fun download(
        url: String,
        target: Path,
        byteLimit: Long,
        timeoutMs: Long,
        onProgress: (Int?) -> Unit,
        verify: (suspend (Path, Long) -> Unit)? = null,
    ) {
        // 回退重试要清空上一次进度，等待新响应提供总大小。
        onProgress(null)
        client.prepareGet(url) {
            timeout { requestTimeoutMillis = timeoutMs }
        }.execute { response ->
            if (response.status.value !in 200..299) error("HTTP ${response.status.value}")
            withContext(Dispatchers.IO) {
                target.parent?.let { fileSystem.createDirectories(it) }
                val partial = "$target.${Random.nextLong().toULong().toString(16)}.part".toPath()
                val sink = fileSystem.sink(partial, mustCreate = true).buffer()
                try {
                    // 压缩传输时 Content-Length 与读取字节数可能不同，此时使用不定进度。
                    val encoding = response.headers[HttpHeaders.ContentEncoding]
                    val total = response.contentLength()?.takeIf {
                        it in 1..byteLimit && (encoding == null || encoding.equals("identity", ignoreCase = true))
                    }
                    var previousPercent = -1
                    fun reportProgress(copied: Long) {
                        if (total == null) return
                        val percent = ((copied * 100) / total).toInt().coerceAtMost(100)
                        if (percent != previousPercent) {
                            previousPercent = percent
                            onProgress(percent)
                        }
                    }
                    val copied = sink.use {
                        reportProgress(0)
                        response.copyBoundedBodyTo(it, byteLimit, ::reportProgress)
                    }
                    verify?.invoke(partial, copied)
                    ensureActive()
                    fileSystem.atomicMove(partial, target)
                } catch (failure: Throwable) {
                    // 在 I/O 线程同步清理，取消后也不会留下部分写入的安装包。
                    runCatching { fileSystem.delete(partial, mustExist = false) }
                        .onFailure { logFailure("PackageDownload", it) { "清理下载临时文件失败" } }
                    throw failure
                }
            }
        }
    }
}

/** 分块校验大文件并响应取消，保持插件与 App 的摘要读取方式一致。 */
internal suspend fun FileSystem.packageSha256(path: Path): String {
    val context = currentCoroutineContext()
    val hash = HashingSource.sha256(source(path))
    val buffer = Buffer()
    hash.buffer().use { source ->
        while (source.read(buffer, 64L * 1024) != -1L) {
            context.ensureActive()
            buffer.clear()
        }
    }
    return hash.hash.hex()
}
