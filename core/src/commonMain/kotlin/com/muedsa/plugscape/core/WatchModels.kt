package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.Episode
import kotlinx.coroutines.flow.Flow
import kotlin.jvm.JvmInline

/** 在一个来源和作品内定位观看记录。跨线路标识、默认剧集和命名线路各有独立的键空间。 */
@JvmInline
value class EpisodeProgressKey private constructor(val value: String) {
    companion object {
        fun of(episodeId: String, lineId: String?, canonicalEpisodeId: String? = null): EpisodeProgressKey {
            val key = when {
                !canonicalEpisodeId.isNullOrBlank() -> "canonical:$canonicalEpisodeId"
                lineId == null -> "default:$episodeId"
                // 编码线路 ID，避免其中的冒号与进度键分隔符混淆。
                else -> "line:${lineId.encodeToByteArray().toHexString()}:$episodeId"
            }
            return EpisodeProgressKey(key)
        }
    }
}

fun Episode.progressKey(lineId: String?): EpisodeProgressKey = EpisodeProgressKey.of(id, lineId, canonicalEpisodeId)

/** 插件开始声明跨线路标识后，原线路上保存的旧进度可以作为续播起点。 */
fun Map<EpisodeProgressKey, EpisodeProgress>.progressFor(episode: Episode, lineId: String?): EpisodeProgress? =
    this[episode.progressKey(lineId)] ?: this[EpisodeProgressKey.of(episode.id, lineId)]

/** 单集播放进度。已播位置可单独保存，播放器未读到总时长时 [durationMs] 为空。 */
data class EpisodeProgress(
    val episodeId: String,
    val positionMs: Long,
    val durationMs: Long? = null,
    val lineId: String? = null,
    val episodeTitle: String? = null,
    val completed: Boolean = false,
    val canonicalEpisodeId: String? = null,
) {
    val progressKey: EpisodeProgressKey
        get() = EpisodeProgressKey.of(episodeId, lineId, canonicalEpisodeId)

    /** 只有已知总时长才计算比例。 */
    val ratio: Float?
        get() = durationMs?.takeIf { it > 0L }?.let { duration ->
            if (completed) 1f else (positionMs.toFloat() / duration).coerceIn(0f, 1f)
        }

    val isWatched: Boolean
        get() = completed || (ratio ?: 0f) >= 0.95f

    /** 看完的剧集下次从插件建议的位置重新播放。 */
    val resumePositionMs: Long?
        get() = positionMs.takeIf { it > 0 && !isWatched }
}

/** 观看作品和剧集的数据快照。封面用于列表，剧照可用于首页横幅。 */
data class RecentMedia(
    val sourceId: String,
    val sourceName: String,
    val mediaId: String,
    val title: String,
    val coverUrl: String? = null,
    val subtitle: String? = null,
    val lastPlayedAt: Long = 0,
    val episode: EpisodeProgress? = null,
    val coverAspect: Double? = null,
    val backdropUrl: String? = null,
    val coverHeaders: Map<String, String> = emptyMap(),
    val backdropHeaders: Map<String, String> = emptyMap(),
)

/** 宿主统一读写观看状态，供插件的最近观看、媒体详情和播放器使用。 */
interface WatchStore {
    fun recent(limit: Long): Flow<List<RecentMedia>>

    /** 每集保留最后一次观看记录。传入来源 ID 时只读取该插件的数据，仍按最近播放时间排序。 */
    fun history(sourceId: String? = null): Flow<List<RecentMedia>>

    fun progress(sourceId: String, mediaId: String): Flow<Map<EpisodeProgressKey, EpisodeProgress>>

    suspend fun saveProgress(media: RecentMedia, episode: EpisodeProgress)

    /** 移除指定剧集的观看记录和续播位置。 */
    suspend fun removeProgress(sourceId: String, mediaId: String, key: EpisodeProgressKey)
}
