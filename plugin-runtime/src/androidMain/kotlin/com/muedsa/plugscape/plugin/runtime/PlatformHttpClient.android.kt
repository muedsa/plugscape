package com.muedsa.plugscape.plugin.runtime

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig

internal actual fun createPlatformHttpClient(configure: HttpClientConfig<*>.() -> Unit): HttpClient =
    createPluginOkHttpClient(configure)
