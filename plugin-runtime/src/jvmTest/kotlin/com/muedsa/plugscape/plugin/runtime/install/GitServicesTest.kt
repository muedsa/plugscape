package com.muedsa.plugscape.plugin.runtime.install

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GitUpdateCheckerTest {

    @Test
    fun picksHighestNewerTag() {
        runBlocking {
            val client = HttpClient(
                MockEngine {
                    respond(
                        content = """[{"name":"v1.0.0"},{"name":"v1.2.0"},{"name":"v1.1.0"}]""",
                        status = HttpStatusCode.OK,
                    )
                },
            )
            val update = GitUpdateChecker(client).check(
                repoUrl = "https://github.com/owner/repo",
                installedVersion = "1.0.0",
            )
            assertEquals("1.2.0", update?.version)
            assertEquals("v1.2.0", update?.sourceRef)
            assertEquals(
                "https://github.com/owner/repo/archive/v1.2.0.zip",
                update?.downloadUrl,
            )
        }
    }

    @Test
    fun returnsNullWhenNoNewerTag() {
        runBlocking {
            val client = HttpClient(
                MockEngine { respond(content = """[{"name":"v1.0.0"}]""", status = HttpStatusCode.OK) },
            )
            assertNull(
                GitUpdateChecker(client).check(
                    repoUrl = "https://github.com/owner/repo",
                    installedVersion = "1.0.0",
                ),
            )
        }
    }

    @Test
    fun fallsBackToDefaultBranchManifest() {
        runBlocking {
            val client = HttpClient(
                MockEngine { request ->
                    val url = request.url.toString()
                    when {
                        url.contains("/tags") -> respond("[]", HttpStatusCode.OK)
                        url.contains("raw.githubusercontent.com") ->
                            respond("""{"version":"1.1.0"}""", HttpStatusCode.OK)

                        else -> respond("", HttpStatusCode.NotFound)
                    }
                },
            )
            val update = GitUpdateChecker(client).check(
                repoUrl = "https://github.com/owner/repo",
                installedVersion = "1.0.0",
            )
            assertEquals("1.1.0", update?.version)
            assertEquals("main", update?.sourceRef)
            assertEquals(
                "https://github.com/owner/repo/archive/main.zip",
                update?.downloadUrl,
            )
        }
    }
}

class GitPluginInstallServiceTest {

    @Test
    fun installsArchiveWithTopLevelDirectory() {
        runBlocking {
            val root = Files.createTempDirectory("plugscape-git-install").toFile()
            try {
                val zip = zipBytes(
                    mapOf(
                        "repo-v1.0.0/plugin.json" to manifest("1.0.0").toByteArray(),
                        "repo-v1.0.0/main.js" to "export default {};".toByteArray(),
                    ),
                )
                val client = HttpClient(
                    MockEngine { respond(content = zip, status = HttpStatusCode.OK) },
                )
                val dataDir = root.resolve("data").absolutePath
                val store = FilePluginVersionStore(
                    root.resolve("data/plugin-versions.json").absolutePath.toPath(),
                )
                val installer = PluginInstaller(dataDir, store, verify = { true })
                val service = GitPluginInstallService(
                    downloader = PluginPackageDownloader(client),
                    installer = installer,
                    cacheDir = root.resolve("cache").absolutePath,
                )

                val outcome = service.install(
                    repoUrl = "https://github.com/owner/repo",
                    ref = "v1.0.0",
                )

                val success = assertIs<InstallOutcome.Success>(
                    outcome,
                    (outcome as? InstallOutcome.Failure)?.message,
                )
                assertEquals("1.0.0", success.record.version)
                assertEquals("v1.0.0", success.record.sourceRef)
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun downloadsArchiveAndChecksUpdateTarget() {
        runBlocking {
            val root = Files.createTempDirectory("plugscape-git-update").toFile()
            try {
                val files = mapOf(
                    "plugin.json" to manifest("1.1.0").toByteArray(),
                    "main.js" to "export default {};".toByteArray(),
                )
                val source = File(root, "source").apply { mkdirs() }
                files.forEach { (name, bytes) -> File(source, name).writeBytes(bytes) }
                val bundleHash = BundleHasher().hash(source.absolutePath.toPath())

                val zipBytes = zipBytes(files.mapKeys { (name, _) -> "repo-1.1.0/$name" })
                val client = HttpClient(
                    MockEngine { request ->
                        assertEquals("https://github.com/owner/repo/archive/v1.1.0.zip", request.url.toString())
                        respond(content = zipBytes, status = HttpStatusCode.OK)
                    },
                )
                val dataDir = root.resolve("data").absolutePath
                val store = FilePluginVersionStore(root.resolve("data/plugin-versions.json").absolutePath.toPath())
                val installer = PluginInstaller(dataDir, store, verify = { true })
                val cache = root.resolve("cache")
                val gitInstaller = GitPluginInstallService(
                    downloader = PluginPackageDownloader(client),
                    installer = installer,
                    cacheDir = cache.absolutePath,
                )

                val repoUrl = "https://github.com/owner/repo"
                val ref = "v1.1.0"
                // 同一归档用于不同候选时，宿主按预期插件 ID 和版本校验更新。
                val differentPlugin = assertIs<InstallOutcome.Failure>(
                    gitInstaller.install(
                        repoUrl, ref, expectedUpdate = PluginUpdateTarget("com.example.other", "1.1.0"),
                    ),
                )
                val differentVersion = assertIs<InstallOutcome.Failure>(
                    gitInstaller.install(
                        repoUrl, ref, expectedUpdate = PluginUpdateTarget("com.example.git", "1.2.0"),
                    ),
                )
                assertEquals(InstallErrorCode.UPDATE_TARGET_MISMATCH, differentPlugin.code)
                assertEquals(InstallErrorCode.UPDATE_TARGET_MISMATCH, differentVersion.code)
                assertTrue(store.all().isEmpty())

                val outcome = gitInstaller.install(
                    repoUrl, ref, expectedUpdate = PluginUpdateTarget("com.example.git", "1.1.0"),
                )

                val success = assertIs<InstallOutcome.Success>(
                    outcome,
                    (outcome as? InstallOutcome.Failure)?.message,
                )
                assertEquals("1.1.0", success.record.version)
                assertEquals(bundleHash, success.record.bundleSha256)
                assertEquals(repoUrl, success.record.sourceUrl)
                assertEquals(ref, success.record.sourceRef)
                assertTrue(File(success.record.installPath, "main.js").isFile)
                assertTrue(cache.listFiles().orEmpty().isEmpty())
            } finally {
                root.deleteRecursively()
            }
        }
    }

    private fun zipBytes(entries: Map<String, ByteArray>): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun manifest(version: String): String = """
        {
          "id": "com.example.git",
          "name": "Git 测试",
          "version": "$version",
          "apiVersion": "1.0",
          "entry": "main.js",
          "permissions": ["storage"]
        }
    """.trimIndent()
}
