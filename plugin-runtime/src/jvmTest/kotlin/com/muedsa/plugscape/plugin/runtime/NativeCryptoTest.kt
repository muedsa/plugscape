package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.test.runTest
import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import javax.crypto.Cipher
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeCryptoTest {
    private val data = byteArrayOf(1, 2, 3)

    @Test
    fun `PKCS1 密钥既可用于 OAEP 又可用于旧协议加密和签名`() = runTest {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicDer = extractPkcs1(keys.public.encoded, public = true)
        val privateDer = extractPkcs1(keys.private.encoded, public = false)
        val publicPem = "-----BEGIN RSA PUBLIC KEY-----\r\n${Base64.encode(publicDer)}\r\n-----END RSA PUBLIC KEY-----"
        val privatePem = "-----BEGIN RSA PRIVATE KEY-----\n${Base64.encode(privateDer)}\n-----END RSA PRIVATE KEY-----"
        val oaep = mapOf("padding" to "oaep", "hash" to "SHA-256", "mgf1Hash" to "SHA-1", "label" to data)
        val legacy = mapOf("padding" to "pkcs1-v1_5")
        for ((pub, priv) in listOf(publicDer to privateDer, publicPem to privatePem, keys.public.encoded to keys.private.encoded)) {
            val sealed = call("rsaEncrypt", oaep, pub, data)
            assertContentEquals(data, call("rsaDecrypt", oaep, priv, sealed))
            expectFailure("CRYPTO_FAILED", "rsaDecrypt", oaep - "label", priv, sealed)

            // 分别通过测试端的 JCA 与宿主的独立兼容入口解开同一密文，覆盖所有密钥容器。
            val encrypted = call("rsaEncrypt", legacy, pub, data)
            val server = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.DECRYPT_MODE, keys.private) }
            assertContentEquals(data, server.doFinal(encrypted))
            assertContentEquals(data, call("rsaDecryptPkcs1v15", priv, encrypted))
            val options = legacy + ("hash" to "SHA-256")
            val signature = call("rsaSign", options, priv, data)
            val reference = Signature.getInstance("SHA256withRSA").apply { initSign(keys.private); update(data) }
            assertContentEquals(reference.sign(), signature)
            assertEquals(true, NativeCrypto.call("rsaVerify", listOf(options, pub, data, signature)))
        }
        expectFailure("CRYPTO_FAILED", "rsaEncrypt", legacy, publicDer, ByteArray(246))
        expectFailure("INVALID_ARGUMENT", "rsaEncrypt", legacy, privatePem, data)
        expectFailure("INVALID_ARGUMENT", "rsaDecrypt", oaep, publicPem, data)
        expectFailure("CRYPTO_FAILED", "rsaEncrypt", legacy, privateDer, data)
        expectFailure("CRYPTO_FAILED", "rsaDecrypt", oaep, publicDer, data)
        expectFailure("CRYPTO_FAILED", "rsaEncrypt", legacy, publicDer.copyOf(10), data)
        expectFailure("INVALID_ARGUMENT", "rsaDecrypt", legacy, privateDer, data)
        expectFailure("INVALID_ARGUMENT", "rsaDecryptPkcs1v15", publicPem, ByteArray(256))
        for (size in listOf(0, 255, 257, 512)) {
            expectFailure("CRYPTO_FAILED", "rsaDecryptPkcs1v15", privateDer, ByteArray(size))
        }
    }

    @Test
    fun `PSS 以摘要字节数为默认盐长 显式零与不匹配签名可区分`() = runTest {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val options = mapOf("padding" to "pss", "hash" to "SHA-256")
        val pub = keys.public.encoded
        val priv = keys.private.encoded
        for (salt in listOf(null, 0, 20, 222)) {
            val config = if (salt == null) options else options + ("saltLength" to salt)
            val signature = call("rsaSign", config, priv, data)
            val verifier = Signature.getInstance("RSASSA-PSS").apply {
                setParameter(PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, salt ?: 32, 1))
                initVerify(keys.public)
                update(data)
            }
            assertEquals(true, verifier.verify(signature))
            assertEquals(true, NativeCrypto.call("rsaVerify", listOf(config, pub, data, signature)))
            assertEquals(false, NativeCrypto.call("rsaVerify", listOf(config, pub, data, signature.copyOf(12))))
            if (salt != null) assertEquals(false, NativeCrypto.call("rsaVerify", listOf(options, pub, data, signature)))
        }
        for (salt in listOf(-1, 0.5, 223)) {
            expectFailure("INVALID_ARGUMENT", "rsaSign", options + ("saltLength" to salt), priv, data)
        }
    }

    @Test
    fun `块填充对齐及末尾零规则稳定 严格拒绝越界标记和无效长度`() = runTest {
        val key = ByteArray(16)
        val raw = mapOf("name" to "AES-ECB", "padding" to "none")
        for (padding in listOf("zero", "ansi-x923", "iso97971", "pkcs7")) {
            val options = raw + ("padding" to padding)
            for (size in listOf(0, 1, 15, 16, 17, 32)) {
                val clear = ByteArray(size) { if (it == size - 1) 0 else 1 }
                val encrypted = call("encrypt", options, key, clear)
                val padded = if (padding == "zero") (size + 15) / 16 * 16 else size + 16 - size % 16
                assertEquals(padded, encrypted.size)
                val expected = if (padding == "zero" && size > 0) clear.copyOf(size - 1) else clear
                assertContentEquals(expected, call("decrypt", options, key, encrypted))
            }
            expectFailure("CRYPTO_FAILED", "decrypt", options, key, data)
            if (padding != "zero") expectFailure("CRYPTO_FAILED", "decrypt", options, key, ByteArray(0))
        }
        val badBlocks = listOf(
            "ansi-x923" to ByteArray(16),
            "ansi-x923" to ByteArray(16).apply { this[15] = 17 },
            "ansi-x923" to ByteArray(16).apply { this[14] = 1; this[15] = 2 },
            "iso97971" to ByteArray(16).apply { this[15] = 1 },
            "iso97971" to ByteArray(32).apply { this[15] = 0x80.toByte() },
        )
        for ((padding, plain) in badBlocks) {
            val malformed = call("encrypt", raw, key, plain)
            expectFailure("CRYPTO_FAILED", "decrypt", raw + ("padding" to padding), key, malformed)
        }
        expectFailure("INVALID_ARGUMENT", "encrypt", raw + ("padding" to "unknown"), key, data)
        expectFailure("INVALID_ARGUMENT", "encrypt", mapOf("name" to "AES-CTR", "counter" to key, "padding" to "zero"), key, data)
        expectFailure("INVALID_ARGUMENT", "hmac", "MD5", ByteArray(0), data)
    }

    @Test
    fun `P256 保留前导零 拒绝无效标量和曲线外公钥`() = runTest {
        // P-256 的 379G 横坐标以零开头，标量 1 与此点协商的结果应当正好是这个横坐标。
        val one = ByteArray(32).apply { this[31] = 1 }
        val x = "005543894af3d00ed7d740abdbd75c96b06877b787db5f70eea78b90a8d7c00a"
        val peer = ("04" + x + "bb4c85a3d8ea29efaafa24406912dd84d5b14dc32bf656ef6c6bd58a5d943f92").hexToByteArray()
        assertEquals(x, call("ecdh", "P-256", one, peer).toHexString())
        val order = "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551".hexToByteArray()
        for (bad in listOf(ByteArray(32), one.copyOf(31), order)) {
            expectFailure("INVALID_ARGUMENT", "ecdh", "P-256", bad, peer)
        }
        for (bad in listOf(peer.copyOf(33), peer.copyOf().apply { this[0] = 3 }, ByteArray(65) { -1 }.apply { this[0] = 4 })) {
            expectFailure("INVALID_ARGUMENT", "ecdh", "P-256", one, bad)
        }
        expectFailure("INVALID_ARGUMENT", "generateEcdhKeyPair", "P-384")
    }

    @Test
    fun `HKDF 可派生到最后一块并拒绝序号回绕`() = runTest {
        suspend fun derive(length: Int, salt: ByteArray? = null) =
            call("hkdf", "SHA-256", data, mapOf("length" to length, "salt" to salt))
        assertEquals(0, derive(0).size)
        val full = derive(8160)
        assertEquals(8160, full.size)
        assertContentEquals(full.copyOf(64), derive(64, ByteArray(0)))
        assertContentEquals(full.copyOf(65), derive(65, ByteArray(32)))
        expectFailure("INVALID_ARGUMENT", "hkdf", "SHA-256", data, mapOf("length" to 8161))
        expectFailure("INVALID_ARGUMENT", "hkdf", "SHA-1", data, mapOf("length" to 32))
        expectFailure("INVALID_ARGUMENT", "hkdf", "SHA-256", data, mapOf("length" to 1, "info" to ByteArray(1025)))
    }

    @Test
    fun `ChaCha20 Poly1305 校验空消息的标签与附加认证数据`() = runTest {
        val key = ByteArray(32)
        val config = mapOf("name" to "ChaCha20-Poly1305", "nonce" to ByteArray(12), "additionalData" to data)
        val sealed = call("encrypt", config, key, ByteArray(0))
        assertEquals(16, sealed.size)
        assertEquals(0, call("decrypt", config, key, sealed).size)
        expectFailure("CRYPTO_FAILED", "decrypt", config - "additionalData", key, sealed)
        expectFailure("CRYPTO_FAILED", "decrypt", config, key, sealed.copyOf(15))
        expectFailure("INVALID_ARGUMENT", "encrypt", config + ("nonce" to ByteArray(24)), key, data)
        expectFailure("INVALID_ARGUMENT", "encrypt", config + ("tagBits" to 96), key, data)
        expectFailure("INVALID_ARGUMENT", "encrypt", config + ("padding" to "none"), key, data)
    }

    private suspend fun call(method: String, vararg args: Any): ByteArray =
        NativeCrypto.call(method, args.toList()) as ByteArray

    private suspend fun expectFailure(code: String, method: String, vararg args: Any) {
        val error = assertFailsWith<NativeCallError> { NativeCrypto.call(method, args.toList()) }
        assertEquals(code, error.code)
    }

    /** 从 JDK 临时生成的 SPKI / PKCS#8 中取出内部密钥，避免在仓库中保存测试私钥或写死长度偏移。 */
    private fun extractPkcs1(encoded: ByteArray, public: Boolean): ByteArray {
        val input = ByteArrayInputStream(encoded)
        fun length(tag: Int): Int {
            assertEquals(tag, input.read())
            val first = input.read()
            if (first < 128) return first
            var size = 0
            repeat(first and 127) { size = size * 256 + input.read() }
            return size
        }
        assertEquals(length(0x30), input.available())
        if (!public) input.skip(length(0x02).toLong()) // 私钥版本
        input.skip(length(0x30).toLong()) // AlgorithmIdentifier
        assertEquals(length(if (public) 0x03 else 0x04), input.available())
        if (public) assertEquals(0, input.read()) // BIT STRING 未使用位数
        return input.readBytes()
    }
}
