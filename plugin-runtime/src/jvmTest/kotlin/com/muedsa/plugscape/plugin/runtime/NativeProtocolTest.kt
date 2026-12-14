package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeProtocolTest {
    private val protobuf = NativeProtobuf()

    @Test
    fun `无描述集时只按无符号值和原始字节读写`() = runTest {
        val fields = listOf(
            mapOf("field" to 1, "type" to "varint", "value" to 9_007_199_254_740_991L),
            mapOf("field" to 1, "type" to "varint", "value" to "9007199254740992"),
            mapOf("field" to 536_870_911, "type" to "fixed64", "value" to "18446744073709551615"),
            mapOf("field" to 7, "type" to "fixed32", "value" to 0x12345678L),
        )
        val encoded = NativeProtoWire.encode(fields)
        assertEquals(fields, NativeProtoWire.decode(encoded))
        assertEquals("3d78563412", encoded.takeLast(5).toByteArray().toHexString())
        assertEquals(emptyList(), NativeProtoWire.decode(ByteArray(0)))
        assertContentEquals(ByteArray(0), NativeProtoWire.encode(emptyList<Any>()))
        // 0a00 是一个空的长度前缀字段，不能被当成缺失字段或空字符串。
        val empty = NativeProtoWire.decode("0a00".hexToByteArray()).single()
        assertContentEquals(ByteArray(0), empty["value"] as ByteArray)
    }

    @Test
    fun `拒绝非法标记 截断的定长字段 超长变整数与长度溢出`() = runTest {
        for (hex in listOf(
            "00", "01", "0b", "0c", "0e", "0f", "808080801000", "08", "0880", "09ff", "0dffffff",
            "0a0200", "0a8080808010", "08ffffffffffffffffff02", "088080808080808080808000",
        )) {
            expectFailure("PARSE") { protobuf.call("decodeRaw", listOf(hex.hexToByteArray())) }
        }
        val field = mapOf("field" to 1, "type" to "varint", "value" to 0)
        for (change in listOf(
            "field" to 0, "field" to 536_870_912, "field" to 1.5, "type" to "group", "type" to "bytes",
            "value" to -1, "value" to 0.5, "value" to 9_007_199_254_740_992L,
            "value" to "18446744073709551616", "value" to "+1",
        )) {
            expectFailure("INVALID_ARGUMENT") { NativeProtoWire.encode(listOf(field + change)) }
        }
        expectFailure("INVALID_ARGUMENT") {
            NativeProtoWire.encode(listOf(mapOf("field" to 1, "type" to "fixed32", "value" to 0x1_0000_0000L)))
        }
    }

    @Test
    fun `字段数量和字节上限涵盖重复项与编码开销`() = runTest {
        val field = mapOf("field" to 1, "type" to "varint", "value" to 0)
        val max = NativeProtoWire.encode(List(16_384) { field })
        assertEquals(16_384, NativeProtoWire.decode(max).size)
        expectFailure("LIMIT_EXCEEDED") { NativeProtoWire.encode(List(16_385) { field }) }
        expectFailure("LIMIT_EXCEEDED") { NativeProtoWire.decode(max + byteArrayOf(8, 0)) }
        val full = ByteArray(NATIVE_BYTES_LIMIT)
        expectFailure("LIMIT_EXCEEDED") {
            NativeProtoWire.encode(listOf(mapOf("field" to 1, "type" to "bytes", "value" to full)))
        }
        expectFailure("LIMIT_EXCEEDED") { NativeBinary.call("bytes.concat", listOf(listOf(full, byteArrayOf(0)))) }
    }

    @Test
    fun `拼接空列表得到空字节 块内置换要求完整且无重复`() = runTest {
        val empty = NativeBinary.call("bytes.concat", listOf(emptyList<Any>()))
        assertContentEquals(ByteArray(0), empty as ByteArray)
        val data = byteArrayOf(1, 2, 3, 4)
        for (order in listOf(emptyList(), listOf(0, 1, 2), listOf(0, 2), listOf(1, 1), (0..256).toList())) {
            expectFailure("INVALID_ARGUMENT") { NativeBinary.call("bytes.permuteBlocks", listOf(data, order)) }
        }
    }

    private suspend fun expectFailure(code: String, action: suspend () -> Unit) {
        assertEquals(code, assertFailsWith<NativeCallError> { action() }.code)
    }
}
