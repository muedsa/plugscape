package com.muedsa.plugscape.search

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import java.net.Inet4Address
import java.net.URLDecoder
import java.util.UUID

private const val MAX_FORM_BYTES = 4096L
internal const val MAX_KEYWORD_LENGTH = 200

/** 一次扫码只接收一个关键词。地址、端口和随机路径都属于本次会话。 */
internal suspend fun awaitLanSearchKeyword(
    lanAddress: Inet4Address,
    onReady: (String) -> Unit,
): String {
    val qrHost = requireNotNull(lanAddress.hostAddress)
    val path = "/${UUID.randomUUID().toString().replace("-", "")}"
    val received = CompletableDeferred<String>()
    val submitLock = Mutex()
    val server = embeddedServer(
        factory = CIO,
        configure = {
            // 监听用 IPv4 通配地址，二维码使用电视的实际局域网地址。端口由系统分配。
            connector {
                host = "0.0.0.0"
                port = 0
            }
            connectionIdleTimeoutSeconds = 15
        },
    ) {
        routing {
            route(path) {
                get { call.respondSearchPage(searchFormPage()) }
                post {
                    if (!call.request.contentType().match(ContentType.Application.FormUrlEncoded)) {
                        call.respondSearchPage(searchFormPage("请使用此网页提交。"), HttpStatusCode.UnsupportedMediaType)
                        return@post
                    }
                    // 编码后的中文可能占用多个字节。先限制请求正文，再检查解码后的关键词长度。
                    val body = call.receiveChannel().readBuffer(MAX_FORM_BYTES + 1).readByteArray()
                    if (body.size > MAX_FORM_BYTES) {
                        call.respondSearchPage(searchFormPage("关键词过长。"), HttpStatusCode.PayloadTooLarge)
                        return@post
                    }
                    val keyword = decodeKeyword(body.decodeToString())
                    if (keyword == null) {
                        call.respondSearchPage(
                            searchFormPage("请输入 1 至 $MAX_KEYWORD_LENGTH 个有效字符。"),
                            HttpStatusCode.BadRequest,
                        )
                        return@post
                    }
                    submitLock.withLock {
                        if (received.isCompleted) {
                            call.respondSearchPage(searchSentPage(), HttpStatusCode.Conflict)
                        } else {
                            // 先发回确认页，再让电视关掉本次会话，避免手机提交后看到连接中断。
                            call.respondSearchPage(searchSentPage())
                            received.complete(keyword)
                        }
                    }
                }
            }
        }
    }
    try {
        server.startSuspend()
        val port = server.engine.resolvedConnectors().single().port
        onReady("http://$qrHost:$port$path")
        return received.await()
    } finally {
        // 返回、换页或 Activity 进入后台时，取消接收也要实际关闭监听端口。
        withContext(NonCancellable) {
            server.stopSuspend(gracePeriodMillis = if (received.isCompleted) 250 else 0, timeoutMillis = 1000)
        }
    }
}

private fun decodeKeyword(form: String): String? {
    val prefix = "keyword="
    if (!form.startsWith(prefix) || '&' in form) return null
    val keyword = runCatching { URLDecoder.decode(form.removePrefix(prefix), Charsets.UTF_8.name()).trim() }
        .getOrNull() ?: return null
    return keyword.takeIf { it.length in 1..MAX_KEYWORD_LENGTH && it.none(Char::isISOControl) }
}

private suspend fun ApplicationCall.respondSearchPage(html: String, status: HttpStatusCode = HttpStatusCode.OK) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(html, ContentType.Text.Html, status)
}
