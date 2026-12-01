package com.muedsa.plugscape

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.muedsa.plugscape.core.logFailure
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.logging.FileHandler
import java.util.logging.Formatter
import java.util.logging.Level
import java.util.logging.LogRecord

/**
 * 启动插件运行时之前接入桌面日志。FileHandler 按大小轮转和加锁，多个桌面实例不会写入同一文件。
 * 原有 Kermit 控制台输出继续生效，日志目录无法写入时应用仍可启动。
 */
internal fun installDesktopLogging(dataDir: File) {
    val directory = File(dataDir, "logs")
    val handler = try {
        Files.createDirectories(directory.toPath())
        // 用户数据目录可能包含百分号，只有文件名中的 %g 是 FileHandler 的轮转占位符。
        val pattern = directory.absoluteFile.invariantSeparatorsPath.replace("%", "%%") + "/plugscape.%g.log"
        FileHandler(pattern, 5 * 1024 * 1024, 3, true).apply {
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
