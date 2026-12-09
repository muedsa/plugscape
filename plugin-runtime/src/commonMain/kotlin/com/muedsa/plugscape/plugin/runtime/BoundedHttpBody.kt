package com.muedsa.plugscape.plugin.runtime

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import okio.Buffer
import okio.BufferedSink

internal class ResponseBodyTooLarge(limit: Long) : Exception("response body exceeds $limit bytes")

/** 仅在流式 HttpStatement.execute 块内调用，避免 Ktor 先缓存整个响应。 */
internal suspend fun HttpResponse.readBoundedBody(limit: Long): ByteArray {
    val buffer = Buffer()
    copyBoundedBodyTo(buffer, limit)
    return buffer.readByteArray()
}

/**
 * Content-Length 可用于提前拒绝，但仍对实际读取的正文计数。到达上限后最多再读
 * 一个字节确认是否结束，异常由流式请求块负责关闭连接。
 */
internal suspend fun HttpResponse.copyBoundedBodyTo(
    sink: BufferedSink,
    limit: Long,
    onBytesCopied: ((Long) -> Unit)? = null,
): Long {
    if (contentLength()?.let { it > limit } == true) throw ResponseBodyTooLarge(limit)
    val channel = bodyAsChannel()
    val buffer = ByteArray(8 * 1024)
    var remaining = limit
    while (true) {
        val count = channel.readAvailable(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
        if (count < 0) {
            channel.closedCause?.let { throw it }
            return limit - remaining
        }
        if (count > remaining) throw ResponseBodyTooLarge(limit)
        sink.write(buffer, 0, count)
        remaining -= count
        onBytesCopied?.invoke(limit - remaining)
    }
}
