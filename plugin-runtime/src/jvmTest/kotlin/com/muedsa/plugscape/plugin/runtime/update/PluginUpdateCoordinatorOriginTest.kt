package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.PluginRelease
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAsset
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleasePage
import com.muedsa.plugscape.core.ReleaseProviderInfo
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.runtime.install.NpmRegistryClient
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.toReleaseOrigin
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PluginUpdateCoordinatorOriginTest {

    @Test
    fun choosesHighestFormalReleaseWithZipAndIgnoresLegacyGitAndDirectZip() = runBlocking {
        val store = InMemoryUpdateStore()
        val plugin = releaseInstalled()
        val legacy = plugin.copy(manifest = plugin.manifest.copy(id = "com.example.legacy"), releaseOrigin = null)
        val zip = legacy.copy(
            manifest = legacy.manifest.copy(id = "com.example.zip"),
            sourceUrl = "https://github.com/owner/repo/archive/v1.0.0.zip",
            sourceRef = null,
        )
        val catalog = TestReleaseCatalog()
        val best = catalog.release("12", "v1.2.0")
        val matching = asset(best.ref, "2", "my-plugin-1.2.0.zip")
        val onlySource = catalog.release("14", "v1.4.0", hasZipAssets = false)
        val noAssets = catalog.release("13", "v1.3.0")
        catalog.pages = mapOf(
            null to ReleasePage(
                listOf(
                    catalog.release("11", "v1.1.0"),
                    catalog.release("21", "v2.1.0-beta.1"),
                    catalog.release("30", "v3.0.0", preRelease = true),
                    catalog.release("99", "nightly"),
                    onlySource,
                ),
                "2",
            ),
            "2" to ReleasePage(listOf(noAssets, best)),
        )
        catalog.attachments = mapOf(
            "12" to listOf(asset(best.ref, "1", "my-plugin-1.2.0-tv.zip"), matching),
        )
        val plugins = listOf(plugin, legacy, zip)
        val coordinator = PluginUpdateCoordinator(
            manager = FakeManager(plugins),
            store = store,
            clock = { 100L },
            releaseChecker = ReleaseUpdateChecker(catalog),
        )

        coordinator.check()

        val state = assertNotNull(store.plugin(plugin.manifest.id))
        assertEquals("1.2.0", state.latestVersion)
        assertEquals("RELEASE", state.sourceKind)
        assertEquals("v1.2.0", state.sourceRef)
        assertEquals(100L, state.lastCheckedAt)
        assertEquals(matching.ref, state.releaseUpdate?.asset)
        assertEquals(listOf(null, "2"), catalog.requestedPages)
        assertEquals(listOf("13", "12"), catalog.requestedAssets)
        assertNull(store.plugin(legacy.manifest.id))
        assertNull(store.plugin(zip.manifest.id))
        assertEquals(mapOf(plugin.manifest.id to state), coordinator.availableUpdates(plugins))
    }

    @Test
    fun asksForAnAttachmentWhenNameIsMissingOrAmbiguousAndClearsExpiredCandidates() = runBlocking {
        val plugin = releaseInstalled(name = "my-plugin.zip")
        val store = InMemoryUpdateStore()
        val catalog = TestReleaseCatalog()
        val next = catalog.release("11", "v1.1.0")
        catalog.pages = mapOf(null to ReleasePage(listOf(next)))
        val renamed = asset(next.ref, "2", "renamed.zip")
        catalog.attachments = mapOf("11" to listOf(renamed))
        val plugins = listOf(plugin)
        val coordinator = PluginUpdateCoordinator(
            manager = FakeManager(plugins),
            store = store,
            releaseChecker = ReleaseUpdateChecker(catalog),
        )

        coordinator.check()
        val candidate = assertNotNull(coordinator.availableUpdates(plugins)[plugin.manifest.id])
        assertEquals(next.ref, candidate.releaseToSelect)
        assertNull(candidate.releaseUpdate?.asset)

        val exactMatch = asset(next.ref, "3", "my-plugin.zip")
        catalog.attachments = mapOf("11" to listOf(renamed, exactMatch))
        coordinator.check()
        assertEquals(exactMatch.ref, coordinator.availableUpdates(plugins)[plugin.manifest.id]?.releaseUpdate?.asset)

        catalog.attachments = mapOf("11" to listOf(exactMatch, exactMatch.copy(ref = exactMatch.ref.copy(key = "4"))))
        coordinator.check()
        assertEquals(next.ref, coordinator.availableUpdates(plugins)[plugin.manifest.id]?.releaseToSelect)

        catalog.pages = mapOf(null to ReleasePage(listOf(catalog.release("10", "v1.0.0"))))
        coordinator.check()
        assertEquals(emptyMap(), coordinator.availableUpdates(plugins))
        assertNull(store.plugin(plugin.manifest.id)?.releaseUpdate)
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
        val plugin = releaseInstalled()
        val id = plugin.manifest.id
        val origin = assertNotNull(plugin.releaseOrigin)
        val next = ReleaseRef(repository, "11", "v1.1.0")
        val candidate = PluginUpdateState(
            pluginId = id,
            latestVersion = "1.1.0",
            sourceKind = "RELEASE",
            sourceUrl = plugin.sourceUrl,
            sourceRef = "v1.1.0",
            releaseUpdate = ReleaseUpdateCandidate(origin, next, asset(next, "2", "my-plugin-1.1.0.zip").ref),
        )
        val store = InMemoryUpdateStore().apply { putPlugin(candidate) }
        val coordinator = PluginUpdateCoordinator(manager = FakeManager(listOf(plugin)), store = store)

        assertEquals(mapOf(id to candidate), coordinator.availableUpdates(listOf(plugin)))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin.copy(version = "1.1.0"))))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin.copy(sourceUrl = "https://github.com/another/repo"))))
        val rebound = origin.copy(asset = origin.asset.copy(key = "99"))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin.copy(releaseOrigin = rebound))))

        // 旧源码归档及远程索引留下的候选都不能进入附件安装。
        store.putPlugin(candidate.copy(sourceKind = "GIT", releaseUpdate = null))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin)))
        store.putPlugin(candidate.copy(sourceKind = null))
        assertEquals(emptyMap(), coordinator.availableUpdates(listOf(plugin)))
    }

    private fun releaseInstalled(name: String = "my-plugin-1.0.0.zip"): InstalledPlugin {
        val release = ReleaseRef(repository, "10", "v1.0.0")
        return installed(repository.webUrl, release.tag)
            .copy(releaseOrigin = asset(release, "1", name).ref.toReleaseOrigin("1.0.0"))
    }

    private fun asset(release: ReleaseRef, key: String, name: String) =
        ReleaseAsset(ReleaseAssetRef(release, key, name))

    private class TestReleaseCatalog : PluginReleaseCatalog {
        override val providers = listOf(ReleaseProviderInfo("github", "GitHub"))
        var pages = emptyMap<String?, ReleasePage>()
        var attachments = emptyMap<String, List<ReleaseAsset>>()
        val requestedPages = mutableListOf<String?>()
        val requestedAssets = mutableListOf<String>()

        fun release(
            key: String,
            tag: String,
            preRelease: Boolean = false,
            hasZipAssets: Boolean? = null,
        ) = PluginRelease(ReleaseRef(repository, key, tag), preRelease = preRelease, hasZipAssets = hasZipAssets)

        override fun parseRepository(providerId: String, input: String) = repository

        override suspend fun listReleases(repository: ReleaseRepositoryRef, cursor: String?): ReleasePage {
            requestedPages += cursor
            return pages.getValue(cursor)
        }

        override suspend fun listAssets(release: ReleaseRef): List<ReleaseAsset> {
            requestedAssets += release.key
            return attachments[release.key].orEmpty()
        }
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
    private companion object {
        val repository = ReleaseRepositoryRef("github", "owner/repo", "https://github.com/owner/repo")
    }
}
