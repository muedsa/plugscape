package com.muedsa.plugscape.plugin.runtime

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import kotlin.coroutines.CoroutineContext

/** 无描述集的 wire format 读写。只有插件显式声明字段类型时才解释嵌套消息和有符号整数。 */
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

    suspend fun decodeBatch(inputs: List<Any?>): List<List<NativeObject>> {
        var remaining = FIELD_LIMIT
        val context = currentCoroutineContext()
        return inputs.map {
            context.ensureActive()
            decode(it.nativeBytes("data"), remaining).also { fields -> remaining -= fields.size }
        }
    }

    suspend fun decode(data: ByteArray, remaining: Int = FIELD_LIMIT): List<NativeObject> {
        val input = CodedInputStream.newInstance(data)
        val context = currentCoroutineContext()
        val result = mutableListOf<NativeObject>()
        while (!input.isAtEnd) {
            context.ensureActive()
            if (result.size >= remaining) nativeLimit("Protobuf 原始字段超过 $FIELD_LIMIT 项")
            val tag = input.checkedTag()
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
                    value = input.readRawBytes(input.checkedLength())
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

    private fun CodedInputStream.checkedTag(): Long = varint().also {
        if (it !in 8L..0xffffffffL) malformed()
    }

    /** ByteArray 输入始终有明确边界，嵌套时采用 pushLimit 设置的子消息剩余长度。 */
    private fun CodedInputStream.checkedLength(): Int {
        val length = varint()
        if (length !in 0L..bytesUntilLimit.toLong()) malformed()
        return length.toInt()
    }

    suspend fun extract(data: ByteArray, fields: NativeObject): NativeObject {
        val extraction = Extraction(currentCoroutineContext())
        val plan = extraction.compile(fields, 0)
        return extraction.message(CodedInputStream.newInstance(data), plan)
    }

    private class Field(
        val name: String, val type: String, val wire: Int, val repeated: Boolean, val child: Plan?,
    )

    private class Plan(val fields: Map<Int, Field>) {
        val repeated = fields.values.filter { it.repeated }
    }

    /** 规则只编译一次。沿同一输入流读取子消息，跳过无关字段时无需复制内容或构造中间对象。 */
    private class Extraction(private val context: CoroutineContext) {
        private var rules = 0
        private var read = 0
        private var items = 0

        fun compile(fields: NativeObject, depth: Int): Plan {
            if (depth > 12) nativeLimit("Protobuf 提取规则嵌套过深")
            if (fields.isEmpty()) nativeArgument("提取规则不能为空")
            val result = mutableMapOf<Int, Field>()
            for ((name, raw) in fields) {
                if (++rules > 256) nativeLimit("Protobuf 提取规则超过 256 项")
                val config = raw.nativeObject("field")
                val number = config["field"].nativeInt("field", 1..0x1fffffff)
                if (name.isBlank() || number in result) nativeArgument("提取名称不能为空，同一消息内字段号不能重复")
                val type = config["type"].nativeString("type")
                val wire = when (type) {
                    "int32", "uint32", "sint32", "int64", "uint64", "sint64", "bool" -> 0
                    "fixed64", "sfixed64", "double" -> 1
                    "message", "bytes", "string" -> 2
                    "fixed32", "sfixed32", "float" -> 5
                    else -> nativeArgument("不支持的 Protobuf 字段类型")
                }
                if (type != "message" && config["fields"] != null) nativeArgument("仅 message 可包含 fields")
                val child = if (type == "message") compile(config["fields"].nativeObject("fields"), depth + 1) else null
                result[number] = Field(name, type, wire, config.optionalBoolean("repeated", false), child)
            }
            return Plan(result)
        }

        private fun countField() {
            context.ensureActive()
            if (++read > FIELD_LIMIT) nativeLimit("Protobuf 提取超过 $FIELD_LIMIT 项")
        }

        fun message(input: CodedInputStream, plan: Plan): NativeObject {
            // 大量空子消息也能通过重复字段产生大量空列表，分配前先限制结果规模。
            items += 1 + plan.repeated.size
            if (items > NATIVE_ITEMS_LIMIT) nativeLimit("Protobuf 提取结果过大")
            val result = mutableMapOf<String, Any?>()
            val lists = plan.repeated.associate { it.name to mutableListOf<Any>() }
            result.putAll(lists)
            while (!input.isAtEnd) {
                countField()
                val tag = input.checkedTag()
                val wire = tag.toInt() and 7
                val field = plan.fields[(tag ushr 3).toInt()]
                if (field == null) {
                    when (wire) {
                        0 -> input.varint()
                        1 -> input.skipRawBytes(8)
                        2 -> input.skipRawBytes(input.checkedLength())
                        5 -> input.skipRawBytes(4)
                        else -> malformed()
                    }
                    continue
                }
                val target = lists[field.name]
                if (wire == 2 && field.wire != 2 && target != null) {
                    // packed 数组没有独立标签，同字段的多个 packed 段和普通值都按出现顺序追加。
                    val oldLimit = input.pushLimit(input.checkedLength())
                    while (!input.isAtEnd) {
                        countField()
                        target.add(value(input, field))
                    }
                    input.popLimit(oldLimit)
                } else {
                    if (wire != field.wire) malformed()
                    val value = value(input, field)
                    if (target != null) target.add(value) else result[field.name] = value
                }
            }
            return result
        }

        private fun value(input: CodedInputStream, field: Field): Any = when (field.type) {
            "bool" -> input.varint() != 0L
            "uint32" -> input.varint().toUInt().toLong()
            "int32" -> input.varint().toInt()
            "sint32" -> CodedInputStream.decodeZigZag32(input.varint().toInt())
            "uint64" -> input.varint().toULong().toString()
            "int64" -> input.varint().toString()
            "sint64" -> CodedInputStream.decodeZigZag64(input.varint()).toString()
            "fixed32" -> input.readFixed32().toUInt().toLong()
            "sfixed32" -> input.readFixed32()
            "fixed64" -> input.readFixed64().toULong().toString()
            "sfixed64" -> input.readFixed64().toString()
            "float" -> input.readFloat()
            "double" -> input.readDouble()
            "bytes" -> input.readRawBytes(input.checkedLength())
            "string" -> try {
                input.readRawBytes(input.checkedLength()).decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                malformed()
            }
            "message" -> {
                val oldLimit = input.pushLimit(input.checkedLength())
                val child = message(input, checkNotNull(field.child))
                input.popLimit(oldLimit)
                child
            }
            else -> malformed()
        }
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
