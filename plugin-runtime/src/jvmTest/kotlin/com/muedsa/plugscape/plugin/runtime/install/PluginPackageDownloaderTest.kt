package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.PluginInstallProgress
import java.io.File
import java.nio.file.Files
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PluginPackageDownloaderTest {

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
