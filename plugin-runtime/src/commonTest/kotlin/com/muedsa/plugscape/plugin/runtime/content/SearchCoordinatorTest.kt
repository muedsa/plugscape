package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.SourceHealth
import com.muedsa.plugscape.core.SourceSearchStatus
import com.muedsa.plugscape.plugin.api.CardLayout
import com.muedsa.plugscape.plugin.api.MediaDetail
import com.muedsa.plugscape.plugin.api.MediaSummary
import com.muedsa.plugscape.plugin.api.PluginCapabilities
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginManifest
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

class SearchCoordinatorTest {

    @Test
    fun aggregatesEnabledSources() = runTest {
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(plugin("a"), plugin("b"))),
            gateway = FakeGateway(),
        )

        val results = coordinator.search("query").toList()

        assertEquals(2, results.size)
        assertEquals(setOf("com.example.a", "com.example.b"), results.map { it.sourceId }.toSet())
        assertEquals(SourceSearchStatus.SUCCESS, results.first().status)
        assertEquals("a-query", results.first().items.first().title)
    }

    @Test
    fun passesSourcePageAndPreservesResultMetadata() = runTest {
        val calls = mutableListOf<Pair<String, Int>>()
        val result = SearchResult(
            items = listOf(MediaSummary("page-2", "第二页作品")),
            hasMore = true,
            title = "按发布时间排序",
            layout = CardLayout.WIDE,
        )
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(plugin("a"), plugin("b"))),
            gateway = object : FakeGateway() {
                override suspend fun search(plugin: InstalledPlugin, query: String, page: Int): SearchResult {
                    calls += plugin.manifest.id to page
                    return result
                }
            },
        )

        val aggregate = coordinator.search("q", page = 2, sourceId = "com.example.b").toList().single()
        val local = coordinator.searchSource("com.example.b", "q", page = 3).toList().single()

        assertEquals(listOf("com.example.b" to 2, "com.example.b" to 3), calls)
        assertEquals(aggregate, local)
        assertEquals(result.items, aggregate.items)
        assertEquals(result.hasMore, aggregate.hasMore)
        assertEquals(result.title, aggregate.title)
        assertEquals(result.layout, aggregate.layout)
    }

    @Test
    fun filtersDisabledAndNonGlobalSources() = runTest {
        val coordinator = SearchCoordinator(
            manager = FakeManager(
                listOf(
                    plugin("a"),
                    plugin("b").copy(enabled = false),
                    plugin("c").copy(globalSearch = false),
                    plugin("d").copy(manifest = manifest("d", globalSearch = false)),
                ),
            ),
            gateway = FakeGateway(),
        )

        val results = coordinator.search("q").toList()

        assertEquals(listOf("com.example.a"), results.map { it.sourceId })
        assertEquals(emptyList(), coordinator.search("q", sourceId = "com.example.c").toList())
    }

    @Test
    fun searchesOnlyTheSelectedPluginEvenWhenGlobalSearchIsOff() = runTest {
        val selected = plugin("local", globalSearch = false).copy(globalSearch = false)
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(plugin("other"), selected)),
            gateway = FakeGateway(),
        )

        val result = coordinator.searchSource(selected.manifest.id, "q").toList().single()

        assertEquals(selected.manifest.id, result.sourceId)
        assertEquals("local-q", result.items.single().title)
    }

    @Test
    fun skipsDisabledPluginsAndPluginsWithoutLocalSearch() = runTest {
        val disabled = plugin("disabled").copy(enabled = false)
        val disabledHealth = plugin("disabled-health").copy(health = SourceHealth.DISABLED)
        val globalOnly = InstalledPlugin(manifest("global-only", search = false))
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(disabled, disabledHealth, globalOnly)),
            gateway = FakeGateway(),
        )

        assertEquals(emptyList(), coordinator.searchSource(disabled.manifest.id, "q").toList())
        assertEquals(emptyList(), coordinator.searchSource(disabledHealth.manifest.id, "q").toList())
        assertEquals(emptyList(), coordinator.searchSource(globalOnly.manifest.id, "q").toList())
        assertEquals(
            globalOnly.manifest.id,
            coordinator.search("q", sourceId = globalOnly.manifest.id).toList().single().sourceId,
        )
    }

    @Test
    fun mapsFailedSourcesToStatus() = runTest {
        val gateway = object : FakeGateway() {
            override suspend fun search(plugin: InstalledPlugin, query: String, page: Int): SearchResult {
                return when (plugin.manifest.id) {
                    "com.example.auth" -> throw PluginError.AuthRequired()
                    "com.example.broken" -> error("boom")
                    else -> super.search(plugin, query, page)
                }
            }
        }
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(plugin("ok"), plugin("auth"), plugin("broken"))),
            gateway = gateway,
        )

        val results = coordinator.search("q").toList()
        val byId = results.associateBy { it.sourceId }

        assertEquals(SourceSearchStatus.SUCCESS, byId.getValue("com.example.ok").status)
        assertEquals(SourceSearchStatus.NEEDS_AUTH, byId.getValue("com.example.auth").status)
        assertEquals(SourceSearchStatus.ERROR, byId.getValue("com.example.broken").status)
        assertEquals("boom", byId.getValue("com.example.broken").error)
    }

    @Test
    fun timesOutSlowSource() = runTest {
        val gateway = object : FakeGateway() {
            override suspend fun search(plugin: InstalledPlugin, query: String, page: Int): SearchResult {
                delay(10_000)
                return SearchResult()
            }
        }
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(plugin("slow"))),
            gateway = gateway,
            timeout = 10.milliseconds,
        )

        val results = coordinator.search("q").toList()

        assertEquals(SourceSearchStatus.TIMEOUT, results.single().status)
    }

    @Test
    fun zeroExecutionTimeoutLetsSearchRunPastTheLargestFiniteLimit() = runTest {
        val gateway = object : FakeGateway() {
            override suspend fun search(plugin: InstalledPlugin, query: String, page: Int): SearchResult {
                delay(301_000)
                return SearchResult()
            }
        }
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(plugin("slow"))),
            gateway = gateway,
            timeout = PluginExecutionSettings(timeoutSeconds = 0).timeout,
        )

        assertEquals(SourceSearchStatus.SUCCESS, coordinator.search("q").toList().single().status)
    }

    @Test
    fun omitsCancelledSourcesAndKeepsOtherResults() = runTest {
        val gateway = object : FakeGateway() {
            override suspend fun search(plugin: InstalledPlugin, query: String, page: Int): SearchResult {
                when (plugin.manifest.id) {
                    "com.example.cancelled" -> throw CancellationException("search cancelled")
                    "com.example.timedout" -> withTimeout(10.milliseconds) { delay(1000) }
                }
                return super.search(plugin, query, page)
            }
        }
        val coordinator = SearchCoordinator(
            manager = FakeManager(listOf(plugin("ok"), plugin("cancelled"), plugin("timedout"))),
            gateway = gateway,
        )

        val result = coordinator.search("q").toList().single()

        assertEquals("com.example.ok", result.sourceId)
        assertEquals(SourceSearchStatus.SUCCESS, result.status)
    }

    private fun plugin(id: String, globalSearch: Boolean = true): InstalledPlugin =
        InstalledPlugin(manifest = manifest(id, globalSearch))

    private fun manifest(id: String, globalSearch: Boolean = true, search: Boolean = true): PluginManifest = PluginManifest(
        id = "com.example.$id",
        name = id,
        version = "1.0.0",
        apiVersion = "1.0",
        entry = "main.js",
        permissions = emptySet(),
        capabilities = PluginCapabilities(search = search, globalSearch = globalSearch),
    )

    private class FakeManager(
        private val plugins: List<InstalledPlugin>,
    ) : PluginManager {
        override fun installed(): List<InstalledPlugin> = plugins

        override suspend fun setEnabled(pluginId: String, enabled: Boolean) = Unit

        override suspend fun setGlobalSearch(pluginId: String, enabled: Boolean) = Unit

        override suspend fun reload(pluginId: String) = Unit
    }

    private open class FakeGateway : ContentGateway {
        override suspend fun home(plugin: InstalledPlugin) =
            com.muedsa.plugscape.plugin.api.HomeResult()

        override suspend fun catalogConfig(plugin: InstalledPlugin) =
            com.muedsa.plugscape.plugin.api.CatalogConfig()

        override suspend fun catalog(
            plugin: InstalledPlugin,
            selection: Map<String, List<String>>,
            cursor: String?,
        ) = com.muedsa.plugscape.plugin.api.CatalogPage()

        override suspend fun search(plugin: InstalledPlugin, query: String, page: Int): SearchResult {
            return SearchResult(
                items = listOf(
                    MediaSummary(
                        id = "${plugin.manifest.id}-1",
                        title = "${plugin.manifest.name}-$query",
                    ),
                ),
            )
        }

        override suspend fun detail(plugin: InstalledPlugin, mediaId: String): MediaDetail =
            error("not used")

        override suspend fun resolvePlay(
            plugin: InstalledPlugin,
            episode: com.muedsa.plugscape.plugin.api.Episode,
            lineId: String?,
        ): PlaybackDescriptor = error("not used")

        override suspend fun danmaku(
            plugin: InstalledPlugin,
            episode: com.muedsa.plugscape.plugin.api.Episode,
        ) = emptyList<com.muedsa.plugscape.plugin.api.DanmakuComment>()
    }
}
