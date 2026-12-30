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
import io.ktor.http.HttpHeaders
import io.ktor.http.encodedPath
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PluginContentServiceTest {

    @Test
    fun clearKeySurvivesThePluginBridgeButInvalidPayloadsStayOutOfErrors() = runBlocking {
        val root = Files.createTempDirectory("plugscape-clearkey").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(
                """
                {
                  "id": "com.test.clearkey", "name": "密钥测试", "version": "1.0.0",
                  "apiVersion": "1.0", "entry": "main.js"
                }
                """.trimIndent(),
            )
            val fixture = "00112233445566778899aabbccddeeff"
            source.resolve("main.js").writeText(
                """
                import { defineSource } from "@plugscape/sdk";
                export default defineSource({
                  init() {},
                  search() { return { items: [] }; },
                  resolvePlay(episode) {
                    const key = "$fixture";
                    const url = "https://example.test/video.mp4";
                    const video = { key, kid: "0123456789abcdef0123456789abcdef" };
                    const audio = { key: "112233445566778899AABBCCDDEEFF00", kid: "0123456789abcdef0123456789abcdea" };
                    if (episode.id === "missing") return { url, drm: { keys: [video] } };
                    if (episode.id === "bad") return { url, drm: { type: "clearkey", keys: [video] }, kind: "invalid" };
                    return {
                      url, kind: "mp4", drm: { type: "clearkey", keys: [{ key }] },
                      audio: { url: "https://example.test/audio.m4a", kind: "mp4", drm: { type: "clearkey", keys: [audio] } },
                      alternatives: [{
                        id: "backup", label: "备用", url: "https://example.test/video.mpd", kind: "dash",
                        drm: { type: "clearkey", keys: [video, audio] }
                      }]
                    };
                  }
                });
                """.trimIndent(),
            )
            val plugin = manager.installFromDirectory(source.absolutePath)
            val play = service.resolvePlay(plugin, Episode("valid", "正片"), null)
            assertEquals(fixture, play.drm?.keys?.single()?.key)
            assertNull(play.drm?.keys?.single()?.kid)
            assertEquals("112233445566778899AABBCCDDEEFF00", play.audio?.drm?.keys?.single()?.key)
            assertEquals(2, play.alternatives.single().drm?.keys?.size)
            assertFalse(play.toString().contains(fixture))
            for (id in listOf("missing", "bad")) {
                val error = assertFailsWith<IllegalArgumentException> {
                    service.resolvePlay(plugin, Episode(id, "无效"), null)
                }
                assertFalse(error.toString().contains(fixture))
                assertNull(error.cause)
            }
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }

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
            proxyHeaders = mapOf("X-Proxy-Token" to "test-proxy-token"),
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
    fun liveDanmakuWebSocketDeliversBurstInOrderAndClosesWithTheSession() = runBlocking {
        val burstSize = 1_024
        val burstWritten = CompletableDeferred<Unit>()
        val socketClosed = CompletableDeferred<CloseReason?>()
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                get("/login") {
                    call.response.headers.append(HttpHeaders.SetCookie, "session=fixture; Path=/")
                    call.respondText("ok")
                }
                get("/resume") {
                    // 第一条消息处理完之前让服务端发完整批，覆盖队列满后恢复读取的路径。
                    burstWritten.await()
                    call.respondText("ok")
                }
                webSocket("/stream", protocol = "danmaku-fixture") {
                    assertEquals("fixture", call.request.cookies["session"])
                    assertEquals("stream", call.request.cookies["manual"])
                    assertEquals("live", call.request.headers["X-Stream-Mode"])
                    assertEquals("start", (incoming.receive() as Frame.Text).readText())
                    repeat(burstSize) { send(Frame.Text(it.toString())) }
                    flush()
                    burstWritten.complete(Unit)
                    incoming.consumeEach { }
                    socketClosed.complete(closeReason.await())
                }
            }
        }.start(wait = false)
        val root = Files.createTempDirectory("plugscape-danmaku-websocket").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(
                """
                {
                  "id": "com.test.livews", "name": "实时弹幕连接测试", "version": "1.0.0",
                  "apiVersion": "1.0", "entry": "main.js", "permissions": ["network"]
                }
                """.trimIndent(),
            )
            source.resolve("main.js").writeText(
                """
                import { defineSource, http, ws } from "@plugscape/sdk";

                export default defineSource({
                  search() { return { items: [] }; },
                  async getDanmakuStream(episode, emit) {
                    const { address, count } = episode.extras;
                    await http.fetch("http://" + address + "/login", { ipFamily: "ipv4" });
                    const socket = await ws.connect("ws://" + address + "/stream", {
                      ipFamily: "ipv4",
                      protocols: ["danmaku-fixture"],
                      headers: { Cookie: "manual=stream", "X-Stream-Mode": "live" },
                    });
                    let next = 0;
                    socket.onError(message => emit([{ text: message }]));
                    socket.onMessage(async data => {
                      if (data !== String(next)) throw new Error("消息顺序错误: " + data + " / " + next);
                      if (next === 0) await http.fetch("http://" + address + "/resume", { ipFamily: "ipv4" });
                      next++;
                      if (next === Number(count)) emit([{ text: "收到 " + next + " 条" }]);
                    });
                    await socket.send("start");
                    return async () => { await socket.close(4003, "stream stopped"); };
                  },
                });
                """.trimIndent(),
            )
            val pluginId = manager.installFromDirectory(source.absolutePath).manifest.id
            val port = server.engine.resolvedConnectors().single().port
            val episode = Episode(
                "live",
                "直播",
                extras = mapOf("address" to "localhost:$port", "count" to burstSize.toString()),
                danmaku = DanmakuDescriptor("custom", stream = true),
            )
            val batch = withTimeout(20_000) { service.getDanmakuStream(pluginId, episode).first() }
            assertEquals("收到 $burstSize 条", batch.single().text)
            val close = withTimeout(5_000) { socketClosed.await() }
            assertEquals(4003.toShort(), close?.code)
            assertEquals("stream stopped", close?.message)
        } finally {
            service.close()
            server.stop(gracePeriodMillis = 0, timeoutMillis = 2_000)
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
