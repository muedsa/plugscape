package com.muedsa.plugscape.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.LocalPlatformContext
import coil3.network.ktor3.KtorNetworkFetcherFactory
import com.muedsa.plugscape.core.installHttpDebugLogging
import com.muedsa.plugscape.core.logHttpDebug
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java

@OptIn(ExperimentalCoilApi::class)
@Composable
internal actual fun rememberAppImageLoader(httpDebugLogging: Boolean): ImageLoader {
    val context = LocalPlatformContext.current
    val enabled by rememberUpdatedState(httpDebugLogging)
    // 图片加载器及连接池随应用组合销毁。切换调试开关时复用原来的缓存。
    val client = remember(context) {
        HttpClient(Java) {
            installHttpDebugLogging({ enabled }, logBody = false) { logHttpDebug("Image/HTTP", it) }
        }
    }
    val loader = remember(context, client) {
        ImageLoader.Builder(context)
            .components { add(KtorNetworkFetcherFactory(client)) }
            .logMediaImages { enabled }
            .build()
    }
    DisposableEffect(loader, client) {
        onDispose {
            loader.shutdown()
            client.close()
        }
    }
    return loader
}
