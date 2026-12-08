package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.plugin.api.DanmakuDescriptor
import com.muedsa.plugscape.plugin.api.DanmakuMatch
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.install.FilePluginVersionStore
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.encodedPath
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PluginContentServiceTest {

    @Test
    fun danmakuFlagsControlStaticAndLiveCallsAndCancellationRunsCleanup() = runBlocking {
        val root = Files.createTempDirectory("plugscape-danmaku-stream").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val data = PluginDataStores()
        val proxy = DandanplayService(
            http = HttpClient(MockEngine { request ->
                assertEquals("proxy.example.test", request.url.host)
                assertEquals("/api/v2/comment/103", request.url.encodedPath)
                assertEquals("test-proxy-token", request.headers["X-Proxy-Token"])
                respond("""{"count":1,"comments":[{"p":"1,1,16777215,1","m":"代理弹幕"}]}""")
            }),
            bindings = data.storage,
            baseUrl = "https://proxy.example.test",
            proxyToken = "test-proxy-token",
        )
        val service = PluginContentService(manager, data = data, dandanplayGateway = proxy)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(
                """
                {
                  "id": "com.test.danmaku", "name": "弹幕测试", "version": "1.0.0",
                  "apiVersion": "1.0", "entry": "main.js", "permissions": ["storage"]
                }
                """.trimIndent(),
            )
            source.resolve("main.js").writeText(
                """
                import { defineSource, storage } from "@plugscape/sdk";

                export default defineSource({
                  search() { return { items: [] }; },
                  getDanmaku(episode) {
                    return [{ timeMs: 1000, mode: "top", text: episode.extras.cid }];
                  },
                  getDanmakuStream(episode, emit) {
                    emit([{ id: 5, text: "首批:" + episode.extras.cid }]);
                    const timer = setTimeout(() => emit([{ mode: "bottom", text: "后续:" + episode.extras.cid }]), 20);
                    return async () => {
                      clearTimeout(timer);
                      await storage.set("cleaned", true);
                    };
                  },
                });
                """.trimIndent(),
            )
            val pluginId = manager.installFromDirectory(source.absolutePath).manifest.id
            val episode = Episode("e1", "示例剧集", extras = mapOf("cid" to "track-1"))
            val staticOnly = episode.copy(danmaku = DanmakuDescriptor("custom", static = true))
            val liveOnly = episode.copy(danmaku = DanmakuDescriptor("custom", stream = true))
            val disabled = episode.copy(danmaku = DanmakuDescriptor("none", static = true, stream = true))
            val proxyOnly = episode.copy(
                danmaku = DanmakuDescriptor("dandanplay", episodeId = 103, match = DanmakuMatch("示例作品", 3)),
            )

            val static = service.getDanmaku(pluginId, staticOnly).single()
            assertEquals(1000L, static.timeMs)
            assertEquals("top", static.mode)
            assertEquals("track-1", static.text)
            assertEquals("代理弹幕", service.getDanmaku(pluginId, proxyOnly).single().text)
            for (off in listOf(episode, disabled, liveOnly)) {
                assertTrue(service.getDanmaku(pluginId, off).isEmpty())
            }
            for (off in listOf(episode, disabled, staticOnly, proxyOnly)) {
                assertTrue(withTimeout(5_000) { service.getDanmakuStream(pluginId, off).toList() }.isEmpty())
            }

            val live = withTimeout(5_000) { service.getDanmakuStream(pluginId, liveOnly).take(2).toList() }
            assertEquals(listOf("首批:track-1", "后续:track-1"), live.map { it.single().text })
            assertEquals("5", live.first().single().id)
            assertEquals("bottom", live.last().single().mode)
            assertEquals("true", data.storage.read(pluginId)["cleaned"])
        } finally {
            service.close()
            proxy.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun searchDetailAndResolveThroughJsPlugin() {
        runBlocking {
            val root = Files.createTempDirectory("plugscape-content").toFile()
            try {
                val source = File(root, "source").apply { mkdirs() }
                File(source, "plugin.json").writeText(
                    """
                    {
                      "id": "com.example.content",
                      "name": "内容测试",
                      "version": "1.0.0",
                      "apiVersion": "1.0",
                      "entry": "main.js",
                      "permissions": ["storage"]
                    }
                    """.trimIndent(),
                )
                File(source, "main.js").writeText(
                    """
                    import { defineSource } from "@plugscape/sdk";

                    let searches = 0;
                    export default defineSource({
                      async home() {
                        return { rows: [{ title: "热门", items: [{ id: "m1", title: "home" }] }] };
                      },
                      async catalogConfig() {
                        return {
                          groups: [{
                            key: "kind",
                            title: "类型",
                            options: [{ label: "全部", value: "all", selected: true }],
                          }],
                        };
                      },
                      async catalog(selection, cursor) {
                        return {
                          items: [{
                            id: "c1",
                            title: "catalog:" + (selection.kind?.[0] ?? "none") + ":" + String(cursor),
                          }],
                          next: cursor === undefined ? "offset=8&tag=文字" : null,
                        };
                      },
                      async search(query) {
                        if (++searches > 1) throw new Error("没有 init 的插件每次调用使用独立会话");
                        return { items: [{ id: "m1", title: "result:" + query }] };
                      },
                      async getDetail(id) {
                        return {
                          id,
                          title: "detail:" + id,
                          episodes: [{
                            id: "e1", title: "EP1", canonicalEpisodeId: "s01e01",
                            cover: { url: "https://example.com/legacy-cover.jpg" },
                          }],
                        };
                      },
                      async resolvePlay(episode) {
                        return { url: "https://example.com/" + episode.id + ".m3u8", kind: "hls" };
                      },
                    });
                    """.trimIndent(),
                )

                val dataDir = root.resolve("data").absolutePath
                val manager = DefaultPluginManager(
                    dataDir = dataDir,
                    store = FilePluginVersionStore(
                        root.resolve("data/plugin-versions.json").absolutePath.toPath(),
                    ),
                )
                val installed = manager.installFromDirectory(source.absolutePath)
                val service = PluginContentService(manager)

                val search = service.search(installed, "hello")
                assertEquals("result:hello", search.items.single().title)
                assertEquals("result:again", service.search(installed, "again").items.single().title)

                val home = service.home(installed)
                assertEquals("热门", home.rows.single().title)
                assertEquals("home", home.rows.single().items.single().title)

                val config = service.catalogConfig(installed)
                assertEquals("kind", config.groups.single().key)

                val catalog = service.catalog(
                    plugin = installed,
                    selection = mapOf("kind" to listOf("all")),
                    cursor = null,
                )
                assertEquals("catalog:all:undefined", catalog.items.single().title)
                assertEquals("offset=8&tag=文字", catalog.next)
                val nextCatalog = service.catalog(installed, mapOf("kind" to listOf("all")), catalog.next)
                assertEquals("catalog:all:offset=8&tag=文字", nextCatalog.items.single().title)

                val detail = service.detail(installed, "m1")
                assertEquals("detail:m1", detail.title)
                assertEquals("EP1", detail.episodes.single().title)
                assertEquals("s01e01", detail.episodes.single().canonicalEpisodeId)

                val play = service.resolvePlay(installed, detail.episodes.single(), null)
                assertEquals("https://example.com/e1.m3u8", play.url)
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun businessCallsRejectUndeclaredPermissionsBeforeAccessingHostResources() = runBlocking {
        val root = Files.createTempDirectory("plugscape-runtime-permissions").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val data = PluginDataStores()
        val engine = MockEngine { error("未声明网络权限时不能发起请求") }
        val service = PluginContentService(manager, data = data, httpClientFactory = { HttpClient(engine) })
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(
                """
                {
                  "id": "com.test.permissions", "name": "运行权限测试", "version": "1.0.0",
                  "apiVersion": "1.0", "entry": "main.js"
                }
                """.trimIndent(),
            )
            source.resolve("main.js").writeText(
                """
                import { defineSource, http, secrets, storage } from "@plugscape/sdk";

                export default defineSource({
                  async search(permission) {
                    if (permission === "network") await http.fetch("https://example.test/search");
                    if (permission === "storage") await storage.set("blocked", true);
                    if (permission === "secrets") await secrets.set("blocked", "demo");
                    return { items: [] };
                  },
                });
                """.trimIndent(),
            )
            val pluginId = manager.installFromDirectory(source.absolutePath).manifest.id

            for (permission in listOf("network", "storage", "secrets")) {
                val error = assertFailsWith<PluginError.PermissionDenied> { service.search(pluginId, permission) }
                assertEquals(permission, error.permission)
            }
            assertTrue(data.storage.read(pluginId).isEmpty())
            assertTrue(data.secrets.read(pluginId).isEmpty())
        } finally {
            service.close()
            engine.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun passesEpisodeExtrasThroughPlaybackAndDanmaku() = runBlocking {
        val root = Files.createTempDirectory("plugscape-episode-api").toFile()
        val manager = DefaultPluginManager(dataDir = root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(
                """
                {
                  "id": "com.example.episode",
                  "name": "剧集参数测试",
                  "version": "1.0.0",
                  "apiVersion": "1.0", "entry": "main.js"
                }
                """.trimIndent(),
            )
            source.resolve("main.js").writeText(
                """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  search() { return { items: [] }; },
                  getDetail(id) {
                    const line = (id, providerId, danmakuId) => ({
                      id, name: id, episodes: [{
                        id: "ep1", title: "第 1 集", canonicalEpisodeId: "season-1:1",
                        danmaku: { type: "custom", static: true },
                        extras: { providerId, danmakuId },
                      }],
                    });
                    return {
                      id, title: "双线路作品", playSources: [
                        line("primary", "provider-a", "dm-a"),
                        line("backup", "provider-b", "dm-b"),
                      ],
                    };
                  },
                  async resolvePlay(episode, { lineId, routeId }) {
                    return { url: "https://example.com/" + routeId + "/" + lineId + "/"
                      + episode.extras.providerId + ".mp4", kind: "mp4" };
                  },
                  async getDanmaku(episode) {
                    return [{ timeMs: 1000, text: episode.canonicalEpisodeId + ":" + episode.extras.danmakuId }];
                  },
                });
                """.trimIndent(),
            )

            val pluginId = manager.installFromDirectory(source.absolutePath).manifest.id
            val (primary, backup) = service.getDetail(pluginId, "m1").playSources
            val first = primary.episodes.single()
            val second = backup.episodes.single()
            assertEquals(first.id, second.id)

            val primaryPlay = service.resolvePlay(pluginId, first, primary.id, routeId = "cdn")
            val backupPlay = service.resolvePlay(pluginId, second, backup.id, routeId = "cdn")
            assertEquals("https://example.com/cdn/primary/provider-a.mp4", primaryPlay.url)
            assertEquals("https://example.com/cdn/backup/provider-b.mp4", backupPlay.url)
            assertEquals("season-1:1:dm-a", service.getDanmaku(pluginId, first).single().text)
            assertEquals("season-1:1:dm-b", service.getDanmaku(pluginId, second).single().text)
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }
}
