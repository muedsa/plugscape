package com.muedsa.plugscape

import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.DesktopPlaybackSettings
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.plugin.api.ChannelRef
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import kotlinx.serialization.json.Json

/** 在桌面配置目录保存应用设置。首次启动及读取缺少字段的旧配置时使用默认值。 */
class DesktopSettingsStore(private val file: File) {

    private val defaultDanmaku = DanmakuSettings()

    fun load(): AppSettings {
        if (!file.isFile) return AppSettings()
        val properties = Properties()
        file.inputStream().use(properties::load)
        fun readDanmakuPercent(key: String, default: Int): Int =
            properties.getProperty("danmaku.$key")?.toIntOrNull()?.coerceIn(DanmakuSettings.PercentRange) ?: default

        return AppSettings(
            danmaku = DanmakuSettings(
                scalePercent = properties.getProperty("danmaku.scalePercent")?.toIntOrNull()
                    ?.coerceIn(DanmakuSettings.ScaleRange) ?: defaultDanmaku.scalePercent,
                screenPercent = readDanmakuPercent("screenPercent", defaultDanmaku.screenPercent),
                opacityPercent = readDanmakuPercent("opacityPercent", defaultDanmaku.opacityPercent),
                insetTopPercent = readDanmakuPercent("insetTopPercent", defaultDanmaku.insetTopPercent),
                insetBottomPercent = readDanmakuPercent("insetBottomPercent", defaultDanmaku.insetBottomPercent),
            ),
            skipSegmentsEnabled = properties.getProperty("playback.skipSegmentsEnabled", "true").toBoolean(),
            desktopPlayback = DesktopPlaybackSettings(
                hardwareDecoding = properties.getProperty("playback.hardwareDecoding", "false").toBoolean(),
                shaderFiles = DesktopPlaybackSettings.parseShaderFiles(properties.getProperty("playback.glslShaders", "")),
            ),
            pluginExecution = PluginExecutionSettings.fromStored(
                timeoutSeconds = properties.getProperty("plugin.executionTimeoutSeconds")?.toIntOrNull(),
                maxStepsMillions = properties.getProperty("plugin.maxStepsMillions")?.toIntOrNull(),
            ),
            autoCheckUpdates = properties.getProperty("update.autoCheck", "true").toBoolean(),
            autoCheckAppUpdates = properties.getProperty("update.appAutoCheck", "true").toBoolean(),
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
        val properties = Properties().apply {
            setProperty("danmaku.scalePercent", settings.danmaku.scalePercent.toString())
            setProperty("danmaku.screenPercent", settings.danmaku.screenPercent.toString())
            setProperty("danmaku.opacityPercent", settings.danmaku.opacityPercent.toString())
            setProperty("danmaku.insetTopPercent", settings.danmaku.insetTopPercent.toString())
            setProperty("danmaku.insetBottomPercent", settings.danmaku.insetBottomPercent.toString())
            setProperty("playback.skipSegmentsEnabled", settings.skipSegmentsEnabled.toString())
            setProperty("playback.hardwareDecoding", settings.desktopPlayback.hardwareDecoding.toString())
            setProperty("playback.glslShaders", settings.desktopPlayback.shaderFiles.joinToString(";"))
            setProperty("plugin.executionTimeoutSeconds", settings.pluginExecution.timeoutSeconds.toString())
            setProperty("plugin.maxStepsMillions", settings.pluginExecution.maxStepsMillions.toString())
            setProperty("update.autoCheck", settings.autoCheckUpdates.toString())
            setProperty("update.appAutoCheck", settings.autoCheckAppUpdates.toString())
            setProperty("update.allowBeta", settings.allowBetaUpdates.toString())
            setProperty("network.httpDebugLogging", settings.httpDebugLogging.toString())
            setProperty("accelerator.github", settings.githubAcceleratorEnabled.toString())
            setProperty("accelerator.githubPrefix", settings.githubAcceleratorPrefix)
            setProperty("accelerator.npm", settings.npmMirrorEnabled.toString())
            setProperty("accelerator.npmRegistry", settings.npmRegistry)
            setProperty("home.pluginOrder", settings.homePluginOrder.joinToString(","))
            setProperty("home.channelSubscriptions", Json.encodeToString(settings.homeChannelSubscriptions))
        }
        // 自动保存会频繁写入，先生成完整快照，再替换原文件，避免中途写入失败损坏旧设置。
        val target = file.absoluteFile.toPath()
        Files.createDirectories(target.parent)
        val temporary = Files.createTempFile(target.parent, "settings-", ".tmp")
        try {
            Files.newOutputStream(temporary).use { properties.store(it, null) }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
