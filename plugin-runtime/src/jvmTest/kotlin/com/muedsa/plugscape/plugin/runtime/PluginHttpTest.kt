package com.muedsa.plugscape.plugin.runtime

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.muedsa.plugscape.core.installHttpDebugLogging
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.runtime.storage.AesGcmPluginDataProtection
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import java.io.IOException
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PluginHttpTest {

    @Test
    fun httpDebugLoggingFollowsTheSettingAndKeepsTheRawExchange() = runBlocking {
        val enabled = MutableStateFlow(false)
        val messages = Channel<String>(Channel.UNLIMITED)
        val engine = MockEngine {
            respond(
                "fixture-response-body",
                HttpStatusCode.Accepted,
                headersOf(HttpHeaders.SetCookie, "session=fixture-response-cookie"),
            )
        }
        val client = PluginHttpClient(HttpClient(engine) {
            installHttpDebugLogging({ enabled.value }) { messages.trySend(it) }
        })
        val request = Json.parseToJsonElement(
            """{
                "method":"POST",
                "headers":{"Authorization":"Bearer fixture-auth", "Cookie":"session=fixture-request-cookie"},
                "body":"fixture-request-body",
                "redirect":"manual"
            }""".trimIndent(),
        ).jsonObject
        try {
            // 使用同一个会话切换开关，同时验证 Ktor 配置传入了手动重定向客户端。
            client.execute("https://example.test/api?token=logging-disabled", request)
            assertTrue(messages.tryReceive().isFailure)

            enabled.value = true
            val response = Json.parseToJsonElement(
                client.execute("https://example.test/api?token=fixture-url-token", request),
            ).jsonObject
            assertEquals(202, response.getValue("status").jsonPrimitive.int)
            assertEquals("fixture-response-body", response.getValue("text").jsonPrimitive.content)
            val log = withTimeout(5.seconds) {
                buildList { repeat(3) { add(messages.receive()) } }.joinToString("\n")
            }
            for (value in listOf(
                "https://example.test/api?token=fixture-url-token", "Bearer fixture-auth",
                "fixture-request-cookie", "fixture-response-cookie", "fixture-request-body", "fixture-response-body",
                "HTTP 202 响应头用时",
            )) {
                assertTrue(value in log, log)
            }

            enabled.value = false
            client.execute("https://example.test/api?token=logging-disabled-again", request)
            assertTrue(messages.tryReceive().isFailure)
        } finally {
            client.close()
            engine.close()
            messages.close()
        }
    }

    @Test
    fun httpFailuresAreLoggedBeforeThePluginHandlesThem() = runBlocking {
        val engine = MockEngine { request ->
            if (request.url.encodedPath == "/forbidden") {
                respond("private-response-body", HttpStatusCode.Forbidden)
            } else {
                throw IOException(
                    "request ${request.url}\n\tat private-exception-data",
                    UnknownHostException(request.url.host),
                )
            }
        }
        val session = PluginSession(
            pluginId = "http-logging-test",
            entrySource = """
                import { defineSource, http } from "@plugscape/sdk";

                export default defineSource({
                  async search(path) {
                    try {
                      const response = await http.fetch(
                        "https://example.test" + path + "?token=private-url-token",
                        { headers: { Cookie: "session=private-cookie" } },
                      );
                      return response.status;
                    } catch (error) {
                      return error.code;
                    }
                  },
                });
            """.trimIndent(),
            httpClientFactory = { HttpClient(engine) },
            permissions = setOf(PluginPermission.NETWORK),
        )
        val messages = CopyOnWriteArrayList<String>()
        val originalWriters = Logger.config.logWriterList
        Logger.addLogWriter(object : LogWriter() {
            override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
                if (tag == "Plugscape/Plugin/http-logging-test") messages.add(message)
            }
        })
        try {
            session.initialize()
            assertEquals("403", session.call("search", """["/forbidden"]"""))
            assertEquals("\"NETWORK\"", session.call("search", """["/unreachable"]"""))

            val log = messages.joinToString("\n")
            assertTrue("http.fetch GET https://example.test:443" in log, log)
            assertTrue("HTTP 403" in log, log)
            assertTrue("IOException -> UnknownHostException" in log, log)
            // 插件能自行捕获错误，但宿主仍保留根因，且不把原始请求和正文写入日志。
            assertFalse("private-" in log, log)
        } finally {
            Logger.setLogWriters(originalWriters)
            session.close()
            engine.close()
        }
    }

    @Test
    fun httpFetchKeepsLargeResourceLengthForHeadAndNotModified() = runBlocking {
        // MockEngine 的空响应会立即结束。用 HTTP/1.1 持久连接才能复现 OkHttp 等待 304 正文的超时。
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val session = PluginSession(
            pluginId = "http-resource-length",
            entrySource = """
                import { defineSource, http } from "@plugscape/sdk";

                export default defineSource({
                  async search(options) {
                    const response = await http.fetch("http://127.0.0.1:${server.address.port}/video", {
                      ...options, responseType: "bytes", timeoutMs: 5000,
                    });
                    return [response.status, response.headerValues["content-length"], response.bytes.length];
                  },
                });
            """.trimIndent(),
            permissions = setOf(PluginPermission.NETWORK),
        )
        try {
            server.createContext("/video") { exchange ->
                exchange.use {
                    val status = when {
                        exchange.requestMethod == "HEAD" -> 200
                        exchange.requestMethod == "GET" &&
                            exchange.requestHeaders.getFirst(HttpHeaders.IfNoneMatch) == "\"v1\"" -> 304
                        else -> 400
                    }
                    exchange.responseHeaders.set(HttpHeaders.ContentLength, "99999999")
                    exchange.sendResponseHeaders(status, -1)
                }
            }
            server.start()
            session.initialize()
            // 插件探测大视频或复用缓存时仍需知道资源大小，这两种响应的实际正文均为空。
            assertEquals("""[200,["99999999"],0]""", session.call("search", """[{"method":"HEAD"}]"""))
            assertEquals(
                """[304,["99999999"],0]""",
                session.call("search", """[{"headers":{"If-None-Match":"\"v1\""}}]"""),
            )
            assertEquals(
                """[200,["99999999"],0]""",
                session.call("search", """[{"method":"HEAD","maxResponseBytes":1}]"""),
            )
            assertEquals(
                """[304,["99999999"],0]""",
                session.call("search", """[{"headers":{"If-None-Match":"\"v1\""},"maxResponseBytes":1}]"""),
            )
        } finally {
            server.stop(0)
            session.close()
        }
    }

    @Test
    fun rangeProbeUsesPerRequestLimitAndExposesCatchableErrors() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val session = PluginSession(
            pluginId = "http-range",
            entrySource = """
                import { defineSource, http, SourceError } from "@plugscape/sdk";

                export default defineSource({
                  async search(path, maxResponseBytes, mode) {
                    const url = "http://127.0.0.1:${server.address.port}/" + path;
                    const request = { headers: { Range: "bytes=0-0" }, maxResponseBytes, timeoutMs: 5000 };
                    try {
                      if (mode === "dom") return (await http.fetchDom(url, { request })).status;
                      const response = await http.fetch(url, { ...request, responseType: "bytes" });
                      return [response.status, response.headerValues["content-range"], Array.from(response.bytes)];
                    } catch (error) {
                      if (!(error instanceof SourceError)) throw error;
                      return [error.code, error.message];
                    }
                  },
                });
            """.trimIndent(),
            permissions = setOf(PluginPermission.NETWORK),
        )
        try {
            server.createContext("/") { exchange ->
                exchange.use {
                    if (exchange.requestURI.path == "/range" && exchange.requestHeaders.getFirst("Range") == "bytes=0-0") {
                        exchange.responseHeaders.set("Content-Range", "bytes 0-0/99999999")
                        exchange.sendResponseHeaders(206, 1)
                        exchange.responseBody.write(42)
                    } else {
                        // 忽略 Range 的 200 响应可能有 Content-Length，也可能采用分块传输。
                        val body = "你".encodeToByteArray()
                        exchange.sendResponseHeaders(200, if (exchange.requestURI.path == "/chunked") 0 else body.size.toLong())
                        exchange.responseBody.write(body)
                    }
                }
            }
            server.start()
            session.initialize()
            assertEquals("""[206,["bytes 0-0/99999999"],[42]]""", session.call("search", """["range",1]"""))
            val exceeded = """["PARSE","response body exceeds 2 bytes"]"""
            assertEquals(exceeded, session.call("search", """["ignored",2]"""))
            assertEquals(exceeded, session.call("search", """["chunked",2]"""))
            assertEquals(exceeded, session.call("search", """["ignored",2,"dom"]"""))
            // 上限按字节计算，恰好等于上限可以通过，后续省略参数恢复默认值。
            val full = """[200,null,[228,189,160]]"""
            assertEquals(full, session.call("search", """["chunked",3]"""))
            assertEquals(full, session.call("search", """["ignored"]"""))
        } finally {
            server.stop(0)
            session.close()
        }
    }

    @Test
    fun invalidResponseLimitsAreRejectedBeforeSendingEitherBridgeRequest() = runBlocking {
        val engine = MockEngine { respond("ok") }
        val client = PluginHttpClient(HttpClient(engine))
        val url = "https://example.test/video"
        try {
            for (value in listOf(0, -1, 1.5, "1", true, 8_388_609, Double.NaN, Double.POSITIVE_INFINITY)) {
                val failure = assertFailsWith<NativeCallError> {
                    client.fetch(url, mapOf("maxResponseBytes" to value)) { it }
                }
                assertEquals("INVALID_ARGUMENT", failure.code)
            }
            for (value in listOf("0", "-1", "1.5", "\"1\"", "true", "8388609")) {
                val init = Json.parseToJsonElement("""{"maxResponseBytes":$value}""").jsonObject
                val error = Json.parseToJsonElement(client.execute(url, init)).jsonObject
                assertEquals("INVALID_ARGUMENT", error.getValue("code").jsonPrimitive.content)
            }
            assertTrue(engine.requestHistory.isEmpty())
            assertEquals(200, client.fetch(url, mapOf("maxResponseBytes" to 8_388_608)) { it.status })
        } finally {
            client.close()
            engine.close()
        }
    }

    @Test
    fun customLimitStopsReadingWithoutWaitingForEndOfStream() = runBlocking {
        val body = ByteChannel(autoFlush = true)
        val engine = MockEngine { respond(body) }
        val client = PluginHttpClient(HttpClient(engine))
        try {
            // 不提供 Content-Length，也不结束响应。读到超出限制的首个字节后就必须失败。
            body.writeFully(byteArrayOf(1, 2, 3))
            val init = Json.parseToJsonElement("""{"maxResponseBytes":2}""").jsonObject
            val raw = withTimeout(5.seconds) { client.execute("https://example.test/stream", init) }
            val error = Json.parseToJsonElement(raw).jsonObject
            assertEquals("PARSE", error.getValue("code").jsonPrimitive.content)
            assertEquals("response body exceeds 2 bytes", error.getValue("message").jsonPrimitive.content)
        } finally {
            body.cancel(null)
            client.close()
            engine.close()
        }
    }

    @Test
    fun rejectsOversizedGetBeforeReceivingAnyBodyBytes(): Unit = runBlocking {
        // 服务端只给出响应头，不发送正文也不结束响应。若预判失效，请求会等到超时。
        val body = ByteChannel()
        val engine = MockEngine { respond(body, headers = headersOf(HttpHeaders.ContentLength, "99999999")) }
        val client = PluginHttpClient(HttpClient(engine))
        try {
            assertFailsWith<ResponseBodyTooLarge> {
                withTimeout(5.seconds) { client.fetch("https://example.test/video", emptyMap()) { it } }
            }
        } finally {
            body.cancel(null)
            client.close()
            engine.close()
        }
    }

    @Test
    fun rejectsOversizedResponseBeforeTheServerEndsTheBody() = runBlocking {
        val body = ByteChannel(autoFlush = true)
        val engine = MockEngine { respond(body) }
        val client = PluginHttpClient(HttpClient(engine))
        val sender = launch {
            val chunk = ByteArray(8 * 1024)
            repeat(1024) { body.writeFully(chunk) }
            body.writeFully(byteArrayOf(0))
            // 保持响应打开，以区分流式上限和完整缓冲之后的大小检查。
            awaitCancellation()
        }
        try {
            val raw = withTimeout(5.seconds) { client.execute("https://example.test/stream") }
            val error = Json.parseToJsonElement(raw).jsonObject
            assertEquals("PARSE", error.getValue("code").jsonPrimitive.content)
            assertEquals("response body exceeds 8388608 bytes", error.getValue("message").jsonPrimitive.content)
        } finally {
            sender.cancelAndJoin()
            client.close()
            engine.close()
        }
    }

    @Test
    fun httpFetchResolvesThroughHostPromise() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals("https://example.com/api?q=1", request.url.toString())
            respond(
                content = """{"title":"来自 mock 的数据"}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        val client = HttpClient(engine)

        val plugin = """
            import { defineSource, http } from "@plugscape/sdk";

            export default defineSource({
              async search(query) {
                const response = await http.fetch("https://example.com/api?q=1", {
                  responseType: "json",
                });
                return {
                  items: [{ id: "1", title: response.json.title }],
                };
              },
            });
        """.trimIndent()

        val session = PluginSession(
            pluginId = "http-test",
            entrySource = plugin,
            httpClientFactory = { client },
            permissions = setOf(PluginPermission.NETWORK),
        )
        try {
            session.initialize()
            val result = session.call("search", """["test"]""")
            val items = Json.parseToJsonElement(result).jsonObject["items"]!!.jsonArray
            assertEquals("来自 mock 的数据", items[0].jsonObject["title"]!!.jsonPrimitive.content)
        } finally {
            session.close()
        }
    }

    @Test
    fun httpReturnsOnlyTheRequestedBodyType(): Unit = runBlocking {
        val text = """{"title":"示例视频"}"""
        val bytes = byteArrayOf(0, -1, 127)
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/json" -> respond(text)
                "/bytes" -> {
                    assertEquals("POST", request.method.value)
                    assertContentEquals(bytes, (request.body as OutgoingContent.ByteArrayContent).bytes())
                    respond(bytes)
                }
                "/empty" -> respond("")
                "/null" -> respond("null")
                "/invalid" -> respond("""{"title":undefined}""")
                else -> error("未知的模拟请求：${request.url}")
            }
        }
        val session = PluginSession(
            pluginId = "http-modes",
            entrySource = """
                import { defineSource, http } from "@plugscape/sdk";

                export default defineSource({
                  async search(path, responseType) {
                    const init = { responseType };
                    if (path === "/bytes") {
                      init.method = "POST";
                      init.body = new Uint8Array([0, 255, 127]);
                    }
                    const response = await http.fetch("https://example.test" + path, init);
                    return {
                      ...response,
                      bytes: response.bytes === undefined ? undefined : Array.from(response.bytes),
                    };
                  },
                });
            """.trimIndent(),
            httpClientFactory = { HttpClient(engine) },
            permissions = setOf(PluginPermission.NETWORK),
        )
        try {
            session.initialize()
            suspend fun fetch(vararg args: String) =
                Json.parseToJsonElement(session.call("search", Json.encodeToString(args.toList()))).jsonObject

            val metadata = setOf("status", "headers", "headerValues", "finalUrl")
            val textResponse = fetch("/json")
            assertEquals(metadata + "text", textResponse.keys)
            assertEquals(text, textResponse.getValue("text").jsonPrimitive.content)

            val jsonResponse = fetch("/json", "json")
            assertEquals(metadata + "json", jsonResponse.keys)
            assertEquals(Json.parseToJsonElement(text), jsonResponse["json"])
            assertEquals(JsonNull, fetch("/null", "json")["json"])

            val bytesResponse = fetch("/bytes", "bytes")
            assertEquals(metadata + "bytes", bytesResponse.keys)
            assertEquals(listOf(0, 255, 127), bytesResponse.getValue("bytes").jsonArray.map { it.jsonPrimitive.int })
            assertEquals(emptyList(), fetch("/empty", "bytes").getValue("bytes").jsonArray)
            assertFailsWith<PluginError.Parse> { fetch("/empty", "json") }
            assertFailsWith<PluginError.Parse> { fetch("/invalid", "json") }
        } finally {
            session.close()
            engine.close()
        }
    }

    @Test
    fun manualRedirectReturnsFirstResponseAndSharesCookiesWithFollowRequests() = runBlocking {
        val origin = "https://redirect.test"
        val location = "/target?from=start"
        val cookie = "session=verified; Path=/; Secure; HttpOnly"
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/start" -> respond(
                    content = "redirect body",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location to listOf(location), HttpHeaders.SetCookie to listOf(cookie)),
                )

                "/target" -> respond(request.headers[HttpHeaders.Cookie].orEmpty())
                else -> error("未知的模拟请求：${request.url}")
            }
        }
        val session = PluginSession(
            pluginId = "http-redirect",
            entrySource = """
                import { defineSource, http } from "@plugscape/sdk";

                export default defineSource({
                  async search(path, redirect) {
                    return await http.fetch("$origin" + path, { redirect });
                  },
                });
            """.trimIndent(),
            httpClientFactory = { HttpClient(engine) },
            permissions = setOf(PluginPermission.NETWORK),
        )
        try {
            session.initialize()
            suspend fun fetch(vararg args: String) =
                Json.parseToJsonElement(session.call("search", Json.encodeToString(args.toList()))).jsonObject

            val manual = fetch("/start", "manual")
            assertEquals(302, manual.getValue("status").jsonPrimitive.int)
            assertEquals("$origin/start", manual.getValue("finalUrl").jsonPrimitive.content)
            assertEquals("redirect body", manual.getValue("text").jsonPrimitive.content)
            val headers = manual.getValue("headers").jsonObject.entries.associate { it.key.lowercase() to it.value }
            assertEquals(location, headers.getValue("location").jsonPrimitive.content)
            assertEquals(cookie, headers.getValue("set-cookie").jsonPrimitive.content)
            assertEquals(listOf("$origin/start"), engine.requestHistory.map { it.url.toString() })

            // 首跳写入的 Cookie 可在同一会话中通过默认请求读取。
            assertEquals("session=verified", fetch(location).getValue("text").jsonPrimitive.content)
            for (args in listOf(arrayOf("/start", "follow"), arrayOf("/start"))) {
                val followed = fetch(*args)
                assertEquals(200, followed.getValue("status").jsonPrimitive.int)
                assertEquals(origin + location, followed.getValue("finalUrl").jsonPrimitive.content)
                assertEquals("session=verified", followed.getValue("text").jsonPrimitive.content)
            }
        } finally {
            session.close()
            engine.close()
        }
    }

    @Test
    fun responseCookiesSurviveRecreatedHostAndExplicitHeadersStayOnTheirRequest() = runBlocking {
        val directory = Files.createTempDirectory("plugscape-cookies-test").toFile()
        val protection = AesGcmPluginDataProtection { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        val credential = "mock%2Faccount%3Dvalue"
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/login" -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(
                        HttpHeaders.Location to listOf("https://example.test/echo"),
                        HttpHeaders.SetCookie to listOf(
                            "session=$credential; Path=/; Secure; HttpOnly",
                            "locale=zh; Path=/",
                        ),
                    ),
                )

                "/logout" -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.SetCookie, "session=; Max-Age=0; Path=/; Secure"),
                )

                "/redirect" -> respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "https://elsewhere.test/echo"),
                )

                "/echo" -> respond(request.headers[HttpHeaders.Cookie].orEmpty())
                else -> error("未知的模拟请求：${request.url}")
            }
        }
        val plugin = """
            import { defineSource, http } from "@plugscape/sdk";

            export default defineSource({
              async search(path, cookie) {
                const headers = cookie ? { cookie } : {};
                const response = await http.fetch("https://example.test" + path, { headers });
                return response.text;
              },
            });
        """.trimIndent()

        suspend fun request(path: String, cookie: String? = null, pluginId: String = "cookie-test"): String {
            val session = PluginSession(
                pluginId = pluginId,
                entrySource = plugin,
                httpClientFactory = { HttpClient(engine) },
                data = PluginDataStores.persistent(directory.absolutePath, protection),
                permissions = setOf(PluginPermission.NETWORK),
            )
            try {
                session.initialize()
                return Json.decodeFromString(session.call("search", Json.encodeToString(listOf(path, cookie))))
            } finally {
                session.close()
            }
        }

        try {
            val stored = "session=$credential; locale=zh"
            assertEquals(stored, request("/login"))
            val cookieFile = directory.resolve("plugin-data/cookies").listFiles().orEmpty().single()
            assertFalse(cookieFile.readBytes().decodeToString().contains(credential))
            assertEquals(stored, request("/echo"))
            assertEquals("", request("/echo", pluginId = "other-plugin"))

            assertEquals("session=override; locale=zh", request("/echo", "session=override"))
            assertEquals("", request("/redirect", "session=override"))
            assertEquals(stored, request("/echo"))

            request("/logout")
            assertEquals("locale=zh", request("/echo"))
        } finally {
            engine.close()
            directory.deleteRecursively()
        }
    }
}
