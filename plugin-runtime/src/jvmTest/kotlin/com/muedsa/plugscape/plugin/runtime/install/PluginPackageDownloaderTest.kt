package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginInstallProgress
import com.muedsa.plugscape.plugin.runtime.createAppHttpClient
import com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PluginPackageDownloaderTest {

    @Test
    fun defaultClientTimesOutWhileWaitingForHeaders() = runBlocking {
        createPlatformHttpClient().use { assertDownloadTimeout(it, streamBody = false) }
    }

    @Test
    fun appClientTimesOutEvenWhenPackageBytesKeepArriving() = runBlocking {
        createAppHttpClient { false }.use { assertDownloadTimeout(it, streamBody = true) }
    }

    private suspend fun assertDownloadTimeout(client: HttpClient, streamBody: Boolean) {
        // 使用真实的安装客户端和回环连接，避免测试专用的引擎或插件配置掩盖请求时限未生效的问题。
        val dir = Files.createTempDirectory("plugscape-download-timeout").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val finished = CountDownLatch(1)
        try {
            server.createContext("/") { exchange ->
                exchange.use {
                    if (!streamBody && finished.await(5, TimeUnit.SECONDS)) return@use
                    exchange.sendResponseHeaders(200, 100)
                    repeat(100) {
                        exchange.responseBody.write(1)
                        exchange.responseBody.flush()
                        // 持续发送数据，不触发读空闲超时。即使回归也会在有限时间内发完。
                        if (streamBody && finished.await(50, TimeUnit.MILLISECONDS)) return@use
                    }
                }
            }
            server.start()
            val target = dir.resolve("plugin.zip").apply { writeText("previous") }
            val progress = mutableListOf<Int?>()
            assertFailsWith<HttpRequestTimeoutException> {
                PackageFileTransfer(client, FileSystem.SYSTEM).download(
                    url = "http://127.0.0.1:${server.address.port}/plugin.zip",
                    target = target.toOkioPath(),
                    byteLimit = 1024,
                    timeoutMs = 1_000,
                    onProgress = { progress += it },
                )
            }
            // 确认超时发生在预期阶段，尤其不能把尚未收到正文的连接超时算作流式下载超时。
            if (streamBody) {
                assertTrue(progress.filterNotNull().any { it in 1..99 })
            } else {
                assertEquals(listOf<Int?>(null), progress)
            }
            assertEquals("previous", target.readText())
            assertEquals(listOf(target), dir.listFiles()?.toList())
        } finally {
            finished.countDown()
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadsPackageToTarget() {
        runBlocking {
            val dir = Files.createTempDirectory("plugscape-download").toFile()
            try {
                val payload = byteArrayOf(1, 2, 3, 4)
                val client = HttpClient(
                    MockEngine { request ->
                        assertEquals("https://example.com/plugin.zip", request.url.toString())
                        respond(content = payload, status = HttpStatusCode.OK)
                    },
                )
                val target = File(dir, "cache/plugin.zip")
                val progress = mutableListOf<PluginInstallProgress>()
                val result = client.use {
                    PluginPackageDownloader(it).download("https://example.com/plugin.zip", target.absolutePath) { stage ->
                        progress += stage
                    }
                }
                assertIs<PackageDownloadResult.Success>(result)
                assertContentEquals(payload, target.readBytes())
                assertEquals(listOf<PluginInstallProgress>(PluginInstallProgress.Downloading()), progress)
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun reportsPercentAsBytesAreCopiedWhenContentLengthIsKnown() = runBlocking {
        val dir = Files.createTempDirectory("plugscape-download-progress").toFile()
        try {
            // 正文跨越多个读取块，至少要报告一次 0% 和 100% 之间的真进度。
            val payload = ByteArray(16 * 1024)
            val progress = mutableListOf<PluginInstallProgress>()
            HttpClient(MockEngine {
                respond(payload, headers = headersOf(HttpHeaders.ContentLength, payload.size.toString()))
            }).use { client ->
                val result = PluginPackageDownloader(client).download(
                    "https://example.com/plugin.zip",
                    File(dir, "plugin.zip").absolutePath,
                ) { progress += it }
                assertIs<PackageDownloadResult.Success>(result)
            }
            val percentages = progress.filterIsInstance<PluginInstallProgress.Downloading>().mapNotNull { it.percent }
            assertEquals(0, percentages.first())
            assertTrue(percentages.any { it in 1..99 })
            assertEquals(100, percentages.last())
            assertEquals(percentages.distinct().sorted(), percentages)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reportsHttpError() {
        runBlocking {
            val dir = Files.createTempDirectory("plugscape-download").toFile()
            try {
                val client = HttpClient(
                    MockEngine { respond(content = "missing", status = HttpStatusCode.NotFound) },
                )
                val result = PluginPackageDownloader(client).download(
                    "https://example.com/plugin.zip",
                    File(dir, "plugin.zip").absolutePath,
                )
                val failure = assertIs<PackageDownloadResult.Failure>(result)
                assertTrue(failure.message.contains("404"))
            } finally {
                dir.deleteRecursively()
            }
        }
    }
}
