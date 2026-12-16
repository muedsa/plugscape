package com.muedsa.plugscape.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.LocalPlatformContext
import coil3.network.ktor3.KtorNetworkFetcherFactory
import com.muedsa.plugscape.core.installHttpDebugLogging
import com.muedsa.plugscape.core.logHttpDebug
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.util.AttributeKey

@Composable
internal actual fun rememberAppImageLoader(httpDebugLogging: Boolean): ImageLoader {
    val context = LocalPlatformContext.current
    val enabled by rememberUpdatedState(httpDebugLogging)
    // 图片加载器及连接池随应用组合销毁。切换调试开关时复用原来的缓存。
    val client = remember(context) { createDesktopImageHttpClient { enabled } }
    val loader = remember(context, client) {
        createDesktopImageLoader(context, client) { enabled }
    }
    DisposableEffect(loader, client) {
        onDispose {
            loader.shutdown()
            client.close()
        }
    }
    return loader
}

@OptIn(ExperimentalCoilApi::class)
internal fun createDesktopImageLoader(
    context: PlatformContext,
    client: HttpClient,
    debugEnabled: () -> Boolean,
): ImageLoader = ImageLoader.Builder(context)
    .components {
        add(KtorNetworkFetcherFactory(client))
        add(DesktopHeifDecoder.Factory)
    }
    .logMediaImages(debugEnabled)
    .build()

internal fun createDesktopImageHttpClient(debugEnabled: () -> Boolean): HttpClient = HttpClient(Java) {
    install(ImageRedirectCookies)
    installHttpDebugLogging(debugEnabled, logBody = false) { logHttpDebug("Image/HTTP", it) }
}

private class ImageCookieScope(val origin: Url, val values: List<String>)

private val ImageCookieScopeKey = AttributeKey<ImageCookieScope>("PlugscapeImageCookieScope")

private val ImageRedirectCookies = createClientPlugin("PlugscapeImageRedirectCookies") {
    onRequest { request, _ ->
        // 请求属性会由 Ktor 复制给重定向。保存原始 Cookie，避免删除一跳的头时丢失后续同源请求的凭据。
        request.headers.getAll(HttpHeaders.Cookie)?.let { values ->
            request.attributes.put(ImageCookieScopeKey, ImageCookieScope(request.url.build(), values.toList()))
        }
    }
    on(SendingRequest) { request, _ ->
        val scope = request.attributes.getOrNull(ImageCookieScopeKey) ?: return@on
        val target = request.url.build()
        val origin = scope.origin
        // 在发送阶段按初始来源校验，调试日志随后读取本跳实际使用的头。
        request.headers.remove(HttpHeaders.Cookie)
        if (target.protocol == origin.protocol && target.host.equals(origin.host, ignoreCase = true) && target.port == origin.port) {
            request.headers.appendAll(HttpHeaders.Cookie, scope.values)
        }
    }
}
