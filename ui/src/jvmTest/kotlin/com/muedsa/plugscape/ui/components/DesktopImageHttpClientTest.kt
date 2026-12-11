package com.muedsa.plugscape.ui.components

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DesktopImageHttpClientTest {
    @Test
    fun `图片重定向只向初始来源发送 Cookie`() = runBlocking {
        createDesktopImageHttpClient { false }.use { client ->
            withTimeout(10_000) {
                verifyImageRedirectCookies { url, headers ->
                    val response = client.get(url) {
                        headers.forEach { (name, value) -> header(name, value) }
                    }
                    assertEquals(HttpStatusCode.OK, response.status)
                }
            }
        }
    }
}
