package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.roundToLong

/** 只提取插件选流和判断时长所需的清单信息。不会加载 URI，也不会推断站点的清晰度分组规则。 */
internal object NativeHls {
    private const val MAX_LINE = 65_536
    private const val MAX_SEGMENTS = 16_384
    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
    private val decimal = Regex("[0-9]+(?:\\.[0-9]+)?")
    private val resolution = Regex("([0-9]+)[xX]([0-9]+)")
    private val attributeName = Regex("[a-zA-Z0-9_-]+")

    suspend fun parse(args: List<Any?>): NativeObject {
        val text = args.firstOrNull().nativeString("text")
        val options = args.getOrNull(1)?.nativeObject("options").orEmpty()
        val base = options["baseUrl"]?.nativeString("baseUrl")?.let {
            if (it.length > MAX_LINE) nativeLimit("HLS 基准地址过长")
            it.toHttpUrlOrNull() ?: nativeArgument("baseUrl 应为 HTTP 或 HTTPS 地址")
        }
        return Parser(base, options.optionalBoolean("includeSegments", true)).parse(text)
    }

    private fun malformed(reason: String): Nothing = throw NativeCallError("PARSE", reason)

    /** CODECS、NAME 和站点扩展属性经常带逗号。只在引号外分割，并保留未经类型转换的原值。 */
    private fun attributes(text: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var start = 0
        var quoted = false
        for (i in 0..text.length) {
            if (i < text.length) {
                if (text[i] == '"') quoted = !quoted
                if (quoted || text[i] != ',') continue
            }
            if (quoted) malformed("HLS 属性引号未闭合")
            val pair = text.substring(start, i).trim()
            val key = pair.substringBefore('=').trim()
            val raw = pair.substringAfter('=', "").trim()
            if (!attributeName.matches(key) || raw.isEmpty() || key in result) malformed("HLS 属性无效或重复")
            val value = raw.removeSurrounding("\"")
            if ('"' in value) malformed("HLS 属性引号无效")
            if (result.size >= 128) nativeLimit("单行 HLS 属性超过 128 项")
            result[key] = value
            start = i + 1
        }
        return result
    }

    private class Parser(private val base: HttpUrl?, private val includeSegments: Boolean) {
        private val variants = mutableListOf<NativeObject>()
        private val tracks = mutableListOf<NativeObject>()
        private val segments = mutableListOf<NativeObject>()
        private var master = false
        private var media = false
        private var ended = false
        private var discontinuity = false
        private var pendingVariant: Map<String, String>? = null
        private var pendingDuration: Long? = null
        private var title = ""
        private var count = 0
        private var durationUs = 0L
        private var urlBudget = NATIVE_BYTES_LIMIT
        private var attributeBudget = 16_384
        private var codecBudget = 16_384

        suspend fun parse(text: String): NativeObject {
            val lines = text.lineSequence().iterator()
            val first = lines.next()
            if (first.length > MAX_LINE) nativeLimit("HLS 清单行过长")
            if (first.removePrefix("\uFEFF").trim() != "#EXTM3U") malformed("缺少 #EXTM3U 清单头")
            val context = currentCoroutineContext()
            for (raw in lines) {
                context.ensureActive()
                if (raw.length > MAX_LINE) nativeLimit("HLS 清单行过长")
                val line = raw.trim()
                when {
                    line.isEmpty() -> continue
                    line.startsWith("#EXT-X-STREAM-INF:") -> pendingVariant = masterAttributes(line)
                    line.startsWith("#EXT-X-MEDIA:") -> track(masterAttributes(line))
                    line.startsWith("#EXTINF:") -> startSegment(line.substringAfter(':'))
                    line == "#EXT-X-ENDLIST" -> {
                        markMedia()
                        ended = true
                    }
                    line == "#EXT-X-DISCONTINUITY" -> {
                        markMedia()
                        discontinuity = true
                    }
                    line.startsWith("#EXT-X-TARGETDURATION:") || line.startsWith("#EXT-X-MEDIA-SEQUENCE:") ||
                        line.startsWith("#EXT-X-PLAYLIST-TYPE:") -> markMedia()
                    line.startsWith('#') -> continue
                    else -> {
                        val attrs = pendingVariant
                        if (attrs != null) {
                            variants += variant(attrs, resolve(line))
                            pendingVariant = null
                        } else finishSegment(line)
                    }
                }
            }
            if (pendingVariant != null || pendingDuration != null) malformed("HLS 清单缺少对应的 URI")
            if (master) return mapOf("type" to "master", "variants" to variants, "audioTracks" to tracks)
            if (!media) malformed("清单中没有可识别的 HLS 标签")
            return buildMap {
                put("type", "media")
                put("live", !ended)
                put("durationMs", (durationUs + 500) / 1000)
                put("segmentCount", count)
                if (includeSegments) put("segments", segments)
            }
        }

        private fun resolve(uri: String): String {
            if (uri.isBlank()) malformed("HLS 地址为空")
            // HttpUrl 对 ?query 保留当前文件名，也不会把签名中的 %2F 再转义为 %252F。
            val url = if (base == null) uri else base.resolve(uri)?.toString() ?: malformed("HLS 地址无效")
            // 同一个长 baseUrl 可能扩展出大量完整地址，构造清单时即限制，不能只依赖交付 JS 时检查。
            urlBudget -= url.length
            if (urlBudget < 0) nativeLimit("HLS 地址总长度超过 8 MiB")
            return url
        }

        private fun masterAttributes(line: String): Map<String, String> {
            if (media || pendingVariant != null) malformed("HLS 主清单与媒体标签混用或变体缺少 URI")
            master = true
            if (variants.size + tracks.size >= NATIVE_BATCH_LIMIT) nativeLimit("HLS 变体和音轨超过 4096 项")
            val attrs = attributes(line.substringAfter(':'))
            attributeBudget -= attrs.size
            if (attributeBudget < 0) nativeLimit("HLS 属性总数超过 16384 项")
            return attrs
        }

        private fun track(attrs: Map<String, String>) {
            if (attrs["TYPE"] != "AUDIO") return
            tracks += buildMap<String, Any?> {
                put("groupId", attrs["GROUP-ID"]?.takeIf { it.isNotBlank() } ?: malformed("音轨缺少 GROUP-ID"))
                put("name", attrs["NAME"]?.takeIf { it.isNotBlank() } ?: malformed("音轨缺少 NAME"))
                attrs["LANGUAGE"]?.let { put("language", it) }
                attrs["URI"]?.let { put("url", resolve(it)) }
                put("isDefault", attrs["DEFAULT"] == "YES")
                put("autoSelect", attrs["AUTOSELECT"] == "YES")
                put("attributes", attrs)
            }
        }

        private fun variant(attrs: Map<String, String>, url: String): NativeObject = buildMap {
            put("url", url)
            put("attributes", attrs)
            attrs["RESOLUTION"]?.let(resolution::matchEntire)?.let { match ->
                val width = match.groupValues[1].toIntOrNull()
                val height = match.groupValues[2].toIntOrNull()
                if (width != null && height != null && width > 0 && height > 0) {
                    put("width", width)
                    put("height", height)
                }
            }
            attrs["BANDWIDTH"]?.toLongOrNull()?.takeIf { it in 1..MAX_SAFE_INTEGER }?.let { put("bandwidth", it) }
            attrs["FRAME-RATE"]?.takeIf(decimal::matches)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
                ?.let { put("frameRate", it) }
            attrs["AUDIO"]?.let { put("audioGroupId", it) }
            attrs["CODECS"]?.let {
                // 一个属性会再展开为多个 JS 值，不能只按原始属性个数估算对象大小。
                val count = it.count { char -> char == ',' } + 1
                codecBudget -= count
                if (count > 128 || codecBudget < 0) nativeLimit("HLS 编码项数量超限")
                put("codecs", it.split(',').map(String::trim).filter(String::isNotEmpty))
            }
        }

        private fun markMedia() {
            if (master) malformed("HLS 主清单与媒体标签混用")
            media = true
        }

        private fun startSegment(info: String) {
            markMedia()
            if (pendingDuration != null) malformed("HLS 分片缺少 URI")
            val seconds = info.substringBefore(',').trim().takeIf(decimal::matches)?.toDoubleOrNull()
                ?: malformed("HLS 分片时长无效")
            // 先以微秒累加，避免逐个分片取整到毫秒时在长视频上产生明显偏差。
            val micros = (seconds * 1_000_000).roundToLong()
            if (micros > MAX_SAFE_INTEGER - durationUs) nativeLimit("HLS 累计时长过大")
            pendingDuration = micros
            title = info.substringAfter(',', "").trim()
        }

        private fun finishSegment(uri: String) {
            val micros = pendingDuration ?: malformed("HLS 地址前缺少分片或变体标签")
            if (++count > (if (includeSegments) MAX_SEGMENTS else NATIVE_ITEMS_LIMIT)) nativeLimit("HLS 分片数量超限")
            durationUs += micros
            if (includeSegments) segments += buildMap<String, Any?> {
                put("url", resolve(uri))
                put("durationMs", (micros + 500) / 1000)
                if (title.isNotEmpty()) put("title", title)
                if (discontinuity) put("discontinuity", true)
            }
            pendingDuration = null
            discontinuity = false
        }
    }
}
