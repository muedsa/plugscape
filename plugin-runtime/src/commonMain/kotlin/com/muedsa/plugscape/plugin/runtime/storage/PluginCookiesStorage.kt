package com.muedsa.plugscape.plugin.runtime.storage

import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.client.plugins.cookies.matches
import io.ktor.http.Cookie
import io.ktor.http.Url
import io.ktor.http.encodedPath
import com.muedsa.plugscape.plugin.runtime.NativeObject
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/** 同一插件的会话通过数据仓库共享 Cookie。应用使用现有的平台凭据保护将仓库写到本地。 */
internal class PluginCookiesStorage(
    private val pluginId: String,
    private val store: PluginDataStore,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : CookiesStorage {

    override suspend fun get(requestUrl: Url): List<Cookie> = matching(requestUrl).map { it.cookie }

    private suspend fun matching(requestUrl: Url): List<StoredCookie> {
        val cookies = store.read(pluginId).values.map { Json.decodeFromString<StoredCookie>(it) }
        val now = nowMillis()
        if (cookies.any { it.isExpired(now) }) {
            // 在更新时重新判断过期，避免删除读取之后由其他请求续期的 Cookie。
            store.update(pluginId) { it.withoutExpired(now) }
        }
        return cookies.filter { !it.isExpired(now) && it.matches(requestUrl) }
            .sortedByDescending { it.cookie.path?.length ?: 0 }
    }

    internal suspend fun listForPlugin(url: Url, name: String? = null): List<NativeObject> = matching(url)
        .filter { name == null || it.cookie.name == name }
        .map { entry ->
            val cookie = entry.cookie
            mapOf("name" to cookie.name, "value" to cookie.value, "domain" to cookie.domain, "path" to cookie.path,
                "hostOnly" to entry.hostOnly, "secure" to cookie.secure, "httpOnly" to cookie.httpOnly,
                "expiresAt" to entry.expiresAt)
        }

    /** 删除与 URL 匹配的指定 Cookie。所有修改仍由加密仓库按插件 ID 串行处理。 */
    internal suspend fun removeForPlugin(url: Url, name: String, domain: String?, path: String?): Int {
        var removed = 0
        store.update(pluginId) { values ->
            val before = values.withoutExpired(nowMillis())
            val after = before.filterValues { raw ->
                val entry = Json.decodeFromString<StoredCookie>(raw)
                val cookie = entry.cookie
                !(entry.matches(url) && cookie.name == name &&
                    (domain == null || cookie.domain == domain.trimStart('.').lowercase()) &&
                    (path == null || cookie.path == path))
            }
            removed = before.size - after.size
            after
        }
        return removed
    }

    internal suspend fun clearForPlugin(): Int {
        var removed = 0
        store.update(pluginId) { values ->
            removed = values.withoutExpired(nowMillis()).size
            emptyMap()
        }
        return removed
    }

    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) {
        if (cookie.name.isBlank()) return
        val requestedDomain = cookie.domain?.trim()?.takeIf { it.isNotEmpty() }
        val domain = (requestedDomain?.trimStart('.') ?: requestUrl.host).lowercase()
        // 校验来源域名和安全连接。服务端可以为不同于当前请求路径的目录设置 Cookie。
        if (domain.isEmpty() || !cookie.copy(domain = domain, path = "/").matches(requestUrl)) return

        val path = cookie.path?.takeIf { it.startsWith('/') }
            ?: requestUrl.encodedPath.substringBeforeLast('/', "").ifEmpty { "/" }
        val key = Json.encodeToString(listOf(domain, path, cookie.name))
        val now = nowMillis()
        // Max-Age 在接收时换算成绝对时间，重启后沿用同一过期时刻。
        val expiresAt = cookie.maxAge?.let { now + it * 1000L } ?: cookie.expires?.timestamp
        val entry = StoredCookie(cookie.copy(domain = domain, path = path), requestedDomain == null, expiresAt)
        store.update(pluginId) { values ->
            val active = values.withoutExpired(now)
            if (entry.isExpired(now)) active - key else active + (key to Json.encodeToString(entry))
        }
    }

    override fun close() = Unit

    private fun Map<String, String>.withoutExpired(now: Long): Map<String, String> =
        filterValues { !Json.decodeFromString<StoredCookie>(it).isExpired(now) }

    @Serializable
    private data class StoredCookie(val cookie: Cookie, val hostOnly: Boolean, val expiresAt: Long?) {
        fun isExpired(now: Long): Boolean = expiresAt != null && expiresAt <= now

        fun matches(url: Url): Boolean =
            (!hostOnly || cookie.domain.equals(url.host, ignoreCase = true)) &&
                // Ktor 会给请求路径补尾斜杠。这里保留 /folder/ 与 /folder 的作用域差异。
                cookie.path != url.encodedPath.ifEmpty { "/" } + "/" && cookie.matches(url)
    }
}
