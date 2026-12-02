package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpSendPipeline
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.parseClientCookiesHeader
import io.ktor.http.renderCookieHeader
import io.ktor.util.AttributeKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * 插件会话使用的 HTTP 客户端。同一插件的内容与页面调用可共用 Cookie 存储。
 *
 * Ktor 负责单次请求超时。流式读取正文并限制为 8 MiB，随后以文本或 Base64 返回给 SDK。
 */
class PluginHttpClient(
    client: HttpClient = createPlatformHttpClient(),
    cookies: CookiesStorage = AcceptAllCookiesStorage(),
    private val pluginId: String? = null,
) {

    /** 由会话在持有执行锁时更新，供引擎事件循环发起请求时读取。 */
    @Volatile
    internal var activeCallTiming: PluginCallTiming? = null

    private val baseClient = client
    private val followClient = configureClient(cookies)
    // Ktor 按客户端配置重定向。两个实例共用引擎和 Cookie，存储只由 followClient 关闭。
    private val manualClient = configureClient(
        cookies = object : CookiesStorage by cookies {
            override fun close() = Unit
        },
        manualRedirect = true,
    )

    private fun configureClient(
        cookies: CookiesStorage,
        manualRedirect: Boolean = false,
    ): HttpClient = baseClient.config {
        if (manualRedirect) followRedirects = false
        install(HttpCookies) {
            storage = cookies
        }
        expectSuccess = false
    }.apply {
        // 在 Ktor 选出自动 Cookie 后应用本次请求的覆盖值，避免将请求头当作新的服务端 Cookie。
        sendPipeline.intercept(HttpSendPipeline.State) {
            val explicit = context.attributes.getOrNull(EXPLICIT_COOKIE) ?: return@intercept
            val target = context.url.build()
            if (target.protocol != explicit.url.protocol || target.port != explicit.url.port ||
                !target.host.equals(explicit.url.host, ignoreCase = true)
            ) return@intercept

            val names = parseClientCookiesHeader(explicit.value).keys
            val automatic = cookies.get(target).filterNot { it.name in names }.map(::renderCookieHeader)
            context.headers[HttpHeaders.Cookie] = (listOf(explicit.value) + automatic).joinToString("; ")
        }
    }

    /** 手动模式返回首跳响应，其余模式沿用 Ktor 的重定向策略。两种模式都会保存响应中的 Cookie。 */
    suspend fun execute(url: String, init: JsonObject = JsonObject(emptyMap())): String {
        val method = init["method"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "GET"
        val headers = init["headers"] as? JsonObject
        val bodyText = init["body"]?.jsonPrimitive?.contentOrNull
        val bodyBytes = init["bodyBase64"]?.jsonPrimitive?.contentOrNull?.let { Base64.decode(it) }
        val timeoutMs = init["timeoutMs"]?.jsonPrimitive?.longOrNull ?: DEFAULT_TIMEOUT_MS
        val responseType = init["responseType"]?.jsonPrimitive?.contentOrNull ?: "text"
        val client = if (init["redirect"]?.jsonPrimitive?.contentOrNull == "manual") manualClient else followClient

        val request = client.prepareRequest(url) {
            this.method = HttpMethod(method)
            headers?.forEach { (key, value) ->
                value.jsonPrimitive.contentOrNull?.let { text ->
                    if (key.equals(HttpHeaders.Cookie, ignoreCase = true)) {
                        if (text.isNotBlank()) attributes.put(EXPLICIT_COOKIE, ExplicitCookie(this.url.build(), text))
                    } else {
                        header(key, text)
                    }
                }
            }
            timeout {
                requestTimeoutMillis = timeoutMs
            }
            when {
                bodyBytes != null -> setBody(bodyBytes)
                bodyText != null -> setBody(bodyText)
            }
        }
        val timing = currentCoroutineContext()[PluginCallTiming]
        val started = timing?.let { TimeSource.Monotonic.markNow() }
        timing?.startedHttpRequest()
        var headerWait: Duration? = null
        var bodyRead = Duration.ZERO
        var responseEncoding = Duration.ZERO
        var bodyBytesRead = 0
        try {
            return request.execute { response ->
                headerWait = started?.elapsedNow()
                val status = response.status.value
                // fetch 仍向插件返回 4xx/5xx，由插件决定是否需要重试或切换登录页。
                if (status in 400..599) {
                    logFailure("Plugin/${pluginId ?: "HTTP"}") {
                        "http.fetch $method ${httpOriginForLog(response.call.request.url.toString())} 返回 HTTP $status"
                    }
                }
                val bytes = try {
                    measurePluginStage(timing != null, { bodyRead = it }) { response.readBoundedBody(MAX_BODY_BYTES) }
                } catch (_: ResponseBodyTooLarge) {
                    logFailure("Plugin/${pluginId ?: "HTTP"}") {
                        "http.fetch $method ${httpOriginForLog(response.call.request.url.toString())} 响应超过 $MAX_BODY_BYTES 字节"
                    }
                    return@execute error("PARSE", "response body exceeds $MAX_BODY_BYTES bytes")
                }
                // 直接复用已读正文的长度。计时不复制缓冲区，也不需要读取任何额外内容。
                bodyBytesRead = bytes.size
                measurePluginStage(timing != null, { responseEncoding = it }) {
                    buildJsonObject {
                        put("status", status)
                        putJsonObject("headers") {
                            response.headers.entries().forEach { (name, values) ->
                                put(name, values.joinToString(","))
                            }
                        }
                        put("finalUrl", response.call.request.url.toString())
                        when (responseType) {
                            "json" -> put("jsonText", bytes.decodeToString())
                            "bytes" -> put("bytesBase64", Base64.encode(bytes))
                            else -> put("text", bytes.decodeToString())
                        }
                    }.toString()
                }
            }
        } finally {
            if (timing != null && started != null) {
                // 连响应头都未收到时，将失败前的耗时记在等待响应头阶段。
                timing.finishedHttpRequest(headerWait ?: started.elapsedNow(), bodyRead, responseEncoding, bodyBytesRead)
            }
        }
    }

    fun close() {
        manualClient.close()
        followClient.close()
        baseClient.close()
    }

    private fun error(code: String, message: String): String = buildJsonObject {
        put("__error", true)
        put("code", code)
        put("message", message)
    }.toString()

    private data class ExplicitCookie(val url: Url, val value: String)

    private companion object {
        val EXPLICIT_COOKIE = AttributeKey<ExplicitCookie>("PlugscapeExplicitCookie")
        const val DEFAULT_TIMEOUT_MS = 20_000L
        const val MAX_BODY_BYTES = 8L * 1024 * 1024
    }
}
