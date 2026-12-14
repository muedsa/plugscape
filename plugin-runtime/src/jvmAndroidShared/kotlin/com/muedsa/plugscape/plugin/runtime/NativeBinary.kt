package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.brotli.dec.BrotliInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

internal object NativeBinary {
    private val encodings = setOf("utf-8", "utf-16le", "utf-16be", "us-ascii", "iso-8859-1", "gbk", "gb18030", "big5")

    fun textCharset(name: Any?): Charset {
        val encoding = name?.nativeString("charset") ?: "utf-8"
        if (encoding !in encodings) nativeArgument("不支持的字符集")
        return Charset.forName(encoding)
    }

    /** 自动识别时 BOM 优先于 Content-Type，未声明时交给文档自身或 UTF-8。 */
    fun detectedEncoding(bytes: ByteArray, headerEncoding: String?): String? = when {
        bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte() -> "UTF-8"
        bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> "UTF-16LE"
        bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> "UTF-16BE"
        else -> headerEncoding?.takeIf { runCatching { Charset.isSupported(it) }.getOrDefault(false) }
    }

    fun decodeResponse(bytes: ByteArray, encoding: Any?, headerEncoding: String?): String {
        if (encoding != "auto") return bytes.toString(textCharset(encoding))
        val charset = detectedEncoding(bytes, headerEncoding)?.let(Charset::forName) ?: Charsets.UTF_8
        return bytes.toString(charset).removePrefix("\ufeff")
    }

    suspend fun call(operation: String, args: List<Any?>): Any = when (operation) {
        "bytes.concat" -> concat(args.firstOrNull().nativeList("parts"))
        "bytes.xor" -> xor(args.firstOrNull().nativeBytes("data"), args.getOrNull(1).nativeBytes("key"))
        "bytes.permuteBlocks" -> permute(args.firstOrNull().nativeBytes("data"), args.getOrNull(1).nativeList("order"))
        "codec.encodeText", "codec.decodeText" -> transcode(operation, args)
        "codec.encodeBase64", "codec.decodeBase64" -> NativeBase64.call(operation == "codec.encodeBase64", args)
        "compression.compress" -> compress(args)
        "compression.decompress" -> decompress(args)
        else -> throw NativeCallError("UNIMPLEMENTED", "未知的二进制方法")
    }

    /** 先合计真实长度，只为最终结果分配一次空间，避免多段反复相加产生临时数组。 */
    private suspend fun concat(parts: List<*>): ByteArray {
        var size = 0
        val context = currentCoroutineContext()
        for (part in parts) {
            context.ensureActive()
            val bytes = part.nativeBytes("part")
            if (bytes.size > NATIVE_BYTES_LIMIT - size) nativeLimit("拼接结果超过 8 MiB")
            size += bytes.size
        }
        val result = ByteArray(size)
        var offset = 0
        for (part in parts) {
            context.ensureActive()
            val bytes = part.nativeBytes("part")
            bytes.copyInto(result, offset)
            offset += bytes.size
        }
        return result
    }

    private suspend fun xor(data: ByteArray, key: ByteArray): ByteArray {
        if (key.isEmpty()) nativeArgument("异或密钥不能为空")
        val context = currentCoroutineContext()
        return ByteArray(data.size) { i ->
            if (i and 8191 == 0) context.ensureActive()
            (data[i].toInt() xor key[i % key.size].toInt()).toByte()
        }
    }

    /** 目标块位置 i 取自源块 order[i]。拒绝重复下标和残缺尾块，保证操作可逆。 */
    private suspend fun permute(data: ByteArray, order: List<*>): ByteArray {
        val size = order.size
        if (size !in 1..256 || data.size % size != 0) nativeArgument("块长应为 1 到 256，输入必须按块对齐")
        val seen = BooleanArray(size)
        val indices = IntArray(size) { i ->
            val index = order[i].nativeInt("order", 0 until size)
            if (seen[index]) nativeArgument("块内置换下标不能重复")
            seen[index] = true
            index
        }
        val context = currentCoroutineContext()
        val result = ByteArray(data.size)
        for (offset in data.indices step size) {
            if (offset % 8192 < size) context.ensureActive()
            for (i in indices.indices) result[offset + i] = data[offset + indices[i]]
        }
        return result
    }

    private fun transcode(operation: String, args: List<Any?>): Any {
        val charset = textCharset(args.getOrNull(1))
        val fatal = args.getOrNull(2)?.nativeObject("options")?.get("fatal") == true
        return try {
            if (operation == "codec.encodeText") {
                val text = args.firstOrNull().nativeString("text")
                if (!fatal) text.toByteArray(charset) else charset.newEncoder().encode(CharBuffer.wrap(text)).let { buffer ->
                    ByteArray(buffer.remaining()).also { buffer.get(it) }
                }
            } else {
                val data = args.firstOrNull().nativeBytes("data")
                if (!fatal) data.toString(charset) else charset.newDecoder().decode(ByteBuffer.wrap(data)).toString()
            }
        } catch (_: CharacterCodingException) {
            throw NativeCallError("PARSE", "数据与指定字符集不匹配")
        }
    }

    private suspend fun compress(args: List<Any?>): ByteArray {
        val format = args.firstOrNull().nativeString("format")
        val data = args.getOrNull(1).nativeBytes("data")
        val level = args.getOrNull(2)?.nativeObject("options")?.get("level")?.nativeInt("level", 0..9)
            ?: Deflater.DEFAULT_COMPRESSION
        val output = LimitedOutput(NATIVE_BYTES_LIMIT)
        val deflater = when (format) {
            "gzip" -> null
            "zlib" -> Deflater(level)
            "deflate-raw" -> Deflater(level, true)
            else -> nativeArgument("不支持的压缩格式")
        }
        try {
            val stream = if (deflater == null) object : GZIPOutputStream(output) {
                init { def.setLevel(level) }
            } else DeflaterOutputStream(output, deflater)
            val context = currentCoroutineContext()
            stream.use {
                for (offset in data.indices step 8192) {
                    context.ensureActive()
                    it.write(data, offset, minOf(8192, data.size - offset))
                }
            }
            return output.toByteArray()
        } finally {
            deflater?.end()
        }
    }

    private suspend fun decompress(args: List<Any?>): ByteArray {
        val format = args.firstOrNull().nativeString("format")
        val data = args.getOrNull(1).nativeBytes("data")
        val limit = args.getOrNull(2)?.nativeObject("options")?.get("maxOutputBytes")
            ?.nativeInt("maxOutputBytes", 0..NATIVE_BYTES_LIMIT) ?: NATIVE_BYTES_LIMIT
        val output = LimitedOutput(limit)
        val inflater = if (format == "deflate-raw") Inflater(true) else null
        val input = ByteArrayInputStream(data)
        try {
            val stream = when (format) {
                "gzip" -> GZIPInputStream(input)
                "zlib" -> InflaterInputStream(input)
                "deflate-raw" -> InflaterInputStream(input, checkNotNull(inflater))
                "brotli" -> BrotliInputStream(input)
                else -> nativeArgument("不支持的解压格式")
            }
            val context = currentCoroutineContext()
            val buffer = ByteArray(8192)
            stream.use {
                while (true) {
                    context.ensureActive()
                    val count = it.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        } catch (_: IOException) {
            throw NativeCallError("PARSE", "压缩数据不完整或格式不符")
        } finally {
            inflater?.end()
        }
    }

    /** 在缓冲区增长前检查真实输出长度，压缩包声明的长度不参与分配。 */
    private class LimitedOutput(private val limit: Int) : ByteArrayOutputStream() {
        override fun write(value: Int) {
            checkLimit(1)
            super.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            checkLimit(length)
            super.write(bytes, offset, length)
        }

        private fun checkLimit(length: Int) {
            if (length > limit - size()) nativeLimit("压缩或解压结果超过 $limit 字节")
        }
    }
}
