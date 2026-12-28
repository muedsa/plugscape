package com.muedsa.plugscape.plugin.runtime.install

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
import com.muedsa.plugscape.plugin.runtime.db.PluginDatabase
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateCoordinator
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPOutputStream
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NpmInstallServiceTest {

    @Test
    fun installsTarballWithIntegrity() {
        runBlocking {
            val root = Files.createTempDirectory("plugscape-npm-install").toFile()
            try {
                val tarball = tarGz(
                    mapOf(
                        "package/plugin.json" to manifest("1.0.0").toByteArray(),
                        "package/main.js" to "export default {};".toByteArray(),
                    ),
                )
                val integrity = "sha512-" + Base64.getEncoder().encodeToString(sha512(tarball))
                val metadata = """
                    {
                      "dist-tags": { "latest": "1.0.0" },
                      "versions": {
                        "1.0.0": {
                          "version": "1.0.0",
                          "dist": {
                            "tarball": "https://example.com/pkg.tgz",
                            "integrity": "$integrity"
                          }
                        }
                      }
                    }
                """.trimIndent()

                val client = HttpClient(
                    MockEngine { request ->
                        if (request.url.toString().endsWith(".tgz")) {
                            respond(content = tarball, status = HttpStatusCode.OK)
                        } else {
                            respond(content = metadata, status = HttpStatusCode.OK)
                        }
                    },
                )
                val dataDir = root.resolve("data").absolutePath
                val store = FilePluginVersionStore(
                    root.resolve("data/plugin-versions.json").absolutePath.toPath(),
                )
                val installer = PluginInstaller(dataDir, store, verify = { true })
                val service = NpmPluginInstallService(
                    registry = NpmRegistryClient(client),
                    downloader = PluginPackageDownloader(client),
                    installer = installer,
                    cacheDir = root.resolve("cache").absolutePath,
                )

                val outcome = service.install(
                    packageName = "pkg",
                    registryUrl = "https://registry.example.com",
                )

                val success = assertIs<InstallOutcome.Success>(
                    outcome,
                    (outcome as? InstallOutcome.Failure)?.message,
                )
                assertEquals("1.0.0", success.record.version)
                assertEquals("1.0.0", success.record.sourceRef)
                assertEquals(NpmOrigin("https://registry.example.com", "pkg"), store.all().single().npmOrigin)
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun installsFromOfficialRegistryWhenMirrorIsDisabled() = runBlocking {
        assertInstallRegistry(
            AcceleratorSettings(npmEnabled = false, npmRegistry = "https://mirror.example.com/npm"),
            "https://registry.npmjs.org",
            "https://registry.npmjs.org/pkg/-/pkg-1.0.0.tgz",
        )
    }

    @Test
    fun installsFromConfiguredMirrorWithoutProxyingItsTarballThroughGithub() = runBlocking {
        assertInstallRegistry(
            AcceleratorSettings(
                githubEnabled = true,
                githubPrefix = "https://proxy.example.com/",
                npmEnabled = true,
                npmRegistry = "https://mirror.example.com/npm/",
            ),
            "https://mirror.example.com/npm",
            "https://github.com/example/pkg/releases/download/v1.0.0/pkg-1.0.0.tgz",
        )
    }

    @Test
    fun usesOfficialRegistryWhenConfiguredMirrorIsInvalid() = runBlocking {
        assertInstallRegistry(
            AcceleratorSettings(npmEnabled = true, npmRegistry = "http://mirror.example.com"),
            "https://registry.npmjs.org",
            "https://registry.npmjs.org/pkg/-/pkg-1.0.0.tgz",
        )
    }

    @Test
    fun retainsNpmOriginAcrossRestartsAndUpdatesAndRejectsCandidatesAfterRebinding() = runBlocking {
        val root = Files.createTempDirectory("plugscape-npm-origin").toFile()
        try {
            val original = NpmOrigin("https://mirror.example.com/npm", "@scope/pkg")
            val replacement = original.copy(registryUrl = "https://other.example.com/artifactory/npm")
            val originalMetadata = "${original.registryUrl}/@scope%2Fpkg"
            val replacementMetadata = "${replacement.registryUrl}/@scope%2Fpkg"
            val pluginId = "com.example.npm"
            var settings = AcceleratorSettings(npmEnabled = true, npmRegistry = "${original.registryUrl}/")
            var latest = "1.0.0"
            val urls = listOf("1.0.0", "1.1.0", "1.2.0").associateWith { version ->
                "https://github.com/example/pkg/releases/download/v$version/pkg-$version.tgz"
            }
            val archives = urls.entries.associate { (version, url) ->
                url to searchableArchive(version)
            }
            val versions = urls.entries.joinToString(",") { (version, url) ->
                val integrity = "sha512-" + Base64.getEncoder().encodeToString(sha512(archives.getValue(url)))
                """"$version":{"dist":{"tarball":"$url","integrity":"$integrity"}}"""
            }
            val metadataRequests = mutableListOf<String>()
            HttpClient(MockEngine { request ->
                val url = request.url.toString()
                if (url == originalMetadata || url == replacementMetadata) {
                    metadataRequests += url
                    respond("""{"dist-tags":{"latest":"$latest"},"versions":{$versions}}""")
                } else {
                    respond(archives.getValue(url))
                }
            }).use { client ->
                val registry = NpmRegistryClient(client)
                val cacheDir = root.resolve("cache").absolutePath
                val dataDir = root.resolve("data").absolutePath
                val databaseUrl = "jdbc:sqlite:${root.resolve("plugins.db").absolutePath}"
                fun service(manager: DefaultPluginManager) = PluginInstallService(
                    manager = manager,
                    releases = ReleasePluginService(manager.installer(), cacheDir, client = client),
                    npmRegistry = registry,
                    client = client,
                    cacheDir = cacheDir,
                    settings = { settings },
                )

                JdbcSqliteDriver(databaseUrl).use { driver ->
                    PluginDatabase.Schema.create(driver).value
                    val store = SqlPluginVersionStore(PluginDatabase(driver))
                    val manager = DefaultPluginManager(dataDir, store = store)
                    val install = service(manager)
                    val first = install.installNpm(original.packageName, version = null, onProgress = {})
                    assertEquals(original, first.npmOrigin)
                    assertEquals(urls.getValue("1.0.0"), first.sourceUrl)

                    // 旧版只保存 GitHub tarball 和版本号。重装同一包应补录来源，复用安装目录和时间。
                    val record = store.all().single()
                    store.upsert(record.copy(npmOrigin = null))
                    assertNull(manager.installed(pluginId)?.npmOrigin)
                    val restored = install.installNpm(original.packageName, version = "1.0.0", onProgress = {})
                    assertEquals(first.installPath, restored.installPath)
                    assertEquals(record, store.all().single())
                }

                latest = "1.1.0"
                settings = settings.copy(npmRegistry = replacement.registryUrl)
                JdbcSqliteDriver(databaseUrl).use { driver ->
                    val database = PluginDatabase(driver)
                    val manager = DefaultPluginManager(dataDir, store = SqlPluginVersionStore(database))
                    val updates = SqlPluginUpdateStore(database)
                    val coordinator = PluginUpdateCoordinator(manager, updates, npmChecker = NpmUpdateChecker(registry))
                    val install = service(manager)
                    val installed = assertNotNull(manager.installed(pluginId))
                    assertEquals(original, installed.npmOrigin)
                    assertEquals("1.0.0", installed.sourceRef)

                    coordinator.check()
                    val candidate = assertNotNull(coordinator.availableUpdate(installed))
                    assertEquals(original, candidate.npmOrigin)
                    assertEquals("1.1.0", candidate.sourceRef)
                    assertEquals(urls.getValue("1.1.0"), candidate.latestUrl)
                    val updated = install.installUpdate(
                        candidate,
                        asset = null,
                        onProgress = confirmingInstall { error("同仓库同包名的更新无需二次确认") },
                    )
                    assertEquals("1.1.0", updated.version)
                    assertEquals(original, updated.npmOrigin)
                    coordinator.check()
                    assertNull(coordinator.availableUpdate(updated))
                    val noUpdate = assertNotNull(updates.plugin(pluginId))
                    assertEquals(original, noUpdate.npmOrigin)
                    assertNull(noUpdate.sourceRef)

                    latest = "1.2.0"
                    coordinator.check()
                    val stale = assertNotNull(coordinator.availableUpdate(updated))
                    assertEquals("1.2.0", stale.latestVersion)

                    // 两个仓库提供同一 URL 和内容，换源后旧候选仍需失效。
                    val changes = mutableListOf<PluginReplacement>()
                    val rebound = install.installNpm(
                        replacement.packageName,
                        version = updated.version,
                        onProgress = confirmingInstall {
                            changes += it
                            true
                        },
                    )
                    val warning = changes.single()
                    assertTrue(warning.samePackage)
                    assertTrue(original.registryUrl in warning.currentSource)
                    assertTrue(replacement.registryUrl in warning.incomingSource)
                    assertEquals(updated.installPath, rebound.installPath)
                    assertEquals(updated.sourceUrl, rebound.sourceUrl)
                    assertEquals(replacement, rebound.npmOrigin)
                    assertNull(coordinator.availableUpdate(rebound))
                    val rejected = assertFailsWith<InstallException> {
                        install.installUpdate(stale, asset = null, onProgress = {})
                    }
                    assertEquals(InstallErrorCode.VERSION_CONFLICT, rejected.code)
                    assertEquals(rebound, manager.installed(pluginId))
                    coordinator.check()
                    assertEquals(replacement, coordinator.availableUpdate(rebound)?.npmOrigin)
                }
            }
            assertEquals(List(5) { originalMetadata } + List(2) { replacementMetadata }, metadataRequests)
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun assertInstallRegistry(
        settings: AcceleratorSettings,
        expectedRegistry: String,
        tarballUrl: String,
    ) {
        val root = Files.createTempDirectory("plugscape-npm-registry").toFile()
        try {
            val archive = searchableArchive("1.0.0")
            val integrity = "sha512-" + Base64.getEncoder().encodeToString(sha512(archive))
            val requests = mutableListOf<String>()
            val metadataUrl = "$expectedRegistry/pkg"
            HttpClient(MockEngine { request ->
                val url = request.url.toString()
                requests += url
                when (url) {
                    metadataUrl -> respond(
                        """{"dist-tags":{"latest":"1.0.0"},"versions":{"1.0.0":{"dist":{"tarball":"$tarballUrl","integrity":"$integrity"}}}}""",
                    )
                    tarballUrl -> respond(archive)
                    else -> respond("", status = HttpStatusCode.NotFound)
                }
            }).use { client ->
                val manager = DefaultPluginManager(root.resolve("data").absolutePath)
                val cacheDir = root.resolve("cache").absolutePath
                val service = PluginInstallService(
                    manager = manager,
                    releases = ReleasePluginService(manager.installer(), cacheDir, client = client),
                    npmRegistry = NpmRegistryClient(client),
                    client = client,
                    cacheDir = cacheDir,
                    settings = { settings },
                )

                assertEquals(expectedRegistry, service.resolveNpmInstallRegistry())
                val installed = service.installNpm("pkg", version = null, onProgress = {})

                assertEquals(listOf(metadataUrl, tarballUrl), requests)
                assertEquals(tarballUrl, installed.sourceUrl)
                assertEquals("1.0.0", installed.version)
                assertEquals(NpmOrigin(expectedRegistry, "pkg"), installed.npmOrigin)

                // 重装目标来自管理页，不能用用户输入的 npm 包名代替清单中的插件 ID。
                File(installed.installPath, installed.manifest.entry).delete()
                val mismatch = assertFailsWith<InstallException> {
                    service.installNpm("pkg", null, expectedPluginId = "com.test.other", onProgress = {})
                }
                assertEquals(InstallErrorCode.UPDATE_TARGET_MISMATCH, mismatch.code)
                assertNull(manager.installed(installed.pluginId))
                val repaired = service.installNpm("pkg", null, expectedPluginId = installed.pluginId, onProgress = {})
                assertEquals(installed, repaired)
                assertEquals(listOf(installed), manager.inventory().entries)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun searchableArchive(version: String): ByteArray = tarGz(
        mapOf(
            "package/plugin.json" to manifest(version).toByteArray(),
            "package/main.js" to "export default { search: () => ({ items: [] }) };".toByteArray(),
        ),
    )

    private fun tarGz(entries: Map<String, ByteArray>): ByteArray {
        val tar = ByteArrayOutputStream()
        entries.forEach { (name, bytes) ->
            val header = ByteArray(512)
            name.toByteArray().copyInto(header, 0, 0, minOf(name.toByteArray().size, 100))
            writeOctal(header, 100, 8, 0x1ED)
            writeOctal(header, 108, 8, 0)
            writeOctal(header, 116, 8, 0)
            writeOctal(header, 124, 12, bytes.size.toLong())
            writeOctal(header, 136, 12, 0)
            header[156] = '0'.code.toByte()
            "ustar".toByteArray().copyInto(header, 257)
            tar.write(header)
            tar.write(bytes)
            val padding = (512 - bytes.size % 512) % 512
            tar.write(ByteArray(padding))
        }
        tar.write(ByteArray(1024))
        val gzip = ByteArrayOutputStream()
        GZIPOutputStream(gzip).use { it.write(tar.toByteArray()) }
        return gzip.toByteArray()
    }

    private fun writeOctal(header: ByteArray, offset: Int, length: Int, value: Long) {
        val text = value.toString(8).padStart(length - 1, '0') + "\u0000"
        text.toByteArray().copyInto(header, offset)
    }

    private fun sha512(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-512").digest(bytes)

    private fun manifest(version: String): String = """
        {
          "id": "com.example.npm",
          "name": "NPM 测试",
          "version": "$version",
          "apiVersion": "1.0",
          "entry": "main.js",
          "permissions": ["storage"]
        }
    """.trimIndent()
}
