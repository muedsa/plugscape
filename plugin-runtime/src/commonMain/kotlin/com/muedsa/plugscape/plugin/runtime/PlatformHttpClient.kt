package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.core.installHttpDebugLogging
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.util.AttributeKey

internal expect fun createPlatformHttpClient(configure: HttpClientConfig<*>.() -> Unit = {}): HttpClient

/** 工厂随客户端保存，按需建立 IPv4 连接池并继承调试配置。 */
internal val Ipv4ClientFactory = AttributeKey<() -> HttpClient>("PlugscapeIpv4ClientFactory")

/** 为当前地址族提供可挂起接收的 WebSocket 客户端，并继承调试等通用配置。 */
internal val SuspendingWebSocketClientFactory =
    AttributeKey<(HttpClientConfig<*>.() -> Unit) -> HttpClient>("PlugscapeSuspendingWebSocketClientFactory")

/** 每个请求读取当前调试设置，现有插件会话及连接池可以继续复用。 */
fun createAppHttpClient(httpDebugEnabled: () -> Boolean): HttpClient = createPlatformHttpClient {
    installHttpDebugLogging(httpDebugEnabled)
}
