package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class PluginInitTest {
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
                  "permissions": ["storage"],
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

            assertIs<PageResult.Close>(service.onPageEvent(settings, PageEvent("save", mapOf("layout" to "wide"))))
            assertEquals("first:wide:1", service.home(id).rows.single().title)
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
            PluginManifest("com.test.init", "初始化测试", "1.0.0", "1.0", permissions = permissions),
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
