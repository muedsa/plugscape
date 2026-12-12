package com.muedsa.plugscape.plugin.runtime

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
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
    // HEAD 和 304 没有正文，Content-Length 可以表示对应 GET 的资源大小（RFC 9110 §8.6）。
    // 直接返回，交由 HttpStatement.execute 释放响应，避免 OkHttp 在持久连接上等待 304 的正文。
    if (call.request.method == HttpMethod.Head || status == HttpStatusCode.NotModified) return 0L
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
