package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.HttpSendPipeline
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.parseClientCookiesHeader
import io.ktor.http.renderCookieHeader
import io.ktor.util.AttributeKey
import io.ktor.websocket.ChannelOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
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
 * Ktor 负责单次请求超时。按请求上限流式读取正文，最多 8 MiB，随后按调用所需解码。
 */
class PluginHttpClient(
    client: HttpClient = createPlatformHttpClient(),
    internal val cookies: CookiesStorage = AcceptAllCookiesStorage(),
    private val pluginId: String? = null,
    private val useSuspendingWebSockets: Boolean = false,
) {

    /** 由会话在持有执行锁时更新，供引擎事件循环发起请求时读取。 */
    @Volatile
    internal var activeCallTiming: PluginCallTiming? = null

    private val clientLifetime = client.coroutineContext.job
    private val normal = Transport(client)
    private val ipv4 = lazy {
        val factory = client.attributes.getOrNull(Ipv4ClientFactory)
            ?: throw NativeCallError("CAPABILITY_MISSING", "当前 HTTP 引擎没有 IPv4 连接池")
        Transport(factory())
    }

    private inner class Transport(val base: HttpClient) {
        val follow = configureClient(base, manualRedirect = false)
        val manual = configureClient(base, manualRedirect = true)
        // 只有实时弹幕实际打开 WebSocket 时才创建专用客户端，并在本会话结束时关闭。
        private val suspendingSocket = lazy {
            if (!useSuspendingWebSockets) return@lazy null
            base.attributes.getOrNull(SuspendingWebSocketClientFactory)?.invoke {
                configureTransport(suspendingWebSockets = true)
            }?.withExplicitCookies()?.also { socket ->
                // 根客户端已结束时立即关闭，覆盖退出播放与首次连接同时发生的情况。
                clientLifetime.invokeOnCompletion { socket.close() }
            }
        }
        val webSocketClient: HttpClient get() = suspendingSocket.value ?: follow

        fun close() {
            manual.close()
            follow.close()
            base.close()
        }
    }

    private fun configureClient(
        base: HttpClient,
        manualRedirect: Boolean,
    ): HttpClient = base.config { configureTransport(manualRedirect) }.withExplicitCookies()

    private fun HttpClientConfig<*>.configureTransport(
        manualRedirect: Boolean = false,
        suspendingWebSockets: Boolean = false,
    ) {
        if (manualRedirect) followRedirects = false
        install(HttpTimeout)
        install(HttpCookies) {
            // 自动/手动重定向与 IPv4 连接池共用同一份 Cookie 状态。
            storage = object : CookiesStorage by cookies { override fun close() = Unit }
        }
        install(WebSockets) {
            if (suspendingWebSockets) {
                // CIO 能在读取及组装帧时校验大小。每条连接的队列满后暂停对应方向的传输。
                maxFrameSize = NATIVE_BYTES_LIMIT.toLong()
                channels {
                    incoming = bounded(capacity = 256, onOverflow = ChannelOverflow.SUSPEND)
                    outgoing = bounded(capacity = 16, onOverflow = ChannelOverflow.SUSPEND)
                }
            } else {
                channels {
                    // OkHttp 从监听器投递帧，满时关闭接收队列，由 NativeSockets 校验已取出的消息大小。
                    incoming = bounded(capacity = 16, onOverflow = ChannelOverflow.CLOSE)
                    outgoing = bounded(capacity = 4)
                }
            }
        }
        expectSuccess = false
    }

    private fun HttpClient.withExplicitCookies(): HttpClient = apply {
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
        return try {
            exchange(
                url, method, headers?.mapValues { it.value.jsonPrimitive.contentOrNull }.orEmpty(),
                bodyBytes ?: bodyText, timeoutMs, init["redirect"]?.jsonPrimitive?.contentOrNull == "manual", null,
                responseByteLimit(init["maxResponseBytes"]),
            ) { response ->
                buildJsonObject {
                    put("status", response.status)
                    putJsonObject("headers") { response.headers.forEach { (name, values) -> put(name, values.joinToString(",")) } }
                    put("finalUrl", response.finalUrl)
                    when (responseType) {
                        "json" -> put("jsonText", response.body.decodeToString())
                        "bytes" -> put("bytesBase64", Base64.encode(response.body))
                        else -> put("text", response.body.decodeToString())
                    }
                }.toString()
            }
        } catch (failure: NativeCallError) {
            error(failure.code, failure.message.orEmpty())
        } catch (failure: ResponseBodyTooLarge) {
            error("PARSE", failure.message.orEmpty())
        }
    }

    internal suspend fun <T> fetch(url: String, options: NativeObject, transform: (NativeResponse) -> T): T {
        val method = options["method"]?.nativeString("method")?.uppercase() ?: "GET"
        val headers = options["headers"]?.nativeObject("headers")?.mapValues { it.value.nativeString("header") }.orEmpty()
        val timeout = options["timeoutMs"]?.nativeInt("timeoutMs", 1..Int.MAX_VALUE)?.toLong() ?: DEFAULT_TIMEOUT_MS
        val manual = when (options["redirect"]) {
            null, "follow" -> false
            "manual" -> true
            else -> nativeArgument("redirect 应为 follow 或 manual")
        }
        return exchange(
            url, method, headers, options["body"], timeout, manual, options["ipFamily"],
            responseByteLimit(options["maxResponseBytes"]), transform,
        )
    }

    /** JSON 桥和类型化桥共用参数校验。只允许收紧当前请求的限制，不改变其他并发请求。 */
    private fun responseByteLimit(value: Any?): Long {
        if (value == null || value === JsonNull) return NATIVE_BYTES_LIMIT.toLong()
        // JSON 中的数字字符串也必须拒绝，避免与类型化调用的行为不同。
        val number = if (value is JsonPrimitive && !value.isString) value.doubleOrNull else value
        return number.nativeInt("maxResponseBytes", 1..NATIVE_BYTES_LIMIT).toLong()
    }

    private fun transport(family: Any?): Transport = when (family) {
        null, "auto" -> normal
        "ipv4" -> ipv4.value
        else -> nativeArgument("ipFamily 应为 auto 或 ipv4")
    }

    private suspend fun <T> exchange(
        url: String,
        method: String,
        headers: Map<String, String?>,
        body: Any?,
        timeoutMs: Long,
        manual: Boolean,
        family: Any?,
        maxResponseBytes: Long,
        transform: (NativeResponse) -> T,
    ): T {
        val transport = transport(family)
        val client = if (manual) transport.manual else transport.follow

        val request = client.prepareRequest(url) {
            this.method = HttpMethod(method)
            headers.forEach { (key, value) ->
                value?.let { text ->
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
            when (body) {
                is ByteArray -> setBody(body)
                is String -> setBody(body)
                null -> Unit
                else -> nativeArgument("请求正文必须为字符串或 Uint8Array")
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
                    // 即使服务端忽略 Range 或未提供 Content-Length，也在解码正文前按实际字节数限制。
                    measurePluginStage(timing != null, { bodyRead = it }) { response.readBoundedBody(maxResponseBytes) }
                } catch (failure: ResponseBodyTooLarge) {
                    logFailure("Plugin/${pluginId ?: "HTTP"}") {
                        "http.fetch $method ${httpOriginForLog(response.call.request.url.toString())} 响应超过 $maxResponseBytes 字节"
                    }
                    throw failure
                }
                // 直接复用已读正文的长度。计时不复制缓冲区，也不需要读取任何额外内容。
                bodyBytesRead = bytes.size
                measurePluginStage(timing != null, { responseEncoding = it }) {
                    transform(NativeResponse(status, response.headers.entries().associate { it.key to it.value },
                        response.call.request.url.toString(), bytes))
                }
            }
        } finally {
            if (timing != null && started != null) {
                // 连响应头都未收到时，将失败前的耗时记在等待响应头阶段。
                timing.finishedHttpRequest(headerWait ?: started.elapsedNow(), bodyRead, responseEncoding, bodyBytesRead)
            }
        }
    }

    internal suspend fun webSocket(
        address: String,
        options: NativeObject,
        use: suspend DefaultClientWebSocketSession.() -> Unit,
    ) {
        val client = transport(options["ipFamily"]).webSocketClient
        val protocols = options["protocols"]?.nativeList("protocols")?.map { it.nativeString("protocol") }.orEmpty()
        val headers = options["headers"]?.nativeObject("headers").orEmpty()
        if (!address.startsWith("ws://", true) && !address.startsWith("wss://", true)) nativeArgument("需要 ws 或 wss 地址")
        // 在调用者的协程内持有 Upgrade 请求，让握手超时和会话回收同时结束传输。
        client.webSocket(
            request = {
                url(address)
                for ((key, value) in headers) {
                    val text = value.nativeString("header")
                    if (key.equals(HttpHeaders.Cookie, true)) {
                        val target = url.build()
                        attributes.put(EXPLICIT_COOKIE, ExplicitCookie(target, text))
                    } else header(key, text)
                }
                if (protocols.isNotEmpty()) header("Sec-WebSocket-Protocol", protocols.joinToString(", "))
            },
            block = use,
        )
    }

    fun close() {
        normal.close()
        if (ipv4.isInitialized()) ipv4.value.close()
        cookies.close()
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
    }
}

internal data class NativeResponse(val status: Int, val headers: Map<String, List<String>>, val finalUrl: String, val body: ByteArray) {
    fun metadata(): NativeObject = mapOf(
        "status" to status,
        "headers" to headers.mapValues { it.value.joinToString(",") },
        "headerValues" to headers.mapKeys { it.key.lowercase() },
        "finalUrl" to finalUrl,
    )

    fun headerEncoding(): String? = headers.entries.firstOrNull { it.key.equals(HttpHeaders.ContentType, true) }
        ?.value?.firstOrNull()?.let { value ->
            runCatching { io.ktor.http.ContentType.parse(value).parameter("charset") }.getOrNull()
        }
}
