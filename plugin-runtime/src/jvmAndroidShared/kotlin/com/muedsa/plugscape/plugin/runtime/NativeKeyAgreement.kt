package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 仅处理插件显式传入的临时密钥，不读取设备密钥库。跨调用只保留公开的曲线参数。 */
internal object NativeKeyAgreement {
    private val curve = ECGenParameterSpec("secp256r1")
    private val parameters: ECParameterSpec by lazy {
        try {
            AlgorithmParameters.getInstance("EC").apply { init(curve) }.getParameterSpec(ECParameterSpec::class.java)
        } catch (_: GeneralSecurityException) {
            // 部分旧 Android 能生成 EC 密钥，但不提供独立的 EC AlgorithmParameters。
            (generatePair().public as ECPublicKey).params
        }
    }

    private fun generatePair() = KeyPairGenerator.getInstance("EC").apply { initialize(curve) }.generateKeyPair()

    fun ecdh(generate: Boolean, args: List<Any?>): Any {
        if (args.getOrNull(0) != "P-256") nativeArgument("仅支持 P-256 曲线")
        if (generate) {
            val pair = generatePair()
            val point = (pair.public as ECPublicKey).w
            val public = byteArrayOf(4) + point.affineX.fixed32() + point.affineY.fixed32()
            return mapOf("privateKey" to (pair.private as ECPrivateKey).s.fixed32(), "publicKey" to public)
        }

        val secret = args.getOrNull(1).nativeBytes("privateKey")
        val peer = args.getOrNull(2).nativeBytes("peerPublicKey")
        if (secret.size != 32) nativeArgument("P-256 私钥应为 32 字节")
        if (peer.size != 65 || peer[0] != 4.toByte()) nativeArgument("需要 65 字节的 SEC1 未压缩公钥")
        val spec = parameters
        val scalar = BigInteger(1, secret)
        if (scalar.signum() == 0 || scalar >= spec.order) nativeArgument("P-256 私钥标量无效")
        val x = BigInteger(1, peer.copyOfRange(1, 33))
        val y = BigInteger(1, peer.copyOfRange(33, 65))
        val p = (spec.curve.field as ECFieldFp).p
        // 平台提供者对非法点的检查不完全相同。P-256 余因子为 1，先拒绝域外坐标和曲线外的点。
        if (x >= p || y >= p || (y * y).mod(p) != (x * x * x + spec.curve.a * x + spec.curve.b).mod(p)) {
            nativeArgument("P-256 公钥点无效")
        }
        val factory = KeyFactory.getInstance("EC")
        val shared = KeyAgreement.getInstance("ECDH").apply {
            init(factory.generatePrivate(ECPrivateKeySpec(scalar, spec)))
            doPhase(factory.generatePublic(ECPublicKeySpec(ECPoint(x, y), spec)), true)
        }.generateSecret()
        // 协议要求保留 X 坐标的前导零，避免部分提供者返回短数组导致双方派生出不同的密钥。
        if (shared.size == 32) return shared
        if (shared.size !in 1..31) throw GeneralSecurityException()
        return shared.copyInto(ByteArray(32), 32 - shared.size).also { shared.fill(0) }
    }

    /** BigInteger 可能带符号前缀或省掉前导零，协议固定使用 32 字节无符号大端格式。 */
    private fun BigInteger.fixed32(): ByteArray {
        val bytes = toByteArray()
        val count = minOf(bytes.size, 32)
        return bytes.copyInto(ByteArray(32), 32 - count, bytes.size - count)
    }

    /**
     * RFC 8018 的口令是任意字节。PBEKeySpec 要求先转为字符，旧 Android 提供者对编码和
     * SHA-2 的支持也不一致，因此直接复用平台 HMAC，逐块计算 U1 xor ... xor Uc。
     */
    suspend fun pbkdf2(args: List<Any?>): ByteArray {
        val algorithm = "Hmac" + NativeCrypto.hashName(args.getOrNull(0), allowMd5 = false).replace("-", "")
        val password = args.getOrNull(1).nativeBytes("password")
        val options = args.getOrNull(2).nativeObject("options")
        val salt = options["salt"].nativeBytes("salt")
        if (salt.size > 65_536) nativeLimit("PBKDF2 盐超过 65536 字节")
        val iterations = options["iterations"].nativeInt("iterations", 1..Int.MAX_VALUE)
        val length = options["length"].nativeInt("length", 1..1024)
        val context = currentCoroutineContext()
        context.ensureActive()
        // 初始化前读取 macLength 可能提前选定提供者。先让 Android 根据软件密钥选择实现。
        val mac = Mac.getInstance(algorithm)
        // SecretKeySpec 拒绝零长度密钥。HMAC 将短密钥右补零，空口令与单个零字节等效。
        mac.init(SecretKeySpec(password.takeIf { it.isNotEmpty() } ?: byteArrayOf(0), algorithm))
        val size = mac.macLength
        val blocks = (length + size - 1) / size
        // 长度和迭代数都合法时，乘积仍可能极大。使用 Long 在进入迭代前判断总工作量。
        if (blocks.toLong() * iterations > 2_000_000L) nativeLimit("PBKDF2 的 HMAC 总次数超过 2000000")
        val result = ByteArray(length)
        val u = ByteArray(size)
        var complete = false
        try {
            for (block in 1..blocks) {
                context.ensureActive()
                val offset = (block - 1) * size
                val count = minOf(size, length - offset)
                mac.update(salt)
                // PBKDF2 的块编号从 1 开始，按无符号 32 位大端写入。
                for (shift in 24 downTo 0 step 8) mac.update((block ushr shift).toByte())
                mac.doFinal(u, 0)
                u.copyInto(result, offset, 0, count)
                for (round in 1 until iterations) {
                    if (round and 255 == 0) context.ensureActive()
                    mac.update(u)
                    mac.doFinal(u, 0)
                    for (i in 0 until count) {
                        result[offset + i] = (result[offset + i].toInt() xor u[i].toInt()).toByte()
                    }
                }
            }
            complete = true
            return result
        } finally {
            u.fill(0)
            if (!complete) result.fill(0)
        }
    }

    suspend fun hkdf(args: List<Any?>): ByteArray {
        if (args.getOrNull(0) != "SHA-256") nativeArgument("HKDF 仅支持 SHA-256")
        val ikm = args.getOrNull(1).nativeBytes("ikm")
        val options = args.getOrNull(2).nativeObject("options")
        val length = options["length"].nativeInt("length", 0..255 * 32)
        val salt = options["salt"]?.nativeBytes("salt")
        val info = options["info"]?.nativeBytes("info") ?: ByteArray(0)
        if (info.size > 1024) nativeArgument("HKDF info 不能超过 1024 字节")

        // RFC 5869：空盐等价于摘要长度的全零盐。Expand 每轮都包含上一块和从 1 开始的单字节序号。
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt?.takeIf { it.isNotEmpty() } ?: ByteArray(32), mac.algorithm))
        val prk = mac.doFinal(ikm)
        var previous = ByteArray(0)
        try {
            mac.init(SecretKeySpec(prk, mac.algorithm))
            val result = ByteArray(length)
            for (offset in 0 until length step 32) {
                currentCoroutineContext().ensureActive()
                mac.update(previous)
                mac.update(info)
                mac.update((offset / 32 + 1).toByte())
                previous.fill(0)
                previous = mac.doFinal()
                previous.copyInto(result, offset, 0, minOf(32, length - offset))
            }
            return result
        } finally {
            prk.fill(0)
            previous.fill(0)
        }
    }
}
