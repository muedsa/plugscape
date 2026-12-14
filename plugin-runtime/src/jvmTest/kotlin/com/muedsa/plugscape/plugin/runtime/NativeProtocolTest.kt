package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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

    @Test
    fun `字段提取按位转换有符号数和浮点值并保留字节与布尔值`() = runTest {
        val packet = (
            "08ffffffffffffffffff0110ffffffffffffffffff01180321ffffffffffffffff" +
                "2dffffffff31000000000000f83f380142020102"
            ).hexToByteArray()
        val fields = listOf("int32", "int64", "sint64", "sfixed64", "sfixed32", "double", "bool", "bytes")
            .mapIndexed { index, type -> type to mapOf("field" to index + 1, "type" to type) }.toMap()
        val result = NativeProtoWire.extract(packet, fields)
        assertEquals(-1, result["int32"])
        assertEquals("-1", result["int64"])
        assertEquals("-2", result["sint64"])
        assertEquals("-1", result["sfixed64"])
        assertEquals(-1, result["sfixed32"])
        assertEquals(1.5, result["double"])
        assertEquals(true, result["bool"])
        assertContentEquals(byteArrayOf(1, 2), result["bytes"] as ByteArray)
    }

    @Test
    fun `批次数量和原始字段总量均不可拆分绕过`() = runTest {
        val empty = ByteArray(0)
        val items = List(4097) { empty }
        expectFailure("LIMIT_EXCEEDED") { protobuf.call("decodeRawBatch", listOf(items)) }
        expectFailure("LIMIT_EXCEEDED") { NativeDom().call("cleanTextBatch", listOf(items)) }
        expectFailure("LIMIT_EXCEEDED") { NativeCrypto.call("decryptBatch", listOf(ByteArray(32), items)) }
        val full = ByteArray(16_384 * 2) { if (it % 2 == 0) 8 else 0 }
        expectFailure("LIMIT_EXCEEDED") { NativeProtoWire.decodeBatch(listOf(full, byteArrayOf(8, 0))) }
        // 前两项填充后恰好 8 MiB，第三项空明文也会产生一整块 PKCS#7 填充。
        val data = ByteArray(NATIVE_BYTES_LIMIT / 2 - 1)
        val item = mapOf("cipher" to mapOf("name" to "AES-ECB"), "data" to data)
        expectFailure("LIMIT_EXCEEDED") {
            NativeCrypto.call("encryptBatch", listOf(ByteArray(16), listOf(item, item, item + ("data" to empty))))
        }
    }

    @Test
    fun `嵌套消息和 packed 子区间必须独立完整并遵守提取预算`() = runTest {
        val field = mapOf("field" to 1, "type" to "string")
        val nested = mapOf("child" to mapOf("field" to 1, "type" to "message", "fields" to mapOf("s" to field)))
        val packed = mapOf("array" to mapOf("field" to 1, "type" to "fixed32", "repeated" to true))
        // 截断处后还有其他字段。解码器不能借用外层消息的字节补齐子消息。
        for ((rules, hex) in listOf(nested to "0a020a011002", packed to "0a030102031002")) {
            expectFailure("PARSE") { protobuf.call("extract", listOf(hex.hexToByteArray(), rules)) }
        }
        expectFailure("INVALID_ARGUMENT") {
            NativeProtoWire.extract(ByteArray(0), mapOf("a" to field, "b" to field))
        }
        expectFailure("LIMIT_EXCEEDED") {
            NativeProtoWire.extract(ByteArray(0), (1..257).associate { "k$it" to (field + ("field" to it)) })
        }
        val tooMany = NativeProtoWire.encode(listOf(mapOf("field" to 1, "type" to "bytes", "value" to ByteArray(16384))))
        expectFailure("LIMIT_EXCEEDED") {
            NativeProtoWire.extract(tooMany, mapOf("a" to mapOf("field" to 1, "type" to "uint32", "repeated" to true)))
        }
    }

    @Test
    fun `长清单可以仅取摘要但地址展开和编码列表仍受限制`() = runTest {
        val text = "#EXTM3U\n" + "#EXTINF:1,\na\n".repeat(16_385)
        expectFailure("PARSE") { NativeHls.parse(listOf("")) }
        expectFailure("LIMIT_EXCEEDED") { NativeHls.parse(listOf("#EXTM3U" + " ".repeat(65536))) }
        expectFailure("LIMIT_EXCEEDED") { NativeHls.parse(listOf(text)) }
        val summary = NativeHls.parse(listOf(text, mapOf("includeSegments" to false)))
        assertEquals(16_385, summary["segmentCount"])
        assertEquals(16_385_000L, summary["durationMs"])
        assertEquals(false, summary.containsKey("segments"))
        val base = "https://example.test/" + "a".repeat(64_000) + "/index.m3u8"
        val many = "#EXTM3U\n" + "#EXTINF:1,\na\n".repeat(140)
        expectFailure("LIMIT_EXCEEDED") { NativeHls.parse(listOf(many, mapOf("baseUrl" to base))) }
        val codecs = List(128) { "a" }.joinToString(",")
        val variants = "#EXTM3U\n" + "#EXT-X-STREAM-INF:CODECS=\"$codecs\"\nv.m3u8\n".repeat(129)
        expectFailure("LIMIT_EXCEEDED") { NativeHls.parse(listOf(variants)) }
        for (line in listOf("#EXTINF:-1,", "#EXTINF:NaN,", "#EXT-X-STREAM-INF:CODECS=\"missing", "#EXT-X-STREAM-INF:A=1,A=2")) {
            expectFailure("PARSE") { NativeHls.parse(listOf("#EXTM3U\n$line\nv")) }
        }
    }

    @Test
    fun `每一处半包续接都还原原始数据并且限制超大包和批次`() = runTest {
        val options = mapOf("headerSize" to 2, "lengthType" to "uint8", "headerLength" to mapOf("offset" to 1, "type" to "uint8"))
        val stream = "0503ab12340202".hexToByteArray()
        suspend fun split(data: ByteArray) = NativeBinary.call("bytes.splitFrames", listOf(data, options)).nativeObject("result")
        for (cut in 0..stream.size) {
            val first = split(stream.copyOfRange(0, cut))
            val second = split(first["remaining"].nativeBytes("remaining") + stream.copyOfRange(cut, stream.size))
            val frames = first["frames"].nativeList("frames") + second["frames"].nativeList("frames")
            assertEquals(2, frames.size)
            assertContentEquals("0503ab".hexToByteArray(), frames[0].nativeObject("frame")["header"].nativeBytes("header"))
            assertContentEquals("1234".hexToByteArray(), frames[0].nativeObject("frame")["body"].nativeBytes("body"))
            assertContentEquals(ByteArray(0), frames[1].nativeObject("frame")["body"].nativeBytes("body"))
            assertContentEquals(ByteArray(0), second["remaining"].nativeBytes("remaining"))
        }
        expectFailure("LIMIT_EXCEEDED") { split(ByteArray(4097 * 2) { 2 }) }
        expectFailure("PARSE") { split(byteArrayOf(4, 1)) }
        // 第一种只有长度字段，已知最短包头也放不下。第二种需要读完动态长度才知道超限。
        val config = options + mapOf("lengthIncludesHeader" to false, "maxFrameSize" to 5)
        for (prefix in listOf(byteArrayOf(4), byteArrayOf(3, 3))) {
            expectFailure("LIMIT_EXCEEDED") { NativeBinary.call("bytes.splitFrames", listOf(prefix, config)) }
        }
    }

    @Test
    fun `口令派生拒绝超大工作量并尊重已取消的调用`() = runTest {
        val options = mapOf("length" to 32, "iterations" to 1, "salt" to ByteArray(0))
        suspend fun derive(config: NativeObject) = NativeCrypto.call("pbkdf2", listOf("SHA-256", ByteArray(0), config))
        expectFailure("INVALID_ARGUMENT") { derive(options + ("iterations" to 1.5)) }
        expectFailure("INVALID_ARGUMENT") { derive(options + ("iterations" to 0)) }
        expectFailure("LIMIT_EXCEEDED") { derive(options + ("salt" to ByteArray(65_537))) }
        expectFailure("LIMIT_EXCEEDED") { derive(options + mapOf("iterations" to Int.MAX_VALUE, "length" to 1024)) }
        launch {
            cancel()
            assertFailsWith<CancellationException> { derive(options) }
        }.join()
    }

    private suspend fun expectFailure(code: String, action: suspend () -> Unit) {
        assertEquals(code, assertFailsWith<NativeCallError> { action() }.code)
    }
}
