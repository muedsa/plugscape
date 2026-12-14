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

    @Test
    fun hlsMasterKeepsSiteAttributesAndSignedUrls() = runTest {
        verify(
            """
            const text = [
              "\uFEFF#EXTM3U",
              '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="中文,原声",LANGUAGE="zh",DEFAULT=YES,AUTOSELECT=YES,URI="../a.m3u8"',
              '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="b",NAME="内置"',
              '#EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080,FRAME-RATE=59.94,CODECS="avc1.640028, mp4a.40.2",AUDIO="a",BILI-QN=10000,PATHWAY-ID="cdn1"',
              "# comment", "?v=1%2F2&sig=ab%2Bc", '#EXT-X-STREAM-INF:BANDWIDTH=1000', "//cdn.test/v.m3u8",
            ].join("\r\n");
            const playlist = await hls.parse(text, { baseUrl: "https://a.test/v/master.m3u8?old" });
            const [v, backup] = playlist.variants;
            const [a, b] = playlist.audioTracks;
            return [playlist.type, v.url, v.width, v.height, v.bandwidth, v.frameRate, v.codecs, v.audioGroupId,
              v.attributes["BILI-QN"], v.attributes["PATHWAY-ID"], backup.url,
              a.url, a.groupId, a.name, a.language, a.isDefault, a.autoSelect, a.attributes.URI, "url" in b];
            """.trimIndent(),
            """
            ["master","https://a.test/v/master.m3u8?v=1%2F2&sig=ab%2Bc",1920,1080,2400000,59.94,["avc1.640028","mp4a.40.2"],
             "a","10000","cdn1","https://cdn.test/v.m3u8","https://a.test/a.m3u8","a","中文,原声","zh",true,true,"../a.m3u8",false]
            """.trimIndent(),
        )
    }

    @Test
    fun hlsMediaRoundsTheWholeWindowAndCanOmitSegments() = runTest {
        verify(
            """
            const text = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:1.0004,片头,上\none.ts\n" +
              "#EXT-X-DISCONTINUITY\n#EXTINF:1.0004,\n#EXT-X-BYTERANGE:2@0\ntwo.ts\n";
            return [await hls.parse(text), await hls.parse(text + "#EXT-X-ENDLIST", { includeSegments: false })];
            """.trimIndent(),
            """
            [{"type":"media","live":true,"durationMs":2001,"segmentCount":2,"segments":[
              {"url":"one.ts","durationMs":1000,"title":"片头,上"},{"url":"two.ts","durationMs":1000,"discontinuity":true}]},
             {"type":"media","live":false,"durationMs":2001,"segmentCount":2}]
            """.trimIndent(),
        )
    }

    @Test
    fun splitFramesRetainsPartialPacketsAndRespectsActualHeaderSize() = runTest {
        verify(
            """
            const hex = s => Uint8Array.fromHex(s);
            const options = { headerSize: 16, lengthType: "uint32", headerLength: { offset: 4, type: "uint16" } };
            const a = await bytes.splitFrames(hex("ff00000013001200000000000500000001abcf4400000011").subarray(1), options);
            const b = await bytes.splitFrames(await bytes.concat([a.remaining, hex("00100000000000050000000155")]), options);
            const c = await bytes.splitFrames(hex("0a0000000a000000b202000061000900000009000000b202000000"), {
              lengthType: "uint32", endian: "little", headerSize: 12, lengthAdjustment: 4,
            });
            const d = await bytes.splitFrames(hex("aa00000111bb000000"), {
              headerSize: 4, lengthType: "uint24", lengthOffset: 1, lengthIncludesHeader: false,
            });
            return [a.frames[0].header.length, a.frames[0].body.toHex(), a.remaining.toHex(), b.frames[0].body.toHex(),
              b.remaining.length, c.frames.map(x => x.body.toHex()), d.frames.map(x => x.body.toHex())];
            """.trimIndent(),
            """[18,"44","00000011","55",0,["6100","00"],["11",""]]""",
        )
    }

    @Test
    fun checksumAndPbkdf2OperateOnRawBytes() = runTest {
        verify(
            """
            const data = await codec.encodeText("123456789");
            const salt = await codec.encodeText("salt");
            const password = await codec.encodeText("password");
            const empty = new Uint8Array();
            return [
              await checksum.calculate("CRC32", data), await checksum.calculate("Adler32", data),
              await checksum.calculate("CRC32", empty), await checksum.calculate("Adler32", empty),
              (await crypto.pbkdf2("SHA-1", password, { salt, iterations: 2, length: 20 })).toHex(),
              (await crypto.pbkdf2("SHA-256", password, { salt, iterations: 4096, length: 32 })).toHex(),
              (await crypto.pbkdf2("SHA-384", Uint8Array.of(0,128,255), {
                salt: Uint8Array.of(255,0,97), iterations: 3, length: 52,
              })).toHex(),
              (await crypto.pbkdf2("SHA-512", empty, { salt: empty, iterations: 7, length: 24 })).toHex(),
            ];
            """.trimIndent(),
            """
            [3421780262,152961502,0,1,"ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957",
             "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
             "9c9f20522bef286a27d53a5afd8bfcde1447b43a5ceda499fde3a6dc543c9b69a955533672e6babc9a968ff5920aabd5855e9014",
             "2525a297cff2207aeffa6519a19150751fae92a896b0433e"]
            """.trimIndent(),
        )
    }

    @Test
    fun streamingErrorsDistinguishConfigurationDataAndLimits() = runTest {
        verify(
            """
            const data = Uint8Array.of(255,255,255,255);
            const options = { lengthType: "uint32", headerSize: 4 };
            const errors = [];
            for (const call of [
              () => hls.parse("not a playlist"),
              () => hls.parse("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=128"),
              () => hls.parse("#EXTM3U\n#EXTINF:3,\na\n#EXT-X-STREAM-INF:BANDWIDTH=3\nb"),
              () => hls.parse("#EXTM3U", { baseUrl: "file:///tmp/example" }),
              () => bytes.splitFrames(data, { ...options, lengthOffset: 1 }),
              () => bytes.splitFrames(data, options),
              () => bytes.splitFrames(new Uint8Array(4), options),
              () => bytes.splitFrames(Uint8Array.of(4,5), { headerSize: 2, lengthType: "uint8",
                headerLength: { offset: 1, type: "uint8" } }),
              () => checksum.calculate("CRC32C", data),
              () => crypto.pbkdf2("SHA-256", data, { salt: data, length: 33, iterations: 1000001 }),
              () => crypto.pbkdf2("SHA-256", data, { salt: data, length: 0, iterations: 1 }),
            ]) errors.push(await error(call));
            return errors;
            """.trimIndent(),
            """
            ["PARSE","PARSE","PARSE","INVALID_ARGUMENT","INVALID_ARGUMENT","LIMIT_EXCEEDED","PARSE",
             "PARSE","INVALID_ARGUMENT","LIMIT_EXCEEDED","INVALID_ARGUMENT"]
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
                import { binary, bytes, checksum, codec, crypto, defineSource, dom, hls, http, json, protobuf } from "@plugscape/sdk";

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
