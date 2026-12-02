package com.muedsa.plugscape.plugin.runtime

import com.muedsa.plugscape.core.installHttpDebugLogging
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig

internal expect fun createPlatformHttpClient(configure: HttpClientConfig<*>.() -> Unit = {}): HttpClient

/** 每个请求读取当前调试设置，现有插件会话及连接池可以继续复用。 */
fun createAppHttpClient(httpDebugEnabled: () -> Boolean): HttpClient = createPlatformHttpClient {
    installHttpDebugLogging(httpDebugEnabled)
}
