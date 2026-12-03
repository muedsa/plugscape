package com.muedsa.plugscape.plugin.runtime

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.Dns
import java.net.Inet4Address

/** Android 和桌面使用相同的插件传输，IPv4 只改变此客户端的 DNS 候选地址。 */
internal fun createPluginOkHttpClient(configure: HttpClientConfig<*>.() -> Unit): HttpClient {
    fun client(ipv4: Boolean): HttpClient = HttpClient(OkHttp) {
        configure()
        if (ipv4) engine { config { dns(Dns { host -> Dns.SYSTEM.lookup(host).filterIsInstance<Inet4Address>() }) } }
    }
    return client(false).also { it.attributes.put(Ipv4ClientFactory) { client(true) } }
}
