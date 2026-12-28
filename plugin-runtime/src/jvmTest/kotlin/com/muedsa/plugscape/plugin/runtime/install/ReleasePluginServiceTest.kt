package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateState
import com.muedsa.plugscape.plugin.runtime.update.ReleaseUpdateCandidate
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toPath
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReleasePluginServiceTest {

    @Test
    fun bindsLegacyInstallThroughGitHubProxyAndFallsBackToDirect() = runBlocking {
        val zip = zipBytes("1.0.0", "wrapped/")
        val damaged = zip.copyOf().apply { this[lastIndex] = 1 }
        val requests = mutableListOf<String>()
        val client = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                "$PROXY${releaseListUrl()}" -> respond("<html>代理错误页</html>")
                releaseListUrl() -> respond("""[{"id":11,"tag_name":"v1.0.0"}]""")
                "$PROXY${assetListUrl(11)}" -> respond(assetJson("1.0.0", zip.toByteString().sha256().hex()))
                "$PROXY${downloadUrl("1.0.0")}" -> respond(damaged)
                downloadUrl("1.0.0") -> respond(zip)
                else -> error("收到非预期请求 $url")
            }
        })
        val settings = AcceleratorSettings(githubEnabled = true, githubPrefix = PROXY)
        Fixture(client, settings).use { fixture ->
            val previous = fixture.installLegacy(zip)
            val release = fixture.service.listReleases(fixture.repository).releases.single().ref
            val asset = fixture.service.listAssets(release).single().ref

            val warnings = mutableListOf<PluginReplacement>()
            val record = assertIs<InstallOutcome.Success>(
                fixture.service.install(
                    asset,
                    expectedPluginId = previous.pluginId,
                    onProgress = confirmingInstall {
                        warnings += it
                        true
                    },
                ),
            ).record

            // 代理和直连只是两条下载路径。用户仅确认一次，核对的是今后检查更新的仓库。
            val warning = warnings.single()
            assertTrue(warning.samePackage)
            assertEquals("https://github.com/owner/repo", warning.incomingSource)
            assertEquals(previous.installPath, record.installPath)
            assertEquals(previous.installedAt, record.installedAt)
            assertEquals(1, fixture.verifyCount)
            assertEquals("1.0.0", record.version)
            assertEquals("v1.0.0", record.sourceRef)
            assertEquals("https://github.com/owner/repo", record.sourceUrl)
            val origin = assertNotNull(record.releaseOrigin)
            assertEquals(asset, origin.asset)
            assertEquals("my-plugin-v1.2.3.zip", origin.assetNameFor("1.2.3"))
            assertEquals(listOf(record), fixture.store.all())
            assertTrue(File(record.installPath, "main.js").isFile)
            assertTrue(fixture.cache.listFiles().orEmpty().isEmpty())
            assertEquals(
                listOf(
                    "$PROXY${releaseListUrl()}",
                    releaseListUrl(),
                    "$PROXY${assetListUrl(11)}",
                    "$PROXY${assetListUrl(11)}",
                    "$PROXY${downloadUrl("1.0.0")}",
                    downloadUrl("1.0.0"),
                ),
                requests,
            )
        }
    }

    @Test
    fun rejectsChangedAttachmentAndRawDigestMismatchBeforeInstalling() = runBlocking {
        val zip = zipBytes("1.0.0")
        var downloads = 0
        val client = HttpClient(MockEngine { request ->
            when (val url = request.url.toString()) {
                assetListUrl(11) -> respond(assetJson("1.0.0", "0".repeat(64)))
                downloadUrl("1.0.0") -> {
                    downloads += 1
                    respond(zip)
                }
                else -> error("收到非预期请求 $url")
            }
        })
        Fixture(client).use { fixture ->
            val release = ReleaseRef(fixture.repository, "11", "v1.0.0")
            val asset = fixture.service.listAssets(release).single().ref

            val stale = assertIs<InstallOutcome.Failure>(fixture.service.install(asset.copy(key = "999")))
            assertEquals(InstallErrorCode.INVALID_PACKAGE, stale.code)
            assertEquals(0, downloads)

            val badDigest = assertIs<InstallOutcome.Failure>(fixture.service.install(asset))
            assertEquals(InstallErrorCode.HASH_MISMATCH, badDigest.code)
            assertEquals(1, downloads)
            assertTrue(fixture.store.all().isEmpty())
            assertTrue(fixture.cache.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun installsOnlyTheCandidatePluginVersionFromTheCurrentReleaseSource() = runBlocking {
        val zip = zipBytes("1.1.0")
        val client = HttpClient(MockEngine { request ->
            when (val url = request.url.toString()) {
                assetListUrl(12) -> respond(assetJson("1.1.0", zip.toByteString().sha256().hex()))
                downloadUrl("1.1.0") -> respond(zip)
                else -> error("收到非预期请求 $url")
            }
        })
        Fixture(client).use { fixture ->
            val previous = fixture.installBoundRelease(zipBytes("1.0.0"))
            val origin = assertNotNull(previous.releaseOrigin)
            val release = ReleaseRef(fixture.repository, "12", "v1.1.0")
            val asset = fixture.service.listAssets(release).single().ref
            val update = PluginUpdateState(
                pluginId = previous.pluginId,
                latestVersion = "1.1.0",
                sourceKind = "RELEASE",
                releaseUpdate = ReleaseUpdateCandidate(origin, release, asset),
            )

            val wrongId = assertIs<InstallOutcome.Failure>(
                fixture.service.installUpdate(update.copy(pluginId = "com.example.other")),
            )
            assertEquals(InstallErrorCode.UPDATE_TARGET_MISMATCH, wrongId.code)

            val wrongRelease = release.copy(tag = "v1.2.0")
            val wrongVersion = assertIs<InstallOutcome.Failure>(
                fixture.service.installUpdate(
                    update.copy(
                        latestVersion = "1.2.0",
                        releaseUpdate = ReleaseUpdateCandidate(origin, wrongRelease, asset.copy(release = wrongRelease)),
                    ),
                ),
            )
            assertEquals(InstallErrorCode.UPDATE_TARGET_MISMATCH, wrongVersion.code)

            val otherOrigin = origin.copy(asset = origin.asset.copy(key = "99"))
            val stale = assertIs<InstallOutcome.Failure>(
                fixture.service.installUpdate(update.copy(releaseUpdate = ReleaseUpdateCandidate(otherOrigin, release, asset))),
            )
            assertEquals(InstallErrorCode.VERSION_CONFLICT, stale.code)
            assertEquals(listOf(previous), fixture.store.all())

            // 文件改名后，手动选择的附件仍须在锁定的发行版内，并执行同一套清单校验。
            val manual = update.copy(releaseUpdate = ReleaseUpdateCandidate(origin, release))
            val anotherRelease = assertIs<InstallOutcome.Failure>(
                fixture.service.installUpdate(manual, pickedAsset = asset.copy(release = wrongRelease)),
            )
            assertEquals(InstallErrorCode.VERSION_CONFLICT, anotherRelease.code)

            val record = assertIs<InstallOutcome.Success>(
                fixture.service.installUpdate(manual, pickedAsset = asset),
            ).record
            assertEquals("1.1.0", record.version)
            assertEquals(asset, record.releaseOrigin?.asset)
            assertEquals(VersionStatus.PREVIOUS, fixture.store.all().single { it.version == "1.0.0" }.status)
            assertTrue(fixture.cache.listFiles().orEmpty().isEmpty())
        }
    }

    private class Fixture(client: HttpClient, settings: AcceleratorSettings = AcceleratorSettings()) : AutoCloseable {
        private val root = Files.createTempDirectory("plugscape-release-test").toFile()
        private val dataDir = root.resolve("data")
        val cache = root.resolve("cache")
        val store = FilePluginVersionStore(dataDir.resolve("plugin-versions.json").absolutePath.toPath())
        var verifyCount = 0
            private set
        private val installer = PluginInstaller(dataDir.absolutePath, store, verify = {
            verifyCount += 1
            true
        })
        val service = ReleasePluginService(installer, cache.absolutePath, { settings }, client)
        val repository = assertNotNull(service.parseRepository("github", "https://github.com/owner/repo"))

        suspend fun installLegacy(zip: ByteArray): PluginVersionRecord =
            assertIs<InstallOutcome.Success>(
                installer.installZip(
                    root.resolve("legacy.zip").apply { writeBytes(zip) }.absolutePath,
                    sourceUrl = repository.webUrl,
                    sourceRef = "main",
                ),
            ).record

        suspend fun installBoundRelease(zip: ByteArray): PluginVersionRecord =
            assertIs<InstallOutcome.Success>(
                installer.installZip(
                    root.resolve("base.zip").apply { writeBytes(zip) }.absolutePath,
                    releaseAsset = ReleaseAssetRef(ReleaseRef(repository, "11", "v1.0.0"), "2", "my-plugin-v1.0.0.zip"),
                ),
            ).record

        override fun close() {
            service.close()
            root.deleteRecursively()
        }
    }

    private fun zipBytes(version: String, folder: String = ""): ByteArray {
        val output = ByteArrayOutputStream()
        val manifest = """
            {
              "id": "com.example.release",
              "name": "发布附件测试",
              "version": "$version",
              "apiVersion": "1.0",
              "entry": "main.js"
            }
        """.trimIndent()
        ZipOutputStream(output).use { zip ->
            mapOf("plugin.json" to manifest, "main.js" to "export default {};").forEach { (name, contents) ->
                zip.putNextEntry(ZipEntry(folder + name))
                zip.write(contents.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private companion object {
        const val PROXY = "https://proxy.example/"
        const val API = "https://api.github.com/repos/owner/repo/releases"

        fun releaseListUrl() = "$API?page=1&per_page=30"

        fun assetListUrl(id: Int) = "$API/$id/assets?page=1&per_page=30"

        fun downloadUrl(version: String) =
            "https://github.com/owner/repo/releases/download/v$version/my-plugin-v$version.zip"

        fun assetJson(version: String, sha256: String) = """
            [
              {
                "id": 2,
                "name": "my-plugin-v$version.zip",
                "state": "uploaded",
                "browser_download_url": "${downloadUrl(version)}",
                "digest": "sha256:$sha256"
              }
            ]
        """.trimIndent()
    }
}
