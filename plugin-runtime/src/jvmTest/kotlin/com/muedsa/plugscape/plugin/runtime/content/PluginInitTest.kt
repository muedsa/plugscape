package com.muedsa.plugscape.plugin.runtime.content

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.muedsa.js.parser.ParseException
import com.muedsa.js.runtime.module.ExperimentalModuleApi
import com.muedsa.js.runtime.module.ModuleTimingPhase
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.plugin.api.DanmakuDescriptor
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.PluginCallTiming
import com.muedsa.plugscape.plugin.runtime.PluginSession
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PluginInitTest {
    @Test
    @OptIn(ExperimentalModuleApi::class)
    fun upgradeWithoutRuntimeSdkImportKeepsVerificationLightAndCanCallHome() = runBlocking {
        val root = Files.createTempDirectory("plugscape-sdk-import").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            val id = "com.test.sdk-import"
            suspend fun install(version: String, script: String) {
                source.resolve("plugin.json").writeText(
                    """
                    {
                      "id": "$id", "name": "SDK 导入测试", "version": "$version", "apiVersion": "1.0",
                      "entry": "index.js", "capabilities": { "home": true, "search": false, "globalSearch": false }
                    }
                    """.trimIndent(),
                )
                source.resolve("index.js").writeText(script)
                assertEquals(version, manager.installFromDirectory(source.absolutePath).version)
            }

            install("1.0.0", """
                import { defineSource } from "@plugscape/sdk";
                export default defineSource({
                  home() { return { rows: [{ title: "旧版", items: [] }] }; },
                });
            """.trimIndent())
            assertEquals("旧版", service.home(id).rows.single().title)

            // TypeScript 的 import type 会被构建工具擦除。安装时只应解析实际入口及其显式依赖。
            val verification = PluginCallTiming(id, "install")
            withContext(verification) {
                install("2.0.0", """
                    export default {
                      async home() { return { rows: [{ title: "新版", items: [] }] }; },
                    };
                """.trimIndent())
            }
            assertEquals(
                listOf("index.js"),
                verification.entryModulePhases.filter { it.phase == ModuleTimingPhase.PARSE }.map { it.sourceName },
            )
            assertEquals("新版", service.home(id).rows.single().title)
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun staticAndStreamingAuthenticationErrorsRetainThePluginMessageAndPage() = runBlocking {
        val manager = managerFor(
            """
            import { defineSource, SourceError } from "@plugscape/sdk";
            export default defineSource({
              init() {},
              getDanmaku() { throw new SourceError("AUTH_REQUIRED", "需要验证"); },
              async getDanmakuStream() {
                throw new SourceError("AUTH_REQUIRED", "请先登录", { pageId: "login", args: { from: "live" } });
              },
            });
            """.trimIndent(),
            permissions = emptySet(),
        )
        val service = PluginContentService(manager)
        try {
            val id = manager.installed().single().manifest.id
            val episode = Episode("1", "第一集", danmaku = DanmakuDescriptor("custom", static = true, stream = true))
            val static = assertFailsWith<PluginError.AuthRequired> { service.getDanmaku(id, episode) }
            assertNull(static.page)
            assertEquals("需要验证", static.message)
            val stream = assertFailsWith<PluginError.AuthRequired> {
                withTimeout(5.seconds) { service.getDanmakuStream(id, episode).first() }
            }
            assertEquals(PluginPageRef(id, "login", mapOf("from" to "live")), stream.page)
            assertEquals("请先登录", stream.message)
        } finally {
            service.close()
        }
    }

    @Test
    fun streamCanStartAndFinishWhileReusableSessionIsWaitingForStaticComments() = runBlocking {
        val manager = managerFor(
            """
            import { defineSource, http } from "@plugscape/sdk";
            export default defineSource({
              init() {},
              async getDanmaku() {
                await http.fetch("https://example.test/comments");
                return [{ timeMs: 10, text: "静态" }];
              },
              getDanmakuStream(episode, emit) {
                emit([{ text: "实时" }]);
                return () => {};
              },
            });
            """.trimIndent(),
            permissions = setOf(PluginPermission.NETWORK),
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = MockEngine {
            entered.complete(Unit)
            release.await()
            respond("ok")
        }
        val service = PluginContentService(manager, httpClientFactory = { HttpClient(engine) })
        try {
            val id = manager.installed().single().manifest.id
            val episode = Episode("1", "第一集", danmaku = DanmakuDescriptor("custom", static = true, stream = true))
            val static = async { service.getDanmaku(id, episode) }
            withTimeout(5.seconds) { entered.await() }
            val first = withTimeout(5.seconds) { service.getDanmakuStream(id, episode).first() }
            assertEquals("实时", first.single().text)
            assertTrue(static.isActive)
            release.complete(Unit)
            assertEquals("静态", static.await().single().text)
        } finally {
            release.complete(Unit)
            service.close()
            engine.close()
        }
    }

    @Test
    fun initializesOnFirstUseAndStartsAgainForSettingsNewInstallAndReenable() = runBlocking {
        val root = Files.createTempDirectory("plugscape-init").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val data = PluginDataStores()
        val service = PluginContentService(manager, data = data)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(
                """
                {
                  "id": "com.test.init", "name": "初始化测试", "version": "1.0.0", "apiVersion": "1.0",
                  "entry": "main.js", "permissions": ["storage"],
                  "settings": [{ "key": "layout", "label": "布局", "type": "text", "default": "poster" }]
                }
                """.trimIndent(),
            )
            writeEntry(source, "first")
            val first = manager.installFromDirectory(source.absolutePath)
            val id = first.manifest.id
            val settings = PluginPageRef(id, "settings")
            assertEquals("poster", service.getPage(settings).fields.single().default)
            assertNull(data.storage.read(id)["starts"])

            val firstUses = awaitAll(
                async { service.home(id).rows.single().title },
                async { service.search(id, "测试").items.single().title },
            )
            assertEquals(setOf("first:poster:1", "first:poster:2"), firstUses.toSet())
            assertEquals("1", data.storage.read(id)["starts"])

            service.updateSetting(settings, "layout", "wide")
            assertEquals("first:wide:1", service.home(id).rows.single().title)
            assertEquals("2", data.storage.read(id)["starts"])

            // 重复提交同一个值时沿用已初始化的会话。
            service.updateSetting(settings, "layout", "wide")
            assertEquals("first:wide:2", service.home(id).rows.single().title)
            assertEquals("2", data.storage.read(id)["starts"])

            // 同版本号的新包也有独立安装目录。已排队的请求应使用当前激活的那个实例。
            writeEntry(source, "updated")
            val updated = manager.installFromDirectory(source.absolutePath)
            assertEquals(first.version, updated.version)
            assertNotEquals(first.installPath, updated.installPath)
            service.releaseInactiveSessions()
            assertEquals("2", data.storage.read(id)["starts"])
            assertEquals("updated:wide:1", service.search(first, "测试").items.single().title)

            manager.setEnabled(id, false)
            service.releaseSession(id)
            assertFailsWith<IllegalStateException> { service.home(id) }
            manager.setEnabled(id, true)
            assertEquals("updated:wide:1", service.home(id).rows.single().title)
            assertEquals("4", data.storage.read(id)["starts"])
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun failedInitSkipsBusinessCodeAndRetriesWithAFreshEngine() = runBlocking {
        val manager = managerFor(
            """
            import { defineSource, storage, SourceError } from "@plugscape/sdk";

            let attempts = 0;
            export default defineSource({
              async init() {
                attempts++;
                if (!(await storage.get("ready"))) throw new SourceError("NETWORK", "测试初始化失败");
              },
              async search() {
                await storage.set("searched", true);
                return { items: [{ id: "result", title: "ready:" + attempts }] };
              },
            });
            """.trimIndent(),
            permissions = setOf(PluginPermission.STORAGE),
        )
        val data = PluginDataStores()
        val service = PluginContentService(manager, data = data)
        try {
            val id = manager.installed().single().manifest.id
            assertFailsWith<PluginError.Network> { service.search(id, "测试") }
            assertNull(data.storage.read(id)["searched"])
            data.storage.update(id) { it + ("ready" to "true") }
            assertEquals("ready:1", service.search(id, "测试").items.single().title)
            assertEquals("true", data.storage.read(id)["searched"])
        } finally {
            service.close()
        }
    }

    @Test
    fun cancellingInitClosesItsOutstandingRequestAndAllowsRetry() = runBlocking {
        val manager = managerFor(
            """
            import { defineSource, http, storage } from "@plugscape/sdk";

            let started = false;
            export default defineSource({
              async init() {
                await http.fetch("https://example.test/init");
                started = true;
              },
              async search() {
                await storage.set("searched", true);
                return { items: [{ id: "result", title: String(started) }] };
              },
            });
            """.trimIndent(),
            permissions = setOf(PluginPermission.NETWORK, PluginPermission.STORAGE),
        )
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val http = MockEngine {
            if (requests.incrementAndGet() == 1) {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            respond("")
        }
        val data = PluginDataStores()
        val service = PluginContentService(manager, data = data, httpClientFactory = { HttpClient(http) })
        try {
            val id = manager.installed().single().manifest.id
            val first = async { service.search(id, "测试") }
            withTimeout(5.seconds) { entered.await() }
            first.cancelAndJoin()
            withTimeout(5.seconds) { cancelled.await() }
            assertNull(data.storage.read(id)["searched"])
            assertEquals("true", service.search(id, "测试").items.single().title)
            assertEquals(2, requests.get())
        } finally {
            service.close()
            http.close()
        }
    }

    @Test
    fun slowCallsSeparateColdAndReusedSessionsAndCountTheirParallelRequests() = runBlocking {
        val manager = managerFor(
            """
            import { defineSource, http } from "@plugscape/sdk";

            export default defineSource({
              async init() { await http.fetch("https://example.test/init"); },
              async search() {
                const [first, second] = await Promise.all([
                  http.fetch("https://example.test/videos?token=fixture-one"),
                  http.fetch("https://example.test/videos?token=fixture-two"),
                ]);
                return { items: [{ id: "result", title: first.text + second.text }] };
              },
            });
            """.trimIndent(),
            permissions = setOf(PluginPermission.NETWORK),
        )
        val body = "fixture-response-body"
        val engine = MockEngine { request ->
            // 只在业务请求中等待，使两次调用都超过慢调用阈值，同时验证 init 的请求仅计入第一次。
            if (request.url.encodedPath == "/videos") delay(1_100)
            respond(body)
        }
        val service = PluginContentService(manager, httpClientFactory = { HttpClient(engine) })
        val logs = CopyOnWriteArrayList<String>()
        val writers = Logger.config.logWriterList
        Logger.addLogWriter(object : LogWriter() {
            override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
                if (tag == "Plugscape/Plugin/Perf") logs += message
            }
        })
        try {
            val id = manager.installed().single().manifest.id
            repeat(2) { assertEquals(body + body, service.search(id, "fixture-search").items.single().title) }

            assertEquals(2, logs.size)
            val (cold, warm) = logs
            for (phase in listOf("会话 新建", "排队", "读取入口", "加载入口", "init", "业务执行", "结果解码")) {
                assertContains(cold, "，$phase")
            }
            for (phase in listOf("创建引擎", "安装宿主模块", "运行入口模块", "检查入口导出")) {
                assertContains(cold, "$phase ")
                assertFalse("$phase " in warm)
            }
            // 业务启动模块和 main.js 都引用 SDK，同一模块图中只应有一次 SDK 解析记录。
            val parsing = """词法 \d+ ms、语法 \d+ ms"""
            val graph = Regex(
                """加载模块图 \d+ ms［<plugin bootstrap> $parsing，sdk\.js $parsing，main\.js $parsing］""",
            )
            assertTrue(graph.containsMatchIn(cold), cold)
            for (phase in listOf("加载模块图", "模块链接", "顶层求值", "清空微任务")) {
                assertContains(cold, "$phase ")
                assertFalse("$phase " in warm)
            }
            assertContains(cold, "HTTP 3 次（已结束 3 次，按请求累计")
            assertContains(cold, "${body.length * 3} 字节")
            assertContains(warm, "会话 复用")
            assertFalse("加载入口" in warm)
            assertFalse("，init " in warm)
            assertContains(warm, "HTTP 2 次（已结束 2 次，按请求累计")
            assertContains(warm, "${body.length * 2} 字节")
            for (entry in logs) {
                assertContains(entry, "$id search 完成")
                assertContains(entry, "等待响应头")
                assertContains(entry, "正文读取")
                assertContains(entry, "响应封装")
                assertFalse("fixture-" in entry)
            }
        } finally {
            Logger.setLogWriters(writers)
            service.close()
            engine.close()
        }
    }

    @Test
    @OptIn(ExperimentalModuleApi::class)
    fun keepsModuleTimingWhenTheEntryHasASyntaxError() = runBlocking {
        val timing = PluginCallTiming("com.example.entry-error", "search")
        val session = PluginSession(pluginId = "com.example.entry-error", entrySource = "export default ;")
        try {
            withContext(timing) {
                assertFailsWith<ParseException> { session.initialize() }
            }
            // 入口语法错误也要记录失败模块的解析阶段，但不能进入链接和求值。
            val parsing = listOf(ModuleTimingPhase.LEX, ModuleTimingPhase.PARSE)
            assertEquals(
                parsing + parsing + parsing + ModuleTimingPhase.LOAD_GRAPH,
                timing.entryModulePhases.map { it.phase },
            )
            assertEquals(
                listOf("<plugin bootstrap>", "sdk.js", "main.js"),
                timing.entryModulePhases.filter { it.phase == ModuleTimingPhase.PARSE }.map { it.sourceName },
            )
        } finally {
            session.close()
        }
    }

    private fun writeEntry(directory: File, label: String) {
        directory.resolve("main.js").writeText(
            """
            import { defineSource, settings, storage } from "@plugscape/sdk";

            let layout;
            let calls = 0;
            function title() {
              return "$label:" + layout + ":" + (++calls);
            }
            export default defineSource({
              async init() {
                layout = await settings.get("layout");
                if (layout == null) throw new Error("init 需要已加载的宿主设置");
                const starts = (await storage.get("starts")) ?? 0;
                await storage.set("starts", starts + 1);
              },
              async home() { return { rows: [{ title: title(), items: [] }] }; },
              async search() { return { items: [{ id: "result", title: title() }] }; },
            });
            """.trimIndent(),
        )
    }

    private fun managerFor(source: String, permissions: Set<PluginPermission>): PluginManager {
        val plugin = InstalledPlugin(
            PluginManifest("com.test.init", "初始化测试", "1.0.0", "1.0", entry = "main.js", permissions = permissions),
        )
        return object : PluginManager {
            override fun installed() = listOf(plugin)
            override fun entrySource(pluginId: String) = source
            override suspend fun setEnabled(pluginId: String, enabled: Boolean) = Unit
            override suspend fun setGlobalSearch(pluginId: String, enabled: Boolean) = Unit
            override suspend fun reload(pluginId: String) = Unit
        }
    }
}
