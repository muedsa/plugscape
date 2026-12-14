package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginCryptoTest {
    @Test
    fun hmacAndAesPaddingMatchKnownBytesThroughSdk() = runTest {
        // 通过打包后的 SDK 跨过 JS 桥。固定密文用 OpenSSL 对手工补齐的 abc 加密得到，
        // 避免加、解密两边实现相同的错误时，仅靠往返测试无法发现协议不兼容。
        val session = PluginSession(
            pluginId = "crypto-test",
            entrySource = """
                import { codec, crypto, defineSource } from "@plugscape/sdk";

                export default defineSource({
                  async search() {
                    const hmac = await crypto.hmac("MD5", new Uint8Array(16).fill(11), await codec.encodeText("Hi There"));
                    const key = new Uint8Array(16);
                    const iv = new Uint8Array(16).fill(1);
                    const data = await codec.encodeText("abc");
                    const results = [hmac.toHex()];
                    for (const padding of ["zero", "ansi-x923", "iso97971", "pkcs7"]) {
                      for (const options of [{ name: "AES-CBC", padding, iv }, { name: "AES-ECB", padding }]) {
                        const cipher = await crypto.encrypt(options, key, data);
                        results.push(cipher.toHex(), (await crypto.decrypt(options, key, cipher)).toHex());
                      }
                    }
                    return results;
                  },
                });
            """.trimIndent(),
        )
        try {
            session.initialize()
            val result = Json.decodeFromString<List<String>>(session.call("search", "[]"))
            assertEquals(
                listOf(
                    "9294727a3638bb1c13f48ef8158bfc9d", // RFC 2202 第一个 HMAC-MD5 测试向量
                    "fc13c208da14901ce7cc6bfd31b3c8b3", "616263", "d29999ea2b049ae79cb86ba27b1a5f55", "616263",
                    "83ca89f9b1742a5b74dbb0b6b87ea829", "616263", "14b31882005d20abb353c4d8a2a6b825", "616263",
                    "f46b81cd50f81d7d7bdadd05c2b0254e", "616263", "104bb3fe3a0545ba626af684d5f97c14", "616263",
                    "1de29a0fd42b9e73e72736c44fb71d72", "616263", "976a995f94cf4c1e24b6e2fb067e7a69", "616263",
                ),
                result,
            )
        } finally {
            session.close()
        }
    }
}
