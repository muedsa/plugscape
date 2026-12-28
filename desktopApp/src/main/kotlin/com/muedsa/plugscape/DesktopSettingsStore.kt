package com.muedsa.plugscape

import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.DesktopPlaybackSettings
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.api.ChannelRef
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Properties
import kotlinx.serialization.json.Json

/** 在桌面配置目录保存应用设置。首次启动及读取缺少字段的旧配置时使用默认值。 */
class DesktopSettingsStore(file: File) {

    private val target = file.absoluteFile.toPath()
    private val defaultDanmaku = DanmakuSettings()

    /** 只有已安全移走损坏文件时，才允许后续自动保存从默认值生成的新设置。 */
    internal enum class Recovery(val message: String, val readOnly: Boolean) {
        BACKED_UP("设置文件已损坏，已恢复默认设置。原文件已备份到应用数据目录。", false),
        READ_FAILED("无法读取设置文件，已使用默认设置。本次更改仅在退出前有效。", true),
        BACKUP_FAILED("设置文件已损坏且无法备份，已保留原文件。本次更改仅在退出前有效。", true),
    }

    internal var recovery: Recovery? = null
        private set

    fun load(): AppSettings {
        recovery = null
        val properties = Properties()
        try {
            // 仅确认文件不存在时才视为首次启动。无权访问、路径被目录占用等情况不能直接覆盖。
            if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) return AppSettings()
            if (!Files.isRegularFile(target)) throw IOException("设置路径不是普通文件")
            Files.newInputStream(target).use(properties::load)
        } catch (failure: IllegalArgumentException) {
            // Properties.load 遇到残缺的 Unicode 转义前可能已填入部分属性，不能使用这份不完整的快照。
            return recover(failure, malformed = true)
        } catch (failure: IOException) {
            return recover(failure, malformed = false)
        } catch (failure: SecurityException) {
            return recover(failure, malformed = false)
        }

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
            homeChannelSubscriptions = try {
                Json.decodeFromString<List<ChannelRef>>(properties.getProperty("home.channelSubscriptions", "[]"))
            } catch (failure: IllegalArgumentException) {
                // 单个字段无法解码时其余偏好仍然可用，避免连带重置播放和网络设置。
                logFailure("Desktop/Settings", failure) { "首页频道订阅格式无效，已忽略该字段" }
                emptyList()
            },
        )
    }

    private fun recover(failure: Exception, malformed: Boolean): AppSettings {
        if (!malformed) {
            recovery = Recovery.READ_FAILED
            logFailure("Desktop/Settings", failure) { "无法读取设置文件，保留原文件，本次使用临时设置" }
        } else {
            recovery = try {
                val backup = moveToBackup()
                logFailure("Desktop/Settings", failure) { "设置格式损坏，原文件已备份为 ${backup.fileName}，已恢复默认设置" }
                Recovery.BACKED_UP
            } catch (backupFailure: Exception) {
                if (backupFailure !is IOException && backupFailure !is SecurityException) throw backupFailure
                logFailure("Desktop/Settings", failure) { "设置格式损坏，已恢复默认设置" }
                logFailure("Desktop/Settings", backupFailure) { "无法备份设置文件，保留原文件，本次使用临时设置" }
                Recovery.BACKUP_FAILED
            }
        }
        return AppSettings()
    }

    /** 在同一目录改名，原始字节保留不变。下次启动不会重复备份，也不会替换以前的备份。 */
    private fun moveToBackup(): Path {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss-SSS", Locale.ROOT))
        val stem = "${target.fileName}.corrupt-$timestamp"
        var sequence = 1
        while (true) {
            val name = if (sequence == 1) "$stem.bak" else "$stem-$sequence.bak"
            try {
                return Files.move(target, target.resolveSibling(name))
            } catch (_: FileAlreadyExistsException) {
                sequence++
            }
        }
    }

    fun save(settings: AppSettings) {
        // 读取失败后即使文件锁已释放，也不能让基于默认值的自动保存覆盖用户的真实设置。
        // 宿主仍更新内存中的状态，下一次启动会重新尝试加载原文件。
        if (recovery?.readOnly == true) return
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
