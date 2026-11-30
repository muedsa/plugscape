package com.muedsa.plugscape.plugin.runtime.storage

import io.ktor.http.Cookie
import io.ktor.http.Url
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PluginCookiesStorageTest {

    @Test
    fun matchesHostDomainPathAndSecureAndDeletesOnlyMatchingScope() = runTest {
        val jar = PluginCookiesStorage("example", MemoryPluginDataStore())
        val origin = Url("https://example.test/auth/login")
        jar.addCookie(origin, Cookie("local", "host-only"))
        jar.addCookie(origin, Cookie("session", "root", domain = ".EXAMPLE.test", path = "/", secure = true))
        jar.addCookie(origin, Cookie("session", "folder", domain = "example.test", path = "/auth/", secure = true))
        jar.addCookie(origin, Cookie("foreign", "ignore", domain = "another.test", path = "/"))

        assertEquals(listOf("folder", "root"), jar.get(Url("https://media.example.test/auth/read")).map { it.value })
        assertEquals(setOf("host-only", "root"), jar.get(Url("https://example.test/auth")).map { it.value }.toSet())
        assertEquals(listOf("root"), jar.get(Url("https://example.test")).map { it.value })
        assertTrue(jar.get(Url("https://another.test/")).isEmpty())
        assertTrue(jar.get(Url("http://media.example.test/auth/read")).isEmpty())

        jar.addCookie(origin, Cookie("session", "", maxAge = 0, domain = "example.test", path = "/auth/", secure = true))
        assertEquals(listOf("root"), jar.get(Url("https://media.example.test/auth/read")).map { it.value })
    }

    @Test
    fun maxAgeKeepsItsOriginalDeadlineWhenStorageIsReopened() = runTest {
        val url = Url("https://example.test/")
        val store = MemoryPluginDataStore()
        var now = 1_700_000_000_000L
        val first = PluginCookiesStorage("example", store) { now }
        first.addCookie(url, Cookie("relative", "short", maxAge = 5, expires = GMTDate(now - 1_000)))
        first.addCookie(url, Cookie("absolute", "long", expires = GMTDate(now + 8_000)))
        first.close()

        now += 4_000
        val reopened = PluginCookiesStorage("example", store) { now }
        assertEquals(setOf("relative", "absolute"), reopened.get(url).map { it.name }.toSet())
        now += 1_000
        assertEquals(listOf("absolute"), reopened.get(url).map { it.name })
        assertEquals(1, store.read("example").size)
        now += 3_000
        assertTrue(reopened.get(url).isEmpty())
        assertTrue(store.read("example").isEmpty())
    }
}
