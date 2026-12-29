package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.AppUpdatePhase
import com.muedsa.plugscape.plugin.runtime.AcceleratorSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdateServiceTest {

    @Test
    fun selectsNewestCompatibleStableAppReleaseAcrossPages() = runBlocking {
        val android = attachment("1.10.0")
        val client = HttpClient(MockEngine { request ->
            when (request.url.toString()) {
                releasesPage(1) -> respond(
                    """
                    [
                      {"id":1,"tag_name":"sdk-v99.0.0"},
                      {"id":2,"tag_name":"app-v10.0.0","draft":true,"assets":[${attachment("10.0.0")}]},
                      {"id":3,"tag_name":"app-v9.0.0","prerelease":true,"assets":[${attachment("9.0.0")}]},
                      {"id":4,"tag_name":"app-v8.0.0-beta.1","assets":[${attachment("8.0.0-beta.1")}]},
                      {"id":5,"tag_name":"app-v7.0.0","assets":[${attachment("7.0.0", WINDOWS)}]},
                      {"id":6,"tag_name":"app-v1.0.0","assets":[${attachment("1.0.0")}]},
                      {"id":7,"tag_name":"app-v1.9.0","assets":[${attachment("1.9.0")}]}
                    ]
                    """.trimIndent(),
                    headers = headersOf(HttpHeaders.Link, "<${releasesPage(2)}>; rel=\"next\""),
                )
                releasesPage(2) -> respond(
                    """[{"id":8,"tag_name":"app-v1.10.0","body":"更新说明","assets":[$android]}]""",
                )
                else -> error("检查版本时请求了非预期地址 ${request.url}")
            }
        })
        withUpdater(client) { updater, _ ->
            updater.check()

            assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
            val release = assertNotNull(updater.state.value.release)
            assertEquals("1.10.0", release.version)
            assertEquals("更新说明", release.notes)
            assertEquals("$RELEASES/tag/app-v1.10.0", release.pageUrl)
            assertEquals(PACKAGE.size.toLong(), release.packageSize)
        }
    }

    @Test
    fun exposesOfficialReleasePageWhenAttachmentCannotBeVerifiedOrInstalled() = runBlocking {
        for (target in listOf(AppUpdateTarget.ANDROID, AppUpdateTarget.MANUAL)) {
            val asset = when (target) {
                AppUpdateTarget.ANDROID -> attachment(VERSION, digest = null)
                else -> attachment(VERSION)
            }
            val client = HttpClient(MockEngine { request ->
                assertEquals(releasesPage(1), request.url.toString())
                respond(releaseList(asset))
            })
            withUpdater(client, target = target) { updater, cache ->
                updater.check()
                updater.download()
                updater.install()

                assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
                val release = assertNotNull(updater.state.value.release)
                assertEquals("$RELEASES/tag/app-v$VERSION", release.pageUrl)
                assertNull(release.packageSize)
                assertTrue(cache.list().orEmpty().isEmpty())
            }
        }
    }

    @Test
    fun usesOfficialMetadataAndFallsBackWhenProxyReturnsDifferentBytes() = runBlocking {
        val downloadUrl = downloadUrl(VERSION, WINDOWS)
        val requests = mutableListOf<String>()
        val client = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            requests += url
            when (url) {
                releasesPage(1) -> respond(releaseList(attachment(VERSION, WINDOWS)))
                PROXY + downloadUrl -> respond(DAMAGED_PACKAGE)
                downloadUrl -> respond(PACKAGE)
                else -> error("收到非预期请求 $url")
            }
        })
        withUpdater(
            client,
            target = AppUpdateTarget.WINDOWS_X64,
            accelerator = AcceleratorSettings(githubEnabled = true, githubPrefix = PROXY),
            handOff = { path, version ->
                assertEquals(VERSION, version)
                assertEquals(WINDOWS.fileName(VERSION), File(path).name)
                assertContentEquals(PACKAGE, File(path).readBytes())
                AppInstallerHandoff.OPENED
            },
        ) { updater, cache ->
            updater.check()
            updater.download()
            assertEquals(AppUpdatePhase.READY, updater.state.value.phase)
            assertEquals(listOf(WINDOWS.fileName(VERSION)), cache.list().orEmpty().toList())

            updater.install()
            assertEquals(AppUpdatePhase.INSTALLER_OPENED, updater.state.value.phase)
            assertEquals(listOf(releasesPage(1), PROXY + downloadUrl, downloadUrl), requests)
        }
    }

    @Test
    fun failedWindowsInstallerLaunchRetainsTheVerifiedPackageForRetry() = runBlocking {
        var downloads = 0
        val paths = mutableListOf<String>()
        val client = windowsUpdateClient { downloads++ }
        withUpdater(client, target = AppUpdateTarget.WINDOWS_X64, handOff = { path, version ->
            assertEquals(VERSION, version)
            paths += path
            if (paths.size == 1) throw IOException("模拟 Windows Installer 启动失败")
            AppInstallerHandoff.OPENED
        }) { updater, cache ->
            updater.check()
            updater.download()
            val ready = updater.state.value
            assertEquals(AppUpdatePhase.READY, ready.phase)
            updater.install()
            assertEquals(ready.copy(error = "模拟 Windows Installer 启动失败"), updater.state.value)
            val msi = cache.resolve(WINDOWS.fileName(VERSION))
            assertContentEquals(PACKAGE, msi.readBytes())

            // 用户可直接再次点击安装，成功交接后应清除上次失败的提示。
            updater.install()
            assertEquals(ready.copy(phase = AppUpdatePhase.INSTALLER_OPENED), updater.state.value)
            assertEquals(listOf(msi, msi), paths.map(::File))
            assertEquals(1, downloads)
        }
    }

    @Test
    fun packageLostDuringWindowsHandoffAllowsImmediateDownload() = runBlocking {
        var downloads = 0
        var attempts = 0
        val client = windowsUpdateClient { downloads++ }
        withUpdater(client, target = AppUpdateTarget.WINDOWS_X64, handOff = { path, _ ->
            // 此时服务已经重新校验过摘要，平台准备启动安装器时才发现缓存消失。
            if (++attempts == 1) {
                assertTrue(File(path).delete())
                AppInstallerHandoff.PACKAGE_MISSING
            } else {
                assertContentEquals(PACKAGE, File(path).readBytes())
                AppInstallerHandoff.OPENED
            }
        }) { updater, _ ->
            updater.check()
            val available = updater.state.value
            assertEquals(AppUpdatePhase.AVAILABLE, available.phase)
            updater.download()
            updater.install()
            assertEquals(available.copy(error = "安装包已失效，请重新下载。"), updater.state.value)

            // 不必再次检查版本。原安装入口失效，新下载完成后才可交接。
            updater.install()
            assertEquals(1, attempts)
            updater.download()
            assertEquals(available.copy(phase = AppUpdatePhase.READY), updater.state.value)
            updater.install()
            assertEquals(available.copy(phase = AppUpdatePhase.INSTALLER_OPENED), updater.state.value)
            assertEquals(2, attempts)
            assertEquals(2, downloads)
        }
    }

    @Test
    fun rejectsCorruptedDownloadsAndRechecksTheFileAfterInstallerPermission() = runBlocking {
        var downloads = 0
        var handoffs = 0
        val client = HttpClient(MockEngine { request ->
            when (val url = request.url.toString()) {
                releasesPage(1) -> respond(releaseList(attachment(VERSION)))
                downloadUrl(VERSION) -> respond(if (++downloads == 1) DAMAGED_PACKAGE else PACKAGE)
                else -> error("收到非预期请求 $url")
            }
        })
        withUpdater(client, handOff = { _, _ ->
            if (++handoffs == 1) AppInstallerHandoff.PERMISSION_REQUIRED else AppInstallerHandoff.OPENED
        }) { updater, cache ->
            updater.check()
            updater.download()
            updater.install()
            assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
            assertNotNull(updater.state.value.error)
            assertEquals(0, handoffs)
            assertTrue(cache.list().orEmpty().isEmpty())

            updater.download()
            updater.install()
            assertEquals(AppUpdatePhase.PERMISSION_REQUIRED, updater.state.value.phase)
            // 授权页返回后重新校验缓存，阻止被替换的文件发给安装器。
            val downloaded = cache.resolve(ANDROID.fileName(VERSION))
            downloaded.writeBytes(DAMAGED_PACKAGE)
            updater.install()
            assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
            assertEquals(1, handoffs)

            updater.download()
            updater.install()
            assertEquals(AppUpdatePhase.INSTALLER_OPENED, updater.state.value.phase)
            assertEquals(2, handoffs)
            assertEquals(3, downloads)
            assertContentEquals(PACKAGE, downloaded.readBytes())
        }
    }

    @Test
    fun keepsThePendingPackageAndPermissionStateUntilTheUserSelectsTheNewerRelease() = runBlocking {
        val newerVersion = "1.2.0"
        var releases = releaseList(attachment(VERSION))
        val handoffs = mutableListOf<String>()
        val client = HttpClient(MockEngine { request ->
            when (val url = request.url.toString()) {
                releasesPage(1) -> respond(releases)
                downloadUrl(VERSION), downloadUrl(newerVersion) -> respond(PACKAGE)
                else -> error("收到非预期请求 $url")
            }
        })
        withUpdater(client, handOff = { path, version ->
            assertEquals(ANDROID.fileName(version), File(path).name)
            assertContentEquals(PACKAGE, File(path).readBytes())
            handoffs += version
            if (handoffs.size == 1) AppInstallerHandoff.PERMISSION_REQUIRED else AppInstallerHandoff.OPENED
        }) { updater, cache ->
            updater.check()
            updater.download()
            updater.install()
            updater.check()
            assertEquals(AppUpdatePhase.PERMISSION_REQUIRED, updater.state.value.phase)
            assertNull(updater.state.value.newerVersion)

            releases = "[${release(VERSION, 1)},${release(newerVersion, 2)}]"
            updater.check()
            assertEquals(AppUpdatePhase.PERMISSION_REQUIRED, updater.state.value.phase)
            assertEquals(VERSION, updater.state.value.release?.version)
            assertEquals(newerVersion, updater.state.value.newerVersion)

            updater.install()
            assertEquals(listOf(VERSION, VERSION), handoffs)
            assertEquals(newerVersion, updater.state.value.newerVersion)

            updater.selectNewer(newerVersion)
            updater.install()
            assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
            assertEquals(newerVersion, updater.state.value.release?.version)
            assertNull(updater.state.value.newerVersion)
            assertEquals(listOf(VERSION, VERSION), handoffs)
            assertContentEquals(PACKAGE, cache.resolve(ANDROID.fileName(VERSION)).readBytes())

            updater.download()
            updater.install()
            assertEquals(AppUpdatePhase.INSTALLER_OPENED, updater.state.value.phase)
            assertEquals(listOf(VERSION, VERSION, newerVersion), handoffs)
        }
    }

    @Test
    fun recheckingAllowsDownloadAgainAfterTheSystemClearsTheCache() = runBlocking {
        val client = HttpClient(MockEngine { request ->
            when (val url = request.url.toString()) {
                releasesPage(1) -> respond(releaseList(attachment(VERSION)))
                downloadUrl(VERSION) -> respond(PACKAGE)
                else -> error("收到非预期请求 $url")
            }
        })
        withUpdater(client) { updater, cache ->
            updater.check()
            updater.download()
            val downloaded = cache.resolve(ANDROID.fileName(VERSION))
            assertTrue(downloaded.delete())

            updater.check()
            assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
            updater.download()
            assertEquals(AppUpdatePhase.READY, updater.state.value.phase)
            assertContentEquals(PACKAGE, downloaded.readBytes())
        }
    }

    @Test
    fun recheckingInvalidatesAReplacedOrWithdrawnOfficialAttachment() = runBlocking {
        val replacement = byteArrayOf(5, 6, 7, 8)
        var bytes = PACKAGE
        var withdrawn = false
        val client = HttpClient(MockEngine { request ->
            when (val url = request.url.toString()) {
                releasesPage(1) -> {
                    val sha256 = bytes.toByteString().sha256().hex()
                    respond(if (withdrawn) "[]" else releaseList(attachment(VERSION, digest = "sha256:$sha256")))
                }
                downloadUrl(VERSION) -> respond(bytes)
                else -> error("收到非预期请求 $url")
            }
        })
        withUpdater(client) { updater, cache ->
            updater.check()
            updater.download()
            // 官方重传同一版本时，旧包大小相同也要按新摘要重新下载。
            bytes = replacement
            updater.check()
            assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
            updater.install()
            updater.download()
            assertEquals(AppUpdatePhase.READY, updater.state.value.phase)
            assertContentEquals(replacement, cache.resolve(ANDROID.fileName(VERSION)).readBytes())

            withdrawn = true
            updater.check()
            assertEquals(AppUpdatePhase.CURRENT, updater.state.value.phase)
            assertNull(updater.state.value.release)
            updater.install()
        }
    }

    @Test
    fun cancellationRemovesThePartialFileAndKeepsTheCandidate() = runBlocking {
        val client = HttpClient(MockEngine { request ->
            when (val url = request.url.toString()) {
                releasesPage(1) -> respond(releaseList(attachment(VERSION)))
                downloadUrl(VERSION) -> {
                    // 先送一半正文，保持响应未结束，让取消发生在文件已打开之后。
                    val body = ByteChannel(autoFlush = true)
                    body.writeFully(PACKAGE.copyOf(PACKAGE.size / 2))
                    respond(body, headers = headersOf(HttpHeaders.ContentLength, PACKAGE.size.toString()))
                }
                else -> error("收到非预期请求 $url")
            }
        })
        withUpdater(client) { updater, cache ->
            updater.check()
            withTimeout(10_000) {
                val download = launch { updater.download() }
                updater.state.first { it.percent == 50 }
                assertTrue(cache.list().orEmpty().single().endsWith(".part"))
                download.cancelAndJoin()
            }

            updater.install()
            assertTrue(cache.list().orEmpty().isEmpty())
            assertEquals(AppUpdatePhase.AVAILABLE, updater.state.value.phase)
            assertEquals(VERSION, updater.state.value.release?.version)
            assertNull(updater.state.value.error)
        }
    }

    private fun windowsUpdateClient(onDownload: () -> Unit) = HttpClient(MockEngine { request ->
        when (val url = request.url.toString()) {
            releasesPage(1) -> respond(releaseList(attachment(VERSION, WINDOWS)))
            downloadUrl(VERSION, WINDOWS) -> {
                onDownload()
                respond(PACKAGE)
            }
            else -> error("收到非预期请求 $url")
        }
    })

    private suspend fun withUpdater(
        client: HttpClient,
        target: AppUpdateTarget = AppUpdateTarget.ANDROID,
        accelerator: AcceleratorSettings = AcceleratorSettings(),
        handOff: suspend (String, String) -> AppInstallerHandoff = { _, _ -> throw AssertionError("不应打开安装器") },
        block: suspend (AppUpdateService, File) -> Unit,
    ) {
        val cache = Files.createTempDirectory("plugscape-app-update-test").toFile()
        try {
            client.use {
                block(AppUpdateService("1.0.0", target, it, cache.absolutePath, { accelerator }, handOff), cache)
            }
        } finally {
            cache.deleteRecursively()
        }
    }

    private data class TestFile(val prefix: String, val extension: String) {
        fun fileName(version: String): String = "$prefix-$version.$extension"
    }

    private companion object {
        const val RELEASES = "https://github.com/muedsa/plugscape/releases"
        const val API = "https://api.github.com/repos/muedsa/plugscape/releases"
        const val PROXY = "https://proxy.example/"
        const val VERSION = "1.1.0"
        val ANDROID = TestFile("plugscape-android", "apk")
        val WINDOWS = TestFile("plugscape-windows-x64", "msi")
        val PACKAGE = byteArrayOf(1, 2, 3, 4)
        val DAMAGED_PACKAGE = byteArrayOf(1, 2, 3, 5)

        fun releasesPage(page: Int) = "$API?page=$page&per_page=30"

        fun downloadUrl(version: String, file: TestFile = ANDROID) = "$RELEASES/download/app-v$version/${file.fileName(version)}"

        fun release(version: String, id: Int, asset: String = attachment(version)) =
            """{"id":$id,"tag_name":"app-v$version","assets":[$asset]}"""

        fun releaseList(asset: String) = "[${release(VERSION, 1, asset)}]"

        fun attachment(
            version: String,
            file: TestFile = ANDROID,
            digest: String? = "sha256:${PACKAGE.toByteString().sha256().hex()}",
        ) = """
            {
              "name":"${file.fileName(version)}",
              "browser_download_url":"${downloadUrl(version, file)}",
              "size":${PACKAGE.size},
              "state":"uploaded",
              "digest":${digest?.let { "\"$it\"" } ?: "null"}
            }
        """.trimIndent()
    }
}
