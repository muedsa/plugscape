package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.plugin.api.PluginPermission
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/** 通过 App 实际嵌入的 SDK 验证整条路径。HTTP 只访问本地固定响应，避免网络和站点影响用例。 */
class PluginProcessingTest {
    @Test
    fun jsonPrecisionInHttpAndTransforms() = runTest {
        verify(
            """
            const source = '{"a":9007199254740991,"b":9007199254740993,"c":[-9223372036854775809,12.5,1e2,"123"]}';
            const options = { largeInteger: "string" };
            const iv = new Uint8Array(12);
            const key = new Uint8Array(32);
            const cipher = { name: "AES-GCM", iv };
            const sealed = await binary.transform(source, [
              { op: "encodeText" }, { op: "compress", format: "zlib" },
              { op: "encrypt", cipher, key }, { op: "base64Encode", padding: false },
            ]);
            const decoded = await binary.transform(sealed, [
              { op: "base64Decode" }, { op: "decrypt", cipher, key },
              { op: "decompress", format: "zlib" }, { op: "decodeText" },
              { op: "parseJson", ...options },
            ]);
            const plain = await json.parse(await codec.encodeText(source), options);
            const api = await http.fetch("https://example.test/list", { responseType: "json", ...options });
            const fallback = await http.fetch("https://example.test/list", { responseType: "json" });
            return [decoded, plain.b, api.json.id, typeof fallback.json.id, typeof (await json.parse(source)).b,
              await binary.transform("null", [{ op: "parseJson" }])];
            """.trimIndent(),
            """
            [{"a":9007199254740991,"b":"9007199254740993","c":["-9223372036854775809",12.5,100,"123"]},
             "9007199254740993","18446744073709551615","number","number",null]
            """.trimIndent(),
        )
    }

    @Test
    fun extractNestedMessagesAndPackedNumbers() = runTest {
        verify(
            """
            const hex = text => Uint8Array.fromHex(text);
            const first = hex("08ffffffffffffffffff011203e58aa81d0000c03f");
            const second = hex("0809");
            const raw = await protobuf.decodeRawBatch([second, new Uint8Array(), first]);
            const fields = {
              videos: { field: 1, type: "message", repeated: true, fields: {
                id: { field: 1, type: "uint64" }, title: { field: 2, type: "string" },
                score: { field: 3, type: "float" }, tags: { field: 4, type: "string", repeated: true },
              } },
              ids: { field: 2, type: "sint32", repeated: true },
              count: { field: 3, type: "uint32" },
            };
            const packet = await protobuf.encodeRaw([
              { field: 1, type: "bytes", value: first }, { field: 1, type: "bytes", value: second },
              { field: 2, type: "bytes", value: hex("0104") }, { field: 2, type: "varint", value: 5 },
              { field: 3, type: "varint", value: 1 }, { field: 3, type: "varint", value: 2 },
              { field: 5, type: "bytes", value: hex("ff") },
            ]);
            const result = await protobuf.extract(packet, fields);
            const nested = await binary.transform(packet, [
              { op: "base64Encode" }, { op: "base64Decode" }, { op: "extract", fields },
            ]);
            return [result, raw.map(row => row.length), nested.videos[0].id];
            """.trimIndent(),
            """
            [{"videos":[{"id":"18446744073709551615","title":"动","score":1.5,"tags":[]},{"id":"9","tags":[]}],
              "ids":[-1,2,-3],"count":2},[1,0,3],"18446744073709551615"]
            """.trimIndent(),
        )
    }

    @Test
    fun textAndCipherBatchesKeepInputOrder() = runTest {
        verify(
            """
            const cleaned = await dom.cleanTextBatch([
              " <em>海贼</em>王 ", "Tom &amp; Jerry", "第一季&nbsp;完结", "a<br>b",
              "&lt;b&gt;&amp;amp;", "<script>ignored()</script>正文<style>p{}</style>", "",
            ]);
            const literal = await dom.cleanTextBatch(["<em>&lt;A&gt;</em>"], { decodeEntities: false });
            const keep = await dom.cleanTextBatch([" <b>x</b> &amp;  y "], {
              stripTags: false, normalizeWhitespace: false, trim: false,
            });
            const key = new Uint8Array(32);
            const a = { name: "AES-CBC", iv: new Uint8Array(16) };
            const b = { name: "ChaCha20-Poly1305", nonce: new Uint8Array(12) };
            const [x, y] = await crypto.encryptBatch(key, [
              { cipher: a, data: Uint8Array.of(9, 1, 2, 9).subarray(1, 3) },
              { cipher: b, data: new Uint8Array() },
            ]);
            const items = [{ cipher: a, data: x }, { cipher: b, data: y }];
            const opened = await crypto.decryptBatch(key, items);
            y[0] ^= 1;
            return [cleaned, literal, keep, opened.map(v => v.toHex()), await error(() => crypto.decryptBatch(key, items))];
            """.trimIndent(),
            """
            [["海贼王","Tom & Jerry","第一季 完结","a b","<b>&amp;","正文",""],["&lt;A&gt;"],
             [" <b>x</b> &  y "],["0102",""],"CRYPTO_FAILED"]
            """.trimIndent(),
        )
    }

    @Test
    fun rejectMalformedDataAndForbiddenSteps() = runTest {
        verify(
            """
            const data = Uint8Array.of(10, 1, 255);
            const packed = await binary.transform(data, [{ op: "compress", format: "gzip" }]);
            const errors = [];
            for (const call of [
              () => json.parse("not JSON"),
              () => json.parse(Uint8Array.of(255)),
              () => json.parse("1", { largeInteger: "bigint" }),
              () => binary.transform(data, []),
              () => binary.transform(data, Array(17).fill({ op: "base64Encode" })),
              () => binary.transform("null", [{ op: "parseJson" }, { op: "encodeText" }]),
              () => binary.transform(data, [{ op: "http.fetch" }]),
              () => binary.transform(packed, [{ op: "decompress", format: "gzip", maxOutputBytes: 2 }]),
              () => protobuf.decodeRawBatch([data, Uint8Array.of(8)]),
              () => protobuf.extract(data, { bad: { field: 1, type: "string" } }),
              () => protobuf.extract(data, { bad: { field: 1, type: "uint32" } }),
              () => dom.cleanTextBatch(["a"], { trim: "yes" }),
            ]) errors.push(await error(call));
            return errors;
            """.trimIndent(),
            """
            ["PARSE","PARSE","INVALID_ARGUMENT","INVALID_ARGUMENT","LIMIT_EXCEEDED","INVALID_ARGUMENT",
             "INVALID_ARGUMENT","LIMIT_EXCEEDED","PARSE","PARSE","PARSE","INVALID_ARGUMENT"]
            """.trimIndent(),
        )
    }

    private suspend fun verify(script: String, expected: String) {
        val engine = MockEngine { respond("""{"id":18446744073709551615}""") }
        val session = PluginSession(
            pluginId = "processing-test",
            permissions = setOf(PluginPermission.NETWORK),
            httpClientFactory = { HttpClient(engine) },
            entrySource = """
                import { binary, codec, crypto, defineSource, dom, http, json, protobuf } from "@plugscape/sdk";

                async function error(call) {
                  try { await call(); } catch (e) { return e.code; }
                  throw new Error("预期宿主拒绝无效输入");
                }

                export default defineSource({
                  async search() {
                    $script
                  },
                });
            """.trimIndent(),
        )
        try {
            session.initialize()
            val actual = Json.parseToJsonElement(session.call("search", "[]"))
            assertEquals(Json.parseToJsonElement(expected), actual)
        } finally {
            session.close()
            engine.close()
        }
    }
}
