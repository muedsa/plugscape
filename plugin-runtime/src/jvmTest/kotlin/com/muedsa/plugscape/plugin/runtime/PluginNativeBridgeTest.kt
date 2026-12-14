package com.muedsa.plugscape.plugin.runtime

import com.google.protobuf.DescriptorProtos.DescriptorProto
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto
import com.google.protobuf.DescriptorProtos.FileDescriptorProto
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.muedsa.plugscape.plugin.api.PluginPermission
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.security.KeyPairGenerator
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginNativeBridgeTest {
    @Test
    fun `加密保留视图偏移和调用时的字节快照 并校验认证标签`() = runBlocking {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicKey = "-----BEGIN PUBLIC KEY-----\n${Base64.encode(keys.public.encoded)}\n-----END PUBLIC KEY-----"
        val privateKey = "-----BEGIN PRIVATE KEY-----\n${Base64.encode(keys.private.encoded)}\n-----END PRIVATE KEY-----"
        val result = invoke(
            """
            import { codec, crypto, defineSource } from "@plugscape/sdk";

            export default defineSource({
              async search(publicKey, privateKey) {
                const view = Uint8Array.of(9, 97, 98, 99, 9).subarray(1, 4);
                const pending = crypto.digestBatch("SHA-256", [view, new Uint8Array(0)]);
                view[0] = 0;
                const hashes = (await pending).map(data => data.toHex());
                const key = new Uint8Array(16);
                const clear = new Uint8Array(16);
                const options = { name: "AES-GCM", iv: new Uint8Array(12) };
                const encrypted = await crypto.encrypt(options, key, clear);
                const decrypted = await crypto.decrypt(options, key, encrypted);
                const cipher = encrypted.toHex();
                encrypted[encrypted.length - 1] ^= 1;
                let tampered = null;
                try {
                  await crypto.decrypt(options, key, encrypted);
                } catch (error) {
                  tampered = error.code;
                }
                const rc4 = await crypto.encrypt(
                  { name: "RC4" }, await codec.encodeText("Key"), await codec.encodeText("Plaintext")
                );
                const rsa = { hash: "SHA-256", mgf1Hash: "SHA-256", label: Uint8Array.of(1, 2, 3) };
                const sealed = await crypto.rsaEncrypt(rsa, publicKey, Uint8Array.of(2, 4, 8));
                const opened = await crypto.rsaDecrypt(rsa, privateKey, sealed);
                return { hashes, cipher, clear: decrypted.toHex(), tampered, rc4: rc4.toHex(), rsa: opened.toHex() };
              },
            });
            """.trimIndent(),
            args = Json.encodeToString(listOf(publicKey, privateKey)),
        )
        assertJson(
            """
            {
              "hashes": [
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
              ],
              "cipher": "0388dace60b6a392f328c2b971b2fe78ab6e47d42cec13bdf53a67b21257bddf",
              "clear": "00000000000000000000000000000000",
              "tampered": "CRYPTO_FAILED",
              "rc4": "bbf316e8d940af0ad3",
              "rsa": "020408"
            }
            """.trimIndent(),
            result,
        )
    }

    @Test
    fun `RSA 签名验签通过 SDK 传递布尔结果并拒绝不允许的填充组合`() = runBlocking {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicKey = "-----BEGIN PUBLIC KEY-----\n${Base64.encode(keys.public.encoded)}\n-----END PUBLIC KEY-----"
        val privateKey = "-----BEGIN PRIVATE KEY-----\n${Base64.encode(keys.private.encoded)}\n-----END PRIVATE KEY-----"
        val result = invoke(
            """
            import { crypto, defineSource } from "@plugscape/sdk";

            export default defineSource({
              async search(publicKey, privateKey) {
                const data = Uint8Array.of(1, 2, 3);
                const legacy = { padding: "pkcs1-v1_5" };
                const cipher = await crypto.rsaEncrypt(legacy, publicKey, data);
                const results = [cipher.length, (await crypto.rsaDecryptPkcs1v15(privateKey, cipher)).toHex()];
                for (const padding of ["pkcs1-v1_5", "pss"]) {
                  const options = { padding, hash: "SHA-256" };
                  const signature = await crypto.rsaSign(options, privateKey, data);
                  results.push(await crypto.rsaVerify(options, publicKey, data, signature));
                  signature[0] ^= 1;
                  results.push(await crypto.rsaVerify(options, publicKey, data, signature));
                }
                // 普通 JS 插件可以跳过类型检查，这些组合必须在宿主内被拒绝。
                for (const call of [
                  () => crypto.rsaDecrypt(legacy, privateKey, cipher),
                  () => crypto.rsaEncrypt({ ...legacy, hash: "SHA-256" }, publicKey, data),
                  () => crypto.rsaSign({ ...legacy, hash: "MD5" }, privateKey, data),
                  () => crypto.rsaSign({ padding: "pss", hash: "SHA-256", saltLength: -1 }, privateKey, data),
                ]) {
                  try { await call(); } catch (error) { results.push(error.code); }
                }
                return results;
              },
            });
            """.trimIndent(),
            args = Json.encodeToString(listOf(publicKey, privateKey)),
        )
        assertJson(
            """
            [256,"010203",true,false,true,false,"INVALID_ARGUMENT","INVALID_ARGUMENT","INVALID_ARGUMENT","INVALID_ARGUMENT"]
            """.trimIndent(),
            result,
        )
    }

    @Test
    fun `Big5 支持插件显式编解码和按 HTTP 响应头自动解码`() = runBlocking {
        // 固定「測試」的 Big5 字节，避免编码和解码同时误用其他字符集时往返测试仍能通过。
        val engine = MockEngine {
            respond(
                byteArrayOf(0xb4.toByte(), 0xfa.toByte(), 0xb8.toByte(), 0xd5.toByte()),
                headers = headersOf(HttpHeaders.ContentType, "text/plain; charset=Big5"),
            )
        }
        try {
            val result = invoke(
                """
                import { codec, defineSource, http } from "@plugscape/sdk";

                export default defineSource({
                  async search() {
                    const bytes = await codec.encodeText("測試", "big5", { fatal: true });
                    const decoded = await codec.decodeText(bytes, "big5", { fatal: true });
                    const response = await http.fetch("https://example.test/text", { charset: "auto" });
                    return { encoded: bytes.toHex(), decoded, auto: response.text };
                  },
                });
                """.trimIndent(),
                httpClientFactory = { HttpClient(engine) },
                permissions = setOf(PluginPermission.NETWORK),
            )
            assertJson("""{"encoded":"b4fab8d5","decoded":"測試","auto":"測試"}""", result)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `按最终地址和响应字符集提取嵌套 DOM 并释放文档句柄`() = runBlocking {
        val html = """
            <main>
              <section class="season" data-name="第一季"><ul>
                <li class="episode"><a href="ep/1">第一集</a></li>
                <li class="episode"><a href="ep/2">第二集</a></li>
              </ul></section>
            </main>
        """.trimIndent()
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/go" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/show/index.html"))
                "/denied" -> respond("<span>验证</span>", HttpStatusCode.Forbidden)
                else -> respond(
                    html.toByteArray(charset("GB18030")),
                    headers = headersOf(
                        HttpHeaders.ContentType to listOf("text/html; charset=GB18030"),
                        "X-Demo" to listOf("a", "b"),
                    ),
                )
            }
        }
        try {
            val result = invoke(
                """
                import { defineSource, dom, http } from "@plugscape/sdk";

                export default defineSource({
                  async search() {
                    const queries = {
                      seasons: {
                        select: ".season",
                        fields: { title: { read: "attr", attr: "data-name" } },
                        lists: {
                          episodes: {
                            select: ".episode", fields: {
                              title: { select: "a", read: "text" },
                              path: { select: "a", read: "absUrl", attr: ["data-src", "href"] },
                              missing: { select: "img", read: "text" },
                            },
                          },
                        },
                      },
                    };
                    const response = await http.fetchDom("https://example.test/go", { queries });
                    const doc = (await http.fetchDom(response.finalUrl)).document;
                    const first = await doc.selectFirst(".episode");
                    const second = await first.move("nextElementSibling");
                    const parent = await second.move("parent");
                    const children = await parent.children("li");
                    const secondTitle = (await second.read({ title: { read: "text" } })).title;
                    await doc.close();
                    let closed = null;
                    try {
                      await first.read({ text: { read: "text" } });
                    } catch (error) {
                      closed = error.code;
                    }
                    const denied = await http.fetchDom("https://example.test/denied");
                    const deniedDoc = (await http.fetchDom("https://example.test/denied", { parseOn: "any" })).document;
                    const xml = await dom.extract(
                      "<root><item id='7'/></root>",
                      { items: { select: "item", fields: { id: { read: "attr", attr: "id" } } } },
                      { mode: "xml" }
                    );
                    const deniedTitle = (await deniedDoc.selectFirst("span"));
                    const { title } = await deniedTitle.read({ title: { read: "text" } });
                    await deniedDoc.close();
                    return {
                      finalUrl: response.finalUrl, values: response.headerValues["x-demo"], data: response.data,
                      secondTitle, childCount: children.length, closed, denied: denied.document, title, xml,
                    };
                  },
                });
                """.trimIndent(),
                httpClientFactory = { HttpClient(engine) },
                permissions = setOf(PluginPermission.NETWORK),
            )
            assertJson(
                """
                {
                  "finalUrl": "https://example.test/show/index.html",
                  "values": ["a", "b"],
                  "data": {"seasons": [{"title": "第一季", "episodes": [
                    {"title": "第一集", "path": "https://example.test/show/ep/1", "missing": null},
                    {"title": "第二集", "path": "https://example.test/show/ep/2", "missing": null}
                  ]}]},
                  "secondTitle": "第二集", "childCount": 2, "closed": "INVALID_ARGUMENT",
                  "denied": null, "title": "验证", "xml": {"items": [{"id": "7"}]}
                }
                """.trimIndent(),
                result,
            )
        } finally {
            engine.close()
        }
    }

    @Test
    fun `Cookie 支持同名不同路径且使用相同的 HTTP 仓库`() = runBlocking {
        val engine = MockEngine { request -> respond(request.headers[HttpHeaders.Cookie].orEmpty()) }
        try {
            val result = invoke(
                """
                import { cookies, defineSource, http } from "@plugscape/sdk";

                export default defineSource({
                  async search() {
                    const host = "https://example.test";
                    const account = host + "/user/info";
                    await cookies.set(host, "session=root; Path=/; Secure");
                    await cookies.set(account, { name: "session", value: "user%2Ftoken", httpOnly: true });
                    const [first, second] = await cookies.list(account);
                    const sent = (await http.fetch(account)).text;
                    const header = await cookies.header(account);
                    const preferred = await cookies.get(account, "session");
                    const sibling = await cookies.list("https://sub.example.test/user/info");
                    const removed = await cookies.remove(account, { name: "session", path: "/user" });
                    const remaining = await cookies.header(account);
                    const cleared = await cookies.clear();
                    return {
                      paths: [first.path, second.path], sent, header, preferred: preferred.value,
                      hostOnly: preferred.hostOnly, httpOnly: preferred.httpOnly, sibling: sibling.length,
                      removed, remaining, cleared, empty: await cookies.header(account),
                    };
                  },
                });
                """.trimIndent(),
                httpClientFactory = { HttpClient(engine) },
                permissions = setOf(PluginPermission.NETWORK),
            )
            assertJson(
                """
                {
                  "paths": ["/user", "/"], "sent": "session=user%2Ftoken; session=root",
                  "header": "session=user%2Ftoken; session=root",
                  "preferred": "user%2Ftoken", "hostOnly": true, "httpOnly": true, "sibling": 0,
                  "removed": 1, "remaining": "session=root", "cleared": 1, "empty": null
                }
                """.trimIndent(),
                result,
            )
        } finally {
            engine.close()
        }
    }

    @Test
    fun `HTTP 按单次请求时限返回 TIMEOUT`() = runBlocking {
        val engine = MockEngine { awaitCancellation() }
        try {
            val result = withTimeout(5_000) {
                invoke(
                    """
                    import { defineSource, http } from "@plugscape/sdk";

                    export default defineSource({
                      async search() {
                        try {
                          await http.fetch("https://example.test/slow", { timeoutMs: 50 });
                        } catch (error) {
                          return error.code;
                        }
                      },
                    });
                    """.trimIndent(),
                    httpClientFactory = { HttpClient(engine) },
                    permissions = setOf(PluginPermission.NETWORK),
                )
            }
            assertJson(""""TIMEOUT"""", result)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `压缩上限按输出计量 且描述集保留无符号 64 位整数及 bytes`() = runBlocking {
        val message = DescriptorProto.newBuilder().setName("Notice")
            .addField(
                FieldDescriptorProto.newBuilder().setName("seq").setNumber(1)
                    .setType(FieldDescriptorProto.Type.TYPE_UINT64),
            )
            .addField(
                FieldDescriptorProto.newBuilder().setName("content").setNumber(2)
                    .setType(FieldDescriptorProto.Type.TYPE_BYTES),
            )
        val descriptors = FileDescriptorSet.newBuilder().addFile(
            FileDescriptorProto.newBuilder().setName("notice.proto").setPackage("fixture").setSyntax("proto3")
                .addMessageType(message),
        ).build().toByteArray()
        val result = invoke(
            """
            import { assets, codec, compression, defineSource, protobuf } from "@plugscape/sdk";

            export default defineSource({
              async search() {
                const gbk = await codec.encodeText("弹幕", "gb18030", { fatal: true });
                const text = await codec.decodeText(gbk, "gb18030", { fatal: true });
                const schema = await protobuf.load(await assets.readBytes("test.pb"));
                const wire = await schema.encode("fixture.Notice", { seq: "18446744073709551615", content: gbk });
                const packed = await compression.compress("gzip", wire);
                let limit = null;
                try {
                  await compression.decompress("gzip", packed, { maxOutputBytes: 1 });
                } catch (error) {
                  limit = error.code;
                }
                const decoded = await schema.decode("fixture.Notice", await compression.decompress("gzip", packed));
                await schema.close();
                let closed = null;
                try {
                  await schema.decode("fixture.Notice", wire);
                } catch (error) {
                  closed = error.code;
                }
                return { text, seq: decoded.seq, content: decoded.content.toHex(), limit, closed };
              },
            });
            """.trimIndent(),
            readAsset = { if (it == "test.pb") descriptors else null },
        )
        assertJson(
            """{"text":"弹幕","seq":"18446744073709551615","content":"b5afc4bb","limit":"LIMIT_EXCEEDED","closed":"INVALID_ARGUMENT"}""",
            result,
        )
    }

    @Test
    fun `WebSocket 在 IPv4 回环交付首帧和二进制 并传递对端关闭原因`() = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                webSocket("/stream") {
                    send(Frame.Text("first"))
                    val frame = incoming.receive() as Frame.Binary
                    send(frame)
                    close(CloseReason(4001, "fixture done"))
                }
            }
        }.start(wait = false)
        try {
            val port = server.engine.resolvedConnectors().single().port
            val result = invoke(
                """
                import { defineSource, ws } from "@plugscape/sdk";

                export default defineSource({
                  async search(url) {
                    const stream = await ws.connect(url, { ipFamily: "ipv4", timeoutMs: 5000 });
                    const finished = new Promise((resolve, reject) => {
                      const messages = [];
                      stream.onMessage(data => messages.push(typeof data === "string" ? data : data.toHex()));
                      stream.onError(message => reject(new Error(message)));
                      stream.onClose((code, reason) => resolve({ messages, code, reason }));
                    });
                    await stream.send(Uint8Array.of(1, 255, 2, 3).subarray(1, 3));
                    return finished;
                  },
                });
                """.trimIndent(),
                args = Json.encodeToString(listOf("ws://127.0.0.1:$port/stream")),
                permissions = setOf(PluginPermission.NETWORK),
            )
            assertJson("""{"messages":["first","ff02"],"code":4001,"reason":"fixture done"}""", result)
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 2_000)
        }
    }

    @Test
    fun `WebSocket 消息回调抛错后归还连接额度 并交付主动关闭原因`() = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                webSocket("/stream") {
                    send(Frame.Text("ready"))
                    incoming.consumeEach { }
                }
            }
        }.start(wait = false)
        try {
            val port = server.engine.resolvedConnectors().single().port
            val result = withTimeout(15_000) {
                invoke(
                    """
                    import { defineSource, ws } from "@plugscape/sdk";

                    export default defineSource({
                      async search(url) {
                        let failures = 0;
                        for (let i = 0; i < 10; i++) {
                          const stream = await ws.connect(url);
                          const message = await new Promise(resolve => {
                            stream.onMessage(async () => { throw new Error("测试消息处理失败"); });
                            stream.onError(resolve);
                          });
                          if (message !== "测试消息处理失败") throw new Error(message);
                          failures++;
                        }

                        const stream = await ws.connect(url);
                        let messageFinished = false;
                        return new Promise((resolve, reject) => {
                          stream.onMessage(async () => {
                            await stream.close(4002, "client done");
                            messageFinished = true;
                          });
                          stream.onError(message => reject(new Error(message)));
                          stream.onClose((code, reason) => resolve({ failures, messageFinished, code, reason }));
                        });
                      },
                    });
                    """.trimIndent(),
                    args = Json.encodeToString(listOf("ws://127.0.0.1:$port/stream")),
                    permissions = setOf(PluginPermission.NETWORK),
                )
            }
            assertJson("""{"failures":10,"messageFinished":true,"code":4002,"reason":"client done"}""", result)
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 2_000)
        }
    }

    private suspend fun invoke(
        entry: String,
        args: String = "[]",
        httpClientFactory: () -> HttpClient = ::createPlatformHttpClient,
        permissions: Set<PluginPermission> = emptySet(),
        readAsset: suspend (String) -> ByteArray? = { null },
    ): JsonElement {
        val session = PluginSession(
            pluginId = "native-bridge-test",
            entrySource = entry,
            httpClientFactory = httpClientFactory,
            permissions = permissions,
            readAsset = readAsset,
        )
        try {
            session.initialize()
            return Json.parseToJsonElement(session.call("search", args))
        } finally {
            session.close()
        }
    }

    private fun assertJson(expected: String, result: JsonElement) =
        assertEquals(Json.parseToJsonElement(expected), result)
}
