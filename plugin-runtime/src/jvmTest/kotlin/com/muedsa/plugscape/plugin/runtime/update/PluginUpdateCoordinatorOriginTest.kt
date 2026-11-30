package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.runtime.install.GitUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.NpmRegistryClient
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PluginUpdateCoordinatorOriginTest {

    @Test
    fun checksGitOrigin() {
        runBlocking {
            val store = InMemoryUpdateStore()
            val git = installed("https://github.com/owner/repo", "v1.0.0")
            val zip = git.copy(
                manifest = git.manifest.copy(id = "com.example.zip"),
                sourceUrl = "https://github.com/owner/repo/archive/v1.0.0.zip",
                sourceRef = null,
            )
            val requests = mutableListOf<String>()
            val gitClient = HttpClient(
                MockEngine { request ->
                    requests += request.url.toString()
                    respond("""[{"name":"v1.1.0"}]""", HttpStatusCode.OK)
                },
            )
            val plugins = listOf(git, zip)
            val coordinator = PluginUpdateCoordinator(
                manager = FakeManager(plugins),
                store = store,
                clock = { 100L },
                gitChecker = GitUpdateChecker(gitClient),
            )

            coordinator.check()

            assertEquals(listOf("https://api.github.com/repos/owner/repo/tags?per_page=100"), requests)
            val state = store.plugin(git.manifest.id)
            assertEquals("1.1.0", state?.latestVersion)
            assertEquals("GIT", state?.sourceKind)
            assertEquals("v1.1.0", state?.sourceRef)
            assertEquals(100L, state?.lastCheckedAt)
            assertNull(store.plugin(zip.manifest.id))
            assertEquals(mapOf(git.manifest.id to state), coordinator.availableUpdates(plugins))
        }
    }

    @Test
    fun checksNpmOrigin() {
        runBlocking {
            val store = InMemoryUpdateStore()
            val npmClient = HttpClient(
                MockEngine { request ->
                    assertEquals("https://registry.npmjs.org/pkg", request.url.toString())
                    respond(
                        content = """
                            {
                              "dist-tags": { "latest": "1.2.0", "beta": "1.3.0-beta.1" },
                              "versions": {
                                "1.2.0": {
                                  "version": "1.2.0",
                                  "dist": {
                                    "tarball": "https://registry.npmjs.org/pkg/-/pkg-1.2.0.tgz",
                                    "integrity": "sha512-abc"
                                  }
                                },
                                "1.3.0-beta.1": {
                                  "dist": {
                                    "tarball": "https://registry.npmjs.org/pkg/-/pkg-1.3.0-beta.1.tgz",
                                    "integrity": "sha512-beta"
                                  }
                                }
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                    )
                },
            )
            val coordinator = PluginUpdateCoordinator(
                manager = FakeManager(
                    listOf(
                        installed(
                            sourceUrl = "https://registry.npmjs.org/pkg/-/pkg-1.0.0.tgz",
                            sourceRef = "1.0.0",
                        ),
                    ),
                ),
                store = store,
                clock = { 100L },
                npmChecker = NpmUpdateChecker(NpmRegistryClient(npmClient)),
            )

            coordinator.check()

            val state = store.plugin("com.example.origin")
            assertEquals("1.2.0", state?.latestVersion)
            assertEquals("NPM", state?.sourceKind)
            assertEquals("sha512-abc", state?.latestIntegrity)

            coordinator.check(allowBeta = true)

            val beta = store.plugin("com.example.origin")
            assertEquals("1.3.0-beta.1", beta?.latestVersion)
            assertEquals("sha512-beta", beta?.latestIntegrity)
        }
    }

    @Test
    fun onlyDisplaysCachedCandidatesForTheCurrentSourceAndVersion() {
        val plugin = installed("https://github.com/owner/repo", "v1.0.0")
        val id = plugin.manifest.id
        val candidate = PluginUpdateState(
            pluginId = id,
            latestVersion = "1.1.0",
            latestUrl = "https://github.com/owner/repo/archive/v1.1.0.zip",
            sourceKind = "GIT",
            sourceUrl = plugin.sourceUrl,
            sourceRef = "v1.1.0",
        )
        val store = InMemoryUpdateStore().apply { putPlugin(candidate) }
        val coordinator = PluginUpdateCoordinator(manager = FakeManager(listOf(plugin)), store = store)

        assertEquals(mapOf(id to candidate), coordinator.availableUpdates(listOf(plugin)))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin.copy(version = "1.1.0"))))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin.copy(sourceUrl = "https://github.com/another/repo"))))

        // 更早版本留下的索引候选没有来源类型，加载已有数据库时不再显示。
        store.putPlugin(candidate.copy(sourceKind = null))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin)))
    }

    private fun installed(sourceUrl: String, sourceRef: String) = InstalledPlugin(
        manifest = PluginManifest(
            id = "com.example.origin",
            name = "Origin",
            version = "1.0.0",
            apiVersion = "1.0",
            entry = "main.js",
            permissions = emptySet(),
        ),
        version = "1.0.0",
        sourceUrl = sourceUrl,
        sourceRef = sourceRef,
    )

    private class FakeManager(private val plugins: List<InstalledPlugin>) : PluginManager {
        override fun installed(): List<InstalledPlugin> = plugins

        override suspend fun setEnabled(pluginId: String, enabled: Boolean) = Unit

        override suspend fun setGlobalSearch(pluginId: String, enabled: Boolean) = Unit

        override suspend fun reload(pluginId: String) = Unit
    }

    private class InMemoryUpdateStore : PluginUpdateStore {
        private val plugins = mutableMapOf<String, PluginUpdateState>()

        override fun plugin(pluginId: String): PluginUpdateState? = plugins[pluginId]

        override fun putPlugin(state: PluginUpdateState) {
            plugins[state.pluginId] = state
        }
    }
}
