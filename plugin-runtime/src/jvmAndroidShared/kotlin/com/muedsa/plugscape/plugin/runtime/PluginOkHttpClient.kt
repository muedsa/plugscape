package com.muedsa.plugscape.plugin.runtime

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import java.net.Inet4Address

/** Android 和桌面使用相同的插件传输，IPv4 只改变此客户端的 DNS 候选地址。 */
internal actual fun createPlatformHttpClient(configure: HttpClientConfig<*>.() -> Unit): HttpClient {
    val ipv4Dns = Dns { host -> Dns.SYSTEM.lookup(host).filterIsInstance<Inet4Address>() }
    fun client(ipv4: Boolean): HttpClient = HttpClient(OkHttp) {
        // 安装和更新直接使用基础客户端。请求上的 timeout 只声明时限，由此插件执行总超时。
        // 不统一设置时长，让元数据、插件包和应用安装包各自指定单次请求的时限。
        install(HttpTimeout)
        configure()
        if (ipv4) engine { config { dns(ipv4Dns) } }
    }.also { client ->
        // CIO 的读取协程能等待缓冲腾出空间。IPv4 模式只改 DNS 结果，握手仍使用原域名。
        client.attributes.put(SuspendingWebSocketClientFactory) { configureWebSocket ->
            HttpClient(CIO) {
                configure()
                configureWebSocket()
                if (ipv4) engine {
                    dnsResolver = { host ->
                        withContext(Dispatchers.IO) { ipv4Dns.lookup(host).mapNotNull { it.hostAddress } }
                    }
                }
            }
        }
    }
    return client(false).also { it.attributes.put(Ipv4ClientFactory) { client(true) } }
}
