package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 非分片 MP4 的 CENC 索引。偏移按文件顺序计算，不能套用播放器合并编辑列表后的时间线，
 * 否则有片头裁剪的文件会把样本和 senc 中的 IV 错开。只保留偏移、长度和加密记录，不缓存媒体数据。
 */
internal class CencMp4Index private constructor(private val tracks: List<EncryptedTrack>) {
    fun decrypt(position: Long, buffer: ByteArray, offset: Int, length: Int) {
        try {
            for (track in tracks) track.decrypt(position, buffer, offset, length)
        } catch (_: GeneralSecurityException) {
            throw ClearKeyRequestException("设备无法处理 MP4 的 AES-CTR 加密样本")
        }
    }

    companion object {
        val EMPTY = CencMp4Index(emptyList())

        fun parse(bytes: ByteArray, headerSize: Int, drm: ClearKeyDrm): CencMp4Index {
            val moov = Box("moov", bytes, headerSize, bytes.size)
            try {
                // 分片 MP4 的 IV 位于各 moof，仍由 FragmentedMp4Extractor 和 MediaDrm 负责。
                if (moov.child("mvex") != null) return EMPTY
                val lookup = ClearKeyLookup(drm)
                val tracks = mutableListOf<EncryptedTrack>()
                // 数量来自网络文件，分配数组前先限制所有轨道的总样本数，防止固定大小表放大内存。
                var remaining = 1_000_000
                for (trak in moov.children().filter { it.type == "trak" }) {
                    val table = trak.child("mdia")?.child("minf")?.child("stbl") ?: continue
                    val encryption = table.encryption() ?: continue
                    val key = lookup.keyFor(encryption.kid)
                    val senc = table.child("senc")?.payload()
                        ?: throw ClearKeyRequestException("加密 MP4 缺少内嵌的 senc 样本加密表")
                    val flags = senc.int
                    if (flags != 0 && flags != 2) throw ClearKeyRequestException("不支持此 MP4 的样本加密参数")
                    val count = senc.int
                    if (count !in 1..remaining || tracks.size >= 16) invalidIndex()
                    remaining -= count
                    val sizes = table.sampleSizes(count)
                    val offsets = table.sampleOffsets(sizes)
                    tracks += EncryptedTrack(offsets, sizes, encryption.ivSize, senc, flags == 2, key)
                }
                return if (tracks.isEmpty()) EMPTY else CencMp4Index(tracks)
            } catch (_: java.nio.BufferUnderflowException) {
                invalidIndex()
            } catch (_: IndexOutOfBoundsException) {
                invalidIndex()
            } catch (_: GeneralSecurityException) {
                throw ClearKeyRequestException("设备不支持 MP4 的 AES-CTR 解密")
            }
        }
    }
}

private fun invalidIndex(): Nothing = throw ClearKeyRequestException("加密 MP4 的样本索引不完整或无效")

/** 只遍历父盒范围内的直接子盒，不在编解码配置或其他任意字节中搜索标记。 */
private class Box(val type: String, val bytes: ByteArray, val start: Int, val end: Int) {
    fun payload(): ByteBuffer = ByteBuffer.wrap(bytes, start, end - start).slice()

    fun children(skip: Int = 0): Sequence<Box> = sequence {
        val data = payload()
        var p = start + skip
        while (p < end) {
            if (end - p < 8) invalidIndex()
            val declared = data.getInt(p - start).toLong() and 0xffff_ffffL
            val header = if (declared == 1L) 16 else 8
            val size = when (declared) {
                0L -> (end - p).toLong()
                1L -> data.getLong(p - start + 8)
                else -> declared
            }
            if (size < header || size > end - p) invalidIndex()
            val name = String(bytes, p + 4, 4, Charsets.ISO_8859_1)
            yield(Box(name, bytes, p + header, p + size.toInt()))
            p += size.toInt()
        }
    }

    fun child(type: String): Box? = children().firstOrNull { it.type == type }
    fun required(type: String): Box = child(type) ?: invalidIndex()
}

private class Encryption(val kid: String, val ivSize: Int)

private fun Box.encryption(): Encryption? {
    val stsd = child("stsd") ?: return null
    val entry = stsd.children(8).firstOrNull { it.type == "encv" || it.type == "enca" } ?: return null
    // 每轨只接受一个固定的样本描述。不能把首个 tenc 的密钥套在覆盖 KID 的分组或其他描述上。
    val hasKeyGroups = children().any { it.type == "sgpd" && it.payload().getInt(4) == 0x73656967 } // seig
    if (stsd.payload().getInt(4) != 1 || hasKeyGroups) {
        throw ClearKeyRequestException("暂不支持非分片 MP4 同一轨道内切换密钥")
    }
    val skip = if (entry.type == "encv") 78 else when (entry.payload().getShort(8).toInt()) {
        0 -> 28
        1 -> 44
        2 -> 64
        else -> invalidIndex()
    }
    val sinf = entry.children(skip).firstOrNull { it.type == "sinf" } ?: invalidIndex()
    if (sinf.required("schm").payload().getInt(4) != 0x63656e63) {
        throw ClearKeyRequestException("非分片 MP4 仅支持 cenc（AES-CTR）")
    }
    val tenc = sinf.required("schi").required("tenc").payload()
    val version = tenc.int ushr 24
    val pattern = tenc.short.toInt() and 0xff
    val isProtected = tenc.get().toInt()
    val ivSize = tenc.get().toInt()
    if (version > 1 || pattern != 0 || isProtected != 1 || (ivSize != 8 && ivSize != 16)) {
        throw ClearKeyRequestException("不支持此 MP4 的 tenc 加密参数")
    }
    val kid = ByteArray(16)
    tenc.get(kid)
    return Encryption(kid.toHexString(), ivSize)
}

/** stsz 允许整轨统一大小，stz2 用 4/8/16 位紧凑存储。两者的计数都必须和 senc 一致。 */
private fun Box.sampleSizes(count: Int): IntArray {
    val stsz = child("stsz")
    val table = (stsz ?: required("stz2")).payload()
    table.int // version + flags
    val field = table.int
    if (table.int != count) invalidIndex()
    var pair = 0
    return IntArray(count) { i ->
        val size = when {
            stsz != null -> if (field == 0) table.int else field
            field == 16 -> table.short.toInt() and 0xffff
            field == 8 -> table.get().toInt() and 0xff
            field == 4 -> if (i % 2 == 0) {
                pair = table.get().toInt() and 0xff
                pair ushr 4
            } else pair and 15
            else -> invalidIndex()
        }
        if (size <= 0) invalidIndex()
        size
    }
}

/** stsc 用从 1 开始的块编号描述每段的样本数，stco/co64 给出每个块的绝对位置。 */
private fun Box.sampleOffsets(sizes: IntArray): LongArray {
    val co64 = child("co64")
    val chunks = (co64 ?: required("stco")).payload()
    val map = required("stsc").payload()
    chunks.int
    map.int
    val chunkCount = chunks.int
    val runs = map.int
    if (chunkCount !in 1..sizes.size || runs !in 1..chunkCount || map.int != 1) invalidIndex()
    val offsets = LongArray(sizes.size)
    var sample = 0
    var firstChunk = 1
    var previousEnd = 0L
    repeat(runs) { run ->
        val perChunk = map.int
        if (map.int != 1 || perChunk <= 0) invalidIndex()
        val nextChunk = if (run == runs - 1) chunkCount + 1 else map.int
        if (nextChunk <= firstChunk || nextChunk > chunkCount + 1) invalidIndex()
        repeat(nextChunk - firstChunk) {
            var offset = if (co64 != null) chunks.long else chunks.int.toLong() and 0xffff_ffffL
            if (offset < previousEnd || perChunk > sizes.size - sample) invalidIndex()
            repeat(perChunk) {
                offsets[sample] = offset
                offset += sizes[sample++]
                if (offset < 0) invalidIndex()
            }
            previousEnd = offset
        }
        firstChunk = nextChunk
    }
    if (sample != sizes.size) invalidIndex()
    return offsets
}

/** 每轨保留紧凑索引，不为每帧创建对象。每个 Media3 数据源只由自身加载线程顺序调用。 */
private class EncryptedTrack(
    private val offsets: LongArray,
    private val sizes: IntArray,
    private val ivSize: Int,
    senc: ByteBuffer,
    subsamples: Boolean,
    key: ByteArray,
) {
    private val records = ByteArray(senc.remaining()).also { senc.get(it) }
    private val data = ByteBuffer.wrap(records)
    private val recordOffsets = if (subsamples) IntArray(sizes.size) else null
    private val aes = Cipher.getInstance("AES/CTR/NoPadding")
    private val secret = SecretKeySpec(key, "AES")
    private val counter = ByteArray(16)
    private val scratch = ByteArray(16)

    init {
        if (recordOffsets == null) {
            if (records.size != sizes.size * ivSize) invalidIndex()
        } else {
            for (i in sizes.indices) {
                recordOffsets[i] = data.position()
                if (data.remaining() < ivSize + 2) invalidIndex()
                data.position(data.position() + ivSize)
                val count = data.short.toInt() and 0xffff
                var total = 0L
                repeat(count) {
                    total += data.short.toInt() and 0xffff
                    val encrypted = data.int
                    if (encrypted < 0) invalidIndex()
                    total += encrypted
                }
                if (count > 0 && total != sizes[i].toLong()) invalidIndex()
            }
            if (data.hasRemaining()) invalidIndex()
        }
    }

    fun decrypt(position: Long, bytes: ByteArray, offset: Int, length: Int) {
        val end = position + length
        val found = offsets.binarySearch(position)
        var i = if (found >= 0) found else (-found - 2).coerceAtLeast(0)
        while (i < sizes.size && offsets[i] < end) {
            val start = offsets[i]
            val sampleEnd = start + sizes[i]
            if (sampleEnd > position) {
                val iv = recordOffsets?.get(i) ?: (i * ivSize)
                val count = if (recordOffsets == null) 0 else data.getShort(iv + ivSize).toInt() and 0xffff
                if (count == 0) {
                    val from = maxOf(position, start)
                    decryptRange(
                        bytes, offset + (from - position).toInt(), (minOf(end, sampleEnd) - from).toInt(),
                        iv, (from - start).toInt(),
                    )
                } else {
                    // 子样本的明文头不消耗密钥流，后续加密段从上一段密文末尾继续计数。
                    var p = start
                    var encryptedBefore = 0
                    data.position(iv + ivSize + 2)
                    repeat(count) {
                        p += data.short.toInt() and 0xffff
                        val size = data.int
                        val from = maxOf(position, p)
                        val until = minOf(end, p + size)
                        if (until > from) {
                            decryptRange(
                                bytes, offset + (from - position).toInt(), (until - from).toInt(),
                                iv, encryptedBefore + (from - p).toInt(),
                            )
                        }
                        encryptedBefore += size
                        p += size
                    }
                }
            }
            i++
        }
    }

    /** 由绝对位置重新计算 CTR，不依赖前一次 read，支持任意 Range、重试及跨 AES 块的短读。 */
    private fun decryptRange(bytes: ByteArray, offset: Int, length: Int, iv: Int, encryptedBefore: Int) {
        counter.fill(0)
        records.copyInto(counter, 0, iv, iv + ivSize)
        var blocks = encryptedBefore / 16
        for (i in counter.lastIndex downTo 0) {
            if (blocks == 0) break
            val value = (counter[i].toInt() and 0xff) + blocks
            counter[i] = value.toByte()
            blocks = value ushr 8
        }
        aes.init(Cipher.DECRYPT_MODE, secret, IvParameterSpec(counter))
        val skip = encryptedBefore % 16
        if (skip == 0) {
            aes.doFinal(bytes, offset, length, bytes, offset)
        } else {
            // 部分 Android 提供程序会缓存不足一块的 update。先处理一个完整块，再原地处理剩余内容。
            val first = minOf(16 - skip, length)
            bytes.copyInto(scratch, skip, offset, offset + first)
            if (first == length) {
                aes.doFinal(scratch, 0, 16, scratch, 0)
            } else {
                if (aes.update(scratch, 0, 16, scratch, 0) != 16) invalidIndex()
                aes.doFinal(bytes, offset + first, length - first, bytes, offset + first)
            }
            scratch.copyInto(bytes, offset, skip, skip + first)
        }
    }
}
