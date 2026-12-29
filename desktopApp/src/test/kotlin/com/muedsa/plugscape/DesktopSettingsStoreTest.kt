package com.muedsa.plugscape

import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.DesktopPlaybackSettings
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.plugin.api.ChannelRef
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopSettingsStoreTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val file get() = File(directory.root, "settings.properties")
    private val custom = AppSettings(
        danmaku = DanmakuSettings(scalePercent = 180, insetTopPercent = 10),
        skipSegmentsEnabled = false,
        desktopPlayback = DesktopPlaybackSettings(hardwareDecoding = true, shaderFiles = listOf("放大.glsl")),
        pluginExecution = PluginExecutionSettings(timeoutSeconds = 90, maxStepsMillions = 20),
        homePluginOrder = listOf("sample"),
        homeChannelSubscriptions = listOf(ChannelRef("sample", "新番")),
    )

    @Test
    fun missingFileAndValidSettingsNeedNoRecovery() {
        val store = DesktopSettingsStore(file)
        assertEquals(AppSettings(), store.load())
        assertNull(store.recovery)
        assertFalse(file.exists())

        store.save(custom)
        assertEquals(custom, store.load())
        assertNull(store.recovery)
        assertEquals(listOf(file), directory.root.listFiles()!!.toList())
    }

    @Test
    fun malformedEscapesPreserveOriginalBytesAndDiscardPartiallyReadValues() {
        val store = DesktopSettingsStore(file)
        val backups = mutableMapOf<File, ByteArray>()
        for (badValue in listOf("\\u123", "\\u00gz")) {
            // 首个开关在损坏行之前已解析。读取失败不得启用它，也不得覆盖上一次备份。
            val original = "network.httpDebugLogging=true\r\nhome.pluginOrder=$badValue".encodeToByteArray()
            file.writeBytes(original)
            assertEquals(AppSettings(), store.load())
            assertEquals(DesktopSettingsStore.Recovery.BACKED_UP, store.recovery)
            assertFalse(file.exists())
            val backup = directory.root.listFiles()!!.single { it !in backups }
            assertTrue(backup.name.startsWith("settings.properties.corrupt-") && backup.extension == "bak")
            backups[backup] = original

            // 无需先改设置才能正常重启。恢复后的第一次自动保存仍应生效。
            assertEquals(AppSettings(), DesktopSettingsStore(file).load())
            store.save(custom)
            assertEquals(custom, store.load())
            assertNull(store.recovery)
            backups.forEach { (path, bytes) -> assertContentEquals(bytes, path.readBytes()) }
        }
    }

    @Test
    fun inaccessibleSettingsRemainProtectedUntilSuccessfulReload() {
        val store = DesktopSettingsStore(file)
        // 同名目录在各平台都不可作为设置读取，比修改文件权限更适合在不同权限的 CI 账号下运行。
        Files.createDirectory(file.toPath())
        assertEquals(AppSettings(), store.load())
        assertEquals(DesktopSettingsStore.Recovery.READ_FAILED, store.recovery)
        assertTrue(file.isDirectory)
        Files.delete(file.toPath())
        DesktopSettingsStore(file).save(custom)
        val original = file.readBytes()
        store.save(AppSettings())
        assertContentEquals(original, file.readBytes())

        assertEquals(custom, store.load())
        assertNull(store.recovery)
        store.save(AppSettings())
        assertEquals(AppSettings(), DesktopSettingsStore(file).load())
    }

    @Test
    fun failedBackupDoesNotAllowAutomaticSaveToReplaceOriginal() {
        // NTFS、APFS 和 ext4 的单个文件名上限为 255。原文件可以读取，加上备份后缀则无法改名。
        val path = directory.root.toPath().resolve("s".repeat(230))
        val original = "home.pluginOrder=\\u123".encodeToByteArray()
        Files.write(path, original)
        val store = DesktopSettingsStore(path.toFile())
        assertEquals(AppSettings(), store.load())
        assertEquals(DesktopSettingsStore.Recovery.BACKUP_FAILED, store.recovery)
        store.save(custom)
        assertContentEquals(original, Files.readAllBytes(path))
    }

    @Test
    fun failedSettingsReplacementKeepsTheTargetAndCleansUpTheTemporaryFile() {
        val store = DesktopSettingsStore(file)
        assertEquals(AppSettings(), store.load())
        // 在读取和保存之间让目标被非空目录占用。即使 CI 以高权限运行也能稳定模拟替换被拒绝。
        assertTrue(file.mkdir())
        val marker = file.resolve("保留内容.txt").apply { writeText("原始内容") }
        assertFailsWith<IOException> { store.save(custom) }
        assertEquals("原始内容", marker.readText())
        assertEquals(listOf(file), directory.root.listFiles()!!.toList())

        assertTrue(marker.delete())
        assertTrue(file.delete())
        store.save(custom)
        assertEquals(custom, DesktopSettingsStore(file).load())
    }

    @Test
    fun oneInvalidFieldDoesNotDiscardOtherSettings() {
        file.writeText("home.channelSubscriptions=[bad\nplayback.hardwareDecoding=true\nplugin.executionTimeoutSeconds=13")
        val store = DesktopSettingsStore(file)
        val settings = store.load()
        assertTrue(settings.homeChannelSubscriptions.isEmpty())
        assertTrue(settings.desktopPlayback.hardwareDecoding)
        assertEquals(PluginExecutionSettings.Default, settings.pluginExecution)
        assertNull(store.recovery)
        assertTrue(file.exists())
    }
}
