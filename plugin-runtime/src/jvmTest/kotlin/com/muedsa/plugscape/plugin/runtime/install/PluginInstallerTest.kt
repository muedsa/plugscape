package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.storage.AesGcmPluginDataProtection
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 与应用安装弹窗一样，在同一次安装中接收风险提示并返回用户决定。 */
internal fun confirmingInstall(decide: suspend (PluginReplacement) -> Boolean) = object : PluginInstallProgressListener {
    override fun invoke(progress: PluginInstallProgress) = Unit
    override val confirmReplacement = decide
}

class PluginInstallerTest {

    @Test
    fun asksBeforeVerifyingLocalReplacementAndKeepsDataAcrossBothDecisions() = runBlocking {
        val root = Files.createTempDirectory("plugscape-confirm-install").toFile()
        try {
            val data = root.resolve("data")
            val store = FilePluginVersionStore(data.resolve("plugin-versions.json").absolutePath.toPath())
            val checked = mutableListOf<String>()
            val installer = PluginInstaller(data.absolutePath, store, verify = {
                checked += it.version
                true
            })
            val first = createZip(root, mapOf(
                "plugin.json" to manifest("1.0.0").encodeToByteArray(),
                "main.js" to "export default {};".encodeToByteArray(),
            ))
            val noPrompt = confirmingInstall { error("首次安装和原包重装不应提示") }
            val old = assertIs<InstallOutcome.Success>(installer.installZip(first.path, onProgress = noPrompt)).record
            assertEquals(old, assertIs<InstallOutcome.Success>(installer.installZip(first.path, onProgress = noPrompt)).record)
            val protection = AesGcmPluginDataProtection { SecretKeySpec(ByteArray(32), "AES") }
            val stores = PluginDataStores.persistent(data.absolutePath, protection)
            stores.settings.update(old.pluginId) { mapOf("layout" to "wide") }
            stores.secrets.update(old.pluginId) { mapOf("token" to "fixture") }
            stores.cookies.update(old.pluginId) { mapOf("cookie" to "fixture-cookie") }
            stores.storage.update(old.pluginId) { mapOf("preference" to "keep") }
            suspend fun checkPersistedData() {
                val reopened = PluginDataStores.persistent(data.absolutePath, protection)
                assertEquals("wide", reopened.settings.read(old.pluginId)["layout"])
                assertEquals("fixture", reopened.secrets.read(old.pluginId)["token"])
                assertEquals("fixture-cookie", reopened.cookies.read(old.pluginId)["cookie"])
                assertEquals("keep", reopened.storage.read(old.pluginId)["preference"])
            }
            val next = createZip(root, mapOf(
                "plugin.json" to manifest("2.0.0").replace("\"storage\"", "\"storage\", \"secrets\"").encodeToByteArray(),
                "main.js" to "export default {};".encodeToByteArray(),
            ))
            val warnings = mutableListOf<PluginReplacement>()
            suspend fun replace(accept: Boolean) = installer.installZip(next.path, onProgress = confirmingInstall {
                warnings += it
                accept
            })
            assertFailsWith<CancellationException> { replace(false) }
            val warning = warnings.single()
            assertEquals(old.pluginId, warning.pluginId)
            assertEquals("1.0.0", warning.currentVersion)
            assertEquals("2.0.0", warning.incomingVersion)
            assertEquals("本地 ZIP", warning.incomingSource)
            assertEquals(setOf(PluginPermission.SECRETS), warning.incomingPermissions - assertNotNull(warning.currentPermissions))
            assertEquals(listOf("1.0.0"), checked)
            assertEquals(listOf(old), store.all())
            assertTrue(data.resolve("staging").listFiles().orEmpty().isEmpty())
            checkPersistedData()
            assertEquals("2.0.0", assertIs<InstallOutcome.Success>(replace(true)).record.version)
            assertEquals(listOf(warning, warning), warnings)
            assertEquals(listOf("1.0.0", "2.0.0"), checked)
            checkPersistedData()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun cannotApplyConfirmationToDifferentStagedContents() = runBlocking {
        val root = Files.createTempDirectory("plugscape-confirm-contents").toFile()
        try {
            val data = root.resolve("data")
            val store = FilePluginVersionStore(root.resolve("versions.json").absolutePath.toPath())
            val checked = mutableListOf<String>()
            val installer = PluginInstaller(data.absolutePath, store, verify = {
                checked += it.version
                true
            })
            fun zip(version: String) = createZip(root, mapOf(
                "plugin.json" to manifest(version).encodeToByteArray(),
                "main.js" to "export default {};".encodeToByteArray(),
            ))
            val old = assertIs<InstallOutcome.Success>(installer.installZip(zip("1.0.0").path)).record
            val result = installer.installZip(zip("2.0.0").path, onProgress = confirmingInstall {
                // 用户核对完来源后，只能安装弹窗所对应的内容。
                val script = data.resolve("staging").walkTopDown().single { it.name == "main.js" }
                script.writeText("export default { changed: true };")
                true
            })
            assertEquals(InstallErrorCode.HASH_MISMATCH, assertIs<InstallOutcome.Failure>(result).code)
            assertEquals(listOf("1.0.0"), checked)
            assertEquals(listOf(old), store.all())
            assertTrue(data.resolve("staging").listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun checksPublisherNotReleaseTagAndRejectsStaleConsent() = runBlocking {
        val root = Files.createTempDirectory("plugscape-confirm-rebind").toFile()
        try {
            val store = FilePluginVersionStore(root.resolve("versions.json").absolutePath.toPath())
            val installer = PluginInstaller(root.resolve("data").absolutePath, store)
            fun asset(repo: String, version: String, provider: String = "github") = ReleaseAssetRef(
                ReleaseRef(ReleaseRepositoryRef(provider, repo, "https://$provider.com/$repo"), version, "v$version"),
                version, "app-$version.zip",
            )
            fun zip(version: String) = createZip(root, mapOf(
                "plugin.json" to manifest(version).encodeToByteArray(),
                "main.js" to "export default {};".encodeToByteArray(),
            ), "$version.zip")
            val noPrompt = confirmingInstall { error("同仓库升级不应提示") }
            val first = installer.installZip(zip("1.0.0").path, releaseAsset = asset("a/repo", "1.0.0"), onProgress = noPrompt)
            assertIs<InstallOutcome.Success>(first)
            val second = zip("2.0.0")
            val old = assertIs<InstallOutcome.Success>(
                installer.installZip(second.path, releaseAsset = asset("a/repo", "2.0.0"), onProgress = noPrompt),
            ).record
            val other = asset("b/repo", "2.0.0")
            val prompts = mutableListOf<PluginReplacement>()
            assertFailsWith<CancellationException> {
                installer.installZip(second.path, releaseAsset = other, onProgress = confirmingInstall {
                    prompts += it
                    false
                })
            }
            assertTrue(prompts.single().samePackage)
            assertEquals("https://github.com/a/repo", prompts.single().currentSource)
            assertEquals("https://github.com/b/repo", prompts.single().incomingSource)
            assertEquals(old, store.all().single { it.status == VersionStatus.ACTIVE })

            // 不同平台可以有同名仓库，不能仅比较 owner/repo。
            val gitee = asset("a/repo", "2.0.0", provider = "gitee")
            assertFailsWith<CancellationException> {
                installer.installZip(second.path, releaseAsset = gitee, onProgress = confirmingInstall {
                    prompts += it
                    false
                })
            }
            assertEquals(2, prompts.size)
            assertEquals("https://gitee.com/a/repo", prompts.last().incomingSource)
            assertEquals(old, store.all().single { it.status == VersionStatus.ACTIVE })

            // 模拟用户仍在核对来源时另一个任务完成了同 ID 升级。不能死锁，也不能拿旧决定覆盖新版。
            val stale = withTimeout(5_000) {
                installer.installZip(second.path, releaseAsset = other, onProgress = confirmingInstall {
                    installer.installZip(zip("3.0.0").path, releaseAsset = asset("a/repo", "3.0.0"), onProgress = noPrompt)
                    true
                })
            }
            assertEquals(InstallErrorCode.VERSION_CONFLICT, assertIs<InstallOutcome.Failure>(stale).code)
            assertEquals("3.0.0", store.all().single { it.status == VersionStatus.ACTIVE }.version)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun urlRepairDoesNotExposeSignedLinksOrRequireAReadableOldManifest() = runBlocking {
        val root = Files.createTempDirectory("plugscape-confirm-url").toFile()
        try {
            val manager = DefaultPluginManager(root.resolve("data").absolutePath)
            val cache = root.resolve("cache")
            fun zip(version: String) = createZip(root, mapOf(
                "plugin.json" to manifest(version).encodeToByteArray(),
                "main.js" to "export default { search: () => ({ items: [] }) };".encodeToByteArray(),
            ))
            val previous = manager.installFromZip(zip("1.0.0").path)
            File(previous.installPath, "plugin.json").writeText("{")
            val next = zip("2.0.0").readBytes()
            val warnings = mutableListOf<PluginReplacement>()
            var requests = 0
            HttpClient(MockEngine {
                requests++
                respond(next)
            }).use { client ->
                val service = PluginInstallService(
                    manager, ReleasePluginService(manager.installer(), cache.absolutePath, client = client),
                    NpmRegistryClient(client), client, cache.absolutePath, { AcceleratorSettings() },
                )
                val result = service.installUrl(
                    "https://host.test/private-path/plugin.zip?token=fixture", previous.pluginId,
                    confirmingInstall {
                        warnings += it
                        true
                    },
                )
                assertEquals("2.0.0", result.version)
                assertNull(result.sourceUrl)
            }
            assertEquals(1, requests)
            val prompt = warnings.single()
            assertNull(prompt.currentPermissions)
            assertTrue("host.test" in prompt.incomingSource)
            assertFalse("private-path" in prompt.incomingSource)
            assertFalse("fixture" in prompt.incomingSource)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun repairVerifiesInIsolationAndRollsBackFailedActivations() = runBlocking {
        val root = Files.createTempDirectory("plugscape-repair-rollback").toFile()
        try {
            val data = root.resolve("data")
            val store = FilePluginVersionStore(data.resolve("plugin-versions.json").absolutePath.toPath())
            val zip = createZip(root, mapOf(
                "plugin.json" to manifest("1.0.0").toByteArray(),
                "main.js" to "export default {};".toByteArray(),
            ))
            val original = assertIs<InstallOutcome.Success>(
                PluginInstaller(data.absolutePath, store).installZip(zip.absolutePath),
            ).record
            val target = File(original.installPath)
            val damaged = target.resolve("plugin.json").apply { writeText("{") }
            var verified = false
            var writeAttempted = false
            val brokenStore = object : PluginVersionStore by store {
                override fun activate(record: PluginVersionRecord) {
                    writeAttempted = true
                    error("模拟数据库写入失败")
                }
            }
            val installer = PluginInstaller(data.absolutePath, brokenStore, verify = { candidate ->
                verified = candidate.installPath != original.installPath && damaged.readText() == "{" &&
                    File(candidate.installPath, "plugin.json").readText() == manifest("1.0.0")
                true
            })
            val wrongId = installer.installZip(zip.absolutePath, expectedPluginId = "com.example.other")
            assertEquals(InstallErrorCode.UPDATE_TARGET_MISMATCH, assertIs<InstallOutcome.Failure>(wrongId).code)
            assertFalse(writeAttempted)

            val rejected = PluginInstaller(data.absolutePath, store, verify = { false }).installZip(zip.absolutePath)
            assertEquals(InstallErrorCode.VERIFY_FAILED, assertIs<InstallOutcome.Failure>(rejected).code)
            assertEquals("{", damaged.readText())
            val failed = installer.installZip(zip.absolutePath, expectedPluginId = original.pluginId)
            assertEquals(InstallErrorCode.IO, assertIs<InstallOutcome.Failure>(failed).code)
            assertTrue(verified)
            assertTrue(writeAttempted)
            assertEquals("{", damaged.readText())
            assertEquals(listOf(original), store.all())
            assertEquals(listOf(target), target.parentFile.listFiles()?.toList())

            // 没有激活记录的同名目录绝不能走修复覆盖路径。
            store.removePlugin(original.pluginId)
            val conflict = installer.installZip(zip.absolutePath)
            assertEquals(InstallErrorCode.VERSION_CONFLICT, assertIs<InstallOutcome.Failure>(conflict).code)
            assertEquals("{", damaged.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsVersionsThatAreNotPortableDirectoryNames() = runBlocking {
        val root = Files.createTempDirectory("plugscape-version-path").toFile()
        try {
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("nightly/preview").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
            )
            val data = root.resolve("data")
            val store = FilePluginVersionStore(data.resolve("plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(data.absolutePath, store, verify = { error("版本非法时不得执行入口") })
            val outcome = assertIs<InstallOutcome.Failure>(installer.installZip(zip.absolutePath))
            assertEquals(InstallErrorCode.INVALID_PACKAGE, outcome.code)
            assertTrue(store.all().isEmpty())
            assertFalse(data.resolve("plugins").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun retriesAnInstallWhoseDirectoryWasMovedBeforeTheRecordWasCommitted() = runBlocking {
        val root = Files.createTempDirectory("plugscape-orphan-path").toFile()
        try {
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
            )
            val data = root.resolve("data")
            val store = FilePluginVersionStore(data.resolve("plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(data.absolutePath, store)
            val initial = assertIs<InstallOutcome.Success>(installer.installZip(zip.absolutePath)).record
            // 模拟目录已落盘而记录尚未提交时留下的状态。
            store.remove(initial.pluginId, initial.installId)
            val recovered = assertIs<InstallOutcome.Success>(installer.installZip(zip.absolutePath)).record
            assertEquals(initial.installId, recovered.installId)
            assertEquals(VersionStatus.ACTIVE, recovered.status)
            assertEquals(listOf(recovered), store.all())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun installsZipAtomically() = runBlocking {
        val root = Files.createTempDirectory("plugscape-installer").toFile()
        try {
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0").toByteArray(),
                    "main.js" to "export default { search: async () => ({ items: [] }) };".toByteArray(),
                ),
            )
            val store = FilePluginVersionStore(root.resolve("data/plugin-versions.json").absolutePath.toPath())
            val progress = mutableListOf<PluginInstallProgress>()
            val installer = PluginInstaller(
                dataDir = root.resolve("data").absolutePath,
                store = store,
                verify = {
                    assertEquals(PluginInstallProgress.ActivatingPlugin, progress.last())
                    true
                },
            )

            val outcome = installer.installZip(zip.absolutePath) { progress += it }
            val success = assertIs<InstallOutcome.Success>(
                outcome,
                (outcome as? InstallOutcome.Failure)?.message,
            )
            assertEquals("1.0.0", success.record.version)
            assertEquals(VersionStatus.ACTIVE, success.record.status)
            assertTrue(File(success.record.installPath, "main.js").isFile)
            assertEquals(1, store.all().size)
            assertEquals(listOf(PluginInstallProgress.PreparingPackage, PluginInstallProgress.ActivatingPlugin), progress)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsMissingEntryEvenWhenMainScriptExists() = runBlocking {
        val root = Files.createTempDirectory("plugscape-missing-entry").toFile()
        try {
            val manifestWithoutEntry = """
                {
                  "id": "com.example.installer",
                  "name": "安装器测试",
                  "version": "1.0.0",
                  "apiVersion": "1.0"
                }
            """.trimIndent()
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifestWithoutEntry.toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
            )
            val data = root.resolve("data")
            val store = FilePluginVersionStore(data.resolve("plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(data.absolutePath, store, verify = { error("缺少入口声明时不得执行脚本") })

            val failure = assertIs<InstallOutcome.Failure>(installer.installZip(zip.absolutePath))
            assertEquals(InstallErrorCode.INVALID_PACKAGE, failure.code)
            assertTrue(failure.message.contains("entry"))
            assertTrue(store.all().isEmpty())
            assertFalse(data.resolve("plugins").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun invalidStaticSettingsFailBeforeScriptVerificationAndKeepActiveVersion() = runBlocking {
        val root = Files.createTempDirectory("plugscape-settings-upgrade").toFile()
        try {
            val data = root.resolve("data")
            val store = FilePluginVersionStore(data.resolve("plugin-versions.json").absolutePath.toPath())
            var verifications = 0
            val installer = PluginInstaller(data.absolutePath, store, verify = {
                verifications++
                true
            })
            suspend fun install(version: String, fields: String): InstallOutcome {
                val json = """
                    {
                      "id": "com.example.settings", "name": "静态设置", "version": "$version",
                      "apiVersion": "1.0", "entry": "main.js", "settings": [$fields]
                    }
                """.trimIndent()
                val zip = createZip(root, mapOf(
                    "plugin.json" to json.encodeToByteArray(),
                    "main.js" to "export default {};".encodeToByteArray(),
                ))
                return installer.installZip(zip.absolutePath)
            }

            val text = """{"key":"a","type":"text","label":"设置1","default":"private-value"}"""
            val duplicate = """{"key":"a","type":"hidden","label":"设置2"}"""
            val rejected = assertIs<InstallOutcome.Failure>(install("1.0.0", "$text,$duplicate"))
            assertEquals(InstallErrorCode.INVALID_PACKAGE, rejected.code)
            assertTrue(rejected.message.contains("settings[1].key"))
            assertTrue(store.all().isEmpty())
            assertEquals(0, verifications)

            val original = assertIs<InstallOutcome.Success>(install("1.0.0", text)).record
            // 宽松 JSON 解码会把布尔值或数字转成字符串，掩盖清单与 SDK 约定的类型差异。
            for (badField in listOf(
                duplicate,
                """{"key":"b","type":"switch","label":"启用","default":true}""",
                """{"key":"b","type":"number","label":"数量","default":10}""",
                """{"key":"b","type":"multiselect","label":"选择","options":[]}""",
            )) {
                val failure = assertIs<InstallOutcome.Failure>(install("2.0.0", "$text,$badField"))
                assertEquals(InstallErrorCode.INVALID_PACKAGE, failure.code)
                assertTrue("settings[1]" in failure.message, failure.message)
                assertFalse("private-value" in failure.message)
                assertEquals(1, verifications)
                assertEquals(original, store.all().single())
                assertTrue(File(original.installPath, "main.js").isFile)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsPluginFromUnsupportedApiMajor() = runBlocking {
        val root = Files.createTempDirectory("plugscape-installer").toFile()
        try {
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0", apiVersion = "2.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
            )
            val store = FilePluginVersionStore(root.resolve("data/plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(
                dataDir = root.resolve("data").absolutePath,
                store = store,
                verify = { error("API 版本不匹配时不得加载入口") },
            )

            val failure = assertIs<InstallOutcome.Failure>(installer.installZip(zip.absolutePath))
            assertEquals(InstallErrorCode.UNSUPPORTED_API, failure.code)
            assertTrue(store.all().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsHashMismatchWithoutLeavingActiveVersion() = runBlocking {
        val root = Files.createTempDirectory("plugscape-installer").toFile()
        try {
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
            )
            val store = FilePluginVersionStore(root.resolve("data/plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(
                dataDir = root.resolve("data").absolutePath,
                store = store,
                verify = { true },
            )

            val outcome = installer.installZip(zip.absolutePath, expectedSha256 = "deadbeef")
            val failure = assertIs<InstallOutcome.Failure>(outcome)
            assertEquals(InstallErrorCode.HASH_MISMATCH, failure.code)
            assertTrue(store.all().isEmpty())
            assertFalse(File(root, "data/plugins").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsZipSlip() = runBlocking {
        val root = Files.createTempDirectory("plugscape-installer").toFile()
        try {
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                    "../evil.txt" to "pwned".toByteArray(),
                ),
            )
            val store = FilePluginVersionStore(root.resolve("data/plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(
                dataDir = root.resolve("data").absolutePath,
                store = store,
                verify = { true },
            )

            val outcome = installer.installZip(zip.absolutePath)
            val failure = assertIs<InstallOutcome.Failure>(outcome)
            assertEquals(InstallErrorCode.INVALID_PACKAGE, failure.code)
            assertFalse(File(root, "evil.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rollsBackWhenHealthCheckFails() = runBlocking {
        val root = Files.createTempDirectory("plugscape-installer").toFile()
        try {
            val zip = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
            )
            val store = FilePluginVersionStore(root.resolve("data/plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(
                dataDir = root.resolve("data").absolutePath,
                store = store,
                verify = { false },
            )

            val outcome = installer.installZip(zip.absolutePath)
            val failure = assertIs<InstallOutcome.Failure>(outcome)
            assertEquals(InstallErrorCode.VERIFY_FAILED, failure.code)
            assertTrue(store.all().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun propagatesHealthCheckCancellationAndRestoresPreviousVersion() = runBlocking {
        val root = Files.createTempDirectory("plugscape-installer").toFile()
        try {
            val dataDir = root.resolve("data")
            val store = FilePluginVersionStore(dataDir.resolve("plugin-versions.json").absolutePath.toPath())
            val cancellation = CancellationException("health check cancelled")
            val installer = PluginInstaller(dataDir.absolutePath, store, verify = { record ->
                if (record.version == "1.1.0") throw cancellation
                true
            })
            val first = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
                name = "v1.zip",
            )
            val previous = assertIs<InstallOutcome.Success>(installer.installZip(first.absolutePath)).record
            val second = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.1.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
                name = "v2.zip",
            )

            val failure = assertFailsWith<CancellationException> {
                installer.installZip(second.absolutePath)
            }

            assertSame(cancellation, failure)
            assertEquals(listOf(previous), store.all())
            assertEquals(listOf(previous.installId), File(previous.installPath).parentFile.list()?.toList())
            assertTrue(File(previous.installPath, "main.js").isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun keepsPreviousVersionAndMarksIt() = runBlocking {
        val root = Files.createTempDirectory("plugscape-installer").toFile()
        try {
            val dataDir = root.resolve("data").absolutePath
            val store = FilePluginVersionStore(root.resolve("data/plugin-versions.json").absolutePath.toPath())
            val installer = PluginInstaller(dataDir, store, verify = { true })

            val first = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.0.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
                name = "v1.zip",
            )
            assertIs<InstallOutcome.Success>(installer.installZip(first.absolutePath))

            val second = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.1.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
                name = "v2.zip",
            )
            assertIs<InstallOutcome.Success>(installer.installZip(second.absolutePath))

            val records = store.all()
            assertEquals(2, records.size)
            assertEquals(VersionStatus.PREVIOUS, records.first { it.version == "1.0.0" }.status)
            assertEquals(VersionStatus.ACTIVE, records.first { it.version == "1.1.0" }.status)

            val staleUpdate = assertIs<InstallOutcome.Failure>(
                installer.installZip(
                    first.absolutePath,
                    expectedUpdate = PluginUpdateTarget("com.example.installer", "1.0.0"),
                ),
            )
            assertEquals(InstallErrorCode.VERSION_CONFLICT, staleUpdate.code)
            assertEquals("1.1.0", store.all().single { it.status == VersionStatus.ACTIVE }.version)

            val reinstalled = assertIs<InstallOutcome.Success>(installer.installZip(first.absolutePath)).record
            assertEquals(VersionStatus.ACTIVE, reinstalled.status)
            assertEquals(reinstalled, store.all().single { it.status == VersionStatus.ACTIVE })
            assertEquals("1.1.0", store.all().single { it.status == VersionStatus.PREVIOUS }.version)

            val obsolete = store.all().single { it.status == VersionStatus.PREVIOUS }
            val third = createZip(
                root,
                mapOf(
                    "plugin.json" to manifest("1.2.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                ),
                name = "v3.zip",
            )
            val latest = assertIs<InstallOutcome.Success>(installer.installZip(third.absolutePath)).record
            assertEquals(setOf("1.0.0", "1.2.0"), store.all().map { it.version }.toSet())
            assertTrue(File(reinstalled.installPath).isDirectory)
            assertTrue(File(latest.installPath).isDirectory)
            assertFalse(File(obsolete.installPath).exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createZip(
        directory: File,
        entries: Map<String, ByteArray>,
        name: String = "plugin.zip",
    ): File {
        val zip = File(directory, name)
        ZipOutputStream(zip.outputStream()).use { output ->
            entries.forEach { (path, bytes) ->
                output.putNextEntry(ZipEntry(path))
                output.write(bytes)
                output.closeEntry()
            }
        }
        return zip
    }

    private fun manifest(version: String, apiVersion: String = "1.0"): String = """
        {
          "id": "com.example.installer",
          "name": "安装器测试",
          "version": "$version",
          "apiVersion": "$apiVersion",
          "entry": "main.js",
          "permissions": ["storage"]
        }
    """.trimIndent()
}
