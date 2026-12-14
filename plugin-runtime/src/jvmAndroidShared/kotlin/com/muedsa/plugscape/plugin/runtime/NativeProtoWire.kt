package com.muedsa.plugscape.plugin.runtime

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream

/** 无描述集时仅做一层 wire format 转换。保留顺序和重复项，不推断字符串、嵌套消息或有符号整数。 */
internal object NativeProtoWire {
    private const val FIELD_LIMIT = 16_384
    private const val MAX_SAFE = 9_007_199_254_740_991L

    suspend fun encode(fields: List<*>): ByteArray {
        if (fields.size > FIELD_LIMIT) nativeLimit("Protobuf 原始字段超过 $FIELD_LIMIT 项")
        val buffer = ByteArrayOutputStream()
        val output = CodedOutputStream.newInstance(buffer)
        val context = currentCoroutineContext()
        for (entry in fields) {
            context.ensureActive()
            val item = entry.nativeObject("field")
            val number = item["field"].nativeInt("field", 1..0x1fffffff)
            val value = item["value"]
            when (item["type"]) {
                "varint" -> output.writeUInt64(number, uint64(value))
                "fixed64" -> output.writeFixed64(number, uint64(value))
                "fixed32" -> output.writeFixed32(number, unsignedNumber(value, 0xffffffffL).toInt())
                "bytes" -> {
                    val data = value.nativeBytes("value")
                    val encodedSize = CodedOutputStream.computeByteArraySize(number, data)
                    if (encodedSize > NATIVE_BYTES_LIMIT - output.totalBytesWritten) nativeLimit("Protobuf 编码结果超过 8 MiB")
                    output.writeByteArray(number, data)
                }
                else -> nativeArgument("不支持的 Protobuf 原始字段类型")
            }
            if (output.totalBytesWritten > NATIVE_BYTES_LIMIT) nativeLimit("Protobuf 编码结果超过 8 MiB")
        }
        output.flush()
        return buffer.toByteArray()
    }

    suspend fun decode(data: ByteArray): List<NativeObject> {
        val input = CodedInputStream.newInstance(data)
        val context = currentCoroutineContext()
        val result = mutableListOf<NativeObject>()
        while (!input.isAtEnd) {
            context.ensureActive()
            if (result.size >= FIELD_LIMIT) nativeLimit("Protobuf 原始字段超过 $FIELD_LIMIT 项")
            val tag = input.varint()
            if (tag !in 8L..0xffffffffL) malformed()
            val type: String
            val value: Any
            when (tag.toInt() and 7) {
                0 -> {
                    type = "varint"
                    value = input.varint().jsUnsigned()
                }
                1 -> {
                    type = "fixed64"
                    value = input.readFixed64().jsUnsigned()
                }
                2 -> {
                    type = "bytes"
                    val length = input.varint()
                    // 先检查剩余字节，不能让畸形的长度前缀决定内存分配大小。
                    if (length !in 0L..(data.size - input.totalBytesRead).toLong()) malformed()
                    value = input.readRawBytes(length.toInt())
                }
                5 -> {
                    type = "fixed32"
                    value = input.readFixed32().toUInt().toLong()
                }
                else -> malformed()
            }
            result.add(mapOf("field" to (tag ushr 3).toInt(), "type" to type, "value" to value))
        }
        return result
    }

    /** 标准库的 varint32 会截断高位。读满至多 10 字节再检查字段号和长度，禁止绕回小值。 */
    private fun CodedInputStream.varint(): Long {
        var result = 0L
        for (shift in 0..63 step 7) {
            val part = readRawByte().toInt() and 0xff
            if (shift == 63 && part > 1) malformed()
            result = result or ((part and 127).toLong() shl shift)
            if (part < 128) return result
        }
        malformed()
    }

    private fun malformed(): Nothing = throw NativeCallError("PARSE", "Protobuf 原始字段无效")

    // JVM Long 只保存无符号值的位模式。超过 JS 安全整数范围后，使用十进制字符串无损往返。
    private fun Long.jsUnsigned(): Any = if (this in 0L..MAX_SAFE) this else toULong().toString()

    private fun uint64(value: Any?): Long {
        if (value !is String) return unsignedNumber(value, MAX_SAFE)
        if (value.length !in 1..20 || value.any { it !in '0'..'9' }) nativeArgument("需要无符号十进制字符串")
        return value.toULongOrNull()?.toLong() ?: nativeArgument("数值超出 uint64 范围")
    }

    private fun unsignedNumber(value: Any?, max: Long): Long {
        val number = (value as? Number)?.toDouble() ?: nativeArgument("需要无符号整数")
        val integer = number.toLong()
        if (integer !in 0L..max || number != integer.toDouble()) nativeArgument("无符号整数超出范围")
        return integer
    }
}
