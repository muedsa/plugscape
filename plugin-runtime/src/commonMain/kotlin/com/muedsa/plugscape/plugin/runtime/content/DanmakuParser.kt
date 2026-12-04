package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.plugin.api.DanmakuComment
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlin.math.roundToLong

/** 将站点 XML、弹弹 Play JSON 或宿主 JSON 转换为统一的毫秒时间轴。 */
object DanmakuParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 优先采用调用方指定的格式，否则按内容的首字符推断输入结构。 */
    fun parse(text: String, format: String? = null): List<DanmakuComment> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val resolved = format?.lowercase() ?: when {
            trimmed.startsWith("<") -> "bilibili-xml"
            trimmed.startsWith("[") -> "simple-json"
            else -> "dandanplay-json"
        }
        return when (resolved) {
            "bilibili-xml" -> parseBilibiliXml(trimmed)
            "dandanplay-json" -> runCatching { parseDandanplay(trimmed) }.getOrDefault(emptyList())
            else -> parseSimple(trimmed)
        }
    }

    private fun parseBilibiliXml(text: String): List<DanmakuComment> {
        val regex = Regex("""<d\s+p="([^"]*)"[^>]*>(.*?)</d>""", RegexOption.DOT_MATCHES_ALL)
        return regex.findAll(text).mapNotNull { match ->
            val attributes = match.groupValues[1].split(',')
            val seconds = attributes.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
            val mode = when (attributes.getOrNull(1)?.toIntOrNull()) {
                4 -> "bottom"
                5 -> "top"
                else -> "scroll"
            }
            DanmakuComment(
                timeMs = (seconds * 1000).toLong(),
                mode = mode,
                color = attributes.getOrNull(3)?.toIntOrNull() ?: 0xFFFFFF,
                size = attributes.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 },
                text = unescape(match.groupValues[2]),
            )
        }.toList()
    }

    @Serializable
    private data class DandanplayResponse(
        val success: Boolean? = null,
        val errorCode: Int = 0,
        val count: Int? = null,
        val comments: JsonArray? = null,
    )

    @Serializable
    private data class DandanplayComment(
        val cid: Long? = null,
        val time: Double = 0.0,
        val mode: Int = 1,
        val color: Int = 0xFFFFFF,
        val text: String = "",
        val p: String? = null,
        val m: String? = null,
    )

    /** 官方下载接口返回 p/m。保留展开字段的解析，供已有输入格式使用。 */
    internal fun parseDandanplay(text: String): List<DanmakuComment> {
        val root = json.parseToJsonElement(text)
        val comments = when (root) {
            is JsonObject -> {
                val response = json.decodeFromJsonElement<DandanplayResponse>(root)
                check(response.success != false && response.errorCode == 0) { "弹弹play弹幕查询失败" }
                response.comments ?: if (response.count == 0) JsonArray(emptyList()) else error("弹幕响应缺少列表")
            }
            is JsonArray -> root
            else -> error("弹幕响应格式无效")
        }
        return comments.mapNotNull { item ->
            val comment = runCatching { json.decodeFromJsonElement<DandanplayComment>(item) }.getOrNull()
                ?: return@mapNotNull null
            val parameters = comment.p?.split(',', limit = 4)
            val time = if (parameters == null) comment.time else parameters.first().toDoubleOrNull()
            if (time == null || !time.isFinite() || time < 0.0 || time >= Long.MAX_VALUE / 1000.0) {
                return@mapNotNull null
            }
            val message = comment.m ?: comment.text
            if (message.isBlank()) return@mapNotNull null
            val mode = if (parameters == null) comment.mode else parameters.getOrNull(1)?.toIntOrNull()
            val color = if (parameters == null) comment.color else parameters.getOrNull(2)?.toIntOrNull()
            DanmakuComment(
                id = comment.cid?.toString(),
                timeMs = (time * 1000).roundToLong(),
                mode = when (mode) {
                    4 -> "bottom"
                    5 -> "top"
                    else -> "scroll"
                },
                color = color?.takeIf { it in 0..0xFFFFFF } ?: 0xFFFFFF,
                text = message,
            )
        }
    }

    private fun parseSimple(text: String): List<DanmakuComment> {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        return when (root) {
            is JsonArray -> runCatching {
                json.decodeFromJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(DanmakuComment.serializer()),
                    root,
                )
            }.getOrThrow()

            is JsonObject -> runCatching {
                root["comments"]?.let { json.decodeFromJsonElement<List<DanmakuComment>>(it) }.orEmpty()
            }.getOrElse { error("invalid danmaku payload: ${it.message}") }

            else -> emptyList()
        }
    }

    private fun unescape(value: String): String = value
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
}
