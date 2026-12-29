package com.muedsa.plugscape

import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.ui.screens.settings.LogCleanupResult
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.logging.FileHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 每个桌面实例只创建一个文件组。历史清理不占用界面线程，也不参与日志写入。 */
internal class DesktopLogFiles(dataDir: File) {
    companion object {
        const val RetentionDays = 3
        const val HistoryLimitMiB = 50
        private const val FileCount = 3
        private val Timestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss-SSS", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
        // 只匹配当前命名、从 2 开始的同毫秒启动序号和旧版 plugscape.0.log 等固定名称。
        private val FileName = Regex(
            """(plugscape(?:-(\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}-\d{3})(?:-(?:[2-9]|[1-9]\d+))?)?)\.[0-${FileCount - 1}]\.log""",
        )
    }

    private val directory = File(dataDir, "logs").absoluteFile.toPath()
    private val cleanup = Mutex()
    private var currentStem: String? = null

    /** 让 FileHandler 先取得整组锁再创建第一个日志，避免并行清理误删尚未加锁的空文件。 */
    fun openHandler(startedAt: LocalDateTime = LocalDateTime.now(), limit: Int = 5 * 1024 * 1024): FileHandler {
        Files.createDirectories(directory)
        val prefix = "plugscape-" + startedAt.format(Timestamp)
        // 目录中的百分号是路径字符，只有文件名中的 %g 表示轮转序号。
        val base = directory.toFile().invariantSeparatorsPath.replace("%", "%%")
        for (sequence in 1..Int.MAX_VALUE) {
            val stem = if (sequence == 1) prefix else "$prefix-$sequence"
            val reservation = directory.resolve("$stem.opening")
            try {
                Files.createFile(reservation)
            } catch (_: FileAlreadyExistsException) {
                continue
            }
            try {
                // 即使主文件被单独移走，轮转文件或仍在使用的组锁也不能被新实例复用。
                if (Files.exists(groupLock(stem), NOFOLLOW_LINKS) ||
                    (0 until FileCount).any { Files.exists(directory.resolve("$stem.$it.log"), NOFOLLOW_LINKS) }
                ) continue
                return FileHandler("$base/$stem.%g.log", limit, FileCount, true).also { currentStem = stem }
            } finally {
                try {
                    Files.deleteIfExists(reservation)
                } catch (failure: IOException) {
                    logFailure("Desktop", failure) { "无法移除日志启动占位文件" }
                }
            }
        }
        throw IOException("无法为本次启动分配日志文件名")
    }

    /** 自动清理和手动清理共用筛选逻辑。先按最后写入时间过期，再从最旧的文件开始释放容量。 */
    suspend fun clean(clearAll: Boolean = false, now: Instant = Instant.now()): LogCleanupResult =
        withContext(Dispatchers.IO) {
            cleanup.withLock { cleanHistory(clearAll, now) }
        }

    private data class HistoryFile(val path: Path, val stem: String, val attributes: BasicFileAttributes)

    private fun cleanHistory(clearAll: Boolean, now: Instant): LogCleanupResult {
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return LogCleanupResult()
        // Windows 目录联接点可能同时报告 isDirectory 和 isOther。不要沿链接清理其他目录。
        val root = Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!root.isDirectory || root.isOther) throw IOException("日志路径不是普通目录")
        val history = mutableListOf<HistoryFile>()
        val active = mutableSetOf<String>()
        var failures = 0
        Files.newDirectoryStream(directory, "plugscape*.log").use { entries ->
            for (path in entries) {
                val stem = logStem(path) ?: continue
                if (stem == currentStem || stem in active) continue
                try {
                    val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    if (!attributes.isRegularFile) continue
                    if (isActive(stem)) {
                        active.add(stem)
                        continue
                    }
                    history.add(HistoryFile(path, stem, attributes))
                } catch (_: NoSuchFileException) {
                    // 另一实例可能已完成清理，或恰好发生了轮转。
                } catch (_: IOException) {
                    failures++
                }
            }
        }

        // 同一组的文件可能在同一毫秒内轮转，序号大的内容更早。
        history.sortWith(compareBy<HistoryFile> { it.attributes.lastModifiedTime() }
            .thenBy { it.stem }.thenByDescending { it.path.fileName })
        val cutoff = now.minus(RetentionDays.toLong(), ChronoUnit.DAYS)
        val limit = HistoryLimitMiB * 1024L * 1024
        var remaining = history.sumOf { it.attributes.size() }
        var removed = 0
        var bytes = 0L
        for (file in history) {
            if (!clearAll && remaining <= limit && !file.attributes.lastModifiedTime().toInstant().isBefore(cutoff)) break
            try {
                if (isActive(file.stem)) {
                    remaining -= file.attributes.size()
                    continue
                }
                if (!deleteUnchanged(file)) {
                    failures++
                    continue
                }
                removed++
                bytes += file.attributes.size()
            } catch (_: NoSuchFileException) {
                // 其他实例已移除的文件不计入本次释放量，但也不再占用历史容量。
            } catch (_: IOException) {
                failures++
                continue
            }
            remaining -= file.attributes.size()
        }
        return LogCleanupResult(removed, bytes, failures)
    }

    private fun logStem(path: Path): String? {
        val match = FileName.matchEntire(path.fileName.toString()) ?: return null
        val time = match.groups[2]?.value ?: return "plugscape"
        try {
            LocalDateTime.parse(time, Timestamp)
        } catch (_: DateTimeParseException) {
            return null
        }
        return match.groupValues[1]
    }

    private fun groupLock(stem: String) = directory.resolve("$stem.0.log.lck")

    /** FileHandler 在整个轮转周期内持有第 0 号文件的锁。异常退出可能留下已解锁的 .lck。 */
    private fun isActive(stem: String): Boolean {
        val lock = groupLock(stem)
        if (Files.notExists(lock, NOFOLLOW_LINKS)) return false
        if (!Files.isRegularFile(lock, NOFOLLOW_LINKS)) return true
        return !withFileLock(lock) { true }
    }

    /** 清理前再次核对文件身份，避免把扫描后替换、更新或被其他程序锁定的文件当作旧日志。 */
    private fun deleteUnchanged(file: HistoryFile) = withFileLock(file.path) {
        val current = Files.readAttributes(file.path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!current.isRegularFile || current.fileKey() != file.attributes.fileKey() ||
            current.size() != file.attributes.size() || current.lastModifiedTime() != file.attributes.lastModifiedTime()
        ) return@withFileLock false
        Files.delete(file.path)
        true
    }

    private inline fun withFileLock(path: Path, action: () -> Boolean): Boolean =
        FileChannel.open(path, WRITE, NOFOLLOW_LINKS).use { channel ->
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            lock?.use { action() } ?: false
        }
}
