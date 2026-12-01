package com.muedsa.plugscape.core

/** 直接读取 JVM 的堆栈帧，避免异常消息中的多行正文混入诊断输出。 */
internal actual fun Throwable.stackFramesForLog(limit: Int): List<String> =
    stackTrace.take(limit).map { it.toString() }
