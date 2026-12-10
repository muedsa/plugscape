package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.DanmakuDescriptor
import com.muedsa.plugscape.plugin.api.DanmakuMatch

/** 使用现有进度键识别单集，只有插件明确声明的跨线路身份才共享绑定。 */
data class DandanplayBindingKey(
    val sourceId: String,
    val mediaId: String,
    val episode: EpisodeProgressKey,
)

data class DandanplayEpisode(
    val id: Long,
    val title: String,
    val number: String? = null,
    val season: String? = null,
)

/** anime 搜索带剧集，TMDB 搜索返回作品，展开时再查询它的剧集。 */
data class DandanplayWork(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val episodes: List<DandanplayEpisode>? = null,
)

data class DandanplaySearchResult(
    val works: List<DandanplayWork>,
    val hasMore: Boolean = false,
)

/** 主标题优先。自动匹配与手动选择共用查询词顺序及空白、重复值的处理。 */
fun dandanplaySearchTitles(title: String, aliases: List<String>): List<String> =
    (listOf(title) + aliases).map(String::trim).filter { it.length >= 2 }.distinct()

/** 应用宿主的弹幕入口，底层认证凭据不属于此契约。 */
interface DandanplayGateway {
    suspend fun readBinding(key: DandanplayBindingKey): Long?

    suspend fun saveBinding(key: DandanplayBindingKey, episodeId: Long)

    suspend fun search(match: DanmakuMatch): DandanplaySearchResult

    suspend fun episodes(work: DandanplayWork): List<DandanplayEpisode>

    /** 只有作品名和集数都匹配且结果唯一时自动选中。 */
    suspend fun matchEpisode(hint: DanmakuMatch): Long?

    suspend fun comments(episodeId: Long): List<DanmakuComment>

    /** 用户为当前剧集选过弹幕库时优先使用该绑定，再尝试插件提供的编号和搜索提示。 */
    suspend fun commentsFor(
        descriptor: DanmakuDescriptor,
        bindingKey: DandanplayBindingKey? = null,
    ): List<DanmakuComment> {
        val episodeId = bindingKey?.let { readBinding(it) }
            ?: descriptor.episodeId?.takeIf { it > 0 }
            ?: descriptor.match?.let { matchEpisode(it) }
            ?: return emptyList()
        return comments(episodeId)
    }
}
