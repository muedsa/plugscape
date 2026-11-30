package com.muedsa.plugscape.plugin.runtime.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.plugin.runtime.storage.AesGcmPluginDataProtection
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SqlWatchStoreTest {

    @Test
    fun historyIncludesEveryEpisodeAndDeletingOneRefreshesTheRecentMedia() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            var time = 100L
            val store = SqlWatchStore(PluginDatabase(driver)) { time++ }
            val otherSource = media.copy(sourceId = "com.example.b")
            val second = first.copy(episodeId = "ep-2", positionMs = 28_000)
            val resumed = first.copy(positionMs = 43_000)
            store.saveProgress(media, first)
            store.saveProgress(media, second)
            store.saveProgress(otherSource, first)
            store.saveProgress(media, resumed)

            assertEquals(listOf(resumed, first, second), store.history().first().map { it.episode })
            assertEquals(listOf(resumed, second), store.history(media.sourceId).first().map { it.episode })
            assertEquals(listOf(first), store.history(otherSource.sourceId).first().map { it.episode })
            store.removeProgress(media.sourceId, media.mediaId, first.progressKey)
            assertEquals(listOf(first, second), store.history().first().map { it.episode })
            assertEquals(listOf(second), store.history(media.sourceId).first().map { it.episode })
            assertEquals(listOf(first), store.history(otherSource.sourceId).first().map { it.episode })
            assertEquals(listOf(otherSource.sourceId, media.sourceId), store.recent(3).first().map { it.sourceId })
            assertEquals(second, store.recent(3).first().last().episode)
            assertEquals(mapOf(second.progressKey to second), store.progress(media.sourceId, media.mediaId).first())
        }
    }

    @Test
    fun savesEachEpisodeAndShowsOnlyTheLatestEpisodePerSourceAndMedia() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            var time = 1_000L
            val store = SqlWatchStore(PluginDatabase(driver)) { time++ }
            val otherSource = media.copy(sourceId = "com.example.b")
            val second = first.copy(episodeId = "ep-2", episodeTitle = "第 2 集", positionMs = 28_000)
            store.saveProgress(media, first)
            store.saveProgress(media, second)
            store.saveProgress(otherSource, first.copy(positionMs = 6_000))

            assertEquals(
                mapOf(first.progressKey to first, second.progressKey to second),
                store.progress(media.sourceId, media.mediaId).first(),
            )
            assertEquals(
                6_000L,
                store.progress(otherSource.sourceId, otherSource.mediaId).first().getValue(first.progressKey).positionMs,
            )
            val recent = store.recent(3).first()
            assertEquals(listOf(otherSource.sourceId, media.sourceId), recent.map { it.sourceId })
            assertEquals(second, recent.last().episode)
            assertEquals(recent.take(1), store.recent(1).first())

            val completed = first.copy(positionMs = 60_000, completed = true)
            store.saveProgress(media, completed)
            val latest = assertNotNull(store.recent(3).first().first().episode)
            assertEquals(completed, latest)
            assertTrue(latest.isWatched)
            assertNull(latest.resumePositionMs)
        }
    }

    @Test
    fun canonicalEpisodesOverwriteOnlyWithinTheSameSourceAndMedia() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            var time = 100L
            val store = SqlWatchStore(PluginDatabase(driver)) { time++ }
            val shared = first.copy(canonicalEpisodeId = "s01e01")
            val otherLine = shared.copy(episodeId = "backup-11", lineId = "line-b", positionMs = 29_000)
            val otherMedia = media.copy(mediaId = "other-movie")
            val otherSource = media.copy(sourceId = "com.example.b")
            store.saveProgress(media, shared)
            store.saveProgress(otherMedia, shared)
            store.saveProgress(otherSource, shared)
            store.saveProgress(media, otherLine)

            assertEquals(mapOf(shared.progressKey to otherLine), store.progress(media.sourceId, media.mediaId).first())
            assertEquals(otherLine, store.recent(5).first().first().episode)
            assertEquals(listOf(otherLine, shared), store.history(media.sourceId).first().map { it.episode })
            assertEquals(shared, store.progress(otherMedia.sourceId, otherMedia.mediaId).first().values.single())
            assertEquals(shared, store.progress(otherSource.sourceId, otherSource.mediaId).first().values.single())

            store.removeProgress(media.sourceId, media.mediaId, shared.progressKey)
            assertEquals(emptyMap(), store.progress(media.sourceId, media.mediaId).first())
            assertEquals(listOf(shared, shared), store.history().first().map { it.episode })
        }
    }

    @Test
    fun identicalPlaybackIdsInDifferentLinesKeepIndependentRecords() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            var time = 100L
            val store = SqlWatchStore(PluginDatabase(driver)) { time++ }
            val otherLine = first.copy(lineId = "line-b", positionMs = 40_000)
            val defaultLine = first.copy(lineId = null, positionMs = 5_000)
            val shared = first.copy(lineId = "line-c", canonicalEpisodeId = first.episodeId)
            listOf(first, otherLine, defaultLine, shared).forEach { store.saveProgress(media, it) }

            assertEquals(4, store.progress(media.sourceId, media.mediaId).first().size)
            assertEquals(shared, store.recent(5).first().single().episode)
            store.removeProgress(media.sourceId, media.mediaId, otherLine.progressKey)
            assertEquals(listOf(shared, defaultLine, first), store.history(media.sourceId).first().map { it.episode })
        }
    }

    @Test
    fun restoresTheSameEpisodeLineAndPositionAfterReopeningTheDatabase() = runTest {
        val file = createTempFile("plugscape-watch-", ".db")
        val url = "jdbc:sqlite:${file.toAbsolutePath()}"
        val protection = AesGcmPluginDataProtection { SecretKeySpec(ByteArray(16), "AES") }
        val protectedMedia = media.copy(
            coverHeaders = mapOf("Referer" to "https://example.com/poster"),
            backdropHeaders = mapOf("Authorization" to "Bearer test-backdrop"),
        )
        try {
            JdbcSqliteDriver(url).use { driver ->
                PluginDatabase.Schema.create(driver).value
                SqlWatchStore(PluginDatabase(driver), protection) { 42L }.saveProgress(protectedMedia, first)
            }
            JdbcSqliteDriver(url).use { driver ->
                val recent = SqlWatchStore(PluginDatabase(driver), protection).recent(1).first().single()
                assertEquals(protectedMedia.copy(lastPlayedAt = 42L, episode = first), recent)
                assertEquals(17_000L, recent.episode?.resumePositionMs)
            }
        } finally {
            file.deleteIfExists()
        }
    }

    @Test
    fun keepsPlaybackPositionBeforeTheDurationIsKnown() = runTest {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            PluginDatabase.Schema.create(driver).value
            val store = SqlWatchStore(PluginDatabase(driver))
            val unknownDuration = first.copy(durationMs = null)
            store.saveProgress(media, unknownDuration)

            val saved = assertNotNull(store.recent(1).first().single().episode)
            assertEquals(unknownDuration, saved)
            assertEquals(first.positionMs, saved.resumePositionMs)
            assertNull(saved.ratio)
            assertFalse(saved.isWatched)

            val measured = unknownDuration.copy(durationMs = 34_000)
            store.saveProgress(media, measured)
            assertEquals(0.5f, store.recent(1).first().single().episode?.ratio)

            store.saveProgress(media, unknownDuration.copy(completed = true))
            val finished = assertNotNull(store.recent(1).first().single().episode)
            assertTrue(finished.isWatched)
            assertNull(finished.ratio)
            assertNull(finished.resumePositionMs)
        }
    }

    private val media = RecentMedia(
        sourceId = "com.example.a",
        sourceName = "示例源",
        mediaId = "movie",
        title = "示例作品",
        coverUrl = "https://example.com/cover.jpg",
        coverAspect = 0.731,
        backdropUrl = "https://example.com/backdrop.jpg",
    )
    private val first = EpisodeProgress(
        episodeId = "ep-1",
        positionMs = 17_000,
        durationMs = 60_000,
        lineId = "line-a",
        episodeTitle = "第 1 集",
    )
}
