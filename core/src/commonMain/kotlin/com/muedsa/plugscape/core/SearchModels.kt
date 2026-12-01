package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.CardLayout
import com.muedsa.plugscape.plugin.api.MediaSummary
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.flow.Flow

/** 单个源完成一次搜索后的状态。返回空列表仍可以是 [SUCCESS]。 */
enum class SourceSearchStatus {
    SUCCESS,
    ERROR,
    NEEDS_AUTH,
    TIMEOUT,
    RATE_LIMITED,
}

/** 聚合搜索按源保留的一组结果。作品 ID 的含义由各源定义，跨源导航需要同时携带 [sourceId]。 */
data class SourceSearchResult(
    val sourceId: String,
    val sourceName: String,
    val status: SourceSearchStatus,
    val items: List<MediaSummary> = emptyList(),
    val error: String? = null,
    val authPage: PluginPageRef? = null,
    val hasMore: Boolean = false,
    val layout: CardLayout? = null,
    val title: String? = null,
)

/** 聚合搜索与插件内搜索共用来源状态、超时和错误映射。 */
interface SourceSearchGateway {
    /** 聚合搜索。传入来源 ID 时只重试该来源，仍遵守参与聚合搜索的设置。 */
    fun search(query: String, page: Int = 1, sourceId: String? = null): Flow<SourceSearchResult>

    /** 在指定插件内搜索，要求插件已启用并声明搜索能力。 */
    fun searchSource(sourceId: String, query: String, page: Int = 1): Flow<SourceSearchResult>
}
