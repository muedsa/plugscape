package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/** 通过实际嵌入的 SDK 调用，覆盖字节视图、嵌套结果、整数精度和插件可见的错误码。 */
class PluginProtocolTest {
    @Test
    fun keyAgreementAndAuthenticatedEncryption() = runTest {
        val result = invoke(
            """
            const a = await crypto.generateEcdhKeyPair("P-256");
            const b = await crypto.generateEcdhKeyPair("P-256");
            const ab = await crypto.ecdh("P-256", a.privateKey, b.publicKey);
            const ba = await crypto.ecdh("P-256", b.privateKey, a.publicKey);
            const result = [
              String(a.privateKey.length), String(a.publicKey.length), String(a.publicKey[0]),
              String(ab.length), String(ab.toHex() === ba.toHex()),
            ];

            // RFC 5869 A.1 的输出超过单次摘要长度，能发现 Expand 没有拼接上一块的实现。
            const hex = text => Uint8Array.fromHex(text);
            const derived = await crypto.hkdf("SHA-256", new Uint8Array(22).fill(11), {
              salt: hex("000102030405060708090a0b0c"), info: hex("f0f1f2f3f4f5f6f7f8f9"), length: 42,
            });
            result.push(derived.toHex());

            // RFC 8439 2.8.2 的密文和认证标签，避免只做两端都可能出错的往返测试。
            const key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f");
            const options = {
              name: "ChaCha20-Poly1305", nonce: hex("070000004041424344454647"),
              additionalData: hex("50515253c0c1c2c3c4c5c6c7"),
            };
            const text = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";
            const sealed = await crypto.encrypt(options, key, await codec.encodeText(text));
            result.push(sealed.toHex(), String(await codec.decodeText(await crypto.decrypt(options, key, sealed)) === text));
            sealed[sealed.length - 1] ^= 1;
            for (const call of [
              () => crypto.decrypt(options, key, sealed),
              () => crypto.ecdh("P-256", new Uint8Array(32), a.publicKey),
              () => crypto.ecdh("P-256", a.privateKey, new Uint8Array(65).fill(4)),
              () => crypto.hkdf("SHA-256", ab, { length: 8161 }),
              () => crypto.encrypt(options, key.subarray(1), sealed),
            ]) {
              try { await call(); } catch (e) { result.push(e.code); }
            }
            return result;
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                "32", "65", "4", "32", "true",
                "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
                "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6" +
                    "3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36" +
                    "92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
                    "3ff4def08e4b7a9de576d26586cec64b61161ae10b594f09e26a7e902ecbd0600691",
                "true", "CRYPTO_FAILED", "INVALID_ARGUMENT", "INVALID_ARGUMENT", "INVALID_ARGUMENT", "INVALID_ARGUMENT",
            ),
            result,
        )
    }

    @Test
    fun rawWireAndByteOperations() = runTest {
        val result = invoke(
            """
            const data = Uint8Array.of(9, 1, 2, 3, 4, 5, 6, 9).subarray(1, 7);
            const mixed = await bytes.permuteBlocks(data, [2, 0, 1]);
            const joined = await bytes.concat([data.subarray(0, 2), mixed.subarray(3)]);
            const masked = await bytes.xor(joined, Uint8Array.of(255, 1));
            const encoded = await protobuf.encodeRaw([
              { field: 1, type: "varint", value: 150 },
              { field: 3, type: "bytes", value: joined },
              { field: 1, type: "varint", value: "18446744073709551615" },
              { field: 2, type: "fixed32", value: 4294967295 },
              { field: 4, type: "fixed64", value: "9007199254740992" },
            ]);
            const fields = await protobuf.decodeRaw(encoded);
            const result = [data.toHex(), mixed.toHex(), joined.toHex(), masked.toHex(), encoded.toHex()];
            for (const item of fields) {
              const value = item.type === "bytes" ? item.value.toHex() : item.value;
              result.push([item.field, item.type, typeof item.value, value].join("/"));
            }
            result.push((await protobuf.encodeRaw(fields)).toHex());
            for (const call of [
              () => protobuf.decodeRaw(Uint8Array.of(10, 2, 0)),
              () => protobuf.encodeRaw([{ field: 1, type: "varint", value: 9007199254740992 }]),
              () => bytes.permuteBlocks(data, [1, 1]),
              () => bytes.xor(data, new Uint8Array()),
            ]) {
              try { await call(); } catch (e) { result.push(e.code); }
            }
            return result;
            """.trimIndent(),
        )
        val wire = "0896011a05010206040508ffffffffffffffffff0115ffffffff210000000000002000"
        assertEquals(
            listOf(
                "010203040506", "030102060405", "0102060405", "fe03f905fa", wire,
                "1/varint/number/150", "3/bytes/object/0102060405", "1/varint/string/18446744073709551615",
                "2/fixed32/number/4294967295", "4/fixed64/string/9007199254740992", wire,
                "PARSE", "INVALID_ARGUMENT", "INVALID_ARGUMENT", "INVALID_ARGUMENT",
            ),
            result,
        )
    }

    private suspend fun invoke(script: String): List<String> {
        val session = PluginSession(
            pluginId = "protocol-test",
            entrySource = """
                import { bytes, codec, crypto, defineSource, protobuf } from "@plugscape/sdk";

                export default defineSource({
                  async search() {
                    $script
                  },
                });
            """.trimIndent(),
        )
        try {
            session.initialize()
            return Json.decodeFromString<List<String>>(session.call("search", "[]"))
        } finally {
            session.close()
        }
    }
}
