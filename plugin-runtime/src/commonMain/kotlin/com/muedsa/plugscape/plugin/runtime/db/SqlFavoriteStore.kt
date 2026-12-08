package com.muedsa.plugscape.plugin.runtime.db

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.muedsa.plugscape.core.FavoriteMedia
import com.muedsa.plugscape.core.FavoriteStore
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataProtection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

class SqlFavoriteStore(
    private val database: PluginDatabase,
    private val imageProtection: PluginDataProtection? = null,
    private val requireInstalledSource: Boolean = false,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : FavoriteStore {
    private val queries = database.favoriteQueries

    override fun favorites(sourceId: String?): Flow<List<FavoriteMedia>> {
        val query = if (sourceId == null) queries.selectAll() else queries.selectForSource(sourceId)
        return query.asFlow()
            .mapToList(Dispatchers.IO)
            .map { records -> records.map { it.toFavoriteMedia(imageProtection) } }
            .flowOn(Dispatchers.IO)
    }

    override fun contains(sourceId: String, mediaId: String): Flow<Boolean> = queries.selectOne(sourceId, mediaId)
        .asFlow()
        .mapToOneOrNull(Dispatchers.IO)
        .map { it != null }

    override suspend fun toggle(media: FavoriteMedia) {
        withContext(Dispatchers.IO) {
            database.transaction {
                if (requireInstalledSource && database.pluginVersionQueries.countActive(media.sourceId).executeAsOne() == 0L) {
                    return@transaction
                }
                if (queries.selectOne(media.sourceId, media.mediaId).executeAsOneOrNull() == null) {
                    queries.insert(
                        source_id = media.sourceId,
                        media_id = media.mediaId,
                        source_name = media.sourceName,
                        title = media.title,
                        cover_url = media.coverUrl,
                        subtitle = media.subtitle,
                        added_at = nowMillis(),
                        cover_aspect = media.coverAspect,
                        cover_headers = imageProtection.encodeImageHeaders(media.sourceId, media.coverHeaders),
                    )
                } else {
                    queries.delete(media.sourceId, media.mediaId)
                }
            }
        }
    }

    override suspend fun remove(sourceId: String, mediaId: String) {
        withContext(Dispatchers.IO) { queries.delete(sourceId, mediaId) }
    }
}

private fun Favorite.toFavoriteMedia(protection: PluginDataProtection?) = FavoriteMedia(
    sourceId = source_id,
    sourceName = source_name,
    mediaId = media_id,
    title = title,
    coverUrl = cover_url,
    subtitle = subtitle,
    addedAt = added_at,
    coverAspect = cover_aspect,
    coverHeaders = protection.decodeImageHeaders(source_id, cover_headers),
)
