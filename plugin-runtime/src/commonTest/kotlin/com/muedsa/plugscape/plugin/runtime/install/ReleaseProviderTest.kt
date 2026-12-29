package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseProviderInfo
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import com.muedsa.plugscape.plugin.runtime.DownloadKind
import com.muedsa.plugscape.plugin.runtime.DownloadUrlResolver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseProviderTest {

    @Test
    fun parsesGitHubRepository() {
        val client = HttpClient(MockEngine { error("解析仓库地址无需网络请求") })
        try {
            val provider = provider("github", "github.com", "https://api.github.com/repos", "assets", client)
            val repository = assertNotNull(provider.parseRepository("https://github.com/owner/repo.git"))
            assertEquals("github", repository.providerId)
            assertEquals("owner/repo", repository.key)
            assertEquals("https://github.com/owner/repo", repository.webUrl)
            assertEquals(repository, provider.parseRepository("owner/repo"))
        } finally {
            client.close()
        }
    }

    @Test
    fun parsesGiteeRepositoryAndOnlyExposesUploadedZipAttachments() = runTest {
        val requests = mutableListOf<String>()
        val endpoint = "https://gitee.com/api/v5/repos/owner/repo/releases"
        val upload = "https://gitee.com/owner/repo/releases/download/v1.0.0/my-plugin-v1.0.0.zip"
        val archive = "https://gitee.com/owner/repo/archive/refs/tags/v1.0.0.zip"
        val client = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                "$endpoint?page=1&per_page=30" -> respond(
                    content = """
                        [
                          {
                            "id": 9, "tag_name": "v1.1.0", "prerelease": true,
                            "assets": [{"name":"v1.0.0.zip","browser_download_url":"$archive"}]
                          },
                          {
                            "id": 8, "tag_name": "v1.0.0",
                            "assets":[{"name":"my-plugin-v1.0.0.zip","browser_download_url":"$upload"}]
                          }
                        ]
                    """.trimIndent(),
                    headers = headersOf("total_page", "2"),
                )
                "$endpoint?page=2&per_page=30" -> respond(
                    content = """[{"id":7,"tag_name":"nightly","draft":true}]""",
                    headers = headersOf("total_page", "2"),
                )
                "$endpoint/8/attach_files?page=1&per_page=30" -> respond(
                    content = """
                        [
                          {"id":1,"name":"v1.0.0.zip","browser_download_url":"$archive"},
                          {"id":2,"name":"my-plugin-v1.0.0.zip","size":123,"browser_download_url":"$upload"},
                          {"id":3,"name":"notes.txt","browser_download_url":"https://gitee.com/owner/repo/releases/download/v1.0.0/notes.txt"}
                        ]
                    """.trimIndent(),
                )
                else -> error("收到非预期请求 $url")
            }
        })
        try {
            val provider = provider("gitee", "gitee.com", "https://gitee.com/api/v5/repos", "attach_files", client)
            val repository = assertNotNull(provider.parseRepository("owner/repo"))
            assertEquals("https://gitee.com/owner/repo", repository.webUrl)
            val page = provider.listReleases(repository, null)
            assertEquals("2", page.nextCursor)
            assertEquals(listOf("v1.1.0", "v1.0.0"), page.releases.map { it.ref.tag })
            assertTrue(page.releases.first().preRelease)
            assertEquals(false, page.releases.first().hasZipAssets)
            assertEquals(true, page.releases.last().hasZipAssets)

            val lastPage = provider.listReleases(repository, page.nextCursor)
            assertTrue(lastPage.releases.isEmpty())
            assertNull(lastPage.nextCursor)

            val asset = provider.listAssets(page.releases.last().ref).single()
            assertEquals("2", asset.asset.ref.key)
            assertEquals("my-plugin-v1.0.0.zip", asset.asset.ref.name)
            assertEquals(123L, asset.asset.size)
            assertEquals(upload, asset.url)
            assertFalse(requests.any { "gh-proxy.org" in it })
        } finally {
            client.close()
        }
    }

    @Test
    fun rejectsInvalidRepositoriesAndHosts() {
        val client = HttpClient(MockEngine { error("无效仓库地址无需网络请求") })
        try {
            val provider = provider("github", "github.com", "https://api.github.com/repos", "assets", client)
            assertNull(provider.parseRepository("https://github.com/only-owner"))
            assertNull(provider.parseRepository("file:///tmp/repo"))
            assertNull(provider.parseRepository("https://gitee.com/owner/repo"))
            assertNull(provider.parseRepository("https://github.com/owner/repo/releases"))
            assertNull(provider.parseRepository("owner/.."))
            assertNull(provider.parseRepository("https://user@github.com/owner/repo"))
        } finally {
            client.close()
        }
    }

    @Test
    fun verifiesEscapedTagAndFileNameButOnlyAllowsManualSelectionOfAPreRelease() = runTest {
        val url = "https://github.com/Owner/Repo/releases/download/test%2Fv1.0.0/plugin+%E6%B5%8B%E8%AF%95.zip"
        val client = HttpClient(MockEngine { request ->
            assertEquals("https://api.github.com/repos/owner/repo/releases/9", request.url.toString())
            respond(
                """
                {
                  "id": 9, "tag_name": "test/v1.0.0", "prerelease": true,
                  "assets": [{
                    "id": 5, "state": "uploaded", "name": "plugin+测试.zip",
                    "browser_download_url": "$url", "digest": "SHA256:${"A".repeat(64)}"
                  }]
                }
                """.trimIndent(),
            )
        })
        try {
            val provider = provider("github", "github.com", "https://api.github.com/repos", "assets", client)
            val repo = assertNotNull(provider.parseRepository("owner/repo"))
            val asset = ReleaseAssetRef(ReleaseRef(repo, "9", "test/v1.0.0"), "5", "plugin+测试.zip")
            val resolver = DownloadUrlResolver(AcceleratorSettings(githubEnabled = true))
            val manual = provider.resolveAsset(asset, updating = false, resolver)
            assertEquals(url, manual.url)
            assertEquals("A".repeat(64), manual.expectedSha256())
            assertFalse(manual.metadataFromProxy)
            val failure = assertFailsWith<InstallException> { provider.resolveAsset(asset, updating = true, resolver) }
            assertEquals(InstallErrorCode.UPDATE_TARGET_MISMATCH, failure.code)
        } finally {
            client.close()
        }
    }

    @Test
    fun redirectOrCancellationCannotTurnIntoProxyAuthorization() = runTest {
        val endpoint = "https://api.github.com/repos/owner/repo/releases/9"
        val redirected = "https://another.example/releases/9"
        val requests = mutableListOf<String>()
        var cancel = false
        val client = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            requests += url
            if (cancel) throw CancellationException("取消安装")
            if (url == endpoint) {
                respond("", HttpStatusCode.Found, headersOf("Location", redirected))
            } else {
                respond("""{"id":9,"tag_name":"v1.0.0","assets":[]}""")
            }
        })
        try {
            val provider = provider("github", "github.com", "https://api.github.com/repos", "assets", client)
            val repo = assertNotNull(provider.parseRepository("owner/repo"))
            val ref = ReleaseRef(repo, "9", "v1.0.0")
            val asset = ReleaseAssetRef(ref, "5", "plugin.zip")
            val resolver = DownloadUrlResolver(AcceleratorSettings(githubEnabled = true))
            val wrongRepo = repo.copy(webUrl = "https://github.com/owner/another")
            assertFailsWith<InstallException> {
                provider.resolveAsset(asset.copy(release = ref.copy(repository = wrongRepo)), false, resolver)
            }
            assertTrue(requests.isEmpty())
            val failure = assertFailsWith<InstallException> { provider.resolveAsset(asset, false, resolver) }
            assertEquals(InstallErrorCode.INVALID_PACKAGE, failure.code)
            assertTrue(failure.message.orEmpty().contains("重定向"))
            assertEquals(listOf(endpoint, redirected), requests)
            cancel = true
            assertFailsWith<CancellationException> { provider.resolveAsset(asset, false, resolver) }
            assertEquals(listOf(endpoint, redirected, endpoint), requests)
        } finally {
            client.close()
        }
    }

    @Test
    fun assetNameUsesOnlyAUniqueVersionSegmentFromTheManifest() {
        val repo = ReleaseRepositoryRef("github", "owner/repo", "https://github.com/owner/repo")
        val release = ReleaseRef(repo, "9", "nightly")
        val asset = ReleaseAssetRef(release, "1", "my-plugin-v1.2.3-tv.zip")
        val origin = asset.toReleaseOrigin("1.2.3")
        assertEquals("my-plugin-v1.3.4-tv.zip", origin.assetNameFor("1.3.4"))

        for (name in listOf("my-plugin.zip", "my-plugin-11.2.3.zip", "my-plugin-1.2.3-1.2.3.zip")) {
            val fixed = asset.copy(name = name).toReleaseOrigin("1.2.3")
            assertNull(fixed.versionedName)
            assertEquals(name, fixed.assetNameFor("1.3.4"))
        }
    }

    private fun provider(
        id: String,
        host: String,
        apiBase: String,
        assetEndpoint: String,
        client: HttpClient,
    ) = PublicReleaseProvider(
        info = ReleaseProviderInfo(id, id),
        webHost = host,
        repositoryApiBase = apiBase,
        assetEndpoint = assetEndpoint,
        apiKind = if (id == "github") DownloadKind.GITHUB_API else DownloadKind.OTHER,
        downloadKind = if (id == "github") DownloadKind.GITHUB_DOWNLOAD else DownloadKind.OTHER,
        api = ReleaseApiClient(client) { AcceleratorSettings(githubEnabled = true) },
    )
}
