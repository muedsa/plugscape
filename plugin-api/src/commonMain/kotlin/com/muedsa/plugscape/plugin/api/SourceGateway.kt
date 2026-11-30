package com.muedsa.plugscape.plugin.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * 以源 ID 为参数的插件内容能力契约。
 *
 * 作品 ID 由对应源解释。播放和弹幕使用从该源取得的完整剧集，以保留插件附带的数据。
 */
interface SourceGateway {

    suspend fun home(sourceId: String): HomeResult

    /** 按清单中的渠道 ID 读取 App 首页需要的媒体卡片。 */
    suspend fun getChannel(sourceId: String, channelId: String): ChannelContent

    suspend fun catalogConfig(sourceId: String): CatalogConfig

    /** 按筛选条件读取目录。后续请求应传回上一页的 [CatalogPage.next]。 */
    suspend fun catalog(
        sourceId: String,
        selection: Map<String, List<String>>,
        cursor: String? = null,
    ): CatalogPage

    /** 执行单源搜索，页码从 1 开始。 */
    suspend fun search(sourceId: String, query: String, page: Int = 1): SearchResult

    suspend fun getDetail(sourceId: String, mediaId: String): MediaDetail

    /** 将剧集和可选线路解析为播放器所需的地址及请求信息。 */
    suspend fun resolvePlay(
        sourceId: String,
        episode: Episode,
        lineId: String? = null,
        routeId: String? = null,
    ): PlaybackDescriptor

    /** 开播前返回当前剧集的静态弹幕。 */
    suspend fun getDanmaku(sourceId: String, episode: Episode): List<DanmakuComment> = emptyList()

    /** 收集时启动订阅，取消收集时释放插件的实时弹幕会话。 */
    fun getDanmakuStream(sourceId: String, episode: Episode): Flow<List<LiveDanmakuComment>> = emptyFlow()
}
