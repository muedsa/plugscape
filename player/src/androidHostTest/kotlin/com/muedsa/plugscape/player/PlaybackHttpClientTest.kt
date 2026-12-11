package com.muedsa.plugscape.player

import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import okhttp3.Request

class PlaybackHttpClientTest {
    @Test
    fun `按协议主机和端口限制凭据且保留普通头和 Range`() {
        TestOrigin().use { media ->
            TestOrigin().use { cdn ->
                val referer = "https://watch.example.test/"
                val client = PlaybackHttpClient("${media.url}/playlist.m3u8", mapOf(
                    "cOoKiE" to "session=video",
                    "AUTHORIZATION" to "Bearer video",
                    "Referer" to referer,
                )) { false }

                assertEquals(mapOf("Referer" to referer), client.defaultHeaders)
                client.get("${media.url}/sub/chunk.m4s", mapOf("Range" to "bytes=12-23"))
                media.takeHeaders().also {
                    assertEquals(listOf("session=video"), it["Cookie"])
                    assertEquals(listOf("Bearer video"), it["Authorization"])
                    assertEquals("bytes=12-23", it.getFirst("Range"))
                }

                // 同一 IP 的不同端口也是不同来源。请求级凭据与默认凭据采用同一规则。
                client.get("${cdn.url}/segment", mapOf(
                    "COOKIE" to "request=override",
                    "authorization" to "Bearer request",
                    "Range" to "bytes=12-23",
                ))
                cdn.takeHeaders().also {
                    assertNull(it["Cookie"])
                    assertNull(it["Authorization"])
                    assertEquals(referer, it.getFirst("Referer"))
                    assertEquals("bytes=12-23", it.getFirst("Range"))
                }

                client.get(media.url.replace("127.0.0.1", "localhost") + "/segment")
                media.takeHeaders().also {
                    assertNull(it["Cookie"])
                    assertNull(it["Authorization"])
                }

                val httpsEntry = PlaybackHttpClient(media.url.replace("http://", "https://"), mapOf(
                    "Cookie" to "session=secure",
                    "Authorization" to "Bearer secure",
                )) { false }
                httpsEntry.get("${media.url}/segment")
                media.takeHeaders().also {
                    assertNull(it["Cookie"])
                    assertNull(it["Authorization"])
                }
            }
        }
    }

    @Test
    fun `重定向逐跳校验并在回到入口来源时附上凭据`() {
        TestOrigin().use { media ->
            TestOrigin().use { cdn ->
                media.redirects["/start"] = "/playlist"
                media.redirects["/playlist"] = "${cdn.url}/edge"
                cdn.redirects["/edge"] = "${media.url}/final"
                val referer = "https://watch.example.test/"
                val client = PlaybackHttpClient("${media.url}/start", mapOf(
                    "Cookie" to "session=video",
                    "Authorization" to "Bearer video",
                    "Referer" to referer,
                )) { false }

                client.get("${media.url}/start")

                repeat(3) {
                    val headers = media.takeHeaders()
                    assertEquals("session=video", headers.getFirst("Cookie"))
                    assertEquals("Bearer video", headers.getFirst("Authorization"))
                }
                cdn.takeHeaders().also {
                    assertNull(it["Cookie"])
                    assertNull(it["Authorization"])
                    assertEquals(referer, it.getFirst("Referer"))
                }
            }
        }
    }

    @Test
    fun `同源音轨与视频分别使用自己的凭据且请求级值优先`() {
        TestOrigin().use { media ->
            val video = PlaybackHttpClient("${media.url}/video.mp4", mapOf("Cookie" to "session=video")) { false }
            val audio = PlaybackHttpClient("${media.url}/audio.mp4", mapOf("Cookie" to "session=audio")) { false }
            val backup = PlaybackHttpClient("${media.url}/backup.mp4", mapOf("Cookie" to "session=backup")) { false }

            video.get("${media.url}/video.mp4", mapOf("cOoKiE" to "session=request"))
            audio.get("${media.url}/audio.mp4")
            backup.get("${media.url}/backup.mp4")

            assertEquals(listOf("session=request"), media.takeHeaders()["Cookie"])
            assertEquals(listOf("session=audio"), media.takeHeaders()["Cookie"])
            assertEquals(listOf("session=backup"), media.takeHeaders()["Cookie"])
        }
    }

    /** 模拟 Media3 合并默认头和当前 DataSpec，使用真实的 OkHttp 网络拦截器发送请求。 */
    private fun PlaybackHttpClient.get(url: String, headers: Map<String, String> = emptyMap()) {
        val request = Request.Builder().url(url).apply {
            (defaultHeaders + headers).forEach { (name, value) -> header(name, value) }
        }.build()
        newCall(request).execute().use { assertEquals(200, it.code) }
    }

    private class TestOrigin : AutoCloseable {
        val redirects = ConcurrentHashMap<String, String>()
        private val requests = ConcurrentLinkedQueue<Headers>()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}"

        init {
            server.createContext("/") { exchange ->
                try {
                    requests.add(exchange.requestHeaders)
                    val location = redirects[exchange.requestURI.path]
                    if (location != null) exchange.responseHeaders.set("Location", location)
                    exchange.sendResponseHeaders(if (location == null) 200 else 302, -1)
                } finally {
                    exchange.close()
                }
            }
            server.start()
        }

        fun takeHeaders(): Headers = checkNotNull(requests.poll()) { "没有收到预期的媒体请求" }

        override fun close() = server.stop(0)
    }
}
