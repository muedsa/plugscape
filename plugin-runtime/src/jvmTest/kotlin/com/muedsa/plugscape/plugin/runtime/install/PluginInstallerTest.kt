package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginInstallProgress
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PluginInstallerTest {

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
