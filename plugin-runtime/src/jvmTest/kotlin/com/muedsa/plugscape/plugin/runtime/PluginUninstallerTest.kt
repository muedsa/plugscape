package com.muedsa.plugscape.plugin.runtime

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.muedsa.plugscape.core.AppSettings
import com.muedsa.plugscape.core.DandanplayBindingKey
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.FavoriteMedia
import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.core.UnavailablePlugin
import com.muedsa.plugscape.plugin.api.ChannelRef
import com.muedsa.plugscape.plugin.api.DanmakuDescriptor
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.runtime.content.DandanplayService
import com.muedsa.plugscape.plugin.runtime.content.PluginContentService
import com.muedsa.plugscape.plugin.runtime.content.SearchCoordinator
import com.muedsa.plugscape.plugin.runtime.db.PluginDatabase
import com.muedsa.plugscape.plugin.runtime.db.SqlFavoriteStore
import com.muedsa.plugscape.plugin.runtime.db.SqlWatchStore
import com.muedsa.plugscape.plugin.runtime.install.InstallOutcome
import com.muedsa.plugscape.plugin.runtime.install.PluginUpdateTarget
import com.muedsa.plugscape.plugin.runtime.install.SqlPluginVersionStore
import com.muedsa.plugscape.plugin.runtime.storage.AesGcmPluginDataProtection
import com.muedsa.plugscape.plugin.runtime.storage.FilePluginDataStore
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateCoordinator
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateState
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import java.io.File
import java.nio.file.Files
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PluginUninstallerTest {
    @Test
    fun damagedActiveVersionRemainsManageableWithoutLoadingItOrItsPreviousVersion() = runBlocking {
        val root = Files.createTempDirectory("plugscape-unavailable").toFile()
        val dataDir = root.resolve("data")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            PluginDatabase.Schema.create(driver).value
            val database = PluginDatabase(driver)
            val versions = SqlPluginVersionStore(database)
            val manager = DefaultPluginManager(dataDir.absolutePath, store = versions)
            val data = PluginDataStores()
            val content = PluginContentService(manager, data = data)
            try {
                val id = "com.test.unavailable"
                val other = manager.installFromDirectory(sourcePackage(root, "com.test.other", "1.0.0").absolutePath)
                manager.installFromDirectory(sourcePackage(root, id, "1.0.0").absolutePath)
                val active = manager.installFromDirectory(sourcePackage(root, id, "1.1.0").absolutePath)
                // 模拟只保存了归档地址的旧 npm 版本。文件损坏后仍可核对来源，不会把它加入可用源。
                val record = versions.all().single { it.installPath == active.installPath }
                versions.upsert(record.copy(sourceUrl = "https://registry.example/@scope%2Fdemo/-/demo-1.1.0.tgz"))
                val origin = NpmOrigin("https://registry.example", "@scope/demo")
                assertEquals(origin, manager.installed(id)?.npmOrigin)
                val directory = File(active.installPath)
                val manifest = directory.resolve("plugin.json")
                val original = manifest.readText()
                data.settings.update(id) { mapOf("mode" to "list") }

                fun assertUnavailable(reason: UnavailablePlugin.Reason) {
                    val inventory = manager.inventory()
                    assertEquals(2, inventory.entries.size)
                    val broken = assertIs<UnavailablePlugin>(inventory.entries.single { it.pluginId == id })
                    assertEquals("1.1.0", broken.version)
                    assertEquals(reason, broken.reason)
                    assertEquals(origin, broken.npmOrigin)
                    assertEquals(listOf(other), inventory.installed)
                    assertNull(manager.installed(id))
                }

                manifest.writeText("{")
                assertUnavailable(UnavailablePlugin.Reason.PACKAGE)
                assertFailsWith<IllegalStateException> { content.home(id) }
                assertEquals(listOf(other.pluginId), SearchCoordinator(manager, content).search("测试").toList().map { it.sourceId })
                manifest.writeText(original.replace("\"apiVersion\": \"1.0\"", "\"apiVersion\": \"2.0\""))
                assertUnavailable(UnavailablePlugin.Reason.UNSUPPORTED_API)
                // 旧宿主可能已装入含重复键的包。新版重读时应保留管理入口和用户设置，不能打开有歧义的表单。
                val duplicateKeys = """
                    "settings": [
                      {"key":"mode","type":"text","label":"布局"},
                      {"key":"mode","type":"hidden","label":"旧布局"}
                    ]
                """.trimIndent()
                manifest.writeText(original.replaceFirst("{", "{$duplicateKeys,"))
                assertUnavailable(UnavailablePlugin.Reason.PACKAGE)
                manifest.writeText(original)
                assertEquals(origin, manager.installed(id)?.npmOrigin)
                assertEquals("list", data.settings.read(id)["mode"])
                directory.resolve("main.js").delete()
                assertUnavailable(UnavailablePlugin.Reason.PACKAGE)
                directory.deleteRecursively()
                assertUnavailable(UnavailablePlugin.Reason.PACKAGE)
                // 清单损坏或目录丢失不会触发自动清理，仍由用户确认后按原 ID 删除全部版本。
                assertEquals(2, versions.all().count { it.pluginId == id })
                assertEquals("list", data.settings.read(id)["mode"])
                val coordinator = PluginUpdateCoordinator(manager, SqlPluginUpdateStore(database))
                PluginUninstaller(manager, data, coordinator).uninstall(id, content) {}
                assertEquals(listOf(other), manager.inventory().entries)
                assertTrue(versions.all().none { it.pluginId == id })
                assertFalse(dataDir.resolve("plugins/$id").exists())
                assertTrue(data.settings.read(id).isEmpty())
            } finally {
                content.close()
            }
        } finally {
            driver.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun reinstallsTheOriginalPackageWithoutLosingPreferencesOrTrustingTheDamagedManifest() = runBlocking {
        val root = Files.createTempDirectory("plugscape-reinstall").toFile()
        try {
            val id = "com.test.repair"
            val source = sourcePackage(root, id, "1.0.0")
            val dataDir = root.resolve("data").absolutePath
            val manager = DefaultPluginManager(dataDir)
            val installed = manager.installFromDirectory(source.absolutePath)
            manager.setGlobalSearch(id, false)
            val manifest = File(installed.installPath, "plugin.json")
            manifest.writeText(manifest.readText().replace(id, "com.test.other"))

            val reopened = DefaultPluginManager(dataDir)
            val broken = assertIs<UnavailablePlugin>(reopened.inventory().entries.single())
            assertEquals(id, broken.pluginId)
            assertEquals(id, broken.name)
            val result = reopened.installer().installDirectory(source.absolutePath, expectedPluginId = broken.pluginId)
            val repaired = reopened.installedFromOutcome(result)
            assertEquals(installed.copy(globalSearch = false), repaired)
            assertEquals(listOf(repaired), reopened.inventory().entries)
            assertEquals(source.resolve("plugin.json").readText(), manifest.readText())
            assertEquals(listOf(File(installed.installPath)), manifest.parentFile.parentFile.listFiles()?.toList())

            // 版本目录已完全丢失时也允许重装同一制品，不能要求先删除关联的插件数据。
            manifest.parentFile.deleteRecursively()
            assertNull(reopened.installed(id))
            assertEquals(repaired, reopened.installFromDirectory(source.absolutePath))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun corruptSwitchesRequireExplicitRecoveryAndNeverEnableSearchAutomatically() = runBlocking {
        val root = Files.createTempDirectory("plugscape-state-recovery").toFile()
        try {
            val id = "com.test.state"
            val dataDir = root.resolve("data")
            val manager = DefaultPluginManager(dataDir.absolutePath)
            val installed = manager.installFromDirectory(sourcePackage(root, id, "1.0.0").absolutePath)
            manager.setGlobalSearch(id, false)
            val snapshot = dataDir.resolve("plugin-state").listFiles()!!.single()
            snapshot.writeText("{")
            val broken = assertIs<UnavailablePlugin>(manager.inventory().entries.single())
            assertEquals(UnavailablePlugin.Reason.STATE, broken.reason)
            assertEquals(installed.name, broken.name)
            assertNull(manager.installed(id))
            assertEquals("{", snapshot.readText())

            manager.recoverPluginState(id)
            val recovered = DefaultPluginManager(dataDir.absolutePath).installed().single()
            assertFalse(recovered.enabled)
            assertFalse(recovered.globalSearch)
            manager.setEnabled(id, true)
            // 重复操作不能覆盖用户刚保存的选择，也不能在删除后重新创建快照。
            manager.recoverPluginState(id)
            assertEquals(installed.copy(globalSearch = false), manager.installed(id))
            manager.uninstall(id) {}
            manager.recoverPluginState(id)
            assertFalse(snapshot.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unconfiguredBuildClearsExistingBindingsInTheAndroidHostDirectory() = runBlocking {
        val root = Files.createTempDirectory("plugscape-host-bindings").toFile()
        try {
            // 模拟有代理的旧版在 filesDir 保存绑定，新版的插件数据则在 noBackupFilesDir。
            val files = root.resolve("files").absolutePath
            val existing = FilePluginDataStore(files.toPath() / "host-data" / "dandanplay" / "bindings")
            val binding = mapOf("key" to "103")
            existing.update("removed") { binding }
            existing.update("kept") { binding }
            val data = PluginDataStores.persistent(
                dataDir = root.resolve("no_backup").absolutePath,
                secretProtection = AesGcmPluginDataProtection { error("清理时无需解密") },
                hostDataDir = files,
            )
            assertEquals(binding, data.dandanplayBindings.read("removed"))
            // 不创建代理服务，直接走卸载器使用的清理路径。
            data.clear("removed")
            assertTrue(existing.read("removed").isEmpty())
            assertEquals(binding, existing.read("kept"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deletesOwnedFilesAndRecordsAfterClosingTheActiveStream() = runBlocking {
        val root = Files.createTempDirectory("plugscape-plugin-removal").toFile()
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val dataDir = root.resolve("data")
        val protection = AesGcmPluginDataProtection { SecretKeySpec(ByteArray(32), "AES") }
        val data = PluginDataStores.persistent(dataDir.absolutePath, protection)
        val dandanplay = requireNotNull(DandanplayService.create(
            data.dandanplayBindings, "https://proxy.example.test", emptyMap(),
        ))
        try {
            PluginDatabase.Schema.create(driver).value
            val database = PluginDatabase(driver)
            val versions = SqlPluginVersionStore(database)
            val updateStore = SqlPluginUpdateStore(database)
            val manager = DefaultPluginManager(dataDir.absolutePath, store = versions)
            val content = PluginContentService(manager, data = data)
            try {
                val removeId = "com.example.removed"
                val keepId = "com.example.kept"
                val update = sourcePackage(root, removeId, "1.1.0")
                manager.installFromDirectory(sourcePackage(root, removeId, "1.0.0").absolutePath)
                manager.installFromDirectory(update.absolutePath)
                manager.installFromDirectory(sourcePackage(root, keepId, "1.0.0").absolutePath)
                assertEquals(2, versions.all().count { it.pluginId == removeId })

                val stores = listOf(data.storage, data.settings, data.secrets, data.cookies)
                val favorites = SqlFavoriteStore(database, requireInstalledSource = true)
                val watch = SqlWatchStore(database, requireInstalledSource = true)
                val progress = EpisodeProgress("episode", positionMs = 10_000)
                fun binding(id: String) = DandanplayBindingKey(id, "media", progress.progressKey)
                for (id in listOf(removeId, keepId)) {
                    stores.forEach { it.update(id) { mapOf("key" to id) } }
                    updateStore.putPlugin(PluginUpdateState(id, latestVersion = "2.0.0"))
                    favorites.toggle(FavoriteMedia(id, id, "media", "作品"))
                    watch.saveProgress(RecentMedia(id, id, "media", "作品"), progress)
                    dandanplay.saveBinding(binding(id), 42L)
                }

                val started = CompletableDeferred<Unit>()
                val episode = Episode("episode", "剧集", danmaku = DanmakuDescriptor("custom", stream = true))
                val subscription = launch {
                    content.getDanmakuStream(removeId, episode).collect { started.complete(Unit) }
                }
                withTimeout(5_000) { started.await() }
                manager.setEnabled(removeId, false)
                manager.setGlobalSearch(removeId, false)
                var settings = AppSettings(
                    homePluginOrder = listOf(removeId, keepId),
                    homeChannelSubscriptions = listOf(ChannelRef(removeId, "home"), ChannelRef(keepId, "home")),
                )
                val uninstaller = PluginUninstaller(manager, data, PluginUpdateCoordinator(manager, updateStore))

                withTimeout(5_000) {
                    uninstaller.uninstall(removeId, content) {
                        assertFailsWith<IllegalStateException> { content.home(removeId) }
                        settings = settings.withoutHomePlugin(removeId)
                    }
                }

                assertTrue(subscription.isCancelled)
                assertFalse(dataDir.resolve("plugins/$removeId").exists())
                assertTrue(dataDir.resolve("plugins/$keepId").isDirectory)
                assertEquals(listOf(keepId), versions.all().map { it.pluginId })
                assertNull(updateStore.plugin(removeId))
                assertEquals("2.0.0", updateStore.plugin(keepId)?.latestVersion)
                assertNull(dandanplay.readBinding(binding(removeId)))
                assertEquals(42L, dandanplay.readBinding(binding(keepId)))
                assertEquals(listOf(keepId), settings.homePluginOrder)
                assertEquals(listOf(ChannelRef(keepId, "home")), settings.homeChannelSubscriptions)
                for (store in stores) {
                    assertTrue(store.read(removeId).isEmpty())
                    assertEquals(mapOf("key" to keepId), store.read(keepId))
                }
                for (namespace in listOf("storage", "settings", "secrets", "cookies")) {
                    assertEquals(1, dataDir.resolve("plugin-data/$namespace").listFiles()?.size)
                }
                assertTrue(dataDir.resolve("plugin-state").listFiles().orEmpty().isEmpty())

                // 删除后到达的进度检查点和旧的更新任务都不能重新创建记录。
                favorites.toggle(FavoriteMedia(removeId, removeId, "media", "作品"))
                watch.saveProgress(RecentMedia(removeId, removeId, "media", "作品"), progress)
                assertEquals(listOf(keepId), favorites.favorites().first().map { it.sourceId })
                assertEquals(listOf(keepId), watch.history().first().map { it.sourceId })
                assertIs<InstallOutcome.Failure>(manager.installer().installDirectory(
                    update.absolutePath,
                    expectedUpdate = PluginUpdateTarget(removeId, "1.1.0"),
                ))
                assertNull(manager.installed(removeId))
                // 已卸载插件的迟到写入应丢弃，重装后恢复默认参与聚合搜索。
                manager.setGlobalSearch(removeId, false)
                val reinstalled = manager.installFromDirectory(update.absolutePath)
                assertTrue(reinstalled.enabled)
                assertTrue(reinstalled.globalSearch)
            } finally {
                content.close()
            }
        } finally {
            dandanplay.close()
            driver.close()
            root.deleteRecursively()
        }
    }

    private fun sourcePackage(root: File, id: String, version: String): File = root.resolve("$id-$version").apply {
        mkdirs()
        resolve("plugin.json").writeText(
            """
            {
              "id": "$id", "name": "删除测试", "version": "$version",
              "apiVersion": "1.0", "entry": "main.js", "permissions": ["storage"]
            }
            """.trimIndent(),
        )
        resolve("main.js").writeText(
            """
            import { defineSource, storage } from "@plugscape/sdk";

            export default defineSource({
              home() { return { rows: [] }; },
              search() { return { items: [] }; },
              getDanmakuStream(episode, emit) {
                emit([{ text: "订阅已就绪" }]);
                return async () => { await storage.set("streamClosed", true); };
              },
            });
            """.trimIndent(),
        )
    }
}
