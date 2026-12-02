package com.muedsa.plugscape.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder

class LanSearchServerTest {

    @Test
    fun servesTheFormAndDeliversOneUnicodeKeyword() = runBlocking<Unit> {
        withTimeout(15_000) {
            val listening = CompletableDeferred<String>()
            // 二维码公布测试地址，通过环回地址提交，以检查监听与公布地址是否解耦。
            val qrAddress = InetAddress.getByName("192.0.2.10") as Inet4Address
            val receive = async { awaitLanSearchKeyword(qrAddress) { listening.complete(it) } }
            try {
                val qrUrl = URI(listening.await())
                assertEquals(qrAddress.hostAddress, qrUrl.host)
                val url = "http://${loopback.hostAddress}:${qrUrl.port}${qrUrl.rawPath}"
                val page = withContext(Dispatchers.IO) { browserRequest(url) }
                assertEquals(200, page.status)
                assertEquals("no-store", page.cacheControl)
                assertTrue(page.html.contains("name=\"keyword\""))
                assertTrue(page.html.contains("在电视上搜索"))

                val wrongUrl = URI(url).resolve("/wrong-session").toString()
                val rejected = withContext(Dispatchers.IO) { browserRequest(wrongUrl, "keyword=wrong") }
                assertEquals(404, rejected.status)
                assertFalse(receive.isCompleted)

                val query = "流浪地球 & 3+1"
                val encoded = URLEncoder.encode(" $query ", Charsets.UTF_8.name())
                val result = withContext(Dispatchers.IO) { browserRequest(url, "keyword=$encoded") }
                assertEquals(200, result.status)
                assertTrue(result.html.contains("已发送到电视"))
                assertEquals(query, receive.await())

                withContext(Dispatchers.IO) {
                    assertThrows(ConnectException::class.java) { browserRequest(url) }
                }
            } finally {
                receive.cancelAndJoin()
            }
        }
    }

    @Test
    fun rejectsBlankAndOversizedFormsWithoutFinishingTheSession() = runBlocking<Unit> {
        withTimeout(15_000) {
            val listening = CompletableDeferred<String>()
            val receive = async { awaitLanSearchKeyword(loopback) { listening.complete(it) } }
            try {
                val url = listening.await()
                withContext(Dispatchers.IO) {
                    assertEquals(400, browserRequest(url, "keyword=+++").status)
                    assertEquals(400, browserRequest(url, "keyword=%ZZ").status)
                    assertEquals(413, browserRequest(url, "keyword=" + "a".repeat(5000)).status)
                    assertEquals(200, browserRequest(url, "keyword=valid").status)
                }
                assertEquals("valid", receive.await())
            } finally {
                receive.cancelAndJoin()
            }
        }
    }

    @Test
    fun cancellingTheReceiverClosesTheListeningAddress() = runBlocking<Unit> {
        withTimeout(15_000) {
            val listening = CompletableDeferred<String>()
            val receive = async { awaitLanSearchKeyword(loopback) { listening.complete(it) } }
            val url = listening.await()

            receive.cancelAndJoin()
            withContext(Dispatchers.IO) {
                assertThrows(ConnectException::class.java) { browserRequest(url) }
            }
        }
    }

    private fun browserRequest(url: String, form: String? = null): BrowserReply {
        val connection = URI(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        return try {
            connection.connectTimeout = 2_000
            connection.readTimeout = 4_000
            connection.setRequestProperty("Connection", "close")
            if (form != null) {
                val bytes = form.encodeToByteArray()
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            BrowserReply(
                status,
                stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty(),
                connection.getHeaderField("Cache-Control"),
            )
        } finally {
            connection.disconnect()
        }
    }

    private data class BrowserReply(val status: Int, val html: String, val cacheControl: String?)

    private companion object {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    }
}
