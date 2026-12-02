package com.muedsa.plugscape

import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.plugin.api.ChannelRef
import java.io.File
import java.util.Properties
import kotlinx.serialization.json.Json

/** 在桌面配置目录保存应用设置。首次启动及读取缺少字段的旧配置时使用默认值。 */
class DesktopSettingsStore(private val file: File) {

    private val defaultDanmaku = DanmakuSettings()

    fun load(): AppSettings {
        if (!file.isFile) return AppSettings()
        val properties = Properties()
        file.inputStream().use(properties::load)
        return AppSettings(
            danmaku = DanmakuSettings(
                scalePercent = properties.getProperty("danmaku.scalePercent")?.toIntOrNull()
                    ?.coerceIn(DanmakuSettings.ScaleRange) ?: defaultDanmaku.scalePercent,
                screenPercent = properties.getProperty("danmaku.screenPercent")?.toIntOrNull()
                    ?.coerceIn(DanmakuSettings.PercentRange) ?: defaultDanmaku.screenPercent,
                opacityPercent = properties.getProperty("danmaku.opacityPercent")?.toIntOrNull()
                    ?.coerceIn(DanmakuSettings.PercentRange) ?: defaultDanmaku.opacityPercent,
            ),
            pluginExecution = PluginExecutionSettings.fromStored(
                timeoutSeconds = properties.getProperty("plugin.executionTimeoutSeconds")?.toIntOrNull(),
                maxStepsMillions = properties.getProperty("plugin.maxStepsMillions")?.toIntOrNull(),
            ),
            autoCheckUpdates = properties.getProperty("update.autoCheck", "true").toBoolean(),
            allowBetaUpdates = properties.getProperty("update.allowBeta", "false").toBoolean(),
            httpDebugLogging = properties.getProperty("network.httpDebugLogging", "false").toBoolean(),
            githubAcceleratorEnabled = properties.getProperty("accelerator.github", "false").toBoolean(),
            githubAcceleratorPrefix = properties.getProperty(
                "accelerator.githubPrefix",
                "https://gh-proxy.org/",
            ),
            npmMirrorEnabled = properties.getProperty("accelerator.npm", "false").toBoolean(),
            npmRegistry = properties.getProperty(
                "accelerator.npmRegistry",
                "https://registry.npmmirror.com",
            ),
            homePluginOrder = properties.getProperty("home.pluginOrder", "").split(',').filter(String::isNotEmpty),
            homeChannelSubscriptions = runCatching {
                Json.decodeFromString<List<ChannelRef>>(properties.getProperty("home.channelSubscriptions", "[]"))
            }.getOrDefault(emptyList()),
        )
    }

    fun save(settings: AppSettings) {
        file.parentFile?.mkdirs()
        val properties = Properties().apply {
            setProperty("danmaku.scalePercent", settings.danmaku.scalePercent.toString())
            setProperty("danmaku.screenPercent", settings.danmaku.screenPercent.toString())
            setProperty("danmaku.opacityPercent", settings.danmaku.opacityPercent.toString())
            setProperty("plugin.executionTimeoutSeconds", settings.pluginExecution.timeoutSeconds.toString())
            setProperty("plugin.maxStepsMillions", settings.pluginExecution.maxStepsMillions.toString())
            setProperty("update.autoCheck", settings.autoCheckUpdates.toString())
            setProperty("update.allowBeta", settings.allowBetaUpdates.toString())
            setProperty("network.httpDebugLogging", settings.httpDebugLogging.toString())
            setProperty("accelerator.github", settings.githubAcceleratorEnabled.toString())
            setProperty("accelerator.githubPrefix", settings.githubAcceleratorPrefix)
            setProperty("accelerator.npm", settings.npmMirrorEnabled.toString())
            setProperty("accelerator.npmRegistry", settings.npmRegistry)
            setProperty("home.pluginOrder", settings.homePluginOrder.joinToString(","))
            setProperty("home.channelSubscriptions", Json.encodeToString(settings.homeChannelSubscriptions))
        }
        file.outputStream().use { properties.store(it, null) }
    }
}
