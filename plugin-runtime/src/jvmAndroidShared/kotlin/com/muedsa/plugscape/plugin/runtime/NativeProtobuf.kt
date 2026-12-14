package com.muedsa.plugscape.plugin.runtime

import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.DescriptorValidationException
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Descriptors.FileDescriptor
import com.google.protobuf.DynamicMessage
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.UninitializedMessageException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class NativeProtobuf {
    private val lock = Mutex()
    private val schemas = mutableMapOf<Int, Map<String, Descriptor>>()
    private var next = 1

    suspend fun call(operation: String, args: List<Any?>): Any? = try {
        // 原始字段不依赖描述集，也不占用或等待会话内的描述集句柄。
        when (operation) {
            "encodeRaw" -> NativeProtoWire.encode(args.firstOrNull().nativeList("fields"))
            "decodeRaw" -> NativeProtoWire.decode(args.firstOrNull().nativeBytes("data"))
            "decodeRawBatch" -> NativeProtoWire.decodeBatch(args.firstOrNull().nativeBatch())
            "extract" -> NativeProtoWire.extract(args.firstOrNull().nativeBytes("data"), args.getOrNull(1).nativeObject("fields"))
            else -> schemaCall(operation, args)
        }
    } catch (_: InvalidProtocolBufferException) {
        throw NativeCallError("PARSE", "Protobuf 字节格式无效")
    } catch (_: DescriptorValidationException) {
        throw NativeCallError("PARSE", "Protobuf 描述集无效")
    } catch (_: UninitializedMessageException) {
        nativeArgument("缺少 Protobuf 必填字段")
    }

    private suspend fun schemaCall(operation: String, args: List<Any?>): Any? =
        lock.withLock {
            if (operation == "load") {
                if (schemas.size >= 8) nativeLimit("当前会话打开的 Protobuf 描述集超过 8 个")
                val schema = schema(args.firstOrNull().nativeBytes("descriptorSet"))
                return@withLock next++.also { schemas[it] = schema }
            }
            val id = args.firstOrNull().nativeInt("描述集", 1..Int.MAX_VALUE)
            if (operation == "close") {
                schemas.remove(id)
                return@withLock null
            }
            val schema = schemas[id] ?: nativeArgument("Protobuf 描述集已关闭")
            val type = args.getOrNull(1).nativeString("messageType")
            val descriptor = schema[type.removePrefix(".")] ?: nativeArgument("描述集中没有该消息类型")
            when (operation) {
                "decode" -> {
                    val input = input(args.getOrNull(2).nativeBytes("data"))
                    decode(DynamicMessage.parseFrom(descriptor, input), Budget(), 0)
                }
                "encode" -> encode(descriptor, args.getOrNull(2).nativeObject("value"), 0).toByteArray()
                else -> throw NativeCallError("UNIMPLEMENTED", "未知的 Protobuf 方法")
            }
        }

    private fun input(bytes: ByteArray): CodedInputStream = CodedInputStream.newInstance(bytes).apply {
        setRecursionLimit(32)
        setSizeLimit(NATIVE_BYTES_LIMIT)
    }

    /** descriptor set 含传递依赖，拓扑加载后按完整消息名索引。 */
    private fun schema(bytes: ByteArray): Map<String, Descriptor> {
        if (bytes.size > 1024 * 1024) nativeLimit("Protobuf 描述集超过 1 MiB")
        val files = FileDescriptorSet.parseFrom(input(bytes)).fileList
        if (files.isEmpty() || files.size > 64 || files.map { it.name }.toSet().size != files.size) {
            nativeArgument("Protobuf 描述集文件数无效或文件名重复")
        }
        val resolved = mutableMapOf<String, FileDescriptor>()
        val pending = files.toMutableList()
        while (pending.isNotEmpty()) {
            val ready = pending.firstOrNull { file -> file.dependencyList.all(resolved::containsKey) }
                ?: nativeArgument("Protobuf 描述集有缺失或循环依赖，请使用 include_imports")
            resolved[ready.name] = FileDescriptor.buildFrom(ready, ready.dependencyList.map(resolved::getValue).toTypedArray())
            pending.remove(ready)
        }

        val types = mutableMapOf<String, Descriptor>()
        fun index(descriptor: Descriptor, depth: Int) {
            if (depth > 32 || types.size >= 4096) nativeLimit("Protobuf 描述集过于复杂")
            if (types.put(descriptor.fullName, descriptor) != null) nativeArgument("Protobuf 消息类型重复")
            descriptor.nestedTypes.forEach { index(it, depth + 1) }
        }
        resolved.values.forEach { file -> file.messageTypes.forEach { index(it, 0) } }
        return types
    }

    private fun decode(message: DynamicMessage, budget: Budget, depth: Int): NativeObject = buildMap {
        budget.add(depth)
        message.allFields.forEach { (field, value) ->
            put(field.name, when {
                field.isMapField -> (value as List<*>).associate { raw ->
                    val entry = raw as DynamicMessage
                    val key = field.messageType.findFieldByNumber(1)
                    val item = field.messageType.findFieldByNumber(2)
                    decodeValue(key, entry.getField(key), budget, depth + 1).toString() to
                        decodeValue(item, entry.getField(item), budget, depth + 1)
                }
                field.isRepeated -> (value as List<*>).map { decodeValue(field, checkNotNull(it), budget, depth + 1) }
                else -> decodeValue(field, value, budget, depth + 1)
            })
        }
    }

    private fun decodeValue(field: FieldDescriptor, value: Any, budget: Budget, depth: Int): Any {
        budget.add(depth)
        return when (field.type) {
            FieldDescriptor.Type.UINT64, FieldDescriptor.Type.FIXED64 -> (value as Long).toULong().toString()
            FieldDescriptor.Type.INT64, FieldDescriptor.Type.SINT64, FieldDescriptor.Type.SFIXED64 -> value.toString()
            FieldDescriptor.Type.UINT32, FieldDescriptor.Type.FIXED32 -> (value as Int).toUInt().toLong()
            FieldDescriptor.Type.BYTES -> (value as ByteString).toByteArray()
            FieldDescriptor.Type.ENUM -> (value as com.google.protobuf.Descriptors.EnumValueDescriptor).number
            FieldDescriptor.Type.MESSAGE, FieldDescriptor.Type.GROUP -> decode(value as DynamicMessage, budget, depth)
            else -> value
        }
    }

    private fun encode(descriptor: Descriptor, value: NativeObject, depth: Int): DynamicMessage {
        if (depth > 32) nativeLimit("Protobuf 消息嵌套过深")
        val builder = DynamicMessage.newBuilder(descriptor)
        value.forEach { (name, data) ->
            val field = descriptor.findFieldByName(name) ?: nativeArgument("未知的 Protobuf 字段 $name")
            when {
                field.isMapField -> data.nativeObject(name).forEach { (key, item) ->
                    val entry = DynamicMessage.newBuilder(field.messageType)
                    val keyField = field.messageType.findFieldByNumber(1)
                    val valueField = field.messageType.findFieldByNumber(2)
                    val nativeKey = when (keyField.javaType) {
                        FieldDescriptor.JavaType.BOOLEAN -> key.toBooleanStrictOrNull() ?: nativeArgument("映射键应为布尔值")
                        FieldDescriptor.JavaType.INT -> key.toLongOrNull() ?: nativeArgument("映射键应为整数")
                        else -> key
                    }
                    entry.setField(keyField, encodeValue(keyField, nativeKey, depth + 1))
                    entry.setField(valueField, encodeValue(valueField, item, depth + 1))
                    builder.addRepeatedField(field, entry.build())
                }
                field.isRepeated -> data.nativeList(name).forEach { builder.addRepeatedField(field, encodeValue(field, it, depth + 1)) }
                else -> builder.setField(field, encodeValue(field, data, depth + 1))
            }
        }
        return builder.build()
    }

    private fun encodeValue(field: FieldDescriptor, data: Any?, depth: Int): Any {
        val name = field.name
        return when (field.javaType) {
            FieldDescriptor.JavaType.LONG -> {
                val value = data.nativeString(name)
                if (field.type == FieldDescriptor.Type.UINT64 || field.type == FieldDescriptor.Type.FIXED64) {
                    value.toULongOrNull()?.toLong() ?: nativeArgument("$name 超出无符号 64 位整数范围")
                } else value.toLongOrNull() ?: nativeArgument("$name 超出有符号 64 位整数范围")
            }
            FieldDescriptor.JavaType.INT -> if (field.type == FieldDescriptor.Type.UINT32 || field.type == FieldDescriptor.Type.FIXED32) {
                val number = (data as? Number)?.toDouble() ?: nativeArgument("$name 必须为无符号整数")
                val integer = number.toLong()
                if (integer !in 0L..UInt.MAX_VALUE.toLong() || integer.toDouble() != number) nativeArgument("$name 超出无符号整数范围")
                integer.toInt()
            } else data.nativeInt(name, Int.MIN_VALUE..Int.MAX_VALUE)
            FieldDescriptor.JavaType.FLOAT -> (data as? Number)?.toFloat() ?: nativeArgument("$name 必须是数字")
            FieldDescriptor.JavaType.DOUBLE -> (data as? Number)?.toDouble() ?: nativeArgument("$name 必须是数字")
            FieldDescriptor.JavaType.BOOLEAN -> (data as? Boolean) ?: nativeArgument("$name 必须是布尔值")
            FieldDescriptor.JavaType.STRING -> data.nativeString(name)
            FieldDescriptor.JavaType.BYTE_STRING -> ByteString.copyFrom(data.nativeBytes(name))
            FieldDescriptor.JavaType.ENUM -> field.enumType.findValueByNumber(data.nativeInt(name, Int.MIN_VALUE..Int.MAX_VALUE))
                ?: nativeArgument("$name 的枚举值无效")
            FieldDescriptor.JavaType.MESSAGE -> encode(field.messageType, data.nativeObject(name), depth)
        }
    }

    private class Budget {
        private var count = 0
        fun add(depth: Int) {
            if (depth > 32 || ++count > NATIVE_ITEMS_LIMIT) nativeLimit("Protobuf 结果过于复杂")
        }
    }
}
