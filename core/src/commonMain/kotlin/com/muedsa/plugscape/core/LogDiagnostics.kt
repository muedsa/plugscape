package com.muedsa.plugscape.core

import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException

/**
 * 在异常被转换为界面提示或降级结果时，记录失败操作、异常链和主要堆栈帧。
 * 异常原文可能包含完整 URL、响应正文或插件返回的 JSON，诊断日志只提取异常类型与代码位置。
 */
fun logFailure(tag: String, failure: Throwable? = null, operation: () -> String) {
    if (failure is CancellationException) return
    val severity = if (failure == null) Severity.Warn else Severity.Error
    Logger.logBlock(severity, "Plugscape/$tag", null) {
        buildString {
            append(operation())
            if (failure != null) {
                val causes = generateSequence(failure) { it.cause }.take(8)
                    .toList()
                append("，异常链：").append(
                    causes.joinToString(" -> ") { it::class.simpleName ?: "Throwable" },
                )
                failure.stackFramesForLog(8).forEach { append("\n    at ").append(it) }
                val root = causes.last()
                if (root !== failure) {
                    append("\n根因位置（").append(root::class.simpleName).append("）")
                    root.stackFramesForLog(4).forEach { append("\n    at ").append(it) }
                }
            }
        }
    }
}

internal expect fun Throwable.stackFramesForLog(limit: Int): List<String>

/** 请求诊断只记录协议、主机和端口，路径和查询参数中可能含有签名地址或账号信息。 */
fun httpOriginForLog(value: String): String {
    if (!value.startsWith("http://", ignoreCase = true) && !value.startsWith("https://", ignoreCase = true)) {
        return "非 HTTP 地址"
    }
    val url = runCatching { Url(value) }.getOrNull() ?: return "无效的 HTTP 地址"
    return "${url.protocol.name}://${url.host}:${url.port}"
}
