package com.muedsa.plugscape

import android.content.Context
import androidx.core.content.edit
import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.plugin.api.ChannelRef
import kotlinx.serialization.json.Json

/** 使用应用私有的 SharedPreferences 保存应用设置。读取时为旧版本缺失的字段填入默认值。 */
class AndroidSettingsStore(context: Context) {

    private val preferences = context.getSharedPreferences("plugscape-settings", Context.MODE_PRIVATE)
    private val defaultDanmaku = DanmakuSettings()

    fun load(): AppSettings = AppSettings(
        danmaku = DanmakuSettings(
            scalePercent = preferences.getInt("danmaku.scalePercent", defaultDanmaku.scalePercent)
                .coerceIn(DanmakuSettings.ScaleRange),
            screenPercent = readDanmakuPercent("screenPercent", defaultDanmaku.screenPercent),
            opacityPercent = readDanmakuPercent("opacityPercent", defaultDanmaku.opacityPercent),
            insetTopPercent = readDanmakuPercent("insetTopPercent", defaultDanmaku.insetTopPercent),
            insetBottomPercent = readDanmakuPercent("insetBottomPercent", defaultDanmaku.insetBottomPercent),
        ),
        skipSegmentsEnabled = preferences.getBoolean("playback.skipSegmentsEnabled", true),
        pluginExecution = PluginExecutionSettings.fromStored(
            timeoutSeconds = preferences.getInt(
                "plugin.executionTimeoutSeconds", PluginExecutionSettings.Default.timeoutSeconds,
            ),
            maxStepsMillions = preferences.getInt(
                "plugin.maxStepsMillions", PluginExecutionSettings.Default.maxStepsMillions,
            ),
        ),
        autoCheckUpdates = preferences.getBoolean("update.autoCheck", true),
        autoCheckAppUpdates = preferences.getBoolean("update.appAutoCheck", true),
        allowBetaUpdates = preferences.getBoolean("update.allowBeta", false),
        httpDebugLogging = preferences.getBoolean("network.httpDebugLogging", false),
        githubAcceleratorEnabled = preferences.getBoolean("accelerator.github", false),
        githubAcceleratorPrefix = preferences.getString(
            "accelerator.githubPrefix",
            "https://gh-proxy.org/",
        ).orEmpty(),
        npmMirrorEnabled = preferences.getBoolean("accelerator.npm", false),
        npmRegistry = preferences.getString(
            "accelerator.npmRegistry",
            "https://registry.npmmirror.com",
        ).orEmpty(),
        homePluginOrder = preferences.getString("home.pluginOrder", "").orEmpty().split(',').filter(String::isNotEmpty),
        homeChannelSubscriptions = runCatching {
            Json.decodeFromString<List<ChannelRef>>(preferences.getString("home.channelSubscriptions", "[]").orEmpty())
        }.getOrDefault(emptyList()),
    )

    private fun readDanmakuPercent(key: String, default: Int): Int =
        preferences.getInt("danmaku.$key", default).coerceIn(DanmakuSettings.PercentRange)

    fun save(settings: AppSettings) {
        preferences.edit {
            putInt("danmaku.scalePercent", settings.danmaku.scalePercent)
            putInt("danmaku.screenPercent", settings.danmaku.screenPercent)
            putInt("danmaku.opacityPercent", settings.danmaku.opacityPercent)
            putInt("danmaku.insetTopPercent", settings.danmaku.insetTopPercent)
            putInt("danmaku.insetBottomPercent", settings.danmaku.insetBottomPercent)
            putBoolean("playback.skipSegmentsEnabled", settings.skipSegmentsEnabled)
            putInt("plugin.executionTimeoutSeconds", settings.pluginExecution.timeoutSeconds)
            putInt("plugin.maxStepsMillions", settings.pluginExecution.maxStepsMillions)
            putBoolean("update.autoCheck", settings.autoCheckUpdates)
            putBoolean("update.appAutoCheck", settings.autoCheckAppUpdates)
            putBoolean("update.allowBeta", settings.allowBetaUpdates)
            putBoolean("network.httpDebugLogging", settings.httpDebugLogging)
            putBoolean("accelerator.github", settings.githubAcceleratorEnabled)
            putString("accelerator.githubPrefix", settings.githubAcceleratorPrefix)
            putBoolean("accelerator.npm", settings.npmMirrorEnabled)
            putString("accelerator.npmRegistry", settings.npmRegistry)
            putString("home.pluginOrder", settings.homePluginOrder.joinToString(","))
            putString("home.channelSubscriptions", Json.encodeToString(settings.homeChannelSubscriptions))
        }
    }
}
