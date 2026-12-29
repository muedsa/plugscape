package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.core.PluginInstallProgressListener
import com.muedsa.plugscape.core.PluginReplacement
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseTrustReason
import com.muedsa.plugscape.core.ReleaseTrustWarning
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateState
import com.muedsa.plugscape.plugin.runtime.update.ReleaseUpdateCandidate
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toPath
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
                // 代理将附件和摘要一起替换。必须使用直连取得的官方摘要，才能识别损坏并回退直连。
                "$PROXY${assetListUrl(11)}" -> respond(assetJson("1.0.0", damaged.toByteString().sha256().hex()))
                "$API/11" -> respond(releaseJson(11, "1.0.0", zip))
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
                    "$API/11",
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
                "$API/11" -> respond(releaseJson(11, "1.0.0", zip, "0".repeat(64)))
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
                "$API/12" -> respond(releaseJson(12, "1.1.0", zip))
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

    @Test
    fun neverFallsBackToProxyWhenOfficialMetadataConflictsOrIsInvalid() = runBlocking {
        val zip = zipBytes("1.0.0")
        val valid = releaseJson(11, "1.0.0", zip)
        val url = downloadUrl("1.0.0")
        val requests = mutableListOf<String>()
        var body = valid
        var status = HttpStatusCode.OK
        val client = HttpClient(MockEngine { request ->
            requests += request.url.toString()
            respond(body, status)
        })
        Fixture(client, proxySettings).use { fixture ->
            val asset = fixture.asset()
            val noPrompt = trustDecision { error("元数据冲突不能由用户确认跳过") }
            val invalid = listOf(
                valid.replace("\"id\":11", "\"id\":12"),
                valid.replace("\"tag_name\":\"v1.0.0\"", "\"tag_name\":\"v9.0.0\""),
                valid.replace("\"draft\":false", "\"draft\":true"),
                valid.replace("\"id\": 2", "\"id\": 3"),
                valid.replace("\"name\": \"my-plugin", "\"name\": \"other"),
                valid.replace("uploaded", "new"),
                valid.replace(url, url.replace("owner/repo", "owner/other")),
                valid.replace(url, url.replace("download/v1", "download/v2")),
                valid.replace(url, url.replace("my-plugin", "other")),
                valid.replace(url, url.replace("github.com", "github.com.example")),
                valid.replace("sha256:", "sha256:not-a-digest"),
                valid.replace("\"size\": ${zip.size}", "\"size\": ${MAX_PLUGIN_PACKAGE_BYTES + 1}"),
                "<html>无效响应</html>",
            )
            for (response in invalid) {
                body = response
                val failure = assertIs<InstallOutcome.Failure>(fixture.service.install(asset, onProgress = noPrompt))
                assertTrue(failure.code in setOf(InstallErrorCode.INVALID_PACKAGE, InstallErrorCode.HASH_MISMATCH,
                    InstallErrorCode.UPDATE_TARGET_MISMATCH), failure.toString())
            }
            for (error in listOf(HttpStatusCode.NotFound, HttpStatusCode.Forbidden)) {
                status = error
                val failure = assertIs<InstallOutcome.Failure>(fixture.service.install(asset, onProgress = noPrompt))
                assertEquals(InstallErrorCode.INVALID_PACKAGE, failure.code)
            }
            assertEquals(List(invalid.size + 2) { "$API/11" }, requests)
            assertEquals(0, fixture.verifyCount)
            assertTrue(fixture.store.all().isEmpty())
        }
    }

    @Test
    fun failedUpdateKeepsThePreviousPluginWhenBothDownloadRoutesFailVerification() = runBlocking {
        val zip = zipBytes("1.1.0")
        val requests = mutableListOf<String>()
        val client = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                "$API/12" -> respond(releaseJson(12, "1.1.0", zip))
                "$PROXY${downloadUrl("1.1.0")}" -> respond(zip.copyOf(zip.size - 1))
                downloadUrl("1.1.0") -> respond(zip.copyOf().apply { this[lastIndex] = 1 })
                else -> error("收到非预期请求 $url")
            }
        })
        Fixture(client, proxySettings).use { fixture ->
            val previous = fixture.installBoundRelease(zipBytes("1.0.0"))
            val asset = fixture.asset("12", "1.1.0")
            val candidate = ReleaseUpdateCandidate(assertNotNull(previous.releaseOrigin), asset.release, asset)
            val state = PluginUpdateState(previous.pluginId, latestVersion = "1.1.0", releaseUpdate = candidate)
            val failure = assertIs<InstallOutcome.Failure>(fixture.service.installUpdate(state, onProgress = trustDecision {
                error("摘要不匹配时不能询问是否跳过")
            }))
            assertEquals(InstallErrorCode.HASH_MISMATCH, failure.code)
            assertEquals(listOf("$API/12", "$PROXY${downloadUrl("1.1.0")}", downloadUrl("1.1.0")), requests)
            assertEquals(listOf(previous), fixture.store.all())
            assertTrue(File(previous.installPath, "main.js").isFile)
            assertEquals(1, fixture.verifyCount)
            assertTrue(fixture.cache.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun confirmsOnlyForThisAttemptWhenGitHubIsUnavailableAndStillChecksProxyDigest() = runBlocking {
        val zip = zipBytes("1.0.0")
        val proxy = "${PROXY}private-token/"
        val requests = mutableListOf<String>()
        var valid = false
        val client = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                "$API/11" -> throw IOException("无法联网")
                "$proxy$API/11" -> respond(releaseJson(11, "1.0.0", zip))
                "$proxy${downloadUrl("1.0.0")}" -> respond(if (valid) zip else zip.copyOf().apply { this[lastIndex] = 1 })
                else -> error("收到非预期请求 $url")
            }
        })
        val settings = proxySettings.copy(githubPrefix = proxy, fallbackDirect = false)
        Fixture(client, settings).use { fixture ->
            val asset = fixture.asset()
            val expected = ReleaseTrustWarning(asset, ReleaseTrustReason.PROXY_DIGEST, "https://proxy.example:443")
            val warnings = mutableListOf<ReleaseTrustWarning>()
            suspend fun attempt(accept: Boolean) = fixture.service.install(asset, onProgress = trustDecision {
                warnings += it
                fixture.settings = AcceleratorSettings()
                accept
            })
            val silent = assertIs<InstallOutcome.Failure>(fixture.service.install(asset))
            assertEquals(InstallErrorCode.VERIFY_FAILED, silent.code)
            assertFailsWith<CancellationException> { attempt(false) }
            assertEquals(listOf("$API/11", "$proxy$API/11", "$API/11", "$proxy$API/11"), requests)
            fixture.settings = settings
            assertEquals(InstallErrorCode.HASH_MISMATCH, assertIs<InstallOutcome.Failure>(attempt(true)).code)
            assertEquals(0, fixture.verifyCount)
            assertTrue(fixture.store.all().isEmpty())
            fixture.settings = settings
            valid = true
            assertIs<InstallOutcome.Success>(attempt(true))
            assertEquals(listOf(expected, expected, expected), warnings)
            assertEquals(2, requests.count { it == "$proxy${downloadUrl("1.0.0")}" })
            assertEquals(1, fixture.verifyCount)
            assertTrue(fixture.cache.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun warnsWhenOnlyTheProxyCanReadTheReleaseAndItHasNoDigest() = runBlocking {
        val zip = zipBytes("1.0.0")
        val requests = mutableListOf<String>()
        val client = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                "$API/11" -> respond("", HttpStatusCode.Forbidden, headersOf("X-RateLimit-Remaining", "0"))
                "$PROXY$API/11" -> respond(releaseJson(11, "1.0.0", zip, null))
                "$PROXY${downloadUrl("1.0.0")}" -> respond(zip)
                else -> error("收到非预期请求 $url")
            }
        })
        Fixture(client, proxySettings).use { fixture ->
            val asset = fixture.asset()
            val installed = fixture.service.install(asset, onProgress = trustDecision {
                assertEquals(ReleaseTrustWarning(asset, ReleaseTrustReason.PROXY_DIGEST_MISSING, "https://proxy.example:443"), it)
                assertEquals(listOf("$API/11", "$PROXY$API/11"), requests)
                true
            })
            assertIs<InstallOutcome.Success>(installed)
            assertEquals(3, requests.size)
        }
    }

    @Test
    fun requiresAnExplicitChoiceBeforeAnUnhashedDirectDownloadOnEitherPlatform() = runBlocking {
        val zip = zipBytes("1.0.0")
        for (platform in listOf("github", "gitee")) {
            val details = if (platform == "github") "$API/11" else
                "https://gitee.com/api/v5/repos/owner/repo/releases/11/attach_files?page=1&per_page=30"
            val file = downloadUrl("1.0.0").replace("github.com", "$platform.com")
            val requests = mutableListOf<String>()
            val client = HttpClient(MockEngine { request ->
                val url = request.url.toString()
                requests += url
                when (url) {
                    details -> respond(if (platform == "github") releaseJson(11, "1.0.0", zip, null)
                        else assetJson("1.0.0", null).replace("github.com", "gitee.com"))
                    file -> respond(zip)
                    else -> error("收到非预期请求 $url")
                }
            })
            Fixture(client, if (platform == "github") AcceleratorSettings() else proxySettings).use { fixture ->
                val repository = assertNotNull(fixture.service.parseRepository(platform, "owner/repo"))
                val asset = fixture.asset().copy(release = ReleaseRef(repository, "11", "v1.0.0"))
                val expected = ReleaseTrustWarning(asset, ReleaseTrustReason.OFFICIAL_DIGEST_MISSING, null)
                assertFailsWith<CancellationException> {
                    fixture.service.install(asset, onProgress = trustDecision { assertEquals(expected, it); false })
                }
                assertEquals(listOf(details), requests)
                assertTrue(fixture.store.all().isEmpty())
                val result = fixture.service.install(asset, onProgress = trustDecision { assertEquals(expected, it); true })
                assertIs<InstallOutcome.Success>(result)
                assertEquals(listOf(details, details, file), requests)
            }
        }
    }

    private fun trustDecision(decide: suspend (ReleaseTrustWarning) -> Boolean) = object : PluginInstallProgressListener {
        override fun invoke(progress: PluginInstallProgress) = Unit
        override val confirmReleaseTrust = decide
    }

    private class Fixture(client: HttpClient, var settings: AcceleratorSettings = AcceleratorSettings()) : AutoCloseable {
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

        fun asset(id: String = "11", version: String = "1.0.0") =
            ReleaseAssetRef(ReleaseRef(repository, id, "v$version"), "2", "my-plugin-v$version.zip")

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
        val proxySettings = AcceleratorSettings(githubEnabled = true, githubPrefix = PROXY)

        fun releaseListUrl() = "$API?page=1&per_page=30"

        fun assetListUrl(id: Int) = "$API/$id/assets?page=1&per_page=30"

        fun downloadUrl(version: String) =
            "https://github.com/owner/repo/releases/download/v$version/my-plugin-v$version.zip"

        fun releaseJson(id: Int, version: String, zip: ByteArray, sha256: String? = zip.toByteString().sha256().hex()) = """
            {"id":$id,"tag_name":"v$version","draft":false,"assets":${assetJson(version, sha256, zip.size)}}
        """.trimIndent()

        fun assetJson(version: String, sha256: String?, size: Int? = null) = """
            [
              {
                "id": 2,
                "name": "my-plugin-v$version.zip",
                "state": "uploaded",
                "browser_download_url": "${downloadUrl(version)}",
                "size": $size,
                "digest": ${sha256?.let { "\"sha256:$it\"" } ?: "null"}
              }
            ]
        """.trimIndent()
    }
}
