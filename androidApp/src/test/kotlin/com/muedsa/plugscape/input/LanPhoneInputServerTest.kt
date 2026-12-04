package com.muedsa.plugscape.input

import com.muedsa.plugscape.ui.components.PhoneInputField
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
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
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

class LanPhoneInputServerTest {
    @Test
    fun keepsTheSameBrowserConnectedWhileTvChangesFocus() = runBlocking<Unit> {
        withTimeout(15_000) {
            val listening = CompletableDeferred<String>()
            val fields = MutableStateFlow<PhoneInputField?>(null)
            val edits = Channel<Pair<Long, String>>(Channel.UNLIMITED)
            // 通过环回地址连接，以检查 IPv4 监听与二维码公布的地址是否解耦。
            val qrAddress = InetAddress.getByName("192.0.2.10") as Inet4Address
            val server = launch {
                serveLanPhoneInput(qrAddress, fields, { id, value -> edits.send(id to value) }) { listening.complete(it) }
            }
            try {
                val qrUrl = URI(listening.await())
                assertEquals(qrAddress.hostAddress, qrUrl.host)
                val url = URI("http://${loopback.hostAddress}:${qrUrl.port}${qrUrl.rawPath}")
                val page = withContext(Dispatchers.IO) { requestPage(url) }
                assertEquals(200, page.status)
                assertEquals("no-store", page.cacheControl)
                assertTrue(page.html.contains("电视输入"))
                assertTrue(page.html.contains("new WebSocket(endpoint)"))

                val browser = Browser()
                val socket = browser.connect(url)
                try {
                    assertEquals(JsonNull, browser.focus())
                    fields.value = PhoneInputField(1, "搜索作品", "已有文字", true, "text")
                    assertEquals("已有文字", browser.focus().jsonObject.getValue("value").jsonPrimitive.content)
                    socket.edit(1, " 流浪地球 & 3+1 ")
                    assertEquals(1L to " 流浪地球 & 3+1 ", edits.receive())
                    socket.edit(1, "")
                    assertEquals(1L to "", edits.receive())

                    fields.value = PhoneInputField(2, "备注", "", false, "text")
                    assertEquals(2L, browser.focus().jsonObject.getValue("id").jsonPrimitive.long)
                    socket.edit(1, "上一输入框的延迟输入")
                    socket.edit(2, "第一行\n第二行")
                    assertEquals(2L to "第一行\n第二行", edits.receive())

                    fields.value = null
                    assertEquals(JsonNull, browser.focus())
                    assertFalse(server.isCompleted)
                } finally {
                    socket.abort()
                }
            } finally {
                server.cancelAndJoin()
            }
        }
    }

    @Test
    fun rejectsAnUnknownSessionAndInvalidEditsWithoutStoppingTheReceiver() = runBlocking<Unit> {
        withTimeout(15_000) {
            val listening = CompletableDeferred<String>()
            val fields = MutableStateFlow<PhoneInputField?>(PhoneInputField(1, "密码", null, true, "text"))
            val edits = Channel<String>(Channel.UNLIMITED)
            val server = launch {
                serveLanPhoneInput(loopback, fields, { _, value -> edits.send(value) }) { listening.complete(it) }
            }
            try {
                val url = URI(listening.await())
                val wrong = url.resolve("/wrong-session")
                withContext(Dispatchers.IO) {
                    assertEquals(404, requestPage(wrong).status)
                    val failure = assertThrows(ExecutionException::class.java) {
                        Browser().open(wrong).get(4, TimeUnit.SECONDS)
                    }
                    assertEquals(404, (failure.cause as WebSocketHandshakeException).response.statusCode())
                }
                val browser = Browser()
                val socket = browser.connect(url)
                try {
                    assertEquals(JsonNull, browser.focus().jsonObject.getValue("value"))
                    socket.sendText("invalid JSON", true).get(4, TimeUnit.SECONDS)
                    socket.edit(1, "a".repeat(MAX_PHONE_TEXT_LENGTH + 1))
                    socket.edit(1, "可用的输入")
                    assertEquals("可用的输入", edits.receive())
                    assertFalse(server.isCompleted)
                } finally {
                    socket.abort()
                }
            } finally {
                server.cancelAndJoin()
            }
        }
    }

    @Test
    fun cancellingTheReceiverClosesTheListeningAddress() = runBlocking<Unit> {
        withTimeout(15_000) {
            val listening = CompletableDeferred<String>()
            val server = launch {
                serveLanPhoneInput(loopback, MutableStateFlow(null), { _, _ -> }) { listening.complete(it) }
            }
            val url = URI(listening.await())
            server.cancelAndJoin()
            withContext(Dispatchers.IO) {
                assertThrows(ConnectException::class.java) { requestPage(url) }
            }
        }
    }

    private fun requestPage(url: URI): BrowserReply {
        val connection = url.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        return try {
            connection.connectTimeout = 2_000
            connection.readTimeout = 4_000
            connection.setRequestProperty("Connection", "close")
            val status = connection.responseCode
            val response = if (status < 400) connection.inputStream else connection.errorStream
            BrowserReply(status, response?.bufferedReader()?.use { it.readText() }.orEmpty(), connection.getHeaderField("Cache-Control"))
        } finally {
            connection.disconnect()
        }
    }

    private fun WebSocket.edit(id: Long, value: String) {
        val payload = buildJsonObject {
            put("id", id)
            put("value", value)
        }
        sendText(payload.toString(), true).get(4, TimeUnit.SECONDS)
    }

    private class Browser : WebSocket.Listener {
        private val messages = Channel<String>(Channel.UNLIMITED)
        private val fragments = StringBuilder()

        fun open(url: URI): CompletableFuture<WebSocket> {
            val socketUrl = URI("ws", url.userInfo, url.host, url.port, "${url.path}/input", null, null)
            return HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(socketUrl, this)
        }

        suspend fun connect(url: URI): WebSocket = withContext(Dispatchers.IO) {
            open(url).get(4, TimeUnit.SECONDS)
        }

        suspend fun focus(): JsonElement = Json.parseToJsonElement(messages.receive()).jsonObject.getValue("field")

        override fun onOpen(webSocket: WebSocket) {
            webSocket.request(1)
        }

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*> {
            fragments.append(data)
            if (last) {
                messages.trySend(fragments.toString())
                fragments.clear()
            }
            webSocket.request(1)
            return CompletableFuture.completedFuture(null)
        }
    }

    private data class BrowserReply(val status: Int, val html: String, val cacheControl: String?)

    private companion object {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    }
}
