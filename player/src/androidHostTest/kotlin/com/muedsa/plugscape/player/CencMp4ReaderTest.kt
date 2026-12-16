package com.muedsa.plugscape.player

import androidx.annotation.OptIn
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import com.muedsa.plugscape.plugin.api.ClearKey
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** 用本地构造的样本表和独立的整段加密结果校验，测试不依赖网络、真实内容密钥或 Android 设备。 */
@OptIn(UnstableApi::class)
class CencMp4ReaderTest {
    private val video = ClearKey("000102030405060708090a0b0c0d0e0f", "00112233445566778899aabbccddeeff")
    private val audio = ClearKey("101112131415161718191a1b1c1d1e1f", "ffeeddccbbaa99887766554433221100")
    private val single = ClearKeyDrm(listOf(video.copy(kid = null)))
    private val ftyp = box("ftyp", "isom".encodeToByteArray() + ints(0))
    private val clear = ByteArray(359) { (it * 3).toByte() }
    private val iv = ByteArray(8) { (it + 1).toByte() }

    @Test
    fun wholeSamplesSupportShortReadsChunkChangesAndByteRangeReopens() {
        // 首块两帧，下一块一帧，三帧各自重置 IV。故意让各帧长度与 AES 块不对齐。
        val sizes = intArrayOf(97, 71, 191)
        val ivs = List(3) { i -> iv.copyOf().also { it[7] = i.toByte() } }
        val encrypted = encrypt(video, ivs[0], clear.copyOfRange(0, 97)) +
            encrypt(video, ivs[1], clear.copyOfRange(97, 168)) +
            encrypt(video, ivs[2], clear.copyOfRange(168, clear.size))
        fun moov(start: Int) = box("moov", track(
            video, sizes, ints(0, 2, start, start + 168), ivs.reduce(ByteArray::plus),
            chunkMap = ints(0, 2, 1, 2, 1, 2, 1, 1),
        ))
        val start = ftyp.size + moov(0).size + 8
        val header = ftyp + moov(start)
        val file = header + box("mdat", encrypted)
        val source = Source(file, single, maxRead = 7)
        assertContentEquals(header + box("mdat", clear), source.read(file.size, 11))
        for (p in listOf(168, 0, 16, 1, 95, 97, 66, 167, 354)) {
            source.seek(start + p)
            assertContentEquals(clear.copyOfRange(p, clear.size), source.read(clear.size - p, 37))
        }
    }

    @Test
    fun incompleteIndexCanResumeAndSeekWithCompactSampleSizes() {
        // stz2 的最后半字节是填充，不应算作第 4 帧。三帧的密钥流分别从头开始。
        val sizes = intArrayOf(5, 12, 7)
        val ivs = List(sizes.size) { i -> iv.copyOf().also { it[7] = i.toByte() } }
        fun moov(start: Int) = box("moov", track(
            video, sizes, ints(0, 1, start), ivs.reduce(ByteArray::plus),
            chunkMap = ints(0, 1, 1, sizes.size, 1),
            sizeTable = box("stz2", ints(0, 4, sizes.size) + byteArrayOf(0x5c, 0x70)),
        ))
        val start = ftyp.size + moov(0).size + 8
        val header = ftyp + moov(start)
        val encrypted = encrypt(video, ivs[0], clear.copyOfRange(0, 5)) +
            encrypt(video, ivs[1], clear.copyOfRange(5, 17)) +
            encrypt(video, ivs[2], clear.copyOfRange(17, 24))
        val source = Source(header + box("mdat", encrypted), single)
        source.limit = ftyp.size + 18
        assertContentEquals(ftyp, source.read(ftyp.size))
        assertFailsWith<EOFException> { source.read(1) }

        // 中途断线时 moov 还未交给播放器，Range 要从其头部重试。仅回放部分头后就跳转到样本。
        source.limit = source.bytes.size
        source.seek(ftyp.size)
        assertContentEquals(header.copyOfRange(ftyp.size, ftyp.size + 3), source.read(3))
        source.seek(start + 3)
        assertContentEquals(clear.copyOfRange(3, 24), source.read(21, 1))
        source.seek(0)
        assertContentEquals(header + box("mdat", clear.copyOf(24)), source.read(source.bytes.size))
    }

    @Test
    fun tailIndexSurvivesJumpBackToMediaWithTwoKeysAndSubsamples() {
        val start = ftyp.size + 8
        val longIv = iv + ByteArray(8) { 0xff.toByte() }
        // 两个明文头不消耗 CTR 字节，且第二段密文起点没有对齐到块边界。
        val protected = clear.copyOfRange(4, 41) + clear.copyOfRange(48, clear.size)
        val encrypted = encrypt(video, longIv, protected)
        val videoBytes = clear.copyOfRange(0, 4) + encrypted.copyOfRange(0, 37) +
            clear.copyOfRange(41, 48) + encrypted.copyOfRange(37, encrypted.size)
        val audioBytes = encrypt(audio, iv, clear)
        val media = box("mdat", videoBytes + audioBytes)
        val records = longIv + binary {
            writeShort(2)
            writeShort(4)
            writeInt(37)
            writeShort(7)
            writeInt(clear.size - 48)
        }
        val videoTrack = track(
            video, intArrayOf(clear.size), ints(0, 1, 0, start), records,
            ivSize = 16, subsamples = true, co64 = true,
        )
        val audioTrack = track(audio, intArrayOf(clear.size), ints(0, 1, start + clear.size), iv, audioTrack = true)
        val moov = box("moov", videoTrack + audioTrack)
        val file = ftyp + media + moov
        val source = Source(file, ClearKeyDrm(listOf(audio, video)), maxRead = 4096)
        assertContentEquals(file.copyOfRange(0, start), source.read(start))
        source.seek(ftyp.size + media.size)
        assertContentEquals(moov, source.read(moov.size))
        source.seek(start)
        assertContentEquals(clear + clear, source.read(clear.size * 2))
        source.seek(start + 58)
        assertContentEquals(clear.copyOfRange(58, clear.size), source.read(clear.size - 58, 5))
        assertFailsWith<ClearKeyRequestException> { Source(file, single).read(file.size) }
    }

    @Test
    fun ignoresFragmentsOrdinaryMp4AndNonMp4Content() {
        val fragment = box("moov", box("mvex", byteArrayOf()) + box("trak", byteArrayOf(1, 2)))
        for (bytes in listOf(
            ftyp + fragment + box("moof", clear) + box("mdat", clear),
            ftyp + box("moov", box("trak", byteArrayOf())) + box("mdat", clear),
            "#EXTM3U\n#EXT-X-VERSION:3".encodeToByteArray(),
        )) {
            assertContentEquals(bytes, Source(bytes, single, maxRead = 3).read(bytes.size, 1))
        }
    }

    @Test
    fun invalidKeysAndMalformedTablesFailWithoutRevealingKeyOrKid() {
        val offsets = ints(0, 1, 4096)
        val good = track(video, intArrayOf(clear.size), offsets, iv)
        for ((payload, keys) in listOf(
            good to ClearKeyDrm(listOf(audio)),
            track(video, intArrayOf(clear.size), offsets, iv.copyOf(7)) to single,
            track(video, intArrayOf(clear.size), offsets, iv, scheme = "cbcs") to single,
            track(video, intArrayOf(clear.size), offsets, iv, chunkMap = ints(0, 1, 1, 2, 1)) to single,
            track(video, intArrayOf(clear.size), offsets, iv + byteArrayOf(0, 1), subsamples = true) to single,
            ints(Int.MAX_VALUE, 0) to single,
        )) {
            val file = ftyp + box("moov", payload)
            val error = assertFailsWith<ClearKeyRequestException> { Source(file, keys).read(file.size) }
            assertFalse(error.toString().contains(video.key))
            assertFalse(error.toString().contains(video.kid!!))
        }
    }

    private class Source(val bytes: ByteArray, keys: ClearKeyDrm, val maxRead: Int = 4096) {
        var position = 0
        var limit = bytes.size
        val reader = CencMp4Reader(DataReader { output, offset, length ->
            val n = minOf(length, maxRead, limit - position)
            if (n == 0) return@DataReader -1
            bytes.copyInto(output, offset, position, position + n)
            position += n
            n
        }, keys)

        fun seek(p: Int) {
            position = p
            reader.reopen(p.toLong())
        }

        fun read(size: Int, step: Int = size): ByteArray {
            val result = ByteArray(size + 4)
            var p = 0
            while (p < size) {
                val count = reader.read(result, p + 2, minOf(size - p, step))
                check(count > 0)
                p += count
            }
            assertEquals(0, result.first().toInt())
            assertEquals(0, result.last().toInt())
            return result.copyOfRange(2, size + 2)
        }
    }

    private fun encrypt(key: ClearKey, iv: ByteArray, bytes: ByteArray): ByteArray {
        val aes = Cipher.getInstance("AES/CTR/NoPadding")
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.key.hexToByteArray(), "AES"), IvParameterSpec(iv.copyOf(16)))
        return aes.doFinal(bytes)
    }

    private fun track(
        key: ClearKey,
        sizes: IntArray,
        offsets: ByteArray,
        records: ByteArray,
        chunkMap: ByteArray = ints(0, 1, 1, 1, 1),
        ivSize: Int = 8,
        subsamples: Boolean = false,
        co64: Boolean = false,
        audioTrack: Boolean = false,
        scheme: String = "cenc",
        sizeTable: ByteArray = box("stsz", ints(0, 0, sizes.size, *sizes)),
    ): ByteArray {
        val tenc = box("tenc", ints(0, 0x100 + ivSize) + key.kid!!.hexToByteArray())
        val schm = box("schm", ints(0) + scheme.encodeToByteArray() + ints(0x10000))
        val sinf = box("sinf", schm + box("schi", tenc))
        val entry = if (audioTrack) box("enca", ByteArray(28) + sinf) else box("encv", ByteArray(78) + sinf)
        val table = box("stsd", ints(0, 1) + entry) + sizeTable +
            box("stsc", chunkMap) + box(if (co64) "co64" else "stco", offsets) +
            box("senc", ints(if (subsamples) 2 else 0, sizes.size) + records)
        return box("trak", box("mdia", box("minf", box("stbl", table))))
    }

    private fun box(type: String, data: ByteArray) = ints(data.size + 8) + type.encodeToByteArray() + data
    private fun ints(vararg values: Int) = binary { values.forEach(::writeInt) }

    private fun binary(write: DataOutputStream.() -> Unit): ByteArray {
        val result = ByteArrayOutputStream()
        DataOutputStream(result).use(write)
        return result.toByteArray()
    }
}
