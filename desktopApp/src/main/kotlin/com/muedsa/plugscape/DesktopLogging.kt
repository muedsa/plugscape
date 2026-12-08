package com.muedsa.plugscape

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.muedsa.plugscape.core.logFailure
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.logging.FileHandler
import java.util.logging.Formatter
import java.util.logging.Level
import java.util.logging.LogRecord

private val DesktopLogTimestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss-SSS", Locale.ROOT)
private const val DesktopLogFileCount = 3

/**
 * 启动插件运行时之前接入桌面日志。每次启动使用独立前缀，FileHandler 在本次文件组内按大小轮转。
 * 原有 Kermit 控制台输出继续生效，日志目录无法写入时应用仍可启动。
 */
internal fun installDesktopLogging(dataDir: File) {
    val startupTimestamp = LocalDateTime.now().format(DesktopLogTimestamp)
    val directory = File(dataDir, "logs")
    val handler = try {
        Files.createDirectories(directory.toPath())
        val stem = reserveLogStem(directory.toPath(), "plugscape-$startupTimestamp")
        // 用户数据目录可能包含百分号，只有文件名中的 %g 是 FileHandler 的轮转占位符。
        val pattern = directory.absoluteFile.invariantSeparatorsPath.replace("%", "%%") + "/$stem.%g.log"
        // 首个日志已创建为空文件，追加模式避免打开时把它轮转成一个空的历史文件。
        FileHandler(pattern, 5 * 1024 * 1024, DesktopLogFileCount, true).apply {
            encoding = Charsets.UTF_8.name()
            formatter = object : Formatter() {
                override fun format(record: LogRecord): String = "${record.instant} ${record.message}\n"
            }
        }
    } catch (error: IOException) {
        logFailure("Desktop", error) { "无法在应用数据目录创建运行日志" }
        return
    }
    Logger.addLogWriter(object : LogWriter() {
        override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
            val text = buildString {
                append(severity.name.uppercase()).append(" [").append(tag).append("] ").append(message)
                throwable?.let { append('\n').append(it.stackTraceToString()) }
            }
            // 使用一条记录写入整段消息，多个线程上报的堆栈不会交错。
            handler.publish(LogRecord(Level.INFO, text))
        }
    })
    Runtime.getRuntime().addShutdownHook(Thread(handler::close, "Plugscape log close"))

    // 启动或后台线程的未捕获异常经过相同的文件输出，并尊重已注册的默认处理器。
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        logFailure("Desktop", error) { "线程 ${thread.name} 出现未捕获异常" }
        previous?.uncaughtException(thread, error)
    }
}

private fun reserveLogStem(directory: Path, prefix: String): String {
    var sequence = 1
    while (true) {
        val stem = if (sequence == 1) prefix else "$prefix-$sequence"
        // 当前日志可能被单独移走，剩余的轮转文件也表明这个前缀已用过。
        if ((1 until DesktopLogFileCount).none { Files.exists(directory.resolve("$stem.$it.log")) }) {
            try {
                // 原子创建首个文件，同时启动或时钟回拨遇到同名日志时尝试下一个序号。
                Files.createFile(directory.resolve("$stem.0.log"))
                return stem
            } catch (_: FileAlreadyExistsException) {
                // 该文件组已由其他启动实例占用。
            }
        }
        sequence++
    }
}
