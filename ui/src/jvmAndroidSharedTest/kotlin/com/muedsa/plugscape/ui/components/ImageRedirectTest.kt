package com.muedsa.plugscape.ui.components

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.assertEquals

/** 两端图片客户端共用同一组服务端断言，检查每一跳实际收到的头。 */
internal suspend fun verifyImageRedirectCookies(request: suspend (String, Map<String, String>) -> Unit) {
    ImageTestOrigin().use { source ->
        ImageTestOrigin().use { cdn ->
            val referer = "https://watch.example.test/"
            val cookie = "session=cover"
            source.redirects["/cover"] = "/same-origin"
            source.redirects["/same-origin"] = "${cdn.url}/edge"
            cdn.redirects["/edge"] = "/cached"
            cdn.redirects["/cached"] = "${source.url}/image"

            request("${source.url}/cover", mapOf("cOoKiE" to cookie, "Referer" to referer))
            // 同一客户端随后加载公开图片时，独立请求应从自己的请求头开始。
            request("${source.url}/public", mapOf("Referer" to referer))

            assertEquals(listOf(
                ImageRequestHeaders("/cover", cookie, referer),
                ImageRequestHeaders("/same-origin", cookie, referer),
                ImageRequestHeaders("/image", cookie, referer),
                ImageRequestHeaders("/public", null, referer),
            ), source.requests.toList())
            assertEquals(listOf(
                ImageRequestHeaders("/edge", null, referer),
                ImageRequestHeaders("/cached", null, referer),
            ), cdn.requests.toList())
        }
    }
}

private data class ImageRequestHeaders(val path: String, val cookie: String?, val referer: String?)

private class ImageTestOrigin : AutoCloseable {
    val redirects = ConcurrentHashMap<String, String>()
    val requests = ConcurrentLinkedQueue<ImageRequestHeaders>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url = "http://127.0.0.1:${server.address.port}"

    init {
        server.createContext("/") { exchange ->
            try {
                val path = exchange.requestURI.path
                requests.add(ImageRequestHeaders(path, exchange.requestHeaders.getFirst("Cookie"), exchange.requestHeaders.getFirst("Referer")))
                val location = redirects[path]
                if (location != null) exchange.responseHeaders.set("Location", location)
                exchange.sendResponseHeaders(if (location == null) 200 else 302, -1)
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    override fun close() = server.stop(0)
}
