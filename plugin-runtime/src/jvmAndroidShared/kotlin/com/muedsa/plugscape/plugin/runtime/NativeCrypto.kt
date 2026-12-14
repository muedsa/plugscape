package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object NativeCrypto {
    private const val AES_BLOCK = 16
    private val randomness = SecureRandom()
    private val sha = setOf("SHA-1", "SHA-256", "SHA-384", "SHA-512")

    suspend fun call(operation: String, args: List<Any?>): Any = try {
        when (operation) {
            "digest" -> digest(args.getOrNull(0)).digest(args.getOrNull(1).nativeBytes("data"))
            "digestBatch" -> {
                val digest = digest(args.getOrNull(0))
                val inputs = args.getOrNull(1).nativeBatch()
                inputs.map { input ->
                    currentCoroutineContext().ensureActive()
                    digest.digest(input.nativeBytes("data"))
                }
            }
            "hmac" -> {
                val hmac = "Hmac" + hashName(args.getOrNull(0), allowMd5 = true).replace("-", "")
                val key = args.getOrNull(1).nativeBytes("key")
                if (key.isEmpty()) nativeArgument("HMAC 密钥不能为空")
                Mac.getInstance(hmac).apply { init(SecretKeySpec(key, hmac)) }
                    .doFinal(args.getOrNull(2).nativeBytes("data"))
            }
            "randomBytes" -> ByteArray(args.getOrNull(0).nativeInt("length", 0..65_536)).also(randomness::nextBytes)
            "generateEcdhKeyPair", "ecdh" -> NativeKeyAgreement.ecdh(operation == "generateEcdhKeyPair", args)
            "hkdf" -> NativeKeyAgreement.hkdf(args)
            "pbkdf2" -> NativeKeyAgreement.pbkdf2(args)
            "encrypt", "decrypt" -> cipher(operation == "encrypt", args)
            "encryptBatch", "decryptBatch" -> {
                val key = args.getOrNull(0).nativeBytes("key")
                val items = args.getOrNull(1).nativeBatch()
                val context = currentCoroutineContext()
                var remaining = NATIVE_BYTES_LIMIT
                // 每项重新初始化 Cipher，不能把上一条消息的 IV、计数器或认证状态带入下一条。
                // map 完成之前不交付任何部分明文，单项失败时沿用原来的错误码。
                items.map { item ->
                    context.ensureActive()
                    val request = item.nativeObject("item")
                    val result = cipher(operation == "encryptBatch", listOf(request["cipher"], key, request["data"]))
                    if (result.size > remaining) nativeLimit("批量加解密结果超过 8 MiB")
                    remaining -= result.size
                    result
                }
            }
            "rsaDecryptPkcs1v15" -> NativeRsa.decryptLegacy(args)
            "rsaEncrypt", "rsaDecrypt", "rsaSign", "rsaVerify" -> NativeRsa.call(operation, args)
            else -> throw NativeCallError("UNIMPLEMENTED", "未知的加解密方法")
        }
    } catch (_: GeneralSecurityException) {
        // 密钥、IV、明文和密文都留在调用内部。插件只收到可处理的错误分类。
        throw NativeCallError("CRYPTO_FAILED", "加解密失败，请检查密钥、参数和数据")
    }

    fun hashName(value: Any?, allowMd5: Boolean): String = value.nativeString("algorithm").also { name ->
        if (name !in sha && !(allowMd5 && name == "MD5")) nativeArgument("不支持的摘要算法")
    }

    private fun digest(value: Any?): MessageDigest = MessageDigest.getInstance(hashName(value, allowMd5 = true))

    private suspend fun cipher(encrypt: Boolean, args: List<Any?>): ByteArray {
        val options = args.getOrNull(0).nativeObject("options")
        val name = options["name"].nativeString("name")
        val key = args.getOrNull(1).nativeBytes("key")
        val data = args.getOrNull(2).nativeBytes("data")
        if (options["padding"] != null && name != "AES-CBC" && name != "AES-ECB") {
            nativeArgument("只有 AES-CBC 和 AES-ECB 支持 padding")
        }
        if (name == "RC4") return rc4(key, data)
        if (name == "ChaCha20-Poly1305") {
            if (key.size != 32) nativeArgument("ChaCha20-Poly1305 密钥应为 32 字节")
            if (options["tagBits"] != null) nativeArgument("ChaCha20-Poly1305 使用固定的 16 字节标签")
            val nonce = fixedBytes(options, "nonce", 12)
            if (!encrypt && data.size < 16) throw BadPaddingException()
            // 与 AES-GCM 一样使用密文拼接认证标签。doFinal 验证通过前不会向插件交付任何明文。
            return createChaCha20Poly1305().apply {
                init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
                options["additionalData"]?.let { updateAAD(it.nativeBytes("additionalData")) }
            }.doFinal(data)
        }
        if (key.size !in setOf(16, 24, 32)) nativeArgument("AES 密钥长度应为 16、24 或 32 字节")

        val secret = SecretKeySpec(key, "AES")
        val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        return when (name) {
            "AES-CBC" -> aesBlocks(encrypt, secret, data, options, IvParameterSpec(fixedBytes(options, "iv", AES_BLOCK)))
            "AES-ECB" -> aesBlocks(encrypt, secret, data, options, null)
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

    /** PKCS#7 由 JCA 处理。其他兼容填充统一使用 NoPadding，避免依赖设备厂商特有的算法名称。 */
    private fun aesBlocks(
        encrypt: Boolean,
        key: SecretKeySpec,
        data: ByteArray,
        options: NativeObject,
        iv: IvParameterSpec?,
    ): ByteArray {
        val padding = options["padding"] ?: "pkcs7"
        val jcaPadding = when (padding) {
            "pkcs7" -> "PKCS5Padding"
            "none", "zero", "ansi-x923", "iso97971" -> "NoPadding"
            else -> nativeArgument("不支持的 AES 填充方式")
        }
        // 部分提供者会把空密文直接解成空明文，绕过必须存在的末块检查。
        if ((!encrypt || padding == "none") && data.size % AES_BLOCK != 0) throw BadPaddingException()
        if (data.isEmpty()) {
            if (padding == "none" || padding == "zero") return data
            if (!encrypt) throw BadPaddingException()
        }
        val mode = if (iv == null) "ECB" else "CBC"
        val cipher = Cipher.getInstance("AES/$mode/$jcaPadding")
        cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, key, iv)
        if (encrypt) {
            val count = AES_BLOCK - data.size % AES_BLOCK
            val padded = when (padding) {
                "zero" -> if (count == AES_BLOCK) data else data.copyOf(data.size + count)
                "ansi-x923" -> data.copyOf(data.size + count).also { it[it.lastIndex] = count.toByte() }
                "iso97971" -> data.copyOf(data.size + count).also { it[data.size] = 0x80.toByte() }
                else -> data
            }
            return cipher.doFinal(padded)
        }
        val clear = cipher.doFinal(data)
        return when (padding) {
            // ZeroPadding 没有长度字段，无法区分明文本身的末尾零与填充零。
            "zero" -> clear.copyOf(clear.indexOfLast { it != 0.toByte() } + 1)
            "ansi-x923" -> {
                val count = clear.last().toInt()
                if (count !in 1..AES_BLOCK) throw BadPaddingException()
                val start = clear.size - count
                if ((start until clear.lastIndex).any { clear[it] != 0.toByte() }) throw BadPaddingException()
                clear.copyOf(start)
            }
            "iso97971" -> {
                // ISO 9797-1 方法 2 的 0x80 必须在最后一个块内，不能越界吃掉前面的明文。
                val start = (clear.lastIndex downTo clear.size - AES_BLOCK).firstOrNull { clear[it] != 0.toByte() }
                if (start == null || clear[start] != 0x80.toByte()) throw BadPaddingException()
                clear.copyOf(start)
            }
            else -> clear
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
