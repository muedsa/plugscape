package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.SourceSearchStatus
import com.muedsa.plugscape.core.progressKey
import com.muedsa.plugscape.plugin.api.CardLayout
import com.muedsa.plugscape.plugin.api.ChannelContent
import com.muedsa.plugscape.plugin.api.DanmakuDescriptor
import com.muedsa.plugscape.plugin.api.DanmakuMatch
import com.muedsa.plugscape.plugin.api.PageBlock
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.StreamKind
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.storage.AesGcmPluginDataProtection
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import java.io.File
import java.nio.file.Files
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExampleBundleTest {

    @Test
    fun packagedSimplePluginRuns() = runBlocking {
        val sourceDir = listOf(File("examples/simple"), File("../examples/simple"))
            .first { it.resolve("plugin.json").isFile }
        val zip = sourceDir.resolve("dist/simple.zip")
        check(zip.isFile) { "找不到 Simple 插件包，请先运行 pnpm --filter @plugscape/example-simple build。" }
        val root = Files.createTempDirectory("plugscape-simple").toFile()
        val manager = DefaultPluginManager(dataDir = root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            // 测试直接安装用户拿到的 ZIP，覆盖脚本实际生成的清单、入口与压缩格式。
            val plugin = manager.installFromZip(zip.absolutePath)

            val rows = service.home(plugin).rows
            assertEquals(listOf(CardLayout.POSTER, CardLayout.WIDE, CardLayout.COMPACT), rows.map { it.layout })
            assertEquals(listOf(0.707, 16.0 / 9.0, 1.5), rows.map { it.aspect })
            assertEquals(rows.map { it.id }, plugin.manifest.channels.map { it.id })
            assertTrue(plugin.manifest.pages.any { it.id == "performance" })
            for ((row, channel) in rows.zip(plugin.manifest.channels)) {
                assertEquals(row.title, channel.title)
                assertEquals(
                    ChannelContent(row.items, row.layout, row.aspect),
                    service.getChannel(plugin.manifest.id, channel.id),
                )
            }
            val featured = rows.first().items
            assertEquals(18, featured.size)
            assertEquals(featured.size, featured.map { it.id }.toSet().size)
            assertTrue(featured.all { it.cover?.url?.startsWith("https://") == true })
            assertEquals("2008 · 9:56 · 3D 动画", featured.first().subtitle)
            assertTrue(assertNotNull(featured.first().cover?.aspect) < 1.0)
            assertTrue(assertNotNull(rows[1].items.first().cover?.aspect) > 1.0)

            // 开放电影栏目保留原有作品。弹弹play样例也进入目录和通用搜索。
            val frieren = service.search(plugin, "芙莉莲").items.single()
            assertEquals("frieren-dandanplay-aliases", frieren.id)
            assertTrue(rows[1].items.any { it.id == frieren.id })
            val library = featured + frieren

            val catalogConfig = service.catalogConfig(plugin)
            assertEquals(listOf("type", "kind", "tag"), catalogConfig.groups.map { it.key })
            val first = service.catalog(plugin, emptyMap())
            val second = service.catalog(plugin, emptyMap(), assertNotNull(first.next))
            val last = service.catalog(plugin, emptyMap(), assertNotNull(second.next))
            assertEquals(listOf(8, 8, 3), listOf(first.items.size, second.items.size, last.items.size))
            assertEquals(library, first.items + second.items + last.items)
            assertNull(last.next)
            val filtered = service.catalog(
                plugin = plugin,
                selection = mapOf("type" to listOf("2d"), "tag" to listOf("科幻", "冒险")),
            )
            assertEquals(listOf("hero", frieren.id), filtered.items.map { it.id })
            val hls = service.catalog(plugin, mapOf("kind" to listOf("hls")))
            assertEquals(listOf("big-buck-bunny", "dual-line-demo", "wing-it"), hls.items.map { it.id })

            val search = service.search(plugin, "示例")
            val searchNext = service.search(plugin, "示例", page = 2)
            assertTrue(search.hasMore)
            assertFalse(searchNext.hasMore)
            assertEquals(listOf(12, 7), listOf(search.items.size, searchNext.items.size))
            assertEquals(library, search.items + searchNext.items)
            val blenderNext = service.search(plugin, "Blender", page = 2)
            assertFalse(blenderNext.hasMore)
            assertEquals(featured.drop(12), blenderNext.items)
            assertEquals("sintel", service.search(plugin, "SINTEL 2010").items.single().id)
            assertTrue(service.search(plugin, "不存在的片名").items.isEmpty())

            val detail = service.detail(plugin, "caminandes")
            assertEquals(3, detail.episodes.size)
            assertEquals(listOf(1, 2, 3), detail.episodes.map { it.index })
            assertTrue(detail.episodes.all { (it.durationMs ?: 0) > 0 })
            assertTrue(assertNotNull(detail.backdrop?.aspect) > 1.0)
            assertTrue(detail.rows.single().items.none { it.id == detail.id })

            val aliasEpisode = service.detail(plugin, frieren.id).episodes.single()
            assertEquals(
                DanmakuDescriptor(
                    type = "dandanplay",
                    match = DanmakuMatch(
                        title = "葬送的芙莉莲（Plugscape 别名回退测试）",
                        episode = 1,
                        aliases = listOf("葬送のフリーレン", "葬送的芙莉莲", "Frieren: Beyond Journey's End"),
                    ),
                ),
                aliasEpisode.danmaku,
            )

            val bunny = service.detail(plugin, "demo-hls")
            assertEquals("big-buck-bunny", bunny.id)
            assertEquals(listOf("ep-mp4-1", "ep-hls-1"), bunny.episodes.map { it.id })
            val demoVideoBase = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video"
            val demoStreams = listOf(
                Triple(StreamKind.MP4, "$demoVideoBase/mp4/xgplayer-demo-720p.mp4", 90_080L),
                Triple(StreamKind.HLS, "$demoVideoBase/hls/xgplayer-demo.m3u8", 90_040L),
            )
            for ((episode, stream) in bunny.episodes.zip(demoStreams)) {
                val (kind, url, durationMs) = stream
                val play = service.resolvePlay(plugin, episode)
                assertEquals(kind, play.kind)
                assertEquals(url, play.url)
                assertEquals(durationMs, play.durationMs)
                assertEquals(episode.durationMs, play.durationMs)
                val (alternateKind, alternateUrl) = demoStreams.single { it.first != kind }
                val alternate = play.alternatives.single()
                assertEquals(alternateKind, alternate.kind)
                assertEquals(alternateUrl, alternate.url)
            }
            val staticDanmaku = service.danmaku(plugin, bunny.episodes.first())
            assertEquals(listOf(null, 22, 25, 12, null, null), staticDanmaku.map { it.size })
            val live = withTimeout(5_000) {
                service.getDanmakuStream(plugin.manifest.id, bunny.episodes.first()).first()
            }
            assertEquals("实时弹幕 1 · ${bunny.episodes.first().title}", live.single().text)
            assertEquals(18, live.single().size)
            checkDualLine(service, plugin.manifest.id)
            checkPages(manager, plugin.manifest.id, root.resolve("data"))
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }

    private suspend fun checkDualLine(service: PluginContentService, pluginId: String) {
        val card = service.search(pluginId, "双线路").items.single()
        assertEquals("dual-line-demo", card.id)
        val detail = service.getDetail(pluginId, card.id)
        assertTrue(detail.episodes.isEmpty())
        assertEquals(listOf("primary", "backup"), detail.playSources.map { it.id })
        val (primary, backup) = detail.playSources
        for (line in detail.playSources) {
            assertEquals(listOf(1, 2), line.episodes.map { it.index })
            assertTrue(line.episodes.all { it.durationMs == null })
        }

        val (primaryShared, primaryIndependent) = primary.episodes
        val (backupShared, backupIndependent) = backup.episodes
        assertNotEquals(primaryShared.id, backupShared.id)
        assertEquals(assertNotNull(primaryShared.canonicalEpisodeId), backupShared.canonicalEpisodeId)
        assertEquals(primaryShared.progressKey(primary.id), backupShared.progressKey(backup.id))

        assertEquals(primaryIndependent.id, backupIndependent.id)
        assertNull(primaryIndependent.canonicalEpisodeId)
        assertNull(backupIndependent.canonicalEpisodeId)
        assertNotEquals(primaryIndependent.progressKey(primary.id), backupIndependent.progressKey(backup.id))

        val sharedPlay = service.resolvePlay(pluginId, primaryShared, primary.id)
        assertEquals(StreamKind.MP4, sharedPlay.kind)
        assertNull(sharedPlay.durationMs)
        assertEquals(sharedPlay, service.resolvePlay(pluginId, backupShared, backup.id))
        val primaryPlay = service.resolvePlay(pluginId, primaryIndependent, primary.id)
        val backupPlay = service.resolvePlay(pluginId, backupIndependent, backup.id)
        assertEquals(StreamKind.MP4, primaryPlay.kind)
        assertEquals(StreamKind.HLS, backupPlay.kind)
        assertTrue(primaryPlay.url.endsWith(".mp4"))
        assertTrue(backupPlay.url.endsWith(".m3u8"))
        assertNull(primaryPlay.durationMs)
        assertNull(backupPlay.durationMs)
    }

    private suspend fun checkPages(manager: DefaultPluginManager, pluginId: String, directory: File) {
        val key = SecretKeySpec(ByteArray(32) { 7 }, "AES")
        val services = mutableListOf<PluginContentService>()
        fun createService(): PluginContentService = PluginContentService(
            manager,
            data = PluginDataStores.persistent(directory.absolutePath, AesGcmPluginDataProtection { key }),
        ).also(services::add)

        try {
            val service = createService()
            val spotlight = PluginPageRef(pluginId, "spotlight")
            val first = service.getPage(spotlight)
            val spotlightMedia = assertIs<PageBlock.Media>(first.blocks.single())
            assertEquals(CardLayout.POSTER, spotlightMedia.layout)
            assertEquals(0.707, spotlightMedia.aspect)

            val settings = PluginPageRef(pluginId, "settings")
            assertEquals("poster", service.getPage(settings).fields.single().default)
            service.updateSetting(settings, "spotlightLayout", "wide")
            assertEquals("wide", service.getPage(settings).fields.single().default)
            assertEquals(CardLayout.WIDE, assertIs<PageBlock.Media>(service.getPage(spotlight).blocks.single()).layout)
            assertEquals(CardLayout.WIDE, assertIs<PageBlock.Media>(createService().getPage(spotlight).blocks.single()).layout)

            val textCards = assertIs<PageResult.OpenPage>(service.onPageEvent(spotlight, PageEvent("text-cards")))
            val textPage = service.getPage(PluginPageRef(pluginId, textCards.pageId, textCards.args))
            val textBlocks = textPage.blocks.map { assertIs<PageBlock.Media>(it) }
            assertEquals(listOf(CardLayout.POSTER, CardLayout.TEXT), textBlocks.map { it.layout })
            assertEquals(listOf(true, false), textBlocks.map { it.horizontal })
            assertEquals(listOf(8, 8), textBlocks.map { it.items.size })
            assertTrue(textBlocks.all { block -> block.items.all { it.cover == null && it.title.isNotBlank() } })
            assertTrue(textBlocks.all { block -> block.items.any { it.subtitle == null } })

            val target = assertIs<PageResult.OpenPage>(service.onPageEvent(spotlight, PageEvent("formats")))
            val formats = PluginPageRef(pluginId, target.pageId, target.args)
            val hls = assertIs<PageBlock.Media>(service.getPage(formats).blocks.single())
            assertTrue(hls.horizontal)
            assertEquals(16.0 / 9.0, hls.aspect)
            assertEquals(listOf("big-buck-bunny", "dual-line-demo", "wing-it"), hls.items.map { it.id })
            val filtered = assertIs<PageResult.Update>(
                service.onPageEvent(formats, PageEvent("filter", mapOf("kind" to "mp4"))),
            )
            assertEquals("mp4", filtered.page.fields.single().default)
            assertEquals(
                PageResult.OpenMedia("big-buck-bunny"),
                service.onPageEvent(PluginPageRef(pluginId, "about"), PageEvent("show-film")),
            )

            // 用安装后的 bundle 和默认执行额度验证两组性能测试都能在宿主引擎中运行。
            val benchmark = PluginPageRef(pluginId, "performance")
            assertTrue(service.getPage(benchmark).blocks.isEmpty())
            val benchmarkResult = assertIs<PageResult.Update>(
                service.onPageEvent(benchmark, PageEvent("run-benchmark")),
            )
            assertTrue(assertNotNull(benchmarkResult.page.status).startsWith("计算总耗时"))
            assertEquals(
                listOf(
                    "SHA-256 · @noble/hashes", "AES-128-GCM 加密 · @noble/ciphers", "AES-128-GCM 解密 · @noble/ciphers",
                    "SHA-256 · 宿主原生", "AES-128-GCM 加密 · 宿主原生", "AES-128-GCM 解密 · 宿主原生",
                ),
                benchmarkResult.page.blocks.map { assertIs<PageBlock.Text>(it).text.substringBefore('\n') },
            )
            val domBenchmarkResult = assertIs<PageResult.Update>(
                service.onPageEvent(benchmark, PageEvent("run-dom-benchmark")),
            )
            assertTrue(assertNotNull(domBenchmarkResult.page.status).startsWith("计算总耗时"))
            assertEquals(
                listOf("HTML 解析 · node-html-parser", "CSS 查询 · node-html-parser", "文字和属性提取 · node-html-parser"),
                domBenchmarkResult.page.blocks.map { assertIs<PageBlock.Text>(it).text.substringBefore('\n') },
            )

            val pending = SearchCoordinator(manager, service).search("登录测试", sourceId = pluginId).single()
            assertEquals(SourceSearchStatus.NEEDS_AUTH, pending.status)
            assertEquals("请先通过示例登录验证", pending.error)
            val login = assertNotNull(pending.authPage)
            assertEquals(PluginPageRef(pluginId, "login"), login)
            val captcha = service.getPage(login)
            assertEquals("captcha", captcha.type)
            assertTrue(captcha.imageUrl.orEmpty().startsWith("data:image/png;base64,"))
            val wrong = assertIs<PageResult.Update>(
                service.onPageEvent(login, PageEvent("verify", mapOf("code" to "0000"), captcha.state)),
            )
            assertEquals("验证码不匹配，请重试", wrong.page.status)
            assertEquals(
                PageResult.Close(mapOf("authenticated" to "true")),
                service.onPageEvent(login, PageEvent("verify", mapOf("code" to "2468"), captcha.state)),
            )
            val reopened = createService()
            val retried = SearchCoordinator(manager, reopened).search("登录测试", sourceId = pluginId).single()
            assertEquals(SourceSearchStatus.SUCCESS, retried.status)
            assertEquals("big-buck-bunny", retried.items.single().id)
            assertEquals(16.0 / 9.0, retried.items.single().cover?.aspect)
            reopened.onPageEvent(login, PageEvent("sign-out"))
            assertEquals(
                SourceSearchStatus.NEEDS_AUTH,
                SearchCoordinator(manager, createService()).search("登录测试", sourceId = pluginId).single().status,
            )
        } finally {
            services.forEach { it.close() }
        }
    }
}
