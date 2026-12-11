package com.muedsa.plugscape.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.muedsa.plugscape.core.logHttpDebug
import java.io.IOException
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 记录 Media3 的传输耗时、字节数和失败。实际请求和响应的逐跳头由网络拦截器记录。 */
@OptIn(UnstableApi::class)
internal class Media3HttpDebugDataSource private constructor(
    private val source: HttpDataSource,
    private val enabled: () -> Boolean,
) : DataSource by source {
    private var transfer: Transfer? = null

    override fun open(dataSpec: DataSpec): Long {
        if (!enabled()) return source.open(dataSpec)
        val active = Transfer(dataSpec.uri.toString(), TimeSource.Monotonic.markNow())
        transfer = active
        return try {
            source.open(dataSpec)
        } catch (error: IOException) {
            transfer = null
            if (enabled()) logHttpDebug(PLAYBACK_HTTP_LOG_TAG, "${active.url} 打开失败，${active.elapsedMs()} ms，$error")
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
        source.read(buffer, offset, length).also { count ->
            if (count > 0) transfer?.let { it.bytes += count }
        }
    } catch (error: IOException) {
        transfer?.let { if (enabled()) logHttpDebug(PLAYBACK_HTTP_LOG_TAG, "${it.url} 读取失败，${it.elapsedMs()} ms，$error") }
        throw error
    }

    override fun close() {
        val active = transfer
        transfer = null
        try {
            source.close()
        } finally {
            if (active != null && enabled()) {
                logHttpDebug(PLAYBACK_HTTP_LOG_TAG, "${active.url} 传输结束，${active.bytes} 字节，${active.elapsedMs()} ms")
            }
        }
    }

    private class Transfer(val url: String, val started: TimeMark, var bytes: Long = 0) {
        fun elapsedMs(): Long = started.elapsedNow().inWholeMilliseconds
    }

    companion object {
        fun factory(
            delegate: HttpDataSource.Factory,
            enabled: () -> Boolean,
        ): DataSource.Factory = DataSource.Factory {
            Media3HttpDebugDataSource(delegate.createDataSource(), enabled)
        }
    }
}
