package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.test.runTest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeBase64Test {
    private val standard = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    @Test
    fun `自定义表与 JDK 标准编码逐符号对应 支持空输入和全部尾块长度`() = runTest {
        val reverse = standard.reversed()
        for (size in listOf(0, 1, 2, 3, 256, 257, 258, 16_385)) {
            val data = ByteArray(size) { it.toByte() }
            val encoded = Base64.getEncoder().encodeToString(data)
            val custom = encoded.map { if (it == '=') '=' else reverse[standard.indexOf(it)] }.joinToString("")
            for (padding in listOf(null, true, false)) {
                val expected = if (padding == false) custom.trimEnd('=') else custom
                val config = mapOf("padding" to padding)
                assertEquals(expected, NativeBinary.call("codec.encodeBase64", listOf(data, reverse, config)))
                assertContentEquals(data, NativeBinary.call("codec.decodeBase64", listOf(expected, reverse, config)) as ByteArray)
            }
        }
    }

    @Test
    fun `字符按码点查表 禁用填充时等号也能表示数据`() = runTest {
        val table = "🌙星" + standard.drop(2)
        val data = byteArrayOf(0, 16, 1)
        assertEquals("🌙星🌙星", NativeBinary.call("codec.encodeBase64", listOf(data, table)))
        val normalized = listOf("🌙星\r\n🌙星", table, mapOf("ignoreWhitespace" to true))
        assertContentEquals(data, NativeBinary.call("codec.decodeBase64", normalized) as ByteArray)
        val custom = "=" + standard.drop(1)
        val config = mapOf("padding" to false)
        assertEquals("==", NativeBinary.call("codec.encodeBase64", listOf(byteArrayOf(0), custom, config)))
        assertContentEquals(byteArrayOf(0), NativeBinary.call("codec.decodeBase64", listOf("==", custom, config)) as ByteArray)
    }

    @Test
    fun `避免宽松解码吞掉表外字符 破损填充和非零尾位`() = runTest {
        for (value in listOf("A", "=AAA", "AA=A", "A===", "Zg=", "Zg===", "Zg==AA", "Z g==", "Zg!=", "Zh", "Zh==", "Zm9=", "-_8")) {
            expectFailure("PARSE", "codec.decodeBase64", value)
        }
        expectFailure("PARSE", "codec.decodeBase64", "Zg", standard, mapOf("padding" to true))
        expectFailure("PARSE", "codec.decodeBase64", "Zg==", standard, mapOf("padding" to false))
        for (alphabet in listOf("", standard.drop(1), standard + "=", "B" + standard.drop(1),
            "=" + standard.drop(1), "\ud800" + standard.drop(1), " " + standard.drop(1))) {
            expectFailure("INVALID_ARGUMENT", "codec.decodeBase64", "", alphabet, mapOf("ignoreWhitespace" to true))
        }
        expectFailure("INVALID_ARGUMENT", "codec.encodeBase64", byteArrayOf(), standard, mapOf("padding" to "false"))
        expectFailure("LIMIT_EXCEEDED", "codec.encodeBase64", ByteArray(NATIVE_BYTES_LIMIT / 4 * 3 + 1))
    }

    private suspend fun expectFailure(code: String, method: String, vararg args: Any) {
        val error = assertFailsWith<NativeCallError> { NativeBinary.call(method, args.toList()) }
        assertEquals(code, error.code)
    }
}
