package com.muedsa.plugscape.plugin.runtime.db

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.EpisodeProgressKey
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.core.WatchStore
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataProtection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** 最近观看和详情读取同一份分集记录，保存或删除进度后自动刷新。 */
class SqlWatchStore(
    private val database: PluginDatabase,
    private val imageProtection: PluginDataProtection? = null,
    private val requireInstalledSource: Boolean = false,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : WatchStore {
    override fun recent(limit: Long): Flow<List<RecentMedia>> = database.watchProgressQueries
        .selectRecent(limit.coerceAtLeast(0L))
        .asFlow()
        .mapToList(Dispatchers.IO)
        .map { records -> records.map { it.toRecentMedia(imageProtection) } }
        .flowOn(Dispatchers.IO)

    override fun history(sourceId: String?): Flow<List<RecentMedia>> {
        val queries = database.watchProgressQueries
        val query = if (sourceId == null) queries.selectHistory() else queries.selectHistoryForSource(sourceId)
        return query.asFlow()
            .mapToList(Dispatchers.IO)
            .map { records -> records.map { it.toRecentMedia(imageProtection) } }
            .flowOn(Dispatchers.IO)
    }

    override fun progress(sourceId: String, mediaId: String): Flow<Map<EpisodeProgressKey, EpisodeProgress>> =
        database.watchProgressQueries.selectForMedia(sourceId, mediaId)
            .asFlow()
            .mapToList(Dispatchers.IO)
            .map { records -> records.map(Watch_progress::toEpisodeProgress).associateBy(EpisodeProgress::progressKey) }

    override suspend fun saveProgress(media: RecentMedia, episode: EpisodeProgress) {
        withContext(Dispatchers.IO) {
            val queries = database.watchProgressQueries
            val canonicalEpisodeId = episode.canonicalEpisodeId?.takeIf(String::isNotBlank)
            queries.transaction {
                // 播放页退出时仍可能提交最后一次进度。与安装记录的删除共用数据库事务边界。
                if (requireInstalledSource && database.pluginVersionQueries.countActive(media.sourceId).executeAsOne() == 0L) {
                    return@transaction
                }
                queries.upsert(
                    source_id = media.sourceId,
                    media_id = media.mediaId,
                    progress_key = episode.progressKey.value,
                    episode_id = episode.episodeId,
                    line_id = episode.lineId,
                    canonical_episode_id = canonicalEpisodeId,
                    source_name = media.sourceName,
                    media_title = media.title,
                    cover_url = media.coverUrl,
                    subtitle = media.subtitle,
                    episode_title = episode.episodeTitle,
                    position_ms = episode.positionMs.coerceAtLeast(0),
                    // 0 表示播放器尚未读到总时长。
                    duration_ms = episode.durationMs?.coerceAtLeast(0L) ?: 0L,
                    completed = if (episode.completed) 1L else 0L,
                    last_played_at = nowMillis(),
                    cover_aspect = media.coverAspect,
                    backdrop_url = media.backdropUrl,
                    cover_headers = imageProtection.encodeImageHeaders(media.sourceId, media.coverHeaders),
                    backdrop_headers = imageProtection.encodeImageHeaders(media.sourceId, media.backdropHeaders),
                )
                if (canonicalEpisodeId != null) {
                    // 插件为播放入口补充共享标识后，用共享进度替换该入口原有的独立进度。
                    val oldKey = EpisodeProgressKey.of(episode.episodeId, episode.lineId)
                    queries.deleteEpisode(media.sourceId, media.mediaId, oldKey.value)
                }
            }
        }
    }

    override suspend fun removeProgress(sourceId: String, mediaId: String, key: EpisodeProgressKey) {
        withContext(Dispatchers.IO) {
            database.watchProgressQueries.deleteEpisode(sourceId, mediaId, key.value)
        }
    }
}

private fun Watch_progress.toRecentMedia(protection: PluginDataProtection?) = RecentMedia(
    sourceId = source_id,
    sourceName = source_name,
    mediaId = media_id,
    title = media_title,
    coverUrl = cover_url,
    subtitle = subtitle,
    lastPlayedAt = last_played_at,
    episode = toEpisodeProgress(),
    coverAspect = cover_aspect,
    backdropUrl = backdrop_url,
    coverHeaders = protection.decodeImageHeaders(source_id, cover_headers),
    backdropHeaders = protection.decodeImageHeaders(source_id, backdrop_headers),
)

private fun Watch_progress.toEpisodeProgress() = EpisodeProgress(
    episodeId = episode_id,
    positionMs = position_ms,
    durationMs = duration_ms.takeIf { it > 0L },
    lineId = line_id,
    episodeTitle = episode_title,
    completed = completed != 0L,
    canonicalEpisodeId = canonical_episode_id,
)
