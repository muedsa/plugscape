package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlaybackHttpRelayTest {
    @Test
    fun forwardsHeadersAndPartialContentAndReleasesPortOnClose() {
        val requests = ConcurrentLinkedQueue<List<String?>>()
        TestOrigin { exchange ->
            requests += listOf("X-Media-Token", "Origin", "Range").map(exchange.requestHeaders::getFirst)
            exchange.responseHeaders.set("Accept-Ranges", "bytes")
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.set("Content-Length", "6")
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.responseHeaders.set("Content-Range", "bytes 2-4/6")
                exchange.respond("cde", status = 206)
            }
        }.use { origin ->
            val descriptor = PlaybackDescriptor(
                "${origin.url}/clip.mp4",
                headers = mapOf("X-Media-Token" to "test", "Origin" to "https://example.com"),
            )
            val relay = PlaybackHttpRelay(descriptor)
            relay.use {
                val headers = request(it.url, method = "HEAD")
                assertEquals("6", headers.header("Content-Length"))
                val result = request(it.url, headers = mapOf("Range" to "bytes=2-4"))
                assertEquals(206, result.status)
                assertEquals("bytes 2-4/6", result.header("Content-Range"))
                assertEquals("cde", result.body)
            }
            relay.close()
            assertFailsWith<IOException> { request(relay.url) }
        }
        assertEquals(
            listOf(listOf("test", "https://example.com", null), listOf("test", "https://example.com", "bytes=2-4")),
            requests.toList(),
        )
    }

    @Test
    fun logsRawHttpMetadataOnlyWhileDebugging() {
        val enabled = AtomicBoolean(false)
        val logs = ConcurrentLinkedQueue<String>()
        TestOrigin { exchange ->
            exchange.responseHeaders.set("Content-Range", "bytes 2-4/6")
            exchange.responseHeaders.set("Set-Cookie", "session=raw+value; Path=/")
            // 分块响应由转发器关闭后才读完，测试可直接检查传输结束日志，无需等待后台线程。
            exchange.sendResponseHeaders(206, 0)
            exchange.responseBody.write("cde".encodeToByteArray())
        }.use { origin ->
            val url = "${origin.url}/clip.mp4?signature=a%2Fb"
            val descriptor = PlaybackDescriptor(url, headers = mapOf("Authorization" to "Bearer raw-token"))
            val range = mapOf("Range" to "bytes=2-4")
            PlaybackHttpRelay(descriptor, debugEnabled = enabled::get, debugLog = { logs += it }).use { relay ->
                assertEquals("cde", request(relay.url, headers = range).body)
                assertTrue(logs.isEmpty())

                enabled.set(true)
                val partial = request(relay.url, headers = range)
                assertEquals(206, partial.status)
                assertEquals("cde", partial.body)
                val entries = logs.toList()
                assertEquals(3, entries.size)
                assertContains(entries[0], "GET $url")
                assertContains(entries[0], "authorization: Bearer raw-token", ignoreCase = true)
                assertContains(entries[0], "range: bytes=2-4", ignoreCase = true)
                assertContains(entries[1], "HTTP 206 $url")
                assertContains(entries[1], "content-range: bytes 2-4/6", ignoreCase = true)
                assertContains(entries[1], "set-cookie: session=raw+value; Path=/", ignoreCase = true)
                assertContains(entries[2], "$url 传输结束，3 字节，")

                enabled.set(false)
                logs.clear()
                assertEquals("cde", request(relay.url, headers = range).body)
                assertTrue(logs.isEmpty())
            }
        }
    }

    @Test
    fun rewritesRedirectedHlsPlaylistsAndKeepsCredentialsOnTheirOrigin() {
        val originHeaders = ConcurrentLinkedQueue<List<String?>>()
        val cdnHeaders = ConcurrentLinkedQueue<List<String?>>()
        TestOrigin { exchange ->
            cdnHeaders += exchange.mediaHeaders()
            exchange.respond("cdn fragment")
        }.use { cdn ->
            TestOrigin { exchange ->
                originHeaders += exchange.mediaHeaders()
                when (exchange.requestURI.rawPath) {
                    "/signed" -> exchange.redirectTo("/stream/master")
                    "/stream/master" -> exchange.respond("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=128000\nvariant?mode=a%2Fb\n")
                    "/stream/variant" -> exchange.respond(
                        "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:2,\n${cdn.url}/segment.ts\n",
                    )
                    "/stream/key.bin" -> exchange.respond("key")
                    else -> exchange.sendResponseHeaders(404, -1)
                }
            }.use { origin ->
                PlaybackHttpRelay(PlaybackDescriptor(
                    url = "${origin.url}/signed",
                    kind = StreamKind.HLS,
                    headers = mapOf("X-Media-Token" to "test", "Authorization" to "Bearer sample", "Cookie" to "id=sample"),
                )).use { relay ->
                    val master = request(relay.url, headers = mapOf("Range" to "bytes=0-"))
                    assertEquals(200, master.status)
                    assertEquals("application/vnd.apple.mpegurl", master.header("Content-Type"))
                    val variantUrl = master.body.lineSequence().first { it.startsWith("http://") }
                    assertEquals("mode=a%2Fb", URI(variantUrl).rawQuery)
                    val variant = request(variantUrl)
                    assertEquals("application/vnd.apple.mpegurl", variant.header("Content-Type"))
                    val keyUrl = variant.body.substringAfter("URI=\"").substringBefore('"')
                    assertEquals("key", request(keyUrl).body)
                    val segmentUrl = variant.body.lineSequence().first { it.startsWith("http://") }
                    assertEquals("cdn fragment", request(segmentUrl).body)
                }
            }
        }
        assertEquals(List(4) { listOf("test", "Bearer sample", "id=sample", null) }, originHeaders.toList())
        assertEquals(listOf(listOf("test", null, null, null)), cdnHeaders.toList())
    }

    @Test
    fun keepsEncodedPlaylistPathWhenHlsKeysAndSegmentsOnlyReplaceTheQuery() {
        val path = "/media%2Fhd/play%20list"
        val keyQuery = "key=a%2Bb%2Fc%3D"
        val partQuery = "part=1&sig=a%2Fb+c&sig=%252F%23"
        TestOrigin { exchange ->
            if (exchange.requestURI.rawQuery == "playlist=1") {
                exchange.respond(
                    "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"?$keyQuery\"\n#EXTINF:5,\n?$partQuery#local\n",
                )
            } else {
                // 回显上游实际收到的请求目标，连同重复参数和百分号编码一起核对。
                exchange.respond(exchange.requestURI.toASCIIString())
            }
        }.use { origin ->
            PlaybackHttpRelay(PlaybackDescriptor("${origin.url}$path?playlist=1", kind = StreamKind.HLS)).use { relay ->
                val playlist = request(relay.url).body
                val keyUrl = playlist.substringAfter("URI=\"").substringBefore('"')
                val partUrl = playlist.lineSequence().first { it.startsWith("http://") }
                assertEquals("$path?$keyQuery", request(keyUrl).body)
                assertEquals("$path?$partQuery", request(partUrl).body)
            }
        }
    }

    @Test
    fun queryOnlyRedirectKeepsTheResourcePathAndPlaylistType() {
        TestOrigin { exchange ->
            when (exchange.requestURI.toASCIIString()) {
                "/media/play?entry=1" -> exchange.redirectTo("?playlist=a%2Fb#local")
                "/media/play?playlist=a%2Fb" -> exchange.respond("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=128000\n?variant=1\n")
                "/media/play?variant=1" -> exchange.respond("#EXTM3U\n#EXTINF:5,\n?part=1\n")
                "/media/play?part=1" -> exchange.respond("segment")
                else -> exchange.sendResponseHeaders(404, -1)
            }
        }.use { origin ->
            val descriptor = PlaybackDescriptor("${origin.url}/media/play?entry=1#local", kind = StreamKind.HLS)
            PlaybackHttpRelay(descriptor).use { relay ->
                val master = request(relay.url)
                assertEquals(200, master.status)
                assertEquals("application/vnd.apple.mpegurl", master.header("Content-Type"))
                val playlist = request(master.body.lineSequence().first { it.startsWith("http://") })
                assertEquals("application/vnd.apple.mpegurl", playlist.header("Content-Type"))
                val partUrl = playlist.body.lineSequence().first { it.startsWith("http://") }
                assertEquals("segment", request(partUrl).body)
            }
        }
    }

    @Test
    fun queryOnlySegmentSharingThePlaylistExtensionStillAcceptsRangeRequests() {
        TestOrigin { exchange ->
            when (exchange.requestURI.toASCIIString()) {
                "/media/video.m3u8?playlist=1" -> exchange.respond("#EXTM3U\n#EXTINF:5,\n?part=1\n")
                "/media/video.m3u8?part=1" -> exchange.redirectTo("?part=1&signed=yes")
                "/media/video.m3u8?part=1&signed=yes" -> {
                    if (exchange.requestHeaders.getFirst("Range") == "bytes=0-2") {
                        exchange.responseHeaders.set("Content-Range", "bytes 0-2/6")
                        exchange.respond("abc", status = 206)
                    } else {
                        exchange.respond("abcdef")
                    }
                }
                else -> exchange.sendResponseHeaders(404, -1)
            }
        }.use { origin ->
            PlaybackHttpRelay(PlaybackDescriptor("${origin.url}/media/video.m3u8?playlist=1")).use { relay ->
                val segment = request(relay.url).body.lineSequence().first { it.startsWith("http://") }
                val response = request(segment, headers = mapOf("Range" to "bytes=0-2"))
                assertEquals(206, response.status)
                assertEquals("bytes 0-2/6", response.header("Content-Range"))
                assertEquals("abc", response.body)
            }
        }
    }

    @Test
    fun keepsDashQueryTemplatesOnTheOriginalFileAndPreservesPlaceholders() {
        TestOrigin { exchange ->
            if (exchange.requestURI.rawQuery == "playlist=1") {
                exchange.respond(
                    """
                    <MPD xmlns="urn:mpeg:dash:schema:mpd:2011">
                      <Period><AdaptationSet><Representation id="a">
                        <BaseURL>?track=video</BaseURL>
                        <SegmentTemplate media="?part=${'$'}Number${'$'}&amp;sig=a%2Fb" initialization="?init=1"/>
                      </Representation></AdaptationSet></Period>
                    </MPD>
                    """.trimIndent(),
                )
            } else {
                exchange.respond(exchange.requestURI.toASCIIString())
            }
        }.use { origin ->
            PlaybackHttpRelay(PlaybackDescriptor("${origin.url}/adaptive/stream.mpd?playlist=1")).use { relay ->
                val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(request(relay.url).body.byteInputStream())
                val template = document.getElementsByTagName("SegmentTemplate").item(0) as Element
                val media = template.getAttribute("media").replace("\$Number\$", "4")
                assertEquals("/adaptive/stream.mpd?part=4&sig=a%2Fb", request(media).body)
                assertEquals("/adaptive/stream.mpd?init=1", request(template.getAttribute("initialization")).body)
            }
        }
    }

    @Test
    fun resolvesDashTemplatesAgainstTheFinalManifestDirectory() {
        val requestedSegments = ConcurrentLinkedQueue<URI>()
        TestOrigin { exchange ->
            when (exchange.requestURI.path) {
                "/manifest" -> exchange.redirectTo("/adaptive/video")
                "/adaptive/video" -> exchange.respond(
                    """
                    <MPD xmlns="urn:mpeg:dash:schema:mpd:2011">
                      <Period><AdaptationSet><Representation id="a">
                        <SegmentTemplate media="chunk-${'$'}Number${'$'}.m4s" initialization="/init.mp4"/>
                      </Representation></AdaptationSet></Period>
                    </MPD>
                    """.trimIndent(),
                )
                "/adaptive/chunk-4.m4s", "/init.mp4" -> {
                    requestedSegments += exchange.requestURI
                    exchange.respond("data")
                }
                else -> exchange.sendResponseHeaders(404, -1)
            }
        }.use { origin ->
            PlaybackHttpRelay(PlaybackDescriptor("${origin.url}/manifest", kind = StreamKind.DASH)).use { relay ->
                val response = request(relay.url)
                assertEquals("application/dash+xml", response.header("Content-Type"))
                val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(response.body.byteInputStream())
                val base = URI(document.getElementsByTagName("BaseURL").item(0).textContent)
                val template = document.getElementsByTagName("SegmentTemplate").item(0) as Element
                val media = template.getAttribute("media")
                assertEquals("chunk-\$Number\$.m4s", media)
                assertEquals("data", request(base.resolve(media.replace("\$Number\$", "4")).toString()).body)
                assertEquals("data", request(template.getAttribute("initialization")).body)
            }
        }
        assertEquals(listOf("/adaptive/chunk-4.m4s", "/init.mp4"), requestedSegments.map { it.path })
    }

    @Test
    fun preservesSmoothStreamingTemplatesAndScopesCredentialsToTheManifestOrigin() {
        val headers = ConcurrentLinkedQueue<List<String?>>()
        TestOrigin { exchange ->
            headers += exchange.mediaHeaders()
            exchange.respond(exchange.requestURI.toString())
        }.use { cdn ->
            TestOrigin { exchange ->
                when (exchange.requestURI.path) {
                    "/stream" -> exchange.redirectTo("/live/show.ism/Manifest")
                    "/live/show.ism/Manifest" -> exchange.respond(
                        """
                        <SmoothStreamingMedia>
                          <StreamIndex Url="QualityLevels({bitrate})/Fragments(video={start time})?sig=a%2Fb"/>
                          <StreamIndex Url="${cdn.url}/chunk?start={start_time}&amp;rate={Bitrate}"/>
                        </SmoothStreamingMedia>
                        """.trimIndent(),
                    )
                    else -> {
                        headers += exchange.mediaHeaders()
                        exchange.respond(exchange.requestURI.toString())
                    }
                }
            }.use { origin ->
                val descriptor = PlaybackDescriptor(
                    "${origin.url}/stream",
                    kind = StreamKind.SMOOTH_STREAMING,
                    headers = mapOf("Authorization" to "Bearer abc", "Cookie" to "session=1"),
                )
                PlaybackHttpRelay(descriptor).use { relay ->
                    val response = request(relay.url, headers = mapOf("Range" to "bytes=0-"))
                    assertEquals("application/vnd.ms-sstr+xml", response.header("Content-Type"))
                    val streams = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                        .parse(response.body.byteInputStream()).getElementsByTagName("StreamIndex")
                    val video = (streams.item(0) as Element).getAttribute("Url")
                    val audio = (streams.item(1) as Element).getAttribute("Url")
                    val chunk = request(video.replace("{bitrate}", "4096").replace("{start time}", "12"))
                    assertEquals("/live/show.ism/QualityLevels(4096)/Fragments(video=12)?sig=a%2Fb", chunk.body)
                    assertEquals(listOf(null, "Bearer abc", "session=1", null), headers.remove())
                    val audioChunk = request(audio.replace("{start_time}", "12").replace("{Bitrate}", "128"))
                    assertEquals("/chunk?start=12&rate=128", audioChunk.body)
                    assertEquals(listOf(null, null, null, null), headers.remove())
                }
            }
        }
    }

    @Test
    fun detectsSmoothStreamingWithoutKindAndDoesNotTreatQueryOnlyChunksAsManifests() {
        TestOrigin { exchange ->
            val uri = exchange.requestURI
            if (uri.rawQuery == "time=4") {
                exchange.respond(uri.toString())
            } else {
                val mime = if (uri.path == "/opaque") "application/vnd.ms-sstr+xml; charset=utf-8"
                else "application/octet-stream"
                exchange.respond(
                    """<SmoothStreamingMedia><StreamIndex Url="?time={start time}"/></SmoothStreamingMedia>""",
                    contentType = mime,
                )
            }
        }.use { origin ->
            for (path in listOf("/live.isml/Manifest", "/opaque")) {
                PlaybackHttpRelay(PlaybackDescriptor("${origin.url}$path?entry=1")).use { relay ->
                    val response = request(relay.url)
                    assertEquals("application/vnd.ms-sstr+xml", response.header("Content-Type"))
                    val stream = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                        .parse(response.body.byteInputStream()).getElementsByTagName("StreamIndex").item(0) as Element
                    val chunk = request(stream.getAttribute("Url").replace("{start time}", "4"))
                    assertEquals("$path?time=4", chunk.body)
                }
            }
        }
    }

    private fun HttpExchange.mediaHeaders(): List<String?> =
        listOf("X-Media-Token", "Authorization", "Cookie", "Range").map(requestHeaders::getFirst)

    private fun HttpExchange.redirectTo(location: String) {
        responseHeaders.set("Location", location)
        sendResponseHeaders(302, -1)
    }

    private fun HttpExchange.respond(body: String, status: Int = 200, contentType: String = "application/octet-stream") {
        val bytes = body.encodeToByteArray()
        responseHeaders.set("Content-Type", contentType)
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun request(url: String, method: String = "GET", headers: Map<String, String> = emptyMap()): Response {
        val connection = URI(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            connection.requestMethod = method
            headers.forEach(connection::setRequestProperty)
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return Response(status, connection.headerFields, body)
        } finally {
            connection.disconnect()
        }
    }

    private data class Response(val status: Int, val headers: Map<String?, List<String>>, val body: String) {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value?.firstOrNull()
    }

    private class TestOrigin(respond: (HttpExchange) -> Unit) : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}"

        init {
            server.createContext("/") { exchange ->
                try {
                    respond(exchange)
                } finally {
                    exchange.close()
                }
            }
            server.start()
        }

        override fun close() = server.stop(0)
    }
}
