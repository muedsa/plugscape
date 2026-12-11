package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DefaultPluginManager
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
import kotlin.test.assertIs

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

    private suspend fun assertInstallRegistry(
        settings: AcceleratorSettings,
        expectedRegistry: String,
        tarballUrl: String,
    ) {
        val root = Files.createTempDirectory("plugscape-npm-registry").toFile()
        try {
            val archive = tarGz(
                mapOf(
                    "package/plugin.json" to manifest("1.0.0").toByteArray(),
                    "package/main.js" to "export default { search: () => ({ items: [] }) };".toByteArray(),
                ),
            )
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
            }
        } finally {
            root.deleteRecursively()
        }
    }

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
