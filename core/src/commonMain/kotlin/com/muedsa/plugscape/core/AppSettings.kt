package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.ChannelRef

/**
 * 交给共享界面的应用设置快照，由 Android 和桌面各自持久化。
 *
 * 加速开关和地址分开保存，重新启用时可以沿用原来的配置。
 * [homePluginOrder] 按插件 ID 保存首页入口顺序，未配置的插件排在已配置的入口之后。
 * [homeChannelSubscriptions] 同时保存首页渠道的订阅状态和展示顺序。
 */
data class AppSettings(
    val danmaku: DanmakuSettings = DanmakuSettings(),
    val skipSegmentsEnabled: Boolean = false,
    val globalSearch: Boolean = true,
    val developerMode: Boolean = false,
    val autoCheckUpdates: Boolean = true,
    val allowBetaUpdates: Boolean = false,
    val githubAcceleratorEnabled: Boolean = false,
    val githubAcceleratorPrefix: String = "https://gh-proxy.org/",
    val npmMirrorEnabled: Boolean = false,
    val npmRegistry: String = "https://registry.npmmirror.com",
    val homePluginOrder: List<String> = emptyList(),
    val homeChannelSubscriptions: List<ChannelRef> = emptyList(),
)

/** 弹幕设置使用整数百分比，界面、持久化与播放器共用同一组数值。 */
data class DanmakuSettings(
    val scalePercent: Int = 100,
    val screenPercent: Int = 75,
    val opacityPercent: Int = 100,
) {
    val visible: Boolean get() = screenPercent > 0 && opacityPercent > 0

    companion object {
        val ScaleRange = 10..250
        val PercentRange = 0..100
    }
}
