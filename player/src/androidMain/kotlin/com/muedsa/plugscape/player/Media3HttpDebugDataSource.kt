package com.muedsa.plugscape.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import com.muedsa.plugscape.core.logHttpDebug
import java.io.IOException
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 在 Media3 的 HTTP 源外观察每次 open/read/close，原有数据源继续负责重定向、Range 和视频流。 */
@OptIn(UnstableApi::class)
internal class Media3HttpDebugDataSource private constructor(
    private val source: DefaultHttpDataSource,
    private val defaultHeaders: Map<String, String>,
    private val enabled: () -> Boolean,
) : DataSource by source {
    private var transfer: Transfer? = null

    override fun open(dataSpec: DataSpec): Long {
        if (!enabled()) return source.open(dataSpec)
        val active = Transfer(dataSpec.uri.toString(), TimeSource.Monotonic.markNow())
        transfer = active
        val range = HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)
        logHttpDebug(TAG, buildString {
            append("${dataSpec.httpMethodString} ${dataSpec.uri}")
            for ((name, value) in defaultHeaders + dataSpec.httpRequestHeaders) {
                if (range == null || !name.equals("Range", ignoreCase = true)) append("\n$name: $value")
            }
            range?.let { append("\nRange: $it") }
        })
        return try {
            source.open(dataSpec).also {
                if (enabled()) logHttpDebug(TAG, buildString {
                    append("HTTP ${source.responseCode} ${source.uri ?: dataSpec.uri} 响应头用时 ${active.elapsedMs()} ms")
                    appendResponseHeaders(source.responseHeaders)
                })
            }
        } catch (error: IOException) {
            transfer = null
            if (enabled()) logHttpDebug(TAG, buildString {
                append("${dataSpec.uri} 连接失败，${active.elapsedMs()} ms，$error")
                if (error is HttpDataSource.InvalidResponseCodeException) {
                    append("\nHTTP ${error.responseCode} ${error.responseMessage.orEmpty()}")
                    appendResponseHeaders(error.headerFields)
                }
            })
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
        source.read(buffer, offset, length).also { count ->
            if (count > 0) transfer?.let { it.bytes += count }
        }
    } catch (error: IOException) {
        transfer?.let { if (enabled()) logHttpDebug(TAG, "${it.url} 读取失败，${it.elapsedMs()} ms，$error") }
        throw error
    }

    override fun close() {
        val active = transfer
        transfer = null
        try {
            source.close()
        } finally {
            if (active != null && enabled()) {
                logHttpDebug(TAG, "${active.url} 传输结束，${active.bytes} 字节，${active.elapsedMs()} ms")
            }
        }
    }

    private fun StringBuilder.appendResponseHeaders(headers: Map<String, List<String>>) {
        for ((name, values) in headers) for (value in values) append("\n$name: $value")
    }

    private class Transfer(val url: String, val started: TimeMark, var bytes: Long = 0) {
        fun elapsedMs(): Long = started.elapsedNow().inWholeMilliseconds
    }

    companion object {
        private const val TAG = "Player/HTTP"

        fun factory(
            delegate: DefaultHttpDataSource.Factory,
            defaultHeaders: Map<String, String>,
            enabled: () -> Boolean,
        ): DataSource.Factory = DataSource.Factory {
            Media3HttpDebugDataSource(delegate.createDataSource(), defaultHeaders, enabled)
        }
    }
}
