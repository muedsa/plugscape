package com.muedsa.plugscape.plugin.runtime.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.FavoriteMedia
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.plugin.runtime.install.PluginVersionRecord
import com.muedsa.plugscape.plugin.runtime.install.SqlPluginVersionStore
import com.muedsa.plugscape.plugin.runtime.install.VersionStatus
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateState
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseSchemaTest {

    @Test
    fun versionOneStoresFavoritesAndEpisodeProgress() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            val schema = PluginDatabase.Schema
            assertEquals(1L, schema.version)
            schema.create(driver).value
            val database = PluginDatabase(driver)
            val episode = EpisodeProgress("ep-1", positionMs = 25_000, durationMs = 60_000, lineId = "line-a")
            val watch = SqlWatchStore(database) { 100L }
            watch.saveProgress(media, episode)
            assertEquals(media.copy(lastPlayedAt = 100L, episode = episode), watch.history().first().single())

            val favorites = SqlFavoriteStore(database) { 101L }
            assertEquals(emptyList(), favorites.favorites().first())
            val favorite = FavoriteMedia(media.sourceId, media.sourceName, media.mediaId, media.title)
            favorites.toggle(favorite)
            assertEquals(favorite.copy(addedAt = 101L), favorites.favorites().first().single())
        }
    }

    @Test
    fun favoriteCanBeSavedWithoutCoverAspect() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            val store = SqlFavoriteStore(PluginDatabase(driver)) { 100L }
            val favorite = FavoriteMedia(
                media.sourceId, media.sourceName, media.mediaId, media.title,
                coverUrl = "https://example.com/cover.jpg",
            )
            store.toggle(favorite)
            assertEquals(favorite.copy(addedAt = 100L), store.favorites().first().single())
        }
    }

    @Test
    fun watchProgressCanBeSavedWithOrWithoutBackdrop() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            val store = SqlWatchStore(PluginDatabase(driver)) { 100L }
            val snapshot = media.copy(coverUrl = "https://example.com/cover.jpg", coverAspect = 0.72)
            val episode = EpisodeProgress("ep-1", positionMs = 25_000, lineId = "line-a")
            store.saveProgress(snapshot, episode)
            assertEquals(snapshot.copy(lastPlayedAt = 100L, episode = episode), store.recent(1).first().single())

            val withBackdrop = snapshot.copy(backdropUrl = "https://example.com/backdrop.jpg")
            store.saveProgress(withBackdrop, episode)
            assertEquals(withBackdrop.copy(lastPlayedAt = 100L, episode = episode), store.recent(1).first().single())
        }
    }

    @Test
    fun installedPluginsAndWatchProgressCanBeStoredTogether() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            val database = PluginDatabase(driver)
            val plugins = SqlPluginVersionStore(database)
            val installed = PluginVersionRecord(
                pluginId = media.sourceId,
                installId = "sample-install",
                version = "1.0.0",
                installPath = "/plugins/a",
                bundleSha256 = "a".repeat(64),
                status = VersionStatus.ACTIVE,
                installedAt = 100L,
            )
            plugins.upsert(installed)

            val watch = SqlWatchStore(database)
            assertEquals(emptyList(), watch.recent(3).first())
            val episode = EpisodeProgress("ep-1", positionMs = 15_000, durationMs = 60_000)
            watch.saveProgress(media, episode)
            assertEquals(episode, watch.progress(media.sourceId, media.mediaId).first().getValue(episode.progressKey))
            assertEquals(installed, plugins.all().single())
        }
    }

    @Test
    fun savingCanonicalProgressReplacesTheOriginalLineRecord() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            val named = EpisodeProgress("ep:1", positionMs = 12_000, durationMs = 60_000, lineId = "线路:🎬")
            val default = EpisodeProgress("ep:2", positionMs = 27_000)
            var time = 100L
            val store = SqlWatchStore(PluginDatabase(driver)) { time++ }
            store.saveProgress(media, named)
            store.saveProgress(media, default)
            assertEquals(listOf(default, named), store.history(media.sourceId).first().map { it.episode })

            val updated = named.copy(positionMs = 13_000)
            store.saveProgress(media, updated)
            assertEquals(listOf(updated, default), store.history(media.sourceId).first().map { it.episode })

            val shared = updated.copy(canonicalEpisodeId = "s01e01")
            store.saveProgress(media, shared)
            assertEquals(listOf(shared, default), store.history(media.sourceId).first().map { it.episode })
            store.removeProgress(media.sourceId, media.mediaId, default.progressKey)
            assertEquals(listOf(shared), store.history(media.sourceId).first().map { it.episode })
        }
    }

    @Test
    fun updateStateIncludesSourceAndIntegrity() {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            val store = SqlPluginUpdateStore(PluginDatabase(driver))
            val state = PluginUpdateState(
                pluginId = media.sourceId,
                latestVersion = "1.2.0",
                latestUrl = "https://example.com/a.tgz",
                latestIntegrity = "sha512-abc",
                sourceKind = "NPM",
                sourceUrl = "https://example.com/a.tgz",
                sourceRef = "1.2.0",
                lastCheckedAt = 100L,
            )
            store.putPlugin(state)
            assertEquals(state, store.plugin(state.pluginId))
        }
    }

    private val media = RecentMedia("com.example.a", "示例源", "movie", "示例作品")
}
