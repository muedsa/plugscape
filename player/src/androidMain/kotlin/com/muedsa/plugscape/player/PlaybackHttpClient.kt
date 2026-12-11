package com.muedsa.plugscape.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import com.muedsa.plugscape.core.logHttpDebug
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal const val PLAYBACK_HTTP_LOG_TAG = "Player/HTTP"

/** 每路媒体的 HTTP 调用工厂。凭据随该路入口绑定，连接池可以在不同入口之间复用。 */
@OptIn(UnstableApi::class)
internal class PlaybackHttpClient(
    entryUrl: String,
    headers: Map<String, String>,
    debugEnabled: () -> Boolean,
) : Call.Factory {
    private val origin = entryUrl.toHttpUrlOrNull()
    private val credentials = headers.filterKeys { it.lowercase() in credentialNames }.mapKeys { it.key.lowercase() }

    // 普通头交给 Media3 合并，Range 等按次生成的头随实际请求一起保留。
    val defaultHeaders = headers.filterKeys { it.lowercase() !in credentialNames }

    private val client = transport.newBuilder().addNetworkInterceptor { chain ->
        // 网络拦截器能看到重定向的每一跳，也覆盖播放器发出的独立分片、清单和密钥请求。
        val request = chain.request().withMediaCredentials()
        if (!debugEnabled()) return@addNetworkInterceptor chain.proceed(request)

        val started = TimeSource.Monotonic.markNow()
        logHttpDebug(PLAYBACK_HTTP_LOG_TAG, buildString {
            append("${request.method} ${request.url}")
            appendHeaders(request.headers)
        })
        chain.proceed(request).also { response ->
            if (debugEnabled()) logHttpDebug(PLAYBACK_HTTP_LOG_TAG, buildString {
                append("HTTP ${response.code} ${response.request.url} 响应头用时 ${started.elapsedNow().inWholeMilliseconds} ms")
                appendHeaders(response.headers)
            })
        }
    }.build()

    override fun newCall(request: Request): Call = client.newCall(request)

    private fun Request.withMediaCredentials(): Request {
        val sameOrigin = origin != null && url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
        return newBuilder().apply {
            if (sameOrigin) {
                for ((name, value) in credentials) {
                    // DataSpec 等请求级头优先。跳回入口来源时，可再次补入本路媒体的默认凭据。
                    if (this@withMediaCredentials.header(name) == null) {
                        try {
                            header(name, value)
                        } catch (failure: IllegalArgumentException) {
                            // 从 OkHttp 工作线程正常交付给 Media3 的播放错误处理。
                            throw IOException("媒体请求头 $name 无效", failure)
                        }
                    }
                }
            } else {
                // 即使请求自身设置了凭据头，跨源时也按入口的绑定规则清除。
                credentialNames.forEach { removeHeader(it) }
            }
        }.build()
    }

    private fun StringBuilder.appendHeaders(headers: Headers) {
        headers.forEach { (name, value) -> append("\n$name: $value") }
    }

    private companion object {
        val credentialNames = setOf("cookie", "authorization")

        // 播放仅使用插件显式提供的凭据。复用 Media3 原数据源的超时和同协议重定向策略。
        val transport = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS)
            .followSslRedirects(false)
            .build()
    }
}
