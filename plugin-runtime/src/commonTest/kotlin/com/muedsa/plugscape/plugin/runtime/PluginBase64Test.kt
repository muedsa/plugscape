package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginBase64Test {
    @Test
    fun customBase64RunsThroughEmbeddedSdk() = runTest {
        // 用反向表验证索引 62、63 和不足一组的尾字节。这里也会加载生产构建实际嵌入的 SDK。
        val session = PluginSession(
            pluginId = "base64-test",
            entrySource = """
                import { Base64, codec, defineSource } from "@plugscape/sdk";

                const reverse = Base64.STANDARD_ALPHABET.split("").reverse().join("");
                const custom = new Base64(reverse, { ignoreWhitespace: true });
                const url = new Base64(Base64.URL_SAFE_ALPHABET, { padding: false });

                export default defineSource({
                  async search() {
                    const view = Uint8Array.of(7, 251, 255, 8).subarray(1, 3);
                    const results = [
                      await codec.encodeBase64(view),
                      await new Base64().encode(view),
                      await custom.encode(view),
                      (await custom.decode("BA\nD=")).toHex(),
                      await url.encode(view),
                      (await url.decode("-_8")).toHex(),
                      (await codec.decodeBase64("BAD", reverse)).toHex(),
                      await codec.decodeText(await custom.decode(await custom.encode(await codec.encodeText("弹幕")))),
                    ];
                    for (const run of [
                      () => codec.encodeBase64(view, reverse.slice(1)),
                      () => custom.decode("BAA!"),
                      () => url.decode("-_8="),
                      () => codec.decodeBase64("Zh=="),
                    ]) {
                      try { await run(); } catch (error) { results.push(error.code); }
                    }
                    return results;
                  },
                });
            """.trimIndent(),
        )
        try {
            session.initialize()
            val actual = Json.decodeFromString<List<String>>(session.call("search", "[]"))
            assertEquals(
                listOf(
                    "+/8=", "+/8=", "BAD=", "fbff", "-_8", "fbff", "fbff", "弹幕",
                    "INVALID_ARGUMENT", "PARSE", "PARSE", "PARSE",
                ),
                actual,
            )
        } finally {
            session.close()
        }
    }
}
