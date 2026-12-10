package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.DandanplayBindingKey
import com.muedsa.plugscape.core.DandanplayEpisode
import com.muedsa.plugscape.core.DandanplayGateway
import com.muedsa.plugscape.core.DandanplaySearchResult
import com.muedsa.plugscape.core.DandanplayWork
import com.muedsa.plugscape.core.dandanplaySearchTitles
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.DanmakuMatch
import com.muedsa.plugscape.plugin.api.DanmakuMatchDb
import com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient
import com.muedsa.plugscape.plugin.runtime.readBoundedBody
import com.muedsa.plugscape.plugin.runtime.storage.FilePluginDataStore
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStore
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath
import kotlin.time.Clock

/** 由宿主调用兼容官方响应的弹弹play代理，上游的鉴权由代理完成。 */
class DandanplayService internal constructor(
    private val http: HttpClient,
    private val bindings: PluginDataStore,
    baseUrl: String,
    private val proxyToken: String,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
) : DandanplayGateway, AutoCloseable {
    private val apiBaseUrl = baseUrl.trim().trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }
    private val searches = DandanplayCache<DanmakuMatch, DandanplaySearchResult>(24, 7_200L, nowSeconds)
    private val details = DandanplayCache<String, List<DandanplayEpisode>>(8, 21_600L, nowSeconds)
    private val comments = DandanplayCache<Long, List<DanmakuComment>>(4, 21_600L, nowSeconds)

    override suspend fun readBinding(key: DandanplayBindingKey): Long? =
        bindings.read(key.sourceId)[key.storedKey()]?.toLongOrNull()?.takeIf { it > 0 }

    override suspend fun saveBinding(key: DandanplayBindingKey, episodeId: Long) {
        require(episodeId > 0)
        bindings.update(key.sourceId) { it + (key.storedKey() to episodeId.toString()) }
    }

    /** 手动匹配按插件保存。删除插件时移除对应绑定，弹幕缓存由作品和剧集共用。 */
    internal suspend fun clearBindings(pluginId: String) = bindings.clear(pluginId)

    // 序列化组合键，避免插件自定义作品 ID 中的分隔符造成碰撞。
    private fun DandanplayBindingKey.storedKey(): String = json.encodeToString(listOf(mediaId, episode.value))

    // 播放页也直接调用搜索服务，响应解码和整理应在后台完成。
    override suspend fun search(match: DanmakuMatch): DandanplaySearchResult = withContext(Dispatchers.Default) {
        // 缓存键只包含单次查询所需的参数，别名由自动匹配流程逐项提交。
        val hint = match.copy(
            title = match.title.trim(),
            episode = match.episode?.takeIf { it > 0 },
            aliases = emptyList(),
        )
        require(hint.title.length >= 2) { "请输入至少两个字符的作品名" }
        searches.getOrLoad(hint) {
            val path: String
            val params: Map<String, String>
            when (hint.db) {
                DanmakuMatchDb.ANIME -> {
                    path = "/api/v2/search/episodes"
                    params = buildMap {
                        put("anime", hint.title)
                        hint.episode?.let { put("episode", it.toString()) }
                    }
                }
                DanmakuMatchDb.TMDB -> {
                    path = "/api/v2/search/tmdb"
                    params = mapOf("keyword" to hint.title)
                }
            }
            val result = json.decodeFromString<SearchResponse>(fetch(path, params))
            checkResponse(result.success, result.errorCode)
            val works = result.animes.orEmpty().mapNotNull { work ->
                val id = work.bangumiId?.takeIf(::validWorkId)
                    ?: work.animeId?.takeIf { it > 0 }?.toString() ?: return@mapNotNull null
                val title = work.animeTitle?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val subtitle = listOfNotNull(work.typeDescription, work.startDate?.take(4))
                    .filter(String::isNotBlank).joinToString(" · ").ifBlank { null }
                DandanplayWork(
                    id = id,
                    title = title,
                    subtitle = subtitle,
                    episodes = if (hint.db == DanmakuMatchDb.ANIME) {
                        work.episodes.orEmpty().mapNotNull { it.toEpisode(emptyMap()) }
                    } else null,
                )
            }
            DandanplaySearchResult(works, result.hasMore)
        }
    }

    override suspend fun episodes(work: DandanplayWork): List<DandanplayEpisode> = withContext(Dispatchers.Default) {
        work.episodes?.let { return@withContext it }
        require(validWorkId(work.id)) { "弹弹play作品编号无效" }
        details.getOrLoad(work.id) {
            val path = "/api/v2/bangumi/${work.id}"
            val result = json.decodeFromString<DetailResponse>(fetch(path))
            checkResponse(result.success, result.errorCode)
            val detail = result.bangumi ?: return@getOrLoad emptyList()
            val seasons = detail.seasons.orEmpty().mapNotNull { season ->
                val id = season.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                id to season.name?.takeIf { it.isNotBlank() }
            }.toMap()
            detail.episodes.orEmpty().mapNotNull { it.toEpisode(seasons) }
        }
    }

    override suspend fun matchEpisode(hint: DanmakuMatch): Long? {
        val number = hint.episode?.takeIf { it > 0 } ?: return null
        val primaryTitle = hint.title.trim()
        val titles = dandanplaySearchTitles(hint.title, hint.aliases)
        val knownTitles = titles.map { it.normalizedTitle() }.toSet()
        for (title in titles) {
            val results = search(hint.copy(title = title))
            if (results.hasMore) continue
            val queriedTitle = title.normalizedTitle()
            val exactMatches = results.works.filter { it.title.normalizedTitle() == queriedTitle }
            // 主标题查询按主标题判定。回退查询别名时，服务可能返回作品的正式标题。
            val matchingWorks = if (exactMatches.isEmpty() && title != primaryTitle) {
                results.works.filter { it.title.normalizedTitle() in knownTitles }
            } else exactMatches
            val work = matchingWorks.singleOrNull() ?: continue
            // anime 的集数已由服务端过滤。TMDB 同一集号可能出现在多季，只有唯一结果才采用。
            val episodes = episodes(work)
            val candidates = if (hint.db == DanmakuMatchDb.TMDB) {
                episodes.filter { it.number?.toIntOrNull() == number }
            } else episodes
            candidates.singleOrNull()?.let { return it.id }
        }
        return null
    }

    override suspend fun comments(episodeId: Long): List<DanmakuComment> {
        require(episodeId > 0) { "弹弹play剧集编号无效" }
        // 首版固定下载整合弹幕及简体文字。如果开放选项，缓存键应包含这些参数。
        return comments.getOrLoad(episodeId) {
            withContext(Dispatchers.Default) {
                val body = fetch(
                    path = "/api/v2/comment/$episodeId",
                    params = mapOf("withRelated" to "true", "chConvert" to "1"),
                    followCommentRedirect = true,
                )
                DanmakuParser.parseDandanplay(body)
            }
        }
    }

    private suspend fun fetch(
        path: String,
        params: Map<String, String> = emptyMap(),
        followCommentRedirect: Boolean = false,
    ): String {
        // 代理可部署在子路径下，基础地址的路径前缀也要随每次 API 请求发送。
        var target = URLBuilder("$apiBaseUrl$path").apply {
            params.forEach { (name, value) -> parameters.append(name, value) }
        }.build()
        repeat(3) { hop ->
            var location: String? = null
            val body = http.prepareGet(target) {
                // 代理令牌只用于首跳，弹幕下载地址可能属于其他域名。
                if (hop == 0) header("X-Proxy-Token", proxyToken)
            }.execute { response ->
                when {
                    response.status.isSuccess() -> {
                        val limit = if (followCommentRedirect) 8L * 1024 * 1024 else 1024L * 1024
                        response.readBoundedBody(limit).decodeToString()
                    }
                    followCommentRedirect && response.status == HttpStatusCode.Found -> {
                        location = response.headers[HttpHeaders.Location] ?: error("弹弹play缺少弹幕下载地址")
                        null
                    }
                    response.status == HttpStatusCode.Forbidden || response.status == HttpStatusCode.Unauthorized ->
                        error("弹弹play代理拒绝请求（HTTP ${response.status.value}）")
                    response.status == HttpStatusCode.TooManyRequests ->
                        error("弹弹play请求额度受限，请稍后重试")
                    else -> error("弹弹play请求失败（HTTP ${response.status.value}）")
                }
            }
            if (body != null) return body
            // 代理可原样返回弹幕下载的 302，弹幕客户端随后访问 HTTPS 下载地址。
            target = URLBuilder(target).takeFrom(checkNotNull(location)).build()
            require(target.protocol == URLProtocol.HTTPS && target.user == null && target.password == null) {
                "弹弹play返回了无效的弹幕下载地址"
            }
        }
        error("弹弹play弹幕下载跳转次数过多")
    }

    private fun checkResponse(success: Boolean?, errorCode: Int) {
        check(success != false && errorCode == 0) { "弹弹play查询失败（$errorCode）" }
    }

    override fun close() = http.close()

    private fun String.normalizedTitle(): String = lowercase().filterNot(Char::isWhitespace)

    private fun validWorkId(id: String): Boolean = id.isNotEmpty() && id.all {
        it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' || it == '-' || it == '_'
    }

    companion object {
        /** Android 和桌面共用的弹弹play代理基础地址。 */
        private const val PROXY_BASE_URL = "https://ddp.muedsa.com"
        private const val PROXY_TOKEN = "HTaqghY9cQ9IoGbE"

        /** 基础地址留空时暂停弹弹play请求。地址可含代理前缀，API 路径由服务追加。 */
        fun persistent(dataDir: String): DandanplayService? {
            if (PROXY_BASE_URL.isBlank()) return null
            return DandanplayService(
                http = createPlatformHttpClient {
                    followRedirects = false
                    expectSuccess = false
                    install(HttpTimeout) { requestTimeoutMillis = 8_000 }
                },
                bindings = FilePluginDataStore(dataDir.toPath() / "host-data" / "dandanplay" / "bindings"),
                baseUrl = PROXY_BASE_URL,
                proxyToken = PROXY_TOKEN,
            )
        }
    }
}

/** 限量存储当次运行的结果。同一类查询按序执行，同键并发请求命中刚写入的结果。 */
private class DandanplayCache<K, V>(
    private val capacity: Int,
    private val ttlSeconds: Long,
    private val nowSeconds: () -> Long,
) {
    private val lock = Mutex()
    private val entries = linkedMapOf<K, Pair<Long, V>>()

    suspend fun getOrLoad(key: K, load: suspend () -> V): V = lock.withLock {
        val cached = entries.remove(key)
        if (cached != null && cached.first > nowSeconds()) {
            entries[key] = cached
            return@withLock cached.second
        }
        val value = load()
        entries[key] = (nowSeconds() + ttlSeconds) to value
        if (entries.size > capacity) entries.remove(entries.keys.first())
        value
    }
}

@Serializable
private data class SearchResponse(
    val success: Boolean? = null,
    val errorCode: Int = 0,
    val hasMore: Boolean = false,
    val animes: List<SearchWork>? = null,
)

@Serializable
private data class SearchWork(
    val animeId: Long? = null,
    val bangumiId: String? = null,
    val animeTitle: String? = null,
    val typeDescription: String? = null,
    val startDate: String? = null,
    val episodes: List<EpisodeItem>? = null,
)

@Serializable
private data class DetailResponse(
    val success: Boolean? = null,
    val errorCode: Int = 0,
    val bangumi: WorkDetail? = null,
)

@Serializable
private data class WorkDetail(val seasons: List<SeasonItem>? = null, val episodes: List<EpisodeItem>? = null)

@Serializable
private data class SeasonItem(val id: String? = null, val name: String? = null)

@Serializable
private data class EpisodeItem(
    val episodeId: Long? = null,
    val episodeTitle: String? = null,
    val episodeNumber: String? = null,
    val seasonId: String? = null,
) {
    fun toEpisode(seasons: Map<String, String?>): DandanplayEpisode? {
        val id = episodeId?.takeIf { it > 0 } ?: return null
        val title = episodeTitle?.takeIf { it.isNotBlank() } ?: episodeNumber ?: "剧集 $id"
        return DandanplayEpisode(id, title, episodeNumber, seasonId?.let { seasons[it] ?: it })
    }
}
