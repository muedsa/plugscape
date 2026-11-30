package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.plugin.api.MediaDetail
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.api.SearchResult
import kotlinx.serialization.json.Json

data class SmokeResult(
    val searchTitle: String,
    val detailTitle: String,
    val playUrl: String,
)

/**
 * 运行时冒烟检查。在同一 [PluginSession] 内加载示例插件，依次调用搜索、详情和播放地址解析，
 * 验证 SDK 注入、方法调用和 JSON 到 Kotlin 模型的转换。
 */
class PluginRuntimeSmoke(
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    },
) {

    suspend fun run(): SmokeResult {
        val session = PluginSession(
            pluginId = "sample",
            entrySource = SAMPLE_PLUGIN,
            permissions = setOf(PluginPermission.STORAGE),
        )
        try {
            session.initialize()

            val searchJson = session.call("search", """["测试"]""")
            val detailJson = session.call("getDetail", """["m1"]""")
            val detail = json.decodeFromString<MediaDetail>(detailJson)
            val episode = detail.playSources.single().episodes.single()
            val playJson = session.call("resolvePlay", json.encodeToString(listOf(episode)))

            return SmokeResult(
                searchTitle = json.decodeFromString<SearchResult>(searchJson).items.firstOrNull()?.title.orEmpty(),
                detailTitle = detail.title,
                playUrl = json.decodeFromString<PlaybackDescriptor>(playJson).url,
            )
        } finally {
            session.close()
        }
    }
}
