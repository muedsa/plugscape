package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.ChannelRef
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * 交给共享界面的应用设置快照，由 Android 和桌面各自持久化。
 *
 * 加速开关和地址分开保存，重新启用时可以沿用原来的配置。
 * [homePluginOrder] 按插件 ID 保存首页入口顺序，未配置的插件排在已配置的入口之后。
 * [homeChannelSubscriptions] 同时保存首页渠道的订阅状态和展示顺序。
 */
data class AppSettings(
    val danmaku: DanmakuSettings = DanmakuSettings(),
    val skipSegmentsEnabled: Boolean = true,
    val globalSearch: Boolean = true,
    val developerMode: Boolean = false,
    val autoCheckUpdates: Boolean = true,
    val autoCheckAppUpdates: Boolean = true,
    val allowBetaUpdates: Boolean = false,
    val httpDebugLogging: Boolean = false,
    val githubAcceleratorEnabled: Boolean = false,
    val githubAcceleratorPrefix: String = "https://gh-proxy.org/",
    val npmMirrorEnabled: Boolean = false,
    val npmRegistry: String = "https://registry.npmmirror.com",
    val homePluginOrder: List<String> = emptyList(),
    val homeChannelSubscriptions: List<ChannelRef> = emptyList(),
    val pluginExecution: PluginExecutionSettings = PluginExecutionSettings.Default,
    val desktopPlayback: DesktopPlaybackSettings = DesktopPlaybackSettings(),
) {
    /** 删除插件时，同时移除首页入口的排序和该插件的渠道订阅。 */
    fun withoutHomePlugin(pluginId: String): AppSettings = copy(
        homePluginOrder = homePluginOrder.filterNot { it == pluginId },
        homeChannelSubscriptions = homeChannelSubscriptions.filterNot { it.sourceId == pluginId },
    )
}

/** 着色器按用户输入的顺序保存相对文件名，播放器载入时解析为本机路径。 */
data class DesktopPlaybackSettings(
    val hardwareDecoding: Boolean = false,
    val shaderFiles: List<String> = emptyList(),
) {
    companion object {
        fun parseShaderFiles(text: String): List<String> = text.split(';').map(String::trim).filter(String::isNotEmpty)
    }
}

/** 宿主的等待时限与 Vibe 的解释器步数独立计算。持久化使用秒和百万步，0 解除对应限制。 */
data class PluginExecutionSettings(
    val timeoutSeconds: Int = 30,
    val maxStepsMillions: Int = 10,
) {
    init {
        require(isValidTimeout(timeoutSeconds)) { "插件执行时限必须在 0 到 300 秒之间，以 30 秒递增" }
        require(maxStepsMillions in StepLimitRange) { "插件脚本步数超出支持范围" }
    }

    val timeout: Duration get() = if (timeoutSeconds == 0) Duration.INFINITE else timeoutSeconds.seconds
    val maxSteps: Long? get() = maxStepsMillions.takeIf { it > 0 }?.times(1_000_000L)

    companion object {
        const val TimeoutStepSeconds = 30
        val TimeoutRange = 0..300
        val StepLimitRange = 0..50
        val Default = PluginExecutionSettings()

        /** 旧配置缺项或数值无效时使用默认值。只有明确保存的 0 才解除限制。 */
        fun fromStored(timeoutSeconds: Int?, maxStepsMillions: Int?): PluginExecutionSettings =
            PluginExecutionSettings(
                timeoutSeconds = timeoutSeconds?.takeIf(::isValidTimeout) ?: Default.timeoutSeconds,
                maxStepsMillions = maxStepsMillions?.takeIf { it in StepLimitRange } ?: Default.maxStepsMillions,
            )

        private fun isValidTimeout(seconds: Int): Boolean =
            seconds in TimeoutRange && seconds % TimeoutStepSeconds == 0
    }
}

/**
 * 弹幕设置使用整数百分比，界面、持久化与播放器共用同一组数值。
 *
 * 上下留白以播放器的完整高度为基准，屏占比在扣除留白后的弹幕画布内计算。
 */
data class DanmakuSettings(
    val scalePercent: Int = 100,
    val screenPercent: Int = 75,
    val opacityPercent: Int = 100,
    val insetTopPercent: Int = 0,
    val insetBottomPercent: Int = 0,
) {
    /** 屏占比或透明度为 0，或留白占满画面时，跳过弹幕加载与绘制。 */
    val visible: Boolean
        get() = screenPercent > 0 && opacityPercent > 0 && insetTopPercent + insetBottomPercent < 100

    companion object {
        val ScaleRange = 10..500
        val PercentRange = 0..100
    }
}
