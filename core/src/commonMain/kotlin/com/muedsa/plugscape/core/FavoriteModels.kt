package com.muedsa.plugscape.core

import kotlinx.coroutines.flow.Flow

/** 来源和作品 ID 共同标识收藏。保存展示快照供插件收藏页直接使用。 */
data class FavoriteMedia(
    val sourceId: String,
    val sourceName: String,
    val mediaId: String,
    val title: String,
    val coverUrl: String? = null,
    val subtitle: String? = null,
    val addedAt: Long = 0,
    val coverAspect: Double? = null,
    val coverHeaders: Map<String, String> = emptyMap(),
)

interface FavoriteStore {
    /** 按收藏时间倒序读取记录。插件页传入来源 ID，只读取该插件的收藏。 */
    fun favorites(sourceId: String? = null): Flow<List<FavoriteMedia>>

    fun contains(sourceId: String, mediaId: String): Flow<Boolean>

    /** 根据仓库中的当前状态原子地添加或移除收藏。 */
    suspend fun toggle(media: FavoriteMedia)

    suspend fun remove(sourceId: String, mediaId: String)
}
