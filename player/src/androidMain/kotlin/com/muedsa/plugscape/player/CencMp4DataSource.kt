package com.muedsa.plugscape.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

/**
 * 只在播放进程内转换样本，不改 URL、请求头、响应长度和文件偏移。
 * ProgressiveMediaPeriod 会为 Range 请求反复关闭、打开同一数据源，索引必须跨这些操作保留。
 */
@OptIn(UnstableApi::class)
internal class CencMp4DataSource private constructor(
    private val upstream: DataSource,
    drm: ClearKeyDrm,
) : DataSource by upstream {
    private val reader = CencMp4Reader(upstream, drm)

    override fun open(dataSpec: DataSpec): Long {
        reader.reopen(dataSpec.position)
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
        reader.read(buffer, offset, length)
    } catch (error: ClearKeyRequestException) {
        // KID 不匹配或加密表不受支持时，重新下载同一段数据不会恢复。保留原因为界面提供具体提示。
        // 仅转换本地解析异常，网络中断仍由 Media3 按原策略重试。
        throw CencMp4Exception(error)
    }

    companion object {
        fun factory(upstream: DataSource.Factory, drm: ClearKeyDrm): DataSource.Factory =
            DataSource.Factory { CencMp4DataSource(upstream.createDataSource(), drm) }
    }
}

@OptIn(UnstableApi::class)
private class CencMp4Exception(error: ClearKeyRequestException) :
    ParserException(error.message, error, false, C.DATA_TYPE_MEDIA)

/**
 * 按顶层 box 的声明长度寻找 moov。仅读取头部和索引，不预读 mdat，也不单独发起 HTTP 请求。
 * moov 在文件尾时由 Media3 自己跳过 mdat；拿到索引后回跳到第一个样本，和普通 MP4 行为相同。
 */
@OptIn(UnstableApi::class)
internal class CencMp4Reader(
    private val upstream: DataReader,
    private val drm: ClearKeyDrm,
) : DataReader {
    private var position = 0L
    private var nextHeader = 0L
    private var pending: ByteArray? = null
    private var pendingOffset = 0
    private var index: CencMp4Index? = null

    fun reopen(position: Long) {
        this.position = position
        pending = null
        pendingOffset = 0
        if (position == 0L) nextHeader = 0
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (index == null && pending == null && position == nextHeader) {
            pending = readBoxHeader() ?: return -1
        }
        val prefix = pending
        val count = if (prefix != null) {
            // 即使调用方分多次读头，或要求从非零数组偏移开始，也按原顺序交还未改动的元数据。
            val size = minOf(length, prefix.size - pendingOffset)
            prefix.copyInto(buffer, offset, pendingOffset, pendingOffset + size)
            pendingOffset += size
            if (pendingOffset == prefix.size) {
                pending = null
                pendingOffset = 0
            }
            size
        } else {
            val requested = if (index == null && position < nextHeader) {
                minOf(length.toLong(), nextHeader - position).toInt()
            } else length
            upstream.read(buffer, offset, requested).also { size ->
                if (size > 0) index?.decrypt(position, buffer, offset, size)
            }
        }
        if (count > 0) position += count
        return count
    }

    private fun readBoxHeader(): ByteArray? {
        val header = ByteBuffer.allocate(16)
        val read = fill(header.array(), 0, 8)
        if (read == 0) return null
        val type = header.getInt(4)
        if (read < 8 || (position == 0L && type != FTYP) || type == MOOF) {
            // OTHER 可能实际是清单、另一种容器或单独的媒体分片，识别失败时原样交给 Media3。
            index = CencMp4Index.EMPTY
            return header.array().copyOf(read)
        }
        val declared = header.getInt(0).toLong() and 0xffff_ffffL
        val headerSize = if (declared == 1L) 16 else 8
        val size = if (headerSize == 16) {
            if (fill(header.array(), 8, 16) != 16) throw EOFException("MP4 扩展头不完整")
            header.getLong(8)
        } else declared
        if (size < headerSize || size > Long.MAX_VALUE - position) {
            // size=0 表示延伸到文件尾，后面不会再出现顶层 moov。
            index = CencMp4Index.EMPTY
        } else if (type == MOOV) {
            // 在交出 moov 之前收齐索引，避免 Media3 跳过不识别的大型 senc 造成 IV 缺失。
            if (size > MAX_MOOV_BYTES) throw ClearKeyRequestException("加密 MP4 的 moov 索引过大")
            val bytes = header.array().copyOf(size.toInt())
            if (fill(bytes, headerSize, bytes.size) != bytes.size) throw EOFException("MP4 索引不完整")
            index = CencMp4Index.parse(bytes, headerSize, drm)
            return bytes
        } else {
            nextHeader = position + size
        }
        return header.array().copyOf(headerSize)
    }

    private fun fill(bytes: ByteArray, start: Int, end: Int): Int {
        var cursor = start
        while (cursor < end) {
            // 索引可能较大，换源或退出时应及时响应加载线程的取消，不能一直等待剩余元数据。
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val read = upstream.read(bytes, cursor, end - cursor)
            if (read < 0) break
            if (read == 0) throw IOException("读取 MP4 元数据时数据源未返回内容")
            cursor += read
        }
        return cursor
    }

    private companion object {
        const val FTYP = 0x66747970
        const val MOOF = 0x6d6f6f66
        const val MOOV = 0x6d6f6f76
        const val MAX_MOOV_BYTES = 32L * 1024 * 1024
    }
}
