package com.muedsa.plugscape.plugin.api

import kotlinx.serialization.Serializable

/** 清单中的可订阅渠道。ID 在同一插件内唯一，插件更新时用它恢复用户的订阅。 */
@Serializable
data class PluginChannel(
    val id: String,
    val title: String,
)

/** 宿主按插件和渠道 ID 保存订阅，同名渠道也能独立排序和加载。 */
@Serializable
data class ChannelRef(
    val sourceId: String,
    val channelId: String,
)

/** 一个渠道的媒体卡片与整组排版建议，标题和 ID 从清单读取。 */
@Serializable
data class ChannelContent(
    val items: List<MediaSummary>,
    val layout: CardLayout? = null,
    val aspect: Double? = null,
)
