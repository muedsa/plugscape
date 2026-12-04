package com.muedsa.plugscape.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.muedsa.plugscape.plugin.api.ImageRef
import java.security.MessageDigest

@Composable
internal actual fun rememberMediaImage(image: ImageRef, crossfade: Boolean): ImageRequest {
    val context = LocalPlatformContext.current
    return remember(context, image, crossfade) {
        val request = ImageRequest.Builder(context).data(image.url).crossfade(crossfade)
        if (image.headers.isNotEmpty()) {
            val headers = image.headers.entries.associate { it.key.lowercase() to it.value }.toSortedMap()
            val networkHeaders = NetworkHeaders.Builder().apply {
                headers.forEach { (name, value) -> set(name, value) }
            }.build()
            // 同一 URL 可能按请求头返回不同封面。缓存键使用摘要，避免保存凭据明文或复用另一组请求的图片。
            val input = buildString {
                headers.forEach { (name, value) ->
                    append(name.length).append(':').append(name)
                    append(value.length).append(':').append(value)
                }
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(input.encodeToByteArray()).toHexString()
            request.httpHeaders(networkHeaders)
                .memoryCacheKeyExtra("plugscape.imageHeaders", digest)
                .diskCacheKey("${image.url}#headers=$digest")
        }
        request.build()
    }
}
