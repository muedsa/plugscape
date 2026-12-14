package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.Base64.PaddingOption

/** 复用 Kotlin 标准库的位运算和严格尾块检查。自定义表只负责符号映射，不在 JS 中逐字节拼接字符串。 */
internal object NativeBase64 {
    private const val STANDARD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL_SAFE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private const val WHITESPACE = " \t\r\n\u000c"

    suspend fun call(encode: Boolean, args: List<Any?>): Any {
        val alphabet = args.getOrNull(1)?.nativeString("alphabet") ?: STANDARD
        val options = args.getOrNull(2)?.nativeObject("options")
        val padding = when (options?.get("padding")) {
            null -> PaddingOption.PRESENT_OPTIONAL
            true -> PaddingOption.PRESENT
            false -> PaddingOption.ABSENT
            else -> nativeArgument("padding 必须是布尔值")
        }
        val ignoreWhitespace = when (options?.get("ignoreWhitespace")) {
            null, false -> false
            true -> true
            else -> nativeArgument("ignoreWhitespace 必须是布尔值")
        }
        // 两个标准表直接交给标准库。需要忽略换行时也走映射，避免 MIME 解码器吞掉其他非法字符。
        val preset = when {
            !encode && ignoreWhitespace -> null
            alphabet == STANDARD -> Base64.Default
            alphabet == URL_SAFE -> Base64.UrlSafe
            else -> null
        }
        val table = if (preset == null) {
            Alphabet(alphabet, padding != PaddingOption.ABSENT, ignoreWhitespace)
        } else null
        val codec = (preset ?: Base64.Default).withPadding(padding)
        if (encode) {
            val bytes = args.firstOrNull().nativeBytes("data")
            // 8 MiB 是桥接结果上限，先检查膨胀后的符号数，避免分配必然不能返回的大数组。
            if (bytes.size > NATIVE_BYTES_LIMIT / 4 * 3) nativeLimit("Base64 编码结果超过 8 MiB")
            return table?.encode(codec.encodeToByteArray(bytes)) ?: codec.encode(bytes)
        }
        val text = args.firstOrNull().nativeString("text")
        return try {
            table?.decode(codec, text) ?: codec.decode(text)
        } catch (_: IllegalArgumentException) {
            // 标准库异常可能包含原文中的字符和偏移量，不向插件或日志回传。
            invalidData()
        }
    }

    private fun invalidData(): Nothing = throw NativeCallError("PARSE", "Base64 数据与字符表或填充规则不匹配")

    /** ASCII 表用数组直接查找。非 ASCII 字符按 Unicode 码点处理，避免拆开代理对。 */
    private class Alphabet(value: String, padded: Boolean, private val ignoreWhitespace: Boolean) {
        private val forward = IntArray(128)
        private val reverse = IntArray(128) { -1 }
        private val extra = mutableMapOf<Int, Int>()

        init {
            if (value.length !in 64..128 || value.codePointCount(0, value.length) != 64) {
                nativeArgument("Base64 字符表必须恰好包含 64 个字符")
            }
            var offset = 0
            for (symbol in STANDARD) {
                val point = value.codePointAt(offset)
                offset += Character.charCount(point)
                if (point in 0xd800..0xdfff) nativeArgument("Base64 字符表包含无效的 Unicode 字符")
                if (point == '='.code && padded) nativeArgument("启用填充时字符表不能包含等号")
                if (point < 128 && ignoreWhitespace && point.toChar() in WHITESPACE) {
                    nativeArgument("忽略空白时字符表不能包含被忽略的空白字符")
                }
                if (lookup(point) >= 0) nativeArgument("Base64 字符表不能有重复字符")
                forward[symbol.code] = point
                if (point < 128) reverse[point] = symbol.code else extra[point] = symbol.code
            }
            if (padded) {
                forward['='.code] = '='.code
                reverse['='.code] = '='.code
            }
        }

        private fun lookup(point: Int): Int = if (point < 128) reverse[point] else extra[point] ?: -1

        suspend fun encode(symbols: ByteArray): String {
            val context = currentCoroutineContext()
            if (extra.isEmpty()) {
                // 最常见的置换表可原地替换标准库生成的 ASCII 字节，不需要第二份映射缓冲区。
                for (i in symbols.indices) {
                    if (i and 8191 == 0) context.ensureActive()
                    symbols[i] = forward[symbols[i].toInt()].toByte()
                }
                return symbols.toString(Charsets.US_ASCII)
            }
            val out = StringBuilder(symbols.size)
            for (i in symbols.indices) {
                if (i and 8191 == 0) context.ensureActive()
                val point = forward[symbols[i].toInt()]
                // 桥对字符串按 UTF-16 长度计费，补充平面字符占两个位置。
                if (out.length > NATIVE_BYTES_LIMIT - Character.charCount(point)) nativeLimit("Base64 编码结果超过 8 MiB")
                out.appendCodePoint(point)
            }
            return out.toString()
        }

        suspend fun decode(codec: Base64, text: String): ByteArray {
            val context = currentCoroutineContext()
            val symbols = ByteArray(text.length)
            var offset = 0
            var count = 0
            var nextCheck = 0
            while (offset < text.length) {
                // 代理对会让 offset 一次前进两位，因此不能只在 8192 的整数倍检查取消。
                if (offset >= nextCheck) {
                    context.ensureActive()
                    nextCheck = offset + 8192
                }
                val point = text.codePointAt(offset)
                offset += Character.charCount(point)
                if (ignoreWhitespace && point < 128 && point.toChar() in WHITESPACE) continue
                val symbol = lookup(point)
                if (symbol < 0) invalidData()
                symbols[count++] = symbol.toByte()
            }
            return codec.decode(symbols, 0, count)
        }
    }
}
