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
    val client = remember(context) { createAndroidImageHttpClient { enabled } }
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

internal fun createAndroidImageHttpClient(debugEnabled: () -> Boolean): OkHttpClient =
    OkHttpClient.Builder().addNetworkInterceptor { chain ->
        val original = chain.call().request().url
        val current = chain.request()
        val target = current.url
        // 原始 Call 的 URL 在整个重定向过程中保持稳定。只修改本跳的头，回到原处时还可使用原 Cookie。
        val request = if (current.header("Cookie") != null &&
            (target.scheme != original.scheme || target.host != original.host || target.port != original.port)
        ) {
            current.newBuilder().removeHeader("Cookie").build()
        } else current
        if (!debugEnabled()) return@addNetworkInterceptor chain.proceed(request)

        val started = TimeSource.Monotonic.markNow()
        logHttpDebug("Image/HTTP", buildString {
            append("${request.method} ${request.url}")
            request.headers.forEach { (name, value) -> append("\n$name: $value") }
        })
        chain.proceed(request).also { response ->
            if (debugEnabled()) logHttpDebug("Image/HTTP", buildString {
                append("HTTP ${response.code} ${response.request.url} 响应头用时 ${started.elapsedNow().inWholeMilliseconds} ms")
                response.headers.forEach { (name, value) -> append("\n$name: $value") }
            })
        }
    }.build()
