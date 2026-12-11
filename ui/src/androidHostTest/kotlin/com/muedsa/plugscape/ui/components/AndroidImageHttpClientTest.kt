package com.muedsa.plugscape.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import okhttp3.Request

class AndroidImageHttpClientTest {
    @Test
    fun `图片重定向只向初始来源发送 Cookie`() = runBlocking {
        val client = createAndroidImageHttpClient { false }
        try {
            verifyImageRedirectCookies { url, headers ->
                val request = Request.Builder().url(url).apply {
                    headers.forEach { (name, value) -> header(name, value) }
                }.build()
                client.newCall(request).execute().use { assertEquals(200, it.code) }
            }
        } finally {
            client.connectionPool.evictAll()
        }
    }
}
