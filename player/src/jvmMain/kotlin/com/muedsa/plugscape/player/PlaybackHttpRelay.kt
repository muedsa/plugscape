package com.muedsa.plugscape.player

import com.muedsa.plugscape.core.logHttpDebug
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.time.TimeSource

/**
 * 本次播放独占的回环服务负责转发自定义请求头，并在跨源请求中去掉登录凭据。
 * 播放器负责解复用、缓冲和跳转。媒体正文直接传输，仅自适应清单需要改写子资源地址。
 */
internal class PlaybackHttpRelay(
    descriptor: PlaybackDescriptor,
    private val debugEnabled: () -> Boolean = { false },
    private val debugLog: (String) -> Unit = { logHttpDebug("Player/HTTP", it) },
    bodyIdleTimeout: Duration = Duration.ofSeconds(20),
) : AutoCloseable {
    private val root = URI(descriptor.url).also { require(it.isHttp()) }
    private val bodyIdleNanos = bodyIdleTimeout.toNanos().also { require(it > 0L) }
    private val headers = descriptor.headers.mapKeys { (name, _) ->
        name.lowercase().let { if (it == "referrer") "referer" else it }
    }
    private val rootOrigin = root.origin()
    private val prefix = "/${UUID.randomUUID()}/"
    // 仅替换查询串的分片和密钥会继承 .m3u8 等后缀。用本地路径标明它们是媒体资源，
    // 避免按后缀改写二进制内容，也无需为直播中不断出现的新分片保存逐条记录。
    private val mediaPrefix = "${prefix}media/"
    private val origins = mutableListOf<URI>()
    private val hints = ConcurrentHashMap<URI, StreamKind>()
    private val openBodies = ConcurrentHashMap.newKeySet<InputStream>()
    private val executor = Executors.newCachedThreadPool { task ->
        Thread(task, "Plugscape media HTTP").apply { isDaemon = true }
    }
    // 同一条媒体流的并发请求共用计时线程。短分片结束后立即移除已取消的检查，避免持有旧响应。
    private val timer = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "Plugscape media read timeout").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val local = "http://127.0.0.1:${server.address.port}"

    private val closed = AtomicBoolean()
    val url: String = relayUrl(root, descriptor.kind)

    init {
        server.executor = executor
        server.createContext(prefix, ::serve)
        server.start()
    }

    private fun serve(exchange: HttpExchange) {
        var target: URI? = null
        val started = if (debugEnabled()) TimeSource.Monotonic.markNow() else null
        try {
            val method = exchange.requestMethod
            if (method != "GET" && method != "HEAD") {
                exchange.sendResponseHeaders(405, -1)
                return
            }
            val upstream = upstreamUrl(exchange.requestURI)
            if (upstream == null || closed.get()) {
                exchange.sendResponseHeaders(404, -1)
                return
            }
            target = upstream
            val first = fetch(exchange, upstream)
            val manifest = exchange.manifestKind(upstream, first.header("Content-Type").orEmpty())
            if (manifest != null) hints[upstream] = manifest
            val response = if (first.statusCode() == 206 && manifest != null) {
                // 无后缀地址可能要收到响应后才知道是清单，丢弃局部内容并重新读取完整正文。
                first.body().close()
                fetch(exchange, upstream)
            } else first
            RelayBody(response.body()).use { input ->
                openBodies += input
                try {
                    if (!closed.get()) {
                        val bytes = respond(exchange, response, input, upstream, manifest)
                        if (bytes != null && started != null && debugEnabled()) {
                            debugLog("$upstream 传输结束，$bytes 字节，${started.elapsedNow().inWholeMilliseconds} ms")
                        }
                    }
                } finally {
                    openBodies -= input
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!closed.get() && started != null && debugEnabled()) {
                debugLog("${target ?: root} 转发失败，${started.elapsedNow().inWholeMilliseconds} ms，$error")
            }
            if (!closed.get() && exchange.responseCode < 0) {
                // 已发出响应头的分片只能结束连接，不能再往媒体数据中写入第二个 HTTP 响应。
                exchange.responseHeaders.clear()
                runCatching { exchange.sendResponseHeaders(if (error is HttpTimeoutException) 504 else 502, -1) }
            }
        } finally {
            exchange.close()
        }
    }

    private fun fetch(exchange: HttpExchange, upstream: URI): HttpResponse<InputStream> {
        val request = HttpRequest.newBuilder(upstream)
            .timeout(Duration.ofSeconds(20))
            .method(exchange.requestMethod, HttpRequest.BodyPublishers.noBody())
        val sameOrigin = upstream.origin() == rootOrigin
        val isManifest = exchange.manifestKind(upstream) != null
        headers.forEach { (name, value) ->
            // 跨域重定向和 CDN 子资源不继承原站登录凭据。
            if (name !in managedHeaders && (sameOrigin || name !in credentials) &&
                (!isManifest || name !in rangeHeaders)
            ) {
                request.setHeader(name, value)
            }
        }
        request.setHeader("Accept-Encoding", "identity")
        forwardedRequestHeaders.forEach { name ->
            exchange.requestHeaders.getFirst(name)?.let { request.setHeader(name, it) }
        }
        // 改写后的清单偏移量和原文件不同。已知的清单总是读完整正文。
        if (!isManifest) {
            for (name in rangeHeaders) {
                exchange.requestHeaders.getFirst(name)?.let { request.setHeader(name, it) }
            }
        }
        val outgoing = request.build()
        val started = if (debugEnabled()) TimeSource.Monotonic.markNow() else null
        if (started != null) debugLog(buildString {
            append("${outgoing.method()} ${outgoing.uri()}")
            appendHeaders(outgoing.headers().map())
        })
        return httpClient.send(outgoing, HttpResponse.BodyHandlers.ofInputStream()).also { response ->
            if (started != null && debugEnabled()) debugLog(buildString {
                append("HTTP ${response.statusCode()} ${response.uri()} 响应头用时 ${started.elapsedNow().inWholeMilliseconds} ms")
                appendHeaders(response.headers().map())
            })
        }
    }

    private fun respond(
        exchange: HttpExchange,
        response: HttpResponse<*>,
        input: InputStream,
        upstream: URI,
        manifest: StreamKind?,
    ): Long? {
        val status = response.statusCode()
        val location = response.header("Location")
        if (status in redirectStatuses && location != null) {
            val destination = upstream.resolveResource(location)
            require(destination.isHttp())
            exchange.responseHeaders.set("Location", relayUrl(destination, manifest, exchange.requestURI.isMediaRequest()))
            exchange.sendResponseHeaders(status, -1)
            return null
        }
        for (name in forwardedResponseHeaders) {
            response.header(name)?.let { exchange.responseHeaders.set(name, it) }
        }
        val manifestMime = when (manifest) {
            StreamKind.HLS -> "application/vnd.apple.mpegurl"
            StreamKind.DASH -> "application/dash+xml"
            StreamKind.SMOOTH_STREAMING -> SmoothStreamingMime
            else -> null
        }
        if (manifestMime != null && status == 200) {
            exchange.responseHeaders.set("Content-Type", manifestMime)
            exchange.responseHeaders.remove("Accept-Ranges")
        }
        if (exchange.requestMethod == "HEAD" && manifest == null) {
            response.header("Content-Length")?.let { exchange.responseHeaders.set("Content-Length", it) }
        }
        if (exchange.requestMethod == "HEAD" || status == 204 || status == 304) {
            exchange.sendResponseHeaders(status, -1)
            return null
        }
        if (status == 200 && manifest != null) {
            val bytes = if (response.header("Content-Encoding").equals("gzip", ignoreCase = true)) {
                GZIPInputStream(input).use { it.readNBytes(maxManifestBytes + 1) }
            } else {
                input.readNBytes(maxManifestBytes + 1)
            }
            require(bytes.size <= maxManifestBytes) { "播放清单过大" }
            val rewritten = if (manifest == StreamKind.HLS) {
                rewriteHls(bytes.decodeToString(), upstream).encodeToByteArray()
            } else {
                rewriteXmlManifest(bytes, upstream, manifest)
            }
            exchange.responseHeaders.remove("Content-Encoding")
            exchange.sendResponseHeaders(status, rewritten.size.toLong())
            exchange.responseBody.write(rewritten)
            return rewritten.size.toLong()
        } else {
            val length = response.header("Content-Length")?.toLongOrNull() ?: -1L
            if (length == 0L) {
                exchange.sendResponseHeaders(status, -1)
                return 0L
            }
            // 读到首块数据再提交状态码，首字节超时仍可向播放器返回 504。保留 206 和原始长度以便定位。
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var count = input.read(buffer)
            exchange.sendResponseHeaders(status, length.coerceAtLeast(0))
            var total = 0L
            while (count >= 0) {
                exchange.responseBody.write(buffer, 0, count)
                total += count
                count = input.read(buffer)
            }
            return total
        }
    }

    /**
     * ofInputStream 收到响应头即可返回，HttpRequest.timeout 无法限制其后阻塞的 read。
     * 只在读取上游时计时，播放器暂停消费、下游写入阻塞、清单解压和改写都不占用读取时间。
     * 每份响应至多挂一个检查任务，连续传输只移动截止时间，避免每个数据块都创建一个定时任务。
     */
    private inner class RelayBody(private val source: InputStream) : InputStream() {
        private var nextCheck: ScheduledFuture<*>? = null
        private var deadline = 0L
        private var reading = false
        private var stopped = false
        private var timedOut = false

        override fun read(): Int = readTimed { source.read() }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            readTimed { source.read(bytes, offset, length) }

        override fun available(): Int = source.available()

        private inline fun readTimed(read: () -> Int): Int {
            synchronized(this) {
                if (stopped || closed.get()) throw IOException("媒体转发已关闭")
                deadline = System.nanoTime() + bodyIdleNanos
                reading = true
                if (nextCheck == null) nextCheck = timer.schedule(::checkDeadline, bodyIdleNanos, TimeUnit.NANOSECONDS)
            }
            // 关闭 JDK 响应流可能唤醒为 EOF 或 IOException。保留原始 I/O 异常，其他错误仍直接传播。
            val count = try {
                read()
            } catch (error: IOException) {
                if (synchronized(this) { timedOut }) throw timeout().apply { initCause(error) }
                throw error
            } finally {
                synchronized(this) { reading = false }
            }
            if (timedOut) throw timeout()
            return count
        }

        private fun timeout() = HttpTimeoutException("上游媒体正文读取超时（${TimeUnit.NANOSECONDS.toMillis(bodyIdleNanos)} ms）")

        private fun checkDeadline() {
            synchronized(this) {
                nextCheck = null
                if (stopped || !reading) return
                val remaining = deadline - System.nanoTime()
                if (remaining > 0L) {
                    nextCheck = timer.schedule(::checkDeadline, remaining, TimeUnit.NANOSECONDS)
                    return
                }
                timedOut = true
            }
            // 不持有锁执行底层取消，保证正在返回的 read 也能完成收尾。
            runCatching { close() }
        }

        override fun close() {
            synchronized(this) {
                if (stopped) return
                stopped = true
                nextCheck?.cancel(false)
                nextCheck = null
            }
            source.close()
        }
    }

    private fun HttpResponse<*>.header(name: String): String? = headers().firstValue(name).orElse(null)

    private fun StringBuilder.appendHeaders(headers: Map<String, List<String>>) {
        for ((name, values) in headers) for (value in values) append("\n$name: $value")
    }

    private fun URI.isMediaRequest(): Boolean = rawPath.startsWith(mediaPrefix)

    private fun HttpExchange.manifestKind(uri: URI, contentType: String = ""): StreamKind? {
        if (requestURI.isMediaRequest()) return null
        hints[uri]?.let { return it }
        val mime = contentType.substringBefore(';').trim().lowercase()
        return when {
            "mpegurl" in mime || uri.path.endsWith(".m3u8", ignoreCase = true) -> StreamKind.HLS
            mime == "application/dash+xml" || uri.path.endsWith(".mpd", ignoreCase = true) -> StreamKind.DASH
            mime == SmoothStreamingMime || smoothManifestPath.containsMatchIn(uri.path) -> StreamKind.SMOOTH_STREAMING
            else -> null
        }
    }

    private fun rewriteHls(text: String, base: URI): String {
        var nextIsPlaylist = false
        return text.lineSequence().joinToString("\n") { line ->
            when {
                line.startsWith('#') -> {
                    if (line.startsWith("#EXT-X-STREAM-INF:")) nextIsPlaylist = true
                    val playlist = line.startsWith("#EXT-X-MEDIA:") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:") ||
                        line.startsWith("#EXT-X-RENDITION-REPORT:")
                    hlsUri.replace(line) { match ->
                        val url = rewriteUrl(base, match.groupValues[1], StreamKind.HLS.takeIf { playlist })
                        "URI=\"$url\""
                    }
                }

                line.isBlank() -> line
                else -> rewriteUrl(base, line.trim(), StreamKind.HLS.takeIf { nextIsPlaylist }).also {
                    nextIsPlaylist = false
                }
            }
        }
    }

    /** 共享 XML 的大小限制和外部资源访问限制。两类清单的模板语法和基准地址规则不同。 */
    private fun rewriteXmlManifest(bytes: ByteArray, upstream: URI, kind: StreamKind): ByteArray {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }
        val document = factory.newDocumentBuilder().parse(bytes.inputStream())
        if (kind == StreamKind.SMOOTH_STREAMING) {
            rewriteSmoothStreaming(document, upstream)
        } else {
            rewriteDash(document, upstream)
        }
        return ByteArrayOutputStream().use {
            TransformerFactory.newInstance().newTransformer().transform(DOMSource(document), StreamResult(it))
            it.toByteArray()
        }
    }

    private fun rewriteSmoothStreaming(document: Document, upstream: URI) {
        val streams = document.getElementsByTagNameNS("*", "StreamIndex")
        for (index in 0 until streams.length) {
            val element = streams.item(index) as Element
            val template = element.getAttribute("Url")
            if (template.isBlank()) continue
            // {bitrate} 和 {start time} 不是合法的 URI 字符。只解析模板前缀，保留占位符和签名的原始编码。
            val prefix = template.substringBefore('{')
            val target = upstream.resolveResource(prefix.ifEmpty { "." })
            require(target.isHttp()) { "Smooth Streaming 分片必须使用 HTTP 或 HTTPS" }
            element.setAttribute("Url", relayUrl(target, null, media = true) + template.drop(prefix.length))
        }
    }

    private fun rewriteDash(document: Document, upstream: URI) {
        fun rewrite(element: Element, parentBase: URI) {
            val children = (0 until element.childNodes.length).mapNotNull { element.childNodes.item(it) as? Element }
            val baseUrls = children.filter { it.localName == "BaseURL" }
            val base = baseUrls.firstOrNull()?.let { parentBase.resolveResource(it.textContent.trim()) } ?: parentBase
            baseUrls.forEach { it.textContent = rewriteUrl(parentBase, it.textContent.trim()) }
            for (name in dashUrlAttributes) {
                val value = element.getAttribute(name)
                // 常规相对模板由播放器按 BaseURL 解析。纯查询模板需在补入清单目录前继承文件名。
                if (value.startsWith('/') || value.startsWith('?') ||
                    value.startsWith("http:", true) || value.startsWith("https:", true)
                ) {
                    element.setAttribute(name, rewriteUrl(base, value))
                }
            }
            for (child in children) {
                when (child.localName) {
                    "BaseURL" -> Unit
                    "Location" -> child.textContent = rewriteUrl(upstream, child.textContent.trim(), StreamKind.DASH)
                    else -> rewrite(child, base)
                }
            }
        }

        val root = document.documentElement
        rewrite(root, upstream)
        if ((0 until root.childNodes.length).none { root.childNodes.item(it).localName == "BaseURL" }) {
            // 播放器可能沿用重定向前的地址解析相对模板。显式指定有效清单的目录。
            val base = document.createElementNS(root.namespaceURI, "BaseURL")
            base.textContent = relayUrl(upstream.resolveResource("."), null)
            root.insertBefore(base, root.firstChild)
        }
    }

    /**
     * RFC 3986 §5.2.2 要求空路径继承当前文件名，只有显式提供查询串才替换原查询串。
     * JDK 的 URI.resolve("?part=1") 会丢掉文件名。直接拼接原始编码，避免对签名中的 % 再次转义。
     * 片段标识不随 HTTP 请求发送，也不参与中继查找清单类型。
     */
    private fun URI.resolveResource(reference: String): URI {
        val target = reference.substringBefore('#')
        return when {
            target.isEmpty() -> this
            target.startsWith('?') -> URI(toString().substringBefore('?') + target)
            else -> resolve(target)
        }
    }

    private fun rewriteUrl(base: URI, reference: String, kind: StreamKind? = null): String {
        val resolved = runCatching { base.resolveResource(reference) }.getOrNull() ?: return reference
        if (!resolved.isHttp()) return reference
        return relayUrl(resolved, kind, media = kind == null && reference.startsWith('?'))
    }

    @Synchronized
    private fun relayUrl(uri: URI, kind: StreamKind?, media: Boolean = false): String {
        // 按来源保留原 URL 的层级和模板，播放器可以继续按相对路径解析 DASH 分片。
        val origin = uri.origin()
        val index = origins.indexOf(origin).takeIf { it >= 0 } ?: origins.size.also { origins += origin }
        val target = uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        // 用与 upstreamUrl 一致的地址保存清单类型，避免入口的 #片段、默认端口或空路径导致查找失败。
        if (kind == StreamKind.HLS || kind == StreamKind.DASH || kind == StreamKind.SMOOTH_STREAMING) {
            hints[URI("$origin$target")] = kind
        }
        val route = if (media) mediaPrefix else prefix
        return "$local$route$index$target"
    }

    @Synchronized
    private fun upstreamUrl(request: URI): URI? {
        val path = request.rawPath.removePrefix(if (request.isMediaRequest()) mediaPrefix else prefix)
        val index = path.substringBefore('/').toIntOrNull() ?: return null
        val origin = origins.getOrNull(index) ?: return null
        return URI("$origin/${path.substringAfter('/', "")}" + (request.rawQuery?.let { "?$it" } ?: ""))
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        server.stop(0)
        executor.shutdownNow()
        openBodies.forEach { runCatching { it.close() } }
        timer.shutdownNow()
    }

    private fun URI.isHttp(): Boolean = (scheme.equals("http", true) || scheme.equals("https", true)) && host != null
    private fun URI.origin(): URI {
        val protocol = scheme.lowercase()
        val defaultPort = if (protocol == "https") 443 else 80
        return URI(protocol, null, host.lowercase(), port.takeUnless { it == defaultPort } ?: -1, null, null, null)
    }

    private companion object {
        const val maxManifestBytes = 4 * 1024 * 1024
        const val SmoothStreamingMime = "application/vnd.ms-sstr+xml"
        val smoothManifestPath = Regex("""\.isml?/manifest/?$""", RegexOption.IGNORE_CASE)
        val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()
        val redirectStatuses = setOf(301, 302, 303, 307, 308)
        val managedHeaders = setOf(
            "host", "connection", "content-length", "transfer-encoding", "upgrade", "expect", "proxy-authorization",
        )
        val credentials = setOf("authorization", "cookie")
        val rangeHeaders = setOf("range", "if-range")
        val forwardedRequestHeaders = listOf("If-None-Match", "If-Modified-Since")
        val forwardedResponseHeaders =
            listOf("Content-Type", "Content-Range", "Accept-Ranges", "Content-Encoding", "ETag", "Last-Modified")
        val hlsUri = Regex("\\bURI=\"([^\"]+)\"")
        val dashUrlAttributes = listOf("media", "index", "initialization", "sourceURL")
    }
}
