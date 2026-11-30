package com.muedsa.plugscape.plugin.runtime.install

import java.io.File
import java.nio.file.Files
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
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
                val result = PluginPackageDownloader(client).download(
                    "https://example.com/plugin.zip",
                    target.absolutePath,
                )
                assertIs<PackageDownloadResult.Success>(result)
                assertContentEquals(payload, target.readBytes())
            } finally {
                dir.deleteRecursively()
            }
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
