package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.DandanplayBindingKey
import com.muedsa.plugscape.core.EpisodeProgressKey
import com.muedsa.plugscape.plugin.api.DanmakuDescriptor
import com.muedsa.plugscape.plugin.api.DanmakuMatch
import com.muedsa.plugscape.plugin.api.DanmakuMatchDb
import com.muedsa.plugscape.plugin.runtime.storage.MemoryPluginDataStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DandanplayServiceTest {
    private val proxyToken = "test-proxy-token"
    private val proxyHeaders = mapOf("X-Proxy-Token" to proxyToken, "Authorization" to "Bearer test-only")

    @Test
    fun withoutProxyConfigurationTheServiceIsDisabled() {
        // 测试显式传入空配置，避免依赖构建机是否提供了真实凭据。
        assertNull(DandanplayService.create(MemoryPluginDataStore(), "", emptyMap()))
    }

    @Test
    fun proxyWithoutHeadersDoesNotSendDefaultCredentials() = runTest {
        val engine = MockEngine { request ->
            assertNull(request.headers["X-Proxy-Token"])
            assertNull(request.headers[HttpHeaders.Authorization])
            respond("""{"animes":[]}""")
        }
        service(engine, headers = emptyMap()).use { service ->
            assertEquals(emptyList(), service.search(DanmakuMatch("测试")).works)
        }
    }

    @Test
    fun searchesAnimeByDefaultAndLoadsTmdbSeasonsSeparately() = runTest {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            assertEquals("proxy.example.test", request.url.host)
            assertEquals(proxyToken, request.headers["X-Proxy-Token"])
            assertEquals("Bearer test-only", request.headers[HttpHeaders.Authorization])
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/api/v2/search/episodes" -> {
                    assertEquals("示例作品", request.url.parameters["anime"])
                    assertEquals("3", request.url.parameters["episode"])
                    respond(
                        """{"success":true,"animes":[{"animeId":1,"animeTitle":"示例作品","episodes":[{"episodeId":103,"episodeTitle":"第3集"}]}]}""",
                    )
                }
                "/api/v2/search/tmdb" -> {
                    assertEquals("示例作品", request.url.parameters["keyword"])
                    assertNull(request.url.parameters["episode"])
                    respond("""{"success":true,"animes":[{"bangumiId":"tmdb-tv-10","animeTitle":"示例作品"}]}""")
                }
                "/api/v2/bangumi/tmdb-tv-10" -> respond(
                    """
                    {"success":true,"bangumi":{
                      "seasons":[{"id":"s1","name":"第一季"},{"id":"s2","name":"第二季"}],
                      "episodes":[
                        {"seasonId":"s1","episodeId":203,"episodeTitle":"第3集","episodeNumber":"3"},
                        {"seasonId":"s2","episodeId":303,"episodeTitle":"第3集","episodeNumber":"3"}
                      ]
                    }}
                    """.trimIndent(),
                )
                else -> error("意外的弹弹play接口")
            }
        }
        service(engine).use { service ->
            val descriptor = Json.decodeFromString<DanmakuDescriptor>(
                """{"type":"dandanplay","match":{"title":"示例作品","episode":3}}""",
            )
            val anime = requireNotNull(descriptor.match)
            assertEquals(DanmakuMatchDb.ANIME, anime.db)
            assertEquals(103L, service.matchEpisode(anime))

            val tmdb = anime.copy(db = DanmakuMatchDb.TMDB)
            assertNull(service.matchEpisode(tmdb))
            val work = service.search(tmdb).works.single()
            assertEquals(listOf("第一季", "第二季"), service.episodes(work).map { it.season })
            assertEquals(listOf(203L, 303L), service.episodes(work).map { it.id })
            assertEquals(
                listOf("/api/v2/search/episodes", "/api/v2/search/tmdb", "/api/v2/bangumi/tmdb-tv-10"),
                paths,
            )
        }
    }

    @Test
    fun prefersTheExactPrimaryTitleAndReusesTheQueryAcrossAliasLists() = runTest {
        var searches = 0
        val engine = MockEngine { request ->
            searches++
            assertEquals("/api/v2/search/episodes", request.url.encodedPath)
            assertEquals("主标题", request.url.parameters["anime"])
            assertEquals("3", request.url.parameters["episode"])
            respond(
                """
                {"animes":[
                  {"animeId":1,"animeTitle":"主标题","episodes":[{"episodeId":103}]},
                  {"animeId":2,"animeTitle":"别名","episodes":[{"episodeId":203}]}
                ]}
                """.trimIndent(),
            )
        }
        service(engine).use { service ->
            val hint = DanmakuMatch("主标题", episode = 3, aliases = listOf("别名"))
            assertEquals(103L, service.matchEpisode(hint))
            assertEquals(2, service.search(hint.copy(aliases = listOf("另一写法"))).works.size)
            assertEquals(1, searches)
        }
    }

    @Test
    fun retriesWithDistinctAliasesInOrderAndAcceptsTheKnownOfficialTitle() = runTest {
        val titles = mutableListOf<String>()
        val engine = MockEngine { request ->
            assertEquals("/api/v2/search/episodes", request.url.encodedPath)
            assertEquals("3", request.url.parameters["episode"])
            val title = requireNotNull(request.url.parameters["anime"])
            titles += title
            when (title) {
                "主标题" -> respond(
                    """{"animes":[{"animeId":1,"animeTitle":"原文标题","episodes":[{"episodeId":103}]}]}""",
                )
                "未命中别名" -> respond(
                    """{"animes":[{"animeId":2,"animeTitle":"无关作品","episodes":[{"episodeId":203}]}]}""",
                )
                "原文标题" -> respond(
                    """{"animes":[{"animeId":1,"animeTitle":"主标题","episodes":[{"episodeId":103}]}]}""",
                )
                else -> error("收到非预期的查询标题 $title")
            }
        }
        service(engine).use { service ->
            val descriptor = Json.decodeFromString<DanmakuDescriptor>(
                """
                {
                  "type": "dandanplay",
                  "match": {
                    "title": "主标题",
                    "episode": 3,
                    "aliases": [" 主标题 ", "", " 未命中别名 ", "未命中别名", "原文标题", "后续别名"]
                  }
                }
                """.trimIndent(),
            )
            assertEquals(103L, service.matchEpisode(requireNotNull(descriptor.match)))
            assertEquals(listOf("主标题", "未命中别名", "原文标题"), titles)
        }
    }

    @Test
    fun retriesATmdbAliasAndUsesTheRequestedEpisodeNumber() = runTest {
        val keywords = mutableListOf<String>()
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v2/search/tmdb" -> {
                    val keyword = requireNotNull(request.url.parameters["keyword"])
                    keywords += keyword
                    assertNull(request.url.parameters["episode"])
                    when (keyword) {
                        "剧集主标题" -> respond("""{"animes":[]}""")
                        "剧集别名" -> respond("""{"animes":[{"bangumiId":"tmdb-tv-10","animeTitle":"剧集别名"}]}""")
                        else -> error("收到非预期的 TMDB 关键词 $keyword")
                    }
                }
                "/api/v2/bangumi/tmdb-tv-10" -> respond(
                    """
                    {"bangumi":{"episodes":[
                      {"episodeId":302,"episodeNumber":"2"},
                      {"episodeId":303,"episodeNumber":"3"}
                    ]}}
                    """.trimIndent(),
                )
                else -> error("收到非预期的 TMDB 请求")
            }
        }
        service(engine).use { service ->
            val hint = DanmakuMatch("剧集主标题", episode = 3, db = DanmakuMatchDb.TMDB, aliases = listOf("剧集别名"))
            assertEquals(303L, service.matchEpisode(hint))
            assertEquals(listOf("剧集主标题", "剧集别名"), keywords)
        }
    }

    @Test
    fun sendsProxyTokenOnlyToTheProxyWhenCommentsRedirect() = runTest {
        var requests = 0
        val engine = MockEngine { request ->
            requests++
            assertNull(request.headers["X-AppId"])
            assertNull(request.headers["X-AppSecret"])
            assertNull(request.headers["X-Timestamp"])
            assertNull(request.headers["X-Signature"])
            if (request.url.host == "proxy.example.test") {
                assertEquals(proxyToken, request.headers["X-Proxy-Token"])
                assertEquals("Bearer test-only", request.headers[HttpHeaders.Authorization])
                assertEquals("/dandanplay/api/v2/comment/123", request.url.encodedPath)
                assertEquals("true", request.url.parameters["withRelated"])
                assertEquals("1", request.url.parameters["chConvert"])
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://cdn.example.test/123"))
            } else {
                assertEquals("cdn.example.test", request.url.host)
                assertNull(request.headers["X-Proxy-Token"])
                assertNull(request.headers[HttpHeaders.Authorization])
                assertEquals("/123", request.url.encodedPath)
                respond("""{"count":2,"comments":[{"cid":42,"p":"12.345,4,255,1","m":"测试弹幕"},{"cid":43,"p":"NaN,1,255,1","m":"无效时间"}]}""")
            }
        }
        service(engine, baseUrl = "https://proxy.example.test/dandanplay/").use { service ->
            val comment = service.comments(123).single()
            assertEquals(12_345L, comment.timeMs)
            assertEquals("bottom", comment.mode)
            assertEquals(255, comment.color)
            assertEquals("42", comment.id)
            assertEquals("测试弹幕", comment.text)
            assertEquals(listOf(comment), service.comments(123))
            assertEquals(2, requests)
        }
    }

    @Test
    fun repeatedRedirectsNeverReuseConfiguredHeadersEvenOnTheSameOrigin() = runTest {
        var requests = 0
        val engine = MockEngine { request ->
            val hop = requests++
            for ((name, value) in proxyHeaders) {
                assertEquals(if (hop == 0) value else null, request.headers[name])
            }
            when (hop) {
                0 -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://proxy.example.test/link"))
                1 -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://cdn.example.test/file"))
                2 -> respond("""{"count":0,"comments":[]}""")
                else -> error("意外的重定向请求")
            }
        }
        service(engine).use { service ->
            assertEquals(emptyList(), service.comments(42))
            assertEquals(3, requests)
        }
    }

    @Test
    fun manualBindingsTakePriorityAndUseCanonicalEpisodeIdentityWithinTheWork() = runTest {
        val requests = mutableListOf<String>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            requests += path
            val episodeId = path.substringAfterLast('/').toLong()
            respond("""{"count":1,"comments":[{"p":"1,1,16777215,1","m":"弹幕库 $episodeId"}]}""")
        }
        service(engine).use { service ->
            val first = DandanplayBindingKey("source", "media", EpisodeProgressKey.of("ep-a", "primary", "3"))
            val otherLine = EpisodeProgressKey.of("ep-b", "backup", "3")
            val otherBinding = first.copy(episode = otherLine)
            service.saveBinding(first, 103)
            assertEquals(103L, service.readBinding(otherBinding))
            assertNull(service.readBinding(first.copy(mediaId = "other")))
            assertNull(service.readBinding(first.copy(sourceId = "other")))
            assertEquals(emptyList(), requests)

            val descriptor = DanmakuDescriptor("dandanplay", episodeId = 999, match = DanmakuMatch("不正确的标题", 3))
            assertEquals("弹幕库 103", service.commentsFor(descriptor, otherBinding).single().text)
            service.saveBinding(otherBinding, 203)
            assertEquals("弹幕库 203", service.commentsFor(descriptor, first).single().text)
            assertEquals(listOf("/api/v2/comment/103", "/api/v2/comment/203"), requests)
        }
    }

    private fun service(
        engine: MockEngine,
        baseUrl: String = "https://proxy.example.test",
        headers: Map<String, String> = proxyHeaders,
    ): DandanplayService = DandanplayService(
        http = HttpClient(engine) { followRedirects = false },
        bindings = MemoryPluginDataStore(),
        baseUrl = baseUrl,
        proxyHeaders = headers,
        nowSeconds = { 1_735_689_600L },
    )
}
