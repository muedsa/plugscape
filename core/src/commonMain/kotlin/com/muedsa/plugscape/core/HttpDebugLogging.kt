package com.muedsa.plugscape.core

import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.statement.request
import io.ktor.util.AttributeKey

internal expect fun writeHttpDebugLog(tag: String, message: String)

/** 记录调用方已按当前调试开关选出的原始信息。Android 会分段写入 Logcat。 */
fun logHttpDebug(tag: String, message: String) = writeHttpDebugLog("Plugscape/$tag", message)

private val DebugLoggedRequest = AttributeKey<Unit>("PlugscapeHttpDebugLoggedRequest")

fun HttpClientConfig<*>.installHttpDebugLogging(
    enabled: () -> Boolean,
    logBody: Boolean = true,
    writeLog: (String) -> Unit = { logHttpDebug("HTTP", it) },
) {
    install(Logging) {
        // 插件接口可记录正文。图片客户端只处理 HTTP 头，图片字节继续交给原来的加载器。
        level = if (logBody) LogLevel.ALL else LogLevel.HEADERS
        filter { request ->
            enabled().also { if (it) request.attributes.put(DebugLoggedRequest, Unit) }
        }
        logger = object : Logger {
            override fun log(message: String) {
                // 调试模式保留 Ktor 的完整输出。正文可能异步写入，输出时也检查开关。
                if (enabled()) writeLog(message)
            }
        }
    }
    HttpResponseValidator {
        validateResponse { response ->
            val request = response.request
            if (enabled() && request.attributes.contains(DebugLoggedRequest)) {
                // 这里计到响应头到达。正文下载和插件解析会在后续阶段进行。
                val elapsedMs = response.responseTime.timestamp - response.requestTime.timestamp
                writeLog("${request.method.value} ${request.url} HTTP ${response.status.value} 响应头用时 ${elapsedMs} ms")
            }
        }
    }
}
