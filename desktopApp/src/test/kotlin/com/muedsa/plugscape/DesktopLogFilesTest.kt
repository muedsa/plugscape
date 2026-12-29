package com.muedsa.plugscape

import com.muedsa.plugscape.ui.screens.settings.LogCleanupResult
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.LocalDateTime
import java.util.logging.Level
import java.util.logging.LogRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopLogFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val now = Instant.parse("2026-12-29T12:00:00Z")
    private val start = LocalDateTime.parse("2026-12-29T12:00:00.123")
    private val stem = "plugscape-2026-12-29_12-00-00-123"
    private val mib = 1024L * 1024
    private val dataDir by lazy { temp.newFolder("用户 100%") }
    private val directory by lazy { Files.createDirectories(dataDir.toPath().resolve("logs")) }
    private val logs by lazy { DesktopLogFiles(dataDir) }

    private fun file(name: String, ageSeconds: Long = 0, bytes: Long = 1): Path =
        directory.resolve(name).also { path ->
            // 只设置长度，避免为容量边界用例在内存中分配数十 MiB。
            RandomAccessFile(path.toFile(), "rw").use { it.setLength(bytes) }
            Files.setLastModifiedTime(path, FileTime.from(now.minusSeconds(ageSeconds)))
        }

    @Test
    fun usesLastWriteTimeAndExpiresOnlyFilesOlderThanThreeDays() = runBlocking {
        val expired = file("$stem.2.log", ageSeconds = 72 * 3600 + 1)
        val boundary = file("$stem.1.log", ageSeconds = 72 * 3600)
        val recent = file("plugscape-2025-01-01_00-00-00-000.0.log", ageSeconds = 1)
        val legacy = file("plugscape.0.log", ageSeconds = 72 * 3600 + 1)

        assertEquals(LogCleanupResult(2, 2), logs.clean(now = now))
        assertFalse(Files.exists(expired))
        assertFalse(Files.exists(legacy))
        assertTrue(Files.exists(boundary))
        assertTrue(Files.exists(recent))
        assertEquals(LogCleanupResult(), logs.clean(now = now))
    }

    @Test
    fun removesExpiredFilesThenTrimsOldestUntilExactlyFiftyMiBRemain() = runBlocking {
        val expired = file("$stem.2.log", 4 * 86400, 4 * mib)
        val oldest = file("$stem-2.1.log", 100, 1)
        val newest = file("$stem.0.log", 0, 25 * mib)
        val other = file("$stem-12.0.log", 50, 25 * mib)

        assertEquals(LogCleanupResult(2, 4 * mib + 1), logs.clean(now = now))
        assertFalse(Files.exists(expired))
        assertFalse(Files.exists(oldest))
        assertTrue(Files.exists(newest))
        assertTrue(Files.exists(other))
        assertEquals(LogCleanupResult(), logs.clean(now = now))
        assertEquals(LogCleanupResult(2, 50 * mib), logs.clean(clearAll = true))
        assertEquals(LogCleanupResult(), logs.clean(clearAll = true))
    }

    @Test
    fun activeSessionsDoNotConsumeHistoryBudgetAndOlderRotationsGoFirst() = runBlocking {
        val earlier = file("$stem.2.log", bytes = 20 * mib)
        val later = file("$stem.1.log", bytes = 20 * mib)
        val newest = file("$stem.0.log", bytes = 30 * mib)
        val writer = DesktopLogFiles(dataDir).openHandler(start)
        try {
            writer.publish(LogRecord(Level.INFO, "另一实例的新日志"))
            // 三个历史文件写入时间相同，优先清理序号最大的轮转文件。并行实例不挤占历史配额。
            assertEquals(LogCleanupResult(1, 20 * mib), logs.clean(now = now))
            assertFalse(Files.exists(earlier))
            assertTrue(Files.exists(later))
            assertTrue(Files.exists(newest))
            assertTrue(Files.size(directory.resolve("$stem-2.0.log")) > 0)
        } finally {
            writer.close()
        }
    }

    @Test
    fun parallelInstancesKeepSeparateRotationsAndOnlyClosedGroupsAreCleared() = runBlocking {
        val second = DesktopLogFiles(dataDir)
        val ready = CompletableDeferred<Unit>()
        val writers = listOf(logs, second).map { instance ->
            async(Dispatchers.IO) {
                ready.await()
                instance.openHandler(start, limit = 64)
            }
        }
        ready.complete(Unit)
        val first = writers[0].await()
        try {
            val other = writers[1].await()
            try {
                for (writer in listOf(first, other)) {
                    repeat(4) { writer.publish(LogRecord(Level.INFO, "测试".repeat(100))) }
                }
                // 两个实例均已发生轮转，整组都属于运行中实例。自动清理也不能按时间删除。
                for (prefix in listOf(stem, "$stem-2")) {
                    for (index in 0..2) assertTrue(Files.isRegularFile(directory.resolve("$prefix.$index.log")))
                }
                assertEquals(LogCleanupResult(), logs.clean(now = Instant.now().plusSeconds(4 * 86400)))
                assertEquals(LogCleanupResult(), logs.clean(clearAll = true))
                assertEquals(LogCleanupResult(), second.clean(clearAll = true))
            } finally {
                other.close()
            }
            assertEquals(3, logs.clean(clearAll = true).removed)
            first.publish(LogRecord(Level.INFO, "清理后仍可轮转".repeat(10)))
            assertEquals(3, directory.toFile().listFiles()!!.count { it.extension == "log" })
        } finally {
            first.close()
        }
        assertEquals(3, DesktopLogFiles(dataDir).clean(clearAll = true).removed)
        assertTrue(directory.toFile().listFiles()!!.isEmpty())
    }

    @Test
    fun handlesBusyFilesAndReclaimsLogsAfterAnAbnormalExit() = runBlocking {
        val current = file("$stem.0.log")
        val rotation = file("$stem.1.log")
        val marker = file("$stem.0.log.lck", bytes = 0)
        val busy = file("plugscape.1.log")
        val spare = file("$stem-2.0.log")
        FileChannel.open(marker, WRITE).use { session ->
            session.lock().use {
                FileChannel.open(busy, WRITE).use { file ->
                    file.lock().use {
                        assertEquals(LogCleanupResult(1, 1, 1), logs.clean(clearAll = true))
                        assertFalse(Files.exists(spare))
                        for (path in listOf(current, rotation, marker, busy)) assertTrue(Files.exists(path))
                    }
                }
            }
        }
        // 进程崩溃后 .lck 还在，操作系统已经释放锁，历史日志仍应能被清理。
        assertEquals(LogCleanupResult(3, 3), logs.clean(clearAll = true))
    }

    @Test
    fun neverDeletesUnknownNamesSubdirectoriesOrLinks() = runBlocking {
        val preserved = listOf(
            "other.log", "plugscape.log", "plugscape.3.log", "plugscape.1.log.bak",
            "$stem.3.log", "$stem-1.0.log", "$stem.0.log.old", "plugscape-2026-02-30_00-00-00-000.0.log",
        ).map { file(it, 5 * 86400) }
        val nested = Files.createDirectory(directory.resolve("$stem.0.log")).resolve("plugscape.1.log")
        Files.createFile(nested)
        val target = temp.newFile("外部文件").toPath()
        // Windows 普通账号可能没有创建符号链接的权限。允许创建时额外检查链接本身和目标。
        val link = try {
            Files.createSymbolicLink(directory.resolve("$stem.1.log"), target)
        } catch (_: java.nio.file.FileSystemException) {
            null
        }
        assertEquals(LogCleanupResult(), logs.clean(clearAll = true))
        assertTrue(preserved.all { Files.exists(it) })
        assertTrue(Files.exists(nested))
        assertTrue(Files.exists(target))
        if (link != null) assertTrue(Files.isSymbolicLink(link))
    }

    @Test
    fun missingOrUnusableDirectoryDoesNotPreventStartup() = runBlocking {
        assertEquals(LogCleanupResult(), logs.clean(clearAll = true))
        // 用同名普通文件模拟无法创建日志目录，避免依赖 CI 用户的权限。
        val blocked = dataDir.resolve("logs").apply { writeText("请保留") }
        installDesktopLogging(logs)
        assertFailsWith<IOException> { logs.clean(clearAll = true) }
        assertEquals("请保留", blocked.readText())
    }
}
