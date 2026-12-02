package com.muedsa.plugscape.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import coil3.ImageLoader
import coil3.compose.LocalPlatformContext
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.muedsa.plugscape.core.logHttpDebug
import okhttp3.OkHttpClient
import kotlin.time.TimeSource

@Composable
internal actual fun rememberAppImageLoader(httpDebugLogging: Boolean): ImageLoader {
    val context = LocalPlatformContext.current.applicationContext
    val enabled by rememberUpdatedState(httpDebugLogging)
    val client = remember(context) {
        OkHttpClient.Builder().addNetworkInterceptor { chain ->
            if (!enabled) return@addNetworkInterceptor chain.proceed(chain.request())
            val request = chain.request()
            val started = TimeSource.Monotonic.markNow()
            // 网络拦截器读取每跳实际发送的请求头，直接取值以保留 Cookie 和 Authorization。
            logHttpDebug("Image/HTTP", buildString {
                append("${request.method} ${request.url}")
                request.headers.forEach { (name, value) -> append("\n$name: $value") }
            })
            chain.proceed(request).also { response ->
                if (enabled) logHttpDebug("Image/HTTP", buildString {
                    append("HTTP ${response.code} ${response.request.url} 响应头用时 ${started.elapsedNow().inWholeMilliseconds} ms")
                    response.headers.forEach { (name, value) -> append("\n$name: $value") }
                })
            }
        }.build()
    }
    val loader = remember(context, client) {
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(client)) }
            .logMediaImages { enabled }
            .build()
    }
    DisposableEffect(loader, client) {
        onDispose {
            loader.shutdown()
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
    return loader
}
