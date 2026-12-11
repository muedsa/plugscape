package com.muedsa.plugscape.plugin.runtime.install

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NpmRegistryClientTest {

    @Test
    fun resolvesLatestScopedPackage() {
        runBlocking {
            val client = HttpClient(
                MockEngine { request ->
                    assertTrue(
                        request.url.toString().contains("@scope%2Fplugin"),
                        "unexpected url: ${request.url}",
                    )
                    respond(content = metadata(), status = HttpStatusCode.OK)
                },
            )
            val resolution = NpmRegistryClient(client).resolve("@scope/plugin")
            assertEquals("1.2.0", resolution.version)
            assertEquals("https://registry.npmmirror.com/@scope/plugin/-/plugin-1.2.0.tgz", resolution.tarballUrl)
            assertEquals("sha512-abc", resolution.integrity)
        }
    }

    @Test
    fun prefersBetaWhenAllowed() {
        runBlocking {
            val client = HttpClient(
                MockEngine { respond(content = metadata(), status = HttpStatusCode.OK) },
            )
            val resolution = NpmRegistryClient(client).resolve("@scope/plugin", allowBeta = true)
            assertEquals("1.3.0-beta.1", resolution.version)
        }
    }

    @Test
    fun resolvesExplicitBetaVersionWithoutEnablingBetaUpdates() = runBlocking {
        HttpClient(MockEngine { respond(content = metadata(), status = HttpStatusCode.OK) }).use { client ->
            val resolution = NpmRegistryClient(client).resolve("@scope/plugin", version = "1.3.0-beta.1")
            assertEquals("1.3.0-beta.1", resolution.version)
        }
    }

    @Test
    fun installsByLatestTagEvenWhenOnlyAPrereleaseIsPublished() = runBlocking {
        val betaOnly = """
            {
              "dist-tags": { "latest": "1.3.0-beta.1" },
              "versions": {
                "1.3.0-beta.1": { "dist": { "tarball": "https://registry.npmjs.org/pkg/-/pkg-1.3.0-beta.1.tgz" } }
              }
            }
        """.trimIndent()
        HttpClient(MockEngine { respond(content = betaOnly, status = HttpStatusCode.OK) }).use { client ->
            val registry = NpmRegistryClient(client)
            assertEquals("1.3.0-beta.1", registry.resolve("pkg").version)
            assertNull(NpmUpdateChecker(registry).check("pkg", installedVersion = "1.0.0"))
        }
    }

    @Test
    fun updateCheckerComparesSemver() {
        runBlocking {
            val client = HttpClient(
                MockEngine { respond(content = metadata(), status = HttpStatusCode.OK) },
            )
            val checker = NpmUpdateChecker(NpmRegistryClient(client))
            val update = checker.check(
                packageName = "@scope/plugin",
                installedVersion = "1.0.0",
            )
            assertEquals("1.2.0", update?.version)
            assertEquals("sha512-abc", update?.integrity)
        }
    }

    private fun metadata(): String = """
        {
          "dist-tags": { "latest": "1.2.0", "beta": "1.3.0-beta.1" },
          "versions": {
            "1.2.0": {
              "version": "1.2.0",
              "dist": {
                "tarball": "https://registry.npmmirror.com/@scope/plugin/-/plugin-1.2.0.tgz",
                "integrity": "sha512-abc"
              }
            },
            "1.3.0-beta.1": {
              "version": "1.3.0-beta.1",
              "dist": {
                "tarball": "https://registry.npmmirror.com/@scope/plugin/-/plugin-1.3.0-beta.1.tgz",
                "integrity": "sha512-def"
              }
            }
          }
        }
    """.trimIndent()
}
