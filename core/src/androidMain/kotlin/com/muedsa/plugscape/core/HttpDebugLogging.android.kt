package com.muedsa.plugscape.core

import co.touchlab.kermit.Logger

private val httpDebugLogLock = Any()

internal actual fun writeHttpDebugLog(tag: String, message: String) = synchronized(httpDebugLogLock) {
    // Logcat 限制单条记录长度。保留长网址、头和正文，并避免拆断 Unicode 代理对。
    var start = 0
    while (start < message.length) {
        var end = minOf(start + 1200, message.length)
        if (end < message.length && message[end - 1].isHighSurrogate()) end--
        Logger.d(message.substring(start, end), tag = tag)
        start = end
    }
}
