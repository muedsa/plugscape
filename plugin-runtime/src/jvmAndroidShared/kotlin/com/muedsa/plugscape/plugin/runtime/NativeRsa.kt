package com.muedsa.plugscape.plugin.runtime

import java.security.Key
import java.security.KeyFactory
import java.security.InvalidKeyException
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.SignatureException
import java.security.interfaces.RSAKey
import java.security.spec.InvalidKeySpecException
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.PSSParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import kotlin.io.encoding.Base64

/** 密钥容器与运算填充互相独立。所有 RSA 运算交给平台提供者，失败时不切换填充或摘要。 */
internal object NativeRsa {
    // DER AlgorithmIdentifier，包含 rsaEncryption (1.2.840.113549.1.1.1) 和 NULL 参数。
    private val rsaEncryption = "300d06092a864886f70d0101010500".hexToByteArray()

    fun call(operation: String, args: List<Any?>): Any {
        val options = args.getOrNull(0).nativeObject("options")
        val key = args.getOrNull(1)
        val data = args.getOrNull(2).nativeBytes("data")
        return when (operation) {
            "rsaEncrypt", "rsaDecrypt" -> cipher(operation == "rsaEncrypt", options, key, data)
            "rsaSign" -> signature(options, key, data, null)
            "rsaVerify" -> signature(options, key, data, args.getOrNull(3).nativeBytes("signature"))
            else -> nativeArgument("不支持的 RSA 操作")
        }
    }

    /**
     * 独立的旧协议入口，只解一个完整密文块，不自动拆分或尝试其他填充。
     * 交由提供者执行私钥运算与填充检查。密文长度或解密失败均由 NativeCrypto 统一分类。
     */
    fun decryptLegacy(args: List<Any?>): ByteArray {
        val key = readKey(args.getOrNull(0), public = false)
        val data = args.getOrNull(1).nativeBytes("data")
        val rsa = key as? RSAKey ?: throw InvalidKeyException()
        if (data.size != (rsa.modulus.bitLength() + 7) / 8) throw IllegalBlockSizeException()
        return Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.DECRYPT_MODE, key)
        }.doFinal(data)
    }

    private fun cipher(encrypt: Boolean, options: NativeObject, input: Any?, data: ByteArray): ByteArray {
        if (options["saltLength"] != null) nativeArgument("RSA 加解密不接受签名盐长度")
        return when (options["padding"]) {
            "pkcs1-v1_5" -> {
                // rsaDecrypt 仍然只接受 OAEP，旧协议必须显式使用独立入口。
                if (!encrypt) nativeArgument("rsaDecrypt 仅支持 OAEP")
                if (options["hash"] != null || options["mgf1Hash"] != null || options["label"] != null) {
                    nativeArgument("PKCS#1 v1.5 加密不接受 OAEP 参数")
                }
                Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
                    init(Cipher.ENCRYPT_MODE, readKey(input, public = true))
                }.doFinal(data)
            }
            null, "oaep" -> {
                val hash = NativeCrypto.hashName(options["hash"], allowMd5 = false)
                val mgf = options["mgf1Hash"]?.let { NativeCrypto.hashName(it, allowMd5 = false) } ?: hash
                val label = options["label"]?.nativeBytes("label") ?: ByteArray(0)
                Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
                    init(
                        if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, readKey(input, public = encrypt),
                        OAEPParameterSpec(hash, "MGF1", MGF1ParameterSpec(mgf), PSource.PSpecified(label)),
                    )
                }.doFinal(data)
            }
            else -> nativeArgument("不支持的 RSA 加密填充方式")
        }
    }

    /** 传入待验证签名时只能使用公钥。签名不匹配返回 false，密钥和参数错误仍交给上层处理。 */
    private fun signature(options: NativeObject, input: Any?, data: ByteArray, expected: ByteArray?): Any {
        if (options["mgf1Hash"] != null || options["label"] != null) nativeArgument("RSA 签名不接受 OAEP 参数")
        val hash = NativeCrypto.hashName(options["hash"], allowMd5 = false)
        val algorithm = hash.replace("-", "") + "withRSA"
        val key = readKey(input, public = expected != null)
        val bits = (key as RSAKey).modulus.bitLength()
        val signer = when (options["padding"]) {
            "pkcs1-v1_5" -> {
                if (options["saltLength"] != null) nativeArgument("只有 PSS 支持 saltLength")
                Signature.getInstance(algorithm)
            }
            "pss" -> {
                val digestBytes = MessageDigest.getInstance(hash).digestLength
                // RFC 8017 要求 emBits = modBits - 1，除摘要外还需分隔符和尾字节。
                val maxSalt = (bits - 1 + 7) / 8 - digestBytes - 2
                val salt = (options["saltLength"] ?: digestBytes).nativeInt("saltLength", 0..maxSalt)
                // Conscrypt 按摘要注册 SHA256withRSA/PSS 等名称，优先使用与密钥提供者匹配的实现。
                // 标准 JDK 则使用通用 RSASSA-PSS 名称，两条路径都明确指定相同的签名参数。
                val pss = try {
                    Signature.getInstance("$algorithm/PSS")
                } catch (_: NoSuchAlgorithmException) {
                    Signature.getInstance("RSASSA-PSS")
                }
                pss.apply { setParameter(PSSParameterSpec(hash, "MGF1", MGF1ParameterSpec(hash), salt, 1)) }
            }
            else -> nativeArgument("不支持的 RSA 签名填充方式")
        }
        if (expected == null) {
            signer.initSign(key as PrivateKey)
            signer.update(data)
            return signer.sign()
        }
        signer.initVerify(key as PublicKey)
        if (expected.size != (bits + 7) / 8) return false
        signer.update(data)
        return try {
            signer.verify(expected)
        } catch (_: SignatureException) {
            // 各平台对签名编码损坏的行为不同，统一成与消息被修改相同的验签结果。
            false
        }
    }

    private fun readKey(input: Any?, public: Boolean): Key {
        val factory = KeyFactory.getInstance("RSA")
        fun decode(der: ByteArray): Key = if (public) factory.generatePublic(X509EncodedKeySpec(der))
        else factory.generatePrivate(PKCS8EncodedKeySpec(der))

        if (input is ByteArray) {
            // 裸 DER 不带 PEM 标签。只在容器解析失败时尝试 PKCS#1，不重试实际密码运算。
            return try {
                decode(input)
            } catch (_: InvalidKeySpecException) {
                decode(wrapPkcs1(input, public))
            }
        }
        val text = input.nativeString("key").trim()
        val label = if (public) "PUBLIC KEY" else "PRIVATE KEY"
        val pkcs1 = text.startsWith("-----BEGIN RSA $label-----")
        val type = if (pkcs1) "RSA $label" else label
        val start = "-----BEGIN $type-----"
        val end = "-----END $type-----"
        if (!text.startsWith(start) || !text.endsWith(end)) nativeArgument("需要 $label 或 RSA $label 格式的 PEM")
        val der = try {
            Base64.decode(text.removePrefix(start).removeSuffix(end).filterNot(Char::isWhitespace))
        } catch (_: IllegalArgumentException) {
            nativeArgument("PEM 字节编码无效")
        }
        return decode(if (pkcs1) wrapPkcs1(der, public) else der)
    }

    /** 只补充 SPKI / PKCS#8 外层，内部 RSA 参数仍由 KeyFactory 解析和校验。 */
    private fun wrapPkcs1(key: ByteArray, public: Boolean): ByteArray {
        return if (public) {
            // SPKI 的 BIT STRING 先写未使用位数 0。
            der(0x30, rsaEncryption + der(0x03, byteArrayOf(0) + key))
        } else {
            // PKCS#8 的版本为 0，私钥存入 OCTET STRING。
            der(0x30, byteArrayOf(2, 1, 0) + rsaEncryption + der(0x04, key))
        }
    }

    /** DER 长度小于 128 时用单字节，否则按大端写入最少的长度字节。 */
    private fun der(tag: Int, content: ByteArray): ByteArray {
        val size = content.size
        val count = if (size < 128) 0 else (Int.SIZE_BITS - size.countLeadingZeroBits() + 7) / 8
        val header = ByteArray(2 + count)
        header[0] = tag.toByte()
        header[1] = (if (count == 0) size else 0x80 or count).toByte()
        repeat(count) { header[1 + count - it] = (size ushr (it * 8)).toByte() }
        return header + content
    }
}
