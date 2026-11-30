package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.plugin.api.DanmakuComment
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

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
            "dandanplay-json" -> parseDandanplay(trimmed)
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
        val comments: List<DandanplayComment> = emptyList(),
    )

    @Serializable
    private data class DandanplayComment(
        val cid: Long? = null,
        val time: Double = 0.0,
        val mode: Int = 1,
        val color: Int = 0xFFFFFF,
        val text: String = "",
    )

    private fun parseDandanplay(text: String): List<DanmakuComment> {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val comments = when (root) {
            is JsonObject -> runCatching {
                json.decodeFromJsonElement(DandanplayResponse.serializer(), root).comments
            }.getOrElse { return emptyList() }

            is JsonArray -> runCatching {
                json.decodeFromJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(DandanplayComment.serializer()),
                    root,
                )
            }.getOrElse { return emptyList() }

            else -> return emptyList()
        }
        return comments.map { comment ->
            DanmakuComment(
                id = comment.cid?.toString(),
                timeMs = (comment.time * 1000).toLong(),
                mode = when (comment.mode) {
                    4 -> "bottom"
                    5 -> "top"
                    else -> "scroll"
                },
                color = comment.color,
                text = comment.text,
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
