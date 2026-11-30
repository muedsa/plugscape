package com.muedsa.plugscape.plugin.runtime.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.muedsa.plugscape.core.FavoriteMedia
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
import kotlin.test.assertTrue

class SqlFavoriteStoreTest {

    @Test
    fun favoritesKeepSourceIdentityAndSurviveReopeningTheDatabase() = runTest {
        val file = createTempFile("plugscape-favorite-", ".db")
        val url = "jdbc:sqlite:${file.toAbsolutePath()}"
        val protection = AesGcmPluginDataProtection { SecretKeySpec(ByteArray(16), "AES") }
        val fakeCookie = "session=test-favorite-image"
        val movie = FavoriteMedia(
            sourceId = "com.example.a",
            sourceName = "示例源甲",
            mediaId = "movie",
            title = "示例作品",
            coverUrl = "https://example.com/poster.jpg",
            subtitle = "喜剧",
            coverAspect = 1.37,
            coverHeaders = mapOf("Cookie" to fakeCookie),
        )
        val sameIdFromOtherSource = movie.copy(
            sourceId = "com.example.b",
            sourceName = "示例源乙",
            coverAspect = 1.8,
            coverHeaders = emptyMap(),
        )
        try {
            JdbcSqliteDriver(url).use { driver ->
                PluginDatabase.Schema.create(driver).value
                val database = PluginDatabase(driver)
                var addedAt = 100L
                val store = SqlFavoriteStore(database, protection) { addedAt++ }
                assertFalse(store.contains(movie.sourceId, movie.mediaId).first())
                store.toggle(movie)
                store.toggle(sameIdFromOtherSource)
                val stored = database.favoriteQueries.selectOne(movie.sourceId, movie.mediaId).executeAsOne()
                val encrypted = assertNotNull(stored.cover_headers)
                assertFalse(fakeCookie in encrypted.decodeToString())
            }
            JdbcSqliteDriver(url).use { driver ->
                val store = SqlFavoriteStore(PluginDatabase(driver), protection)
                assertEquals(
                    listOf(sameIdFromOtherSource.copy(addedAt = 101L), movie.copy(addedAt = 100L)),
                    store.favorites().first(),
                )
                assertEquals(listOf(movie.copy(addedAt = 100L)), store.favorites(movie.sourceId).first())
                assertEquals(
                    listOf(sameIdFromOtherSource.copy(addedAt = 101L)),
                    store.favorites(sameIdFromOtherSource.sourceId).first(),
                )
                assertTrue(store.contains(movie.sourceId, movie.mediaId).first())
                store.toggle(movie)
                assertFalse(store.contains(movie.sourceId, movie.mediaId).first())
                assertEquals(emptyList(), store.favorites(movie.sourceId).first())
                assertTrue(store.contains(sameIdFromOtherSource.sourceId, sameIdFromOtherSource.mediaId).first())
                store.remove(sameIdFromOtherSource.sourceId, sameIdFromOtherSource.mediaId)
                assertEquals(emptyList(), store.favorites().first())
            }
        } finally {
            file.deleteIfExists()
        }
    }
}
