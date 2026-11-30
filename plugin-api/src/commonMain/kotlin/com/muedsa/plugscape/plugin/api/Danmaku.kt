package com.muedsa.plugscape.plugin.api

import kotlinx.serialization.Serializable

/** 声明弹幕来源。自定义来源可分别启用静态批量加载和实时订阅。 */
@Serializable
data class DanmakuDescriptor(
    val type: String,
    val static: Boolean = false,
    val stream: Boolean = false,
    val episodeId: Long? = null,
    val matchTitle: String? = null,
    val matchEpisode: Int? = null,
) {
    /** 弹弹 Play 声明沿用插件的静态回调。 */
    val requestsStatic: Boolean get() = type == "dandanplay" || (type == "custom" && static)

    val requestsStream: Boolean get() = type == "custom" && stream
}

/**
 * 用于播放画面的单条弹幕。
 *
 * @property timeMs 应显示时对应的播放位置，单位为毫秒。
 * @property mode 显示方式，滚动、顶部和底部分别使用 `scroll`、`top` 和 `bottom`。
 * @property color RGB 颜色值。
 * @property size 基础字号，单位为 sp，使用正整数。省略时采用宿主的基础字号。
 */
@Serializable
data class DanmakuComment(
    val id: String? = null,
    val timeMs: Long,
    val mode: String = "scroll",
    val color: Int = 0xFFFFFF,
    val size: Int? = null,
    val text: String,
)

/** 实时弹幕由播放器按接收时的位置打时间戳，字号与 [DanmakuComment.size] 使用相同的规则。 */
@Serializable
data class LiveDanmakuComment(
    val id: String? = null,
    val mode: String = "scroll",
    val color: Int = 0xFFFFFF,
    val size: Int? = null,
    val text: String,
)
