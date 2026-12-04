package com.muedsa.plugscape.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import com.muedsa.plugscape.core.logHttpDebug
import com.muedsa.plugscape.plugin.api.ImageRef
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 卡片、详情和续播横幅使用同一种带请求头的 Coil 请求。 */
@Composable
internal expect fun rememberMediaImage(image: ImageRef, crossfade: Boolean = false): ImageRequest

internal val LocalMediaImageLoader = staticCompositionLocalOf<ImageLoader?> { null }

@Composable
internal fun currentMediaImageLoader(): ImageLoader =
    LocalMediaImageLoader.current ?: SingletonImageLoader.get(LocalPlatformContext.current)

@Composable
internal expect fun rememberAppImageLoader(httpDebugLogging: Boolean): ImageLoader

/** 缓存命中时没有 HTTP 往返，仍能从 Coil 的结果看到数据来源和加载时间。 */
internal fun ImageLoader.Builder.logMediaImages(enabled: () -> Boolean) = eventListenerFactory { request ->
    if (!enabled()) return@eventListenerFactory EventListener.NONE
    val url = request.data.toString()
    if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
        return@eventListenerFactory EventListener.NONE
    }
    object : EventListener() {
        private val started = TimeSource.Monotonic.markNow()
        private var decodeStarted: TimeMark? = null
        private var decodeMs: Long? = null

        override fun decodeStart(request: ImageRequest, decoder: Decoder, options: Options) {
            decodeStarted = TimeSource.Monotonic.markNow()
        }

        override fun decodeEnd(request: ImageRequest, decoder: Decoder, options: Options, result: DecodeResult?) {
            decodeMs = decodeStarted?.elapsedNow()?.inWholeMilliseconds
        }

        override fun onSuccess(request: ImageRequest, result: SuccessResult) {
            if (!enabled()) return
            val decode = decodeMs?.let { "，解码 $it ms" }.orEmpty()
            logHttpDebug("Image", "$url ${result.dataSource} 加载 ${started.elapsedNow().inWholeMilliseconds} ms$decode")
        }

        override fun onError(request: ImageRequest, result: ErrorResult) {
            if (enabled()) logHttpDebug("Image", "$url 加载失败，${started.elapsedNow().inWholeMilliseconds} ms\n${result.throwable}")
        }
    }
}
