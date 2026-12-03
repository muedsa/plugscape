package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.core.installHttpDebugLogging
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.util.AttributeKey

internal expect fun createPlatformHttpClient(configure: HttpClientConfig<*>.() -> Unit = {}): HttpClient

/** 工厂随客户端保存，按需建立 IPv4 连接池并继承调试配置。 */
internal val Ipv4ClientFactory = AttributeKey<() -> HttpClient>("PlugscapeIpv4ClientFactory")

/** 每个请求读取当前调试设置，现有插件会话及连接池可以继续复用。 */
fun createAppHttpClient(httpDebugEnabled: () -> Boolean): HttpClient = createPlatformHttpClient {
    installHttpDebugLogging(httpDebugEnabled)
}
