package com.muedsa.plugscape.plugin.runtime

import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.SourceHealth
import com.muedsa.plugscape.plugin.api.PluginCapabilities
import com.muedsa.plugscape.plugin.api.PluginChannel
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.api.PluginPageEntry
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.SettingField
import com.muedsa.plugscape.plugin.runtime.content.PluginContentService
import com.muedsa.plugscape.plugin.runtime.content.SearchCoordinator
import com.muedsa.plugscape.plugin.runtime.install.InstallErrorCode
import com.muedsa.plugscape.plugin.runtime.install.InstallException
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PluginManagerTest {

    @Test
    fun readsAssetsDuringEntryValidationAndThroughTheInstalledVersion() = runBlocking {
        val root = Files.createTempDirectory("plugscape-bundled-assets").toFile()
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("fixtures").mkdirs()
            source.resolve("fixtures/list.txt").writeText("插件资源")
            source.resolve("plugin.json").writeText(Json.encodeToString(
                PluginManifest("com.example.assets", "资源测试", "1.0.0", "1.0", entry = "main.js"),
            ))
            source.resolve("main.js").writeText(
                """
                import { assets, codec, defineSource } from "@plugscape/sdk";

                const title = await codec.decodeText(await assets.readBytes("fixtures/list.txt"));
                export default defineSource({
                  async search() {
                    let outside = null;
                    let missing = null;
                    try {
                      await assets.readBytes("../plugin.json");
                    } catch (error) {
                      outside = error.code;
                    }
                    try {
                      await assets.readBytes("missing.txt");
                    } catch (error) {
                      missing = error.code;
                    }
                    return { items: [{ id: "asset", title: [title, outside, missing].join(" ") }] };
                  },
                });
                """.trimIndent(),
            )
            val manager = DefaultPluginManager(root.resolve("data").absolutePath)
            val plugin = manager.installFromDirectory(source.absolutePath)
            val service = PluginContentService(manager)
            try {
                assertEquals("插件资源 INVALID_ARGUMENT NOT_FOUND", service.search(plugin, "", 1).items.single().title)
            } finally {
                service.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun appliesConfiguredStepLimitToInstallationAndContentSessions() = runBlocking {
        val root = Files.createTempDirectory("plugscape-execution-budget").toFile()
        val strict = PluginExecutionSettings(maxStepsMillions = 1)
        var execution = strict
        val manager = DefaultPluginManager(
            dataDir = root.resolve("data").absolutePath,
            executionSettings = { execution },
        )
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(Json.encodeToString(
                PluginManifest(
                    id = "com.example.budget",
                    name = "入口步数测试",
                    version = "1.0.0",
                    apiVersion = "1.0",
                    entry = "main.js",
                ),
            ))
            source.resolve("main.js").writeText(
                """
                import { defineSource } from "@plugscape/sdk";

                let count = 0;
                for (let i = 0; i < 200000; i++) {
                  count += 1;
                }
                export default defineSource({
                  search() { return { items: [{ id: "count", title: String(count) }] }; },
                });
                """.trimIndent(),
            )

            // 用同一安装器和入口验证调整预算后可以重试，也验证运行时不会回落到固定预算。
            val installFailure = assertFailsWith<InstallException> { manager.installFromDirectory(source.absolutePath) }
            assertEquals(InstallErrorCode.VERIFY_FAILED, installFailure.code)
            execution = strict.copy(maxStepsMillions = 0)
            val plugin = manager.installFromDirectory(source.absolutePath)

            val restricted = PluginContentService(manager, executionSettings = strict)
            try {
                val failure = assertFailsWith<PluginError.Timeout> { restricted.search(plugin, "", 1) }
                val limit = assertIs<ExecutionLimitException>(failure.cause)
                assertEquals("maxSteps", limit.limitName)
                assertEquals(strict.maxSteps, limit.limitValue)
            } finally {
                restricted.close()
            }

            val service = PluginContentService(manager)
            try {
                assertEquals("200000", service.search(plugin, "", 1).items.single().title)
            } finally {
                service.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun keepsSourcePreferencesAfterRestartAndUpgrade() = runBlocking {
        val root = Files.createTempDirectory("plugscape-plugin-state").toFile()
        try {
            val source = root.resolve("source").apply { mkdirs() }
            val dataDir = root.resolve("data").absolutePath
            val id = "com.example.disabled"
            source.resolve("main.js").writeText(
                """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  search(query) { return { items: [{ id: "result", title: query }] }; }
                });
                """.trimIndent(),
            )
            fun writeManifest(version: String) {
                source.resolve("plugin.json").writeText(Json.encodeToString(
                    PluginManifest(id, "启用状态测试", version, "1.0", entry = "main.js"),
                ))
            }

            writeManifest("1.0.0")
            val manager = DefaultPluginManager(dataDir)
            val installed = manager.installFromDirectory(source.absolutePath)
            assertTrue(installed.enabled)
            assertTrue(installed.globalSearch)
            manager.setGlobalSearch(id, false)
            assertTrue(manager.installed().single().enabled)
            manager.setEnabled(id, false)

            val reopened = DefaultPluginManager(dataDir)
            val reopenedSource = reopened.installed().single()
            assertEquals(SourceHealth.DISABLED, reopenedSource.health)
            assertFalse(reopenedSource.globalSearch)
            writeManifest("1.1.0")
            val upgraded = reopened.installFromDirectory(source.absolutePath)
            assertFalse(upgraded.enabled)
            assertFalse(upgraded.globalSearch)
            reopened.setEnabled(id, true)
            val enabledSource = DefaultPluginManager(dataDir).installed().single()
            assertTrue(enabledSource.enabled)
            assertFalse(enabledSource.globalSearch)

            val content = PluginContentService(reopened)
            try {
                val search = SearchCoordinator(reopened, content)
                assertTrue(search.search("作品").toList().isEmpty())
                assertEquals("作品", search.searchSource(id, "作品").toList().single().items.single().title)
                reopened.setGlobalSearch(id, true)
                assertEquals(id, search.search("作品").toList().single().sourceId)
                assertTrue(DefaultPluginManager(dataDir).installed().single().globalSearch)
            } finally {
                content.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun validatesChannelDeclarationsAndCallsOnlyDeclaredChannels(): Unit = runBlocking {
        val root = Files.createTempDirectory("plugscape-channels").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            val manifest = PluginManifest(
                id = "com.test.channels",
                name = "渠道测试",
                version = "1.0.0",
                apiVersion = "1.0",
                entry = "main.js",
                capabilities = PluginCapabilities(search = false, globalSearch = false),
            )
            val channel = PluginChannel("latest", "最新发布")
            val entryFile = source.resolve("main.js")
            val manifestFile = source.resolve("plugin.json")
            entryFile.writeText("export default {};")
            for (channels in listOf(
                listOf(channel, channel.copy(title = "重复 ID")),
                listOf(channel.copy(id = " ")),
                listOf(channel.copy(title = " ")),
            )) {
                manifestFile.writeText(Json.encodeToString(manifest.copy(channels = channels)))
                val error = assertFailsWith<InstallException> { manager.installFromDirectory(source.absolutePath) }
                assertEquals(InstallErrorCode.INVALID_PACKAGE, error.code)
            }

            manifestFile.writeText(Json.encodeToString(manifest.copy(channels = listOf(channel))))
            val error = assertFailsWith<InstallException> { manager.installFromDirectory(source.absolutePath) }
            assertEquals(InstallErrorCode.VERIFY_FAILED, error.code)
            assertTrue(error.message.orEmpty().contains("getChannel"))
            assertTrue(manager.installed().isEmpty())

            entryFile.writeText(
                """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  getChannel(channelId) {
                    return { items: [{ id: "video", title: channelId }], aspect: 1.2 };
                  },
                });
                """.trimIndent(),
            )
            val plugin = manager.installFromDirectory(source.absolutePath)
            assertEquals(listOf(channel), plugin.manifest.channels)
            val content = service.getChannel(plugin.manifest.id, channel.id)
            assertEquals(channel.id, content.items.single().title)
            assertEquals(1.2, content.aspect)
            assertFailsWith<PluginError.NotFound> { service.getChannel(plugin.manifest.id, "missing") }
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun onlyRequiresSearchWhenDeclaredByManifest() = runBlocking {
        val root = Files.createTempDirectory("plugscape-browse-only").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("main.js").writeText(
                """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  home() { return { rows: [{ title: "仅浏览", items: [] }] }; },
                });
                """.trimIndent(),
            )
            fun writeManifest(search: Boolean, globalSearch: Boolean) {
                source.resolve("plugin.json").writeText(
                    """
                    {
                      "id": "com.test.browse", "name": "浏览测试", "version": "1.0.0", "apiVersion": "1.0",
                      "entry": "main.js",
                      "capabilities": { "home": true, "search": $search, "globalSearch": $globalSearch }
                    }
                    """.trimIndent(),
                )
            }

            for ((search, globalSearch) in listOf(true to false, false to true)) {
                writeManifest(search, globalSearch)
                val error = assertFailsWith<InstallException> { manager.installFromDirectory(source.absolutePath) }
                assertEquals(InstallErrorCode.VERIFY_FAILED, error.code)
                assertTrue(error.message.orEmpty().contains("search"))
                assertTrue(manager.installed().isEmpty())
            }

            writeManifest(search = false, globalSearch = false)
            val plugin = manager.installFromDirectory(source.absolutePath)
            assertEquals("仅浏览", service.home(plugin).rows.single().title)
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun reportsAllMissingOrNonCallableDeclaredMethods() = runBlocking {
        val root = Files.createTempDirectory("plugscape-verify-capabilities").toFile()
        try {
            val source = root.resolve("source").apply { mkdirs() }
            val manifest = PluginManifest(
                id = "com.test.capabilities",
                name = "能力声明测试",
                version = "1.0.0",
                apiVersion = "1.0",
                entry = "main.js",
                capabilities = PluginCapabilities(home = true, catalog = true),
                channels = listOf(PluginChannel("latest", "最新发布")),
                pages = listOf(PluginPageEntry("about", "关于")),
            )
            source.resolve("plugin.json").writeText(Json.encodeToString(manifest))
            // 直接提供默认导出，验证没有使用 defineSource 的插件也会接受同样的宿主检查。
            source.resolve("main.js").writeText(
                """
                export default {
                  home: true,
                  catalogConfig: { groups: [] },
                  getPage: null,
                };
                """.trimIndent(),
            )

            val manager = DefaultPluginManager(root.resolve("data").absolutePath)
            val error = assertFailsWith<InstallException> { manager.installFromDirectory(source.absolutePath) }
            assertEquals(InstallErrorCode.VERIFY_FAILED, error.code)
            assertEquals(
                "请在插件入口的默认导出中提供可调用方法 search、getChannel、home、catalogConfig、catalog、getPage",
                error.message,
            )
            assertTrue(manager.installed().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun preservesTheActiveVersionWhenAnUpdateOmitsDeclaredMethods() = runBlocking {
        val root = Files.createTempDirectory("plugscape-verify-update").toFile()
        val manager = DefaultPluginManager(root.resolve("data").absolutePath)
        val service = PluginContentService(manager)
        try {
            val source = root.resolve("source").apply { mkdirs() }
            val manifestFile = source.resolve("plugin.json")
            val entryFile = source.resolve("main.js")
            val manifest = PluginManifest(
                id = "com.test.capabilityupdate",
                name = "能力更新测试",
                version = "1.0.0",
                apiVersion = "1.0",
                entry = "main.js",
                capabilities = PluginCapabilities(search = false, globalSearch = false),
                settings = listOf(SettingField(key = "layout", type = "text", label = "布局", default = "poster")),
            )
            manifestFile.writeText(Json.encodeToString(manifest))
            entryFile.writeText("export default {};")
            val active = manager.installFromDirectory(source.absolutePath)
            val settings = PluginPageRef(manifest.id, "settings")
            assertTrue(service.getPage(settings).savesSettingsOnChange)

            // 显式声明的 settings 页面由插件实现，即使清单仍然包含静态设置字段。
            val update = manifest.copy(
                version = "1.1.0",
                capabilities = manifest.capabilities.copy(catalog = true),
                pages = listOf(PluginPageEntry("settings", "自定义设置")),
            )
            manifestFile.writeText(Json.encodeToString(update))
            entryFile.writeText("export default { catalog() { return { items: [] }; } };")
            val error = assertFailsWith<InstallException> { manager.installFromDirectory(source.absolutePath) }
            assertEquals(InstallErrorCode.VERIFY_FAILED, error.code)
            assertEquals("请在插件入口的默认导出中提供可调用方法 catalogConfig、getPage", error.message)
            assertEquals(active, manager.installed().single())
            val activeDirectory = File(active.installPath)
            assertEquals(listOf(activeDirectory), activeDirectory.parentFile.listFiles()?.toList())
            assertEquals("poster", service.getPage(settings).fields.single().default)

            entryFile.writeText(
                """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  catalogConfig() { return { groups: [] }; },
                  catalog() { return { items: [] }; },
                  getPage(id) { return { id, type: "message", title: "自定义设置" }; },
                });
                """.trimIndent(),
            )
            assertEquals(update.version, manager.installFromDirectory(source.absolutePath).version)
            assertEquals("自定义设置", service.getPage(settings).title)
        } finally {
            service.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun entryVerificationUsesManifestPermissions() = runBlocking {
        val root = Files.createTempDirectory("plugscape-verify-permissions").toFile()
        try {
            val source = root.resolve("source").apply { mkdirs() }
            source.resolve("plugin.json").writeText(
                """
                {
                  "id": "com.test.verifypermissions", "name": "安装权限测试", "version": "1.0.0",
                  "apiVersion": "1.0", "entry": "main.js", "permissions": ["storage"]
                }
                """.trimIndent(),
            )
            source.resolve("main.js").writeText(
                """
                import { defineSource, secrets, storage } from "@plugscape/sdk";

                await storage.set("verification", true);
                if ((await storage.get("verification")) !== true) throw new Error("普通存储未启用");
                try {
                  await secrets.set("verification", "demo");
                  throw new Error("凭据存储未经授权");
                } catch (error) {
                  if (error.code !== "PERMISSION_DENIED" || error.permission !== "secrets") throw error;
                }

                export default defineSource({ search() { return { items: [] }; } });
                """.trimIndent(),
            )

            val manager = DefaultPluginManager(root.resolve("data").absolutePath)
            val plugin = manager.installFromDirectory(source.absolutePath)
            assertEquals("com.test.verifypermissions", plugin.manifest.id)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun installsAndRunsLocalPlugin() = runBlocking {
        val root = Files.createTempDirectory("plugscape-plugin-manager").toFile()
        try {
            val source = File(root, "source").apply { mkdirs() }
            val entry = "dist/plugin.js"
            File(source, "plugin.json").writeText(
                """
                {
                  "id": "com.example.local",
                  "name": "本地示例",
                  "version": "1.0.0",
                  "apiVersion": "1.0",
                  "entry": "$entry",
                  "permissions": ["storage"]
                }
                """.trimIndent(),
            )
            File(source, entry).apply { parentFile.mkdirs() }.writeText(
                """
                import { defineSource } from "@plugscape/sdk";

                export default defineSource({
                  async search(query) {
                    return { items: [{ id: "1", title: "local:" + query }] };
                  },
                });
                """.trimIndent(),
            )

            val manager = DefaultPluginManager(root.resolve("data").absolutePath)
            val installed = manager.installFromDirectory(source.absolutePath)

            assertEquals("com.example.local", installed.manifest.id)
            assertEquals(entry, installed.manifest.entry)
            assertEquals(1, manager.installed().size)
            assertTrue(File(installed.installPath, entry).isFile)

            val session = PluginSession(
                pluginId = installed.manifest.id,
                entrySource = manager.entrySource(installed.manifest.id),
                entryName = installed.manifest.entry,
            )
            try {
                session.initialize()
                val result = session.call("search", """["hello"]""")
                val items = Json.parseToJsonElement(result).jsonObject["items"]!!.jsonArray
                assertEquals("local:hello", items[0].jsonObject["title"]!!.jsonPrimitive.content)
            } finally {
                session.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
