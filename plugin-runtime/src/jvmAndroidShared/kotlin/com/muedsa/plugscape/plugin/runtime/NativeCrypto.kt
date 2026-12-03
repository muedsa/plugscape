package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

internal object NativeCrypto {
    private val randomness = SecureRandom()
    private val sha = setOf("SHA-1", "SHA-256", "SHA-384", "SHA-512")

    suspend fun call(operation: String, args: List<Any?>): Any = try {
        when (operation) {
            "digest" -> digest(args.getOrNull(0), allowMd5 = true).digest(args.getOrNull(1).nativeBytes("data"))
            "digestBatch" -> {
                val digest = digest(args.getOrNull(0), allowMd5 = true)
                val inputs = args.getOrNull(1).nativeList("inputs")
                if (inputs.size > 4096) nativeLimit("摘要批次超过 4096 项")
                inputs.map { input ->
                    currentCoroutineContext().ensureActive()
                    digest.digest(input.nativeBytes("data"))
                }
            }
            "hmac" -> {
                val hmac = "Hmac" + hashName(args.getOrNull(0), allowMd5 = false).replace("-", "")
                val key = args.getOrNull(1).nativeBytes("key")
                if (key.isEmpty()) nativeArgument("HMAC 密钥不能为空")
                Mac.getInstance(hmac).apply { init(SecretKeySpec(key, hmac)) }
                    .doFinal(args.getOrNull(2).nativeBytes("data"))
            }
            "randomBytes" -> ByteArray(args.getOrNull(0).nativeInt("length", 0..65_536)).also(randomness::nextBytes)
            "encrypt", "decrypt" -> cipher(operation == "encrypt", args)
            "rsaEncrypt", "rsaDecrypt" -> rsa(operation == "rsaEncrypt", args)
            else -> throw NativeCallError("UNIMPLEMENTED", "未知的加解密方法")
        }
    } catch (_: GeneralSecurityException) {
        // 密钥、IV、明文和密文都留在调用内部。插件只收到可处理的错误分类。
        throw NativeCallError("CRYPTO_FAILED", "加解密失败，请检查密钥、参数和数据")
    }

    private fun hashName(value: Any?, allowMd5: Boolean): String = value.nativeString("algorithm").also { name ->
        if (name !in sha && !(allowMd5 && name == "MD5")) nativeArgument("不支持的摘要算法")
    }

    private fun digest(value: Any?, allowMd5: Boolean): MessageDigest =
        MessageDigest.getInstance(hashName(value, allowMd5))

    private suspend fun cipher(encrypt: Boolean, args: List<Any?>): ByteArray {
        val options = args.getOrNull(0).nativeObject("options")
        val name = options["name"].nativeString("name")
        val key = args.getOrNull(1).nativeBytes("key")
        val data = args.getOrNull(2).nativeBytes("data")
        if (name == "RC4") return rc4(key, data)
        if (key.size !in setOf(16, 24, 32)) nativeArgument("AES 密钥长度应为 16、24 或 32 字节")

        val secret = SecretKeySpec(key, "AES")
        val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        return when (name) {
            "AES-CBC" -> Cipher.getInstance("AES/CBC/${padding(options)}").apply {
                init(mode, secret, IvParameterSpec(fixedBytes(options, "iv", 16)))
            }.doFinal(data)
            "AES-ECB" -> Cipher.getInstance("AES/ECB/${padding(options)}").apply { init(mode, secret) }.doFinal(data)
            "AES-CTR" -> Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(mode, secret, IvParameterSpec(fixedBytes(options, "counter", 16)))
            }.doFinal(data)
            "AES-GCM" -> {
                val tag = options["tagBits"]?.nativeInt("tagBits", 96..128) ?: 128
                if (tag % 8 != 0) nativeArgument("GCM 标签按整字节指定")
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(mode, secret, GCMParameterSpec(tag, fixedBytes(options, "iv", 12)))
                    options["additionalData"]?.let { updateAAD(it.nativeBytes("additionalData")) }
                }.doFinal(data)
            }
            else -> nativeArgument("不支持的加密算法")
        }
    }

    private fun fixedBytes(options: NativeObject, name: String, size: Int): ByteArray =
        options[name].nativeBytes(name).also { if (it.size != size) nativeArgument("$name 应为 $size 字节") }

    private fun padding(options: NativeObject): String = when (options["padding"]) {
        null, "pkcs7" -> "PKCS5Padding" // JCA 在 AES 的 16 字节块上采用 PKCS#7 的填充规则。
        "none" -> "NoPadding"
        else -> nativeArgument("padding 应为 pkcs7 或 none")
    }

    private fun rsa(encrypt: Boolean, args: List<Any?>): ByteArray {
        val options = args.getOrNull(0).nativeObject("options")
        val hash = hashName(options["hash"], allowMd5 = false)
        val mgf = options["mgf1Hash"]?.let { hashName(it, allowMd5 = false) } ?: hash
        val label = options["label"]?.nativeBytes("label") ?: ByteArray(0)
        val der = rsaKey(args.getOrNull(1), if (encrypt) "PUBLIC KEY" else "PRIVATE KEY")
        val factory = KeyFactory.getInstance("RSA")
        val key = if (encrypt) factory.generatePublic(X509EncodedKeySpec(der))
        else factory.generatePrivate(PKCS8EncodedKeySpec(der))
        return Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
            init(
                if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, key,
                OAEPParameterSpec(hash, "MGF1", MGF1ParameterSpec(mgf), PSource.PSpecified(label)),
            )
        }.doFinal(args.getOrNull(2).nativeBytes("data"))
    }

    private fun rsaKey(input: Any?, label: String): ByteArray {
        if (input is ByteArray) return input
        val text = input.nativeString("key").trim()
        val start = "-----BEGIN $label-----"
        val end = "-----END $label-----"
        if (!text.startsWith(start) || !text.endsWith(end)) nativeArgument("需要 $label 格式的 PEM")
        return try {
            Base64.decode(text.removePrefix(start).removeSuffix(end).filterNot(Char::isWhitespace))
        } catch (_: IllegalArgumentException) {
            nativeArgument("PEM 字节编码无效")
        }
    }

    /** NO视频等旧协议使用 RC4。每次从独立密钥流开始，在大输入上定期检查取消。 */
    private suspend fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        if (key.size !in 1..256) nativeArgument("RC4 密钥长度应为 1 到 256 字节")
        val state = IntArray(256) { it }
        fun swap(left: Int, right: Int) {
            val value = state[left]
            state[left] = state[right]
            state[right] = value
        }
        var j = 0
        for (i in state.indices) {
            j = (j + state[i] + key[i % key.size].toInt()) and 255
            swap(i, j)
        }
        j = 0
        var i = 0
        val context = currentCoroutineContext()
        return ByteArray(data.size) { offset ->
            if (offset and 8191 == 0) context.ensureActive()
            i = (i + 1) and 255
            j = (j + state[i]) and 255
            swap(i, j)
            (data[offset].toInt() xor state[(state[i] + state[j]) and 255]).toByte()
        }
    }
}
