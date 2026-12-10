package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.DandanplayBindingKey
import com.muedsa.plugscape.core.DandanplayGateway
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.FavoriteMedia
import com.muedsa.plugscape.core.FavoriteStore
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.core.WatchStore
import com.muedsa.plugscape.core.progressFor
import com.muedsa.plugscape.core.progressKey
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import com.muedsa.plugscape.plugin.api.MediaDetail
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageGateway
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.SourceGateway
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.navigation.AutoOpenPluginAuthentication
import com.muedsa.plugscape.ui.navigation.DesktopBackPage
import com.muedsa.plugscape.ui.navigation.PluginAuthenticationRequest
import com.muedsa.plugscape.ui.platform.PlatformBackHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 媒体路由键。媒体 ID 由插件分配，需要和来源 ID 一起定位详情。 */
internal data class MediaTarget(
    val sourceId: String,
    val sourceName: String,
    val mediaId: String,
    val resumeEpisode: EpisodeProgress? = null,
)

/**
 * 管理媒体详情、剧集地址解析与播放器之间的状态切换。
 * 从最近观看续播时，先查找上次的剧集和线路，再重新解析地址并应用已保存的播放位置。
 */
@Composable
internal fun MediaRoute(
    target: MediaTarget,
    gateway: SourceGateway,
    pageGateway: PluginPageGateway?,
    dandanplayGateway: DandanplayGateway?,
    danmakuSettings: DanmakuSettings,
    skipSegmentsEnabled: Boolean,
    httpDebugLogging: Boolean,
    isTv: Boolean,
    active: Boolean,
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)?,
    watchStore: WatchStore?,
    favoriteStore: FavoriteStore?,
    onOpenRelated: (String) -> Unit,
    onPageResult: (PageResult) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val isActive by rememberUpdatedState(active)
    val handlePageResult by rememberUpdatedState(onPageResult)
    var detail by remember { mutableStateOf<MediaDetail?>(null) }
    var detailError by remember { mutableStateOf<String?>(null) }
    var detailAuth by remember { mutableStateOf<PluginAuthenticationRequest?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var playback by remember { mutableStateOf<MediaPlayback?>(null) }
    var lastEpisodeId by remember { mutableStateOf(target.resumeEpisode?.episodeId) }
    var lastLineId by remember { mutableStateOf(target.resumeEpisode?.lineId) }
    // 播放时详情页会离开组合，线路内的选集位置随媒体路由保留。
    val episodeFocusHistory = remember(target) { mutableMapOf<String?, Episode>() }
    var pendingResume by remember { mutableStateOf(target.resumeEpisode?.resumePositionMs != null) }
    var resolving by remember { mutableStateOf(false) }
    var playError by remember { mutableStateOf<String?>(null) }
    var playAuth by remember { mutableStateOf<PluginAuthenticationRequest?>(null) }
    var actionAuth by remember { mutableStateOf<PluginAuthenticationRequest?>(null) }
    var submittingAction by remember { mutableStateOf(false) }
    var favoriteError by remember { mutableStateOf<String?>(null) }
    val progressUpdates = remember(watchStore, target.sourceId, target.mediaId) {
        watchStore?.progress(target.sourceId, target.mediaId)?.catch { failure ->
            if (failure is CancellationException) throw failure
            logFailure("Library", failure) { "读取插件 ${target.sourceId} 的播放进度失败" }
            emit(emptyMap())
        }
            ?: flowOf(emptyMap())
    }
    val progress by progressUpdates.collectAsState(emptyMap())
    val favoriteUpdates = remember(favoriteStore, target.sourceId, target.mediaId) {
        favoriteStore?.contains(target.sourceId, target.mediaId)
            ?.map { Result.success(it) }
            ?.catch { error ->
                if (error is CancellationException) throw error
                logFailure("Library", error) { "读取插件 ${target.sourceId} 的收藏状态失败" }
                emit(Result.failure(error))
            } ?: flowOf(null)
    }
    val favorite by favoriteUpdates.collectAsState(null)

    LaunchedEffect(target, retry) {
        detailError = null
        detailAuth = null
        try {
            detail = gateway.getDetail(target.sourceId, target.mediaId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (auth: PluginError.AuthRequired) {
            detailError = auth.message
            detailAuth = auth.page?.let { PluginAuthenticationRequest(it) { retry++ } }
        } catch (error: Exception) {
            detailError = error.message ?: "详情加载失败"
        }
    }

    PlatformBackHandler(enabled = active && playback == null, onBack = onBack)

    val loaded = detail
    val playing = playback
    val cover = loaded?.cover ?: loaded?.backdrop

    fun canHandleDetailAction(): Boolean = isActive && playback == null && !resolving

    suspend fun submitDetailAction(actionId: String, lineId: String?) {
        val pages = pageGateway ?: return
        if (submittingAction || !canHandleDetailAction()) return
        val reference = PluginPageRef(target.sourceId, "detail")
        val event = PageEvent(
            actionId = actionId,
            state = buildMap {
                put("mediaId", target.mediaId)
                if (lineId != null) put("lineId", lineId)
            },
        )
        submittingAction = true
        actionAuth = null
        try {
            val result = runCatchingCancellable { pages.onPageEvent(reference, event) }
            currentCoroutineContext().ensureActive()
            // 用户可能在插件执行期间离开详情或开始播放，迟到的结果不再触发界面操作。
            if (!canHandleDetailAction()) return
            result.onSuccess(handlePageResult).onFailure { failure ->
                actionAuth = (failure as? PluginError.AuthRequired)?.page?.let { page ->
                    PluginAuthenticationRequest(page) {
                        scope.launch {
                            // 等验证页出栈，再用点击时的作品与线路提交同一动作。
                            snapshotFlow { isActive }.first { it }
                            submitDetailAction(actionId, lineId)
                        }
                    }
                }
                if (actionAuth == null) handlePageResult(PageResult.Toast(failure.message ?: "操作失败"))
            }
        } finally {
            submittingAction = false
        }
    }

    fun play(episode: Episode, lineId: String?, resume: EpisodeProgress? = null) {
        val media = loaded ?: return
        if (resolving) return
        resolving = true
        playError = null
        playAuth = null
        actionAuth = null
        scope.launch {
            try {
                val descriptor = gateway.resolvePlay(target.sourceId, episode, lineId)
                val saved = if (!media.disableProgress && !descriptor.live) {
                    progressUpdates.first().progressFor(episode, lineId) ?: resume
                } else {
                    null
                }
                // 续播传递绝对位置，由播放器按实际时间线定位。插件的参考时长可能与当前流不同。
                val startPosition = saved?.resumePositionMs ?: descriptor.startPositionMs
                val danmaku = episode.danmaku ?: media.danmaku
                val danmakuEpisode = if (danmaku == episode.danmaku) episode else episode.copy(danmaku = danmaku)
                // 自定义静态弹幕沿用插件起播前的回调。弹弹play请求随播放页启动。
                val comments = if (danmakuSettings.visible && danmaku?.requestsStatic == true) {
                    runCatchingCancellable { gateway.getDanmaku(target.sourceId, danmakuEpisode) }.getOrDefault(emptyList())
                } else emptyList()
                val stream = if (danmakuSettings.visible && danmaku?.requestsStream == true) {
                    gateway.getDanmakuStream(target.sourceId, danmakuEpisode)
                } else null
                ensureActive()
                lastEpisodeId = episode.id
                lastLineId = lineId
                if (isTv) episodeFocusHistory[lineId] = episode
                playback = MediaPlayback(danmakuEpisode, lineId, descriptor.copy(startPositionMs = startPosition), comments, stream)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (auth: PluginError.AuthRequired) {
                playError = auth.message
                // 认证完成后保留原线路和续播进度，重新解析这一集的播放地址。
                playAuth = auth.page?.let { PluginAuthenticationRequest(it) { play(episode, lineId, resume) } }
            } catch (error: Exception) {
                playError = error.message?.let { "播放地址解析失败：$it" } ?: "播放地址解析失败"
            } finally {
                resolving = false
            }
        }
    }

    AutoOpenPluginAuthentication(detailAuth ?: actionAuth ?: playAuth, active, onAuthenticate)

    LaunchedEffect(loaded, active) {
        val media = loaded ?: return@LaunchedEffect
        val resume = target.resumeEpisode ?: return@LaunchedEffect
        if (!active || !pendingResume) return@LaunchedEffect
        pendingResume = false
        if (media.disableProgress) return@LaunchedEffect
        val match = media.findEpisode(resume)
        if (match == null) {
            playError = "上次观看的剧集暂不可用，请重新选择"
        } else {
            play(match.first, match.second, resume)
        }
    }

    when {
        playing != null && loaded != null -> {
            val danmaku = playing.episode.danmaku?.takeIf { it.usesDandanplay }
            val dandanplay = dandanplayGateway?.takeIf { danmaku != null }
            val binding = DandanplayBindingKey(target.sourceId, target.mediaId, playing.episode.progressKey(playing.lineId))
            var comments by remember(playing) { mutableStateOf(playing.danmaku) }
            var manualMatchApplied by remember(playing) { mutableStateOf(false) }
            LaunchedEffect(playing, gateway, dandanplay, active, danmakuSettings.visible, manualMatchApplied) {
                if (!active || !danmakuSettings.visible || danmaku == null || manualMatchApplied) {
                    return@LaunchedEffect
                }
                val loadedComments = runCatchingCancellable {
                    // 只有播放页知道作品与线路，能将保存的绑定限定到当前剧集。
                    dandanplay?.commentsFor(danmaku, binding) ?: gateway.getDanmaku(target.sourceId, playing.episode)
                }
                    .onFailure { error ->
                        logFailure("Dandanplay", error) { "加载插件 ${target.sourceId} 的弹弹play弹幕失败" }
                    }
                    .getOrDefault(emptyList())
                // 用户可能在自动查询尚未结束时已经确认新匹配，保留手动结果。
                if (!manualMatchApplied) comments = loadedComments
            }
            PlayerScreen(
                title = "${loaded.title} · ${playing.episode.title}",
                descriptor = playing.descriptor,
                onBack = { playback = null },
                danmaku = comments,
                danmakuStream = playing.danmakuStream,
                danmakuSettings = danmakuSettings,
                danmakuMatchDialog = if (dandanplay == null) null else { dismiss ->
                    DandanplayMatchDialog(
                        gateway = dandanplay,
                        initialTitle = danmaku?.match?.title?.takeIf { it.isNotBlank() } ?: loaded.title,
                        initialDb = danmaku?.match?.db,
                        aliases = danmaku?.match?.aliases.orEmpty(),
                        isTv = isTv,
                        onDismiss = dismiss,
                        onSelect = { episode ->
                            // 下载成功后提交绑定。下载或写入失败时允许在弹窗中重试。
                            val matchedComments = dandanplay.comments(episode.id)
                            dandanplay.saveBinding(binding, episode.id)
                            manualMatchApplied = true
                            comments = matchedComments
                        },
                    )
                },
                skipSegmentsEnabled = skipSegmentsEnabled,
                httpDebugLogging = httpDebugLogging,
                isTv = isTv,
                active = active,
                onProgress = watchStore?.takeUnless { loaded.disableProgress || playing.descriptor.live }?.let { store ->
                    val recent = RecentMedia(
                        sourceId = target.sourceId,
                        sourceName = target.sourceName,
                        mediaId = target.mediaId,
                        title = loaded.title,
                        coverUrl = cover?.url,
                        subtitle = loaded.tags.take(2).joinToString(" · ").ifBlank { null },
                        coverAspect = cover?.aspect,
                        backdropUrl = loaded.backdrop?.url,
                        coverHeaders = cover?.headers.orEmpty(),
                        backdropHeaders = loaded.backdrop?.headers.orEmpty(),
                    )
                    val save: suspend (PlayerState) -> Unit = { snapshot ->
                        store.saveProgress(
                            recent,
                            EpisodeProgress(
                                episodeId = playing.episode.id,
                                positionMs = snapshot.positionMs,
                                durationMs = snapshot.durationMs,
                                lineId = playing.lineId,
                                episodeTitle = playing.episode.title,
                                completed = snapshot.ended,
                                canonicalEpisodeId = playing.episode.canonicalEpisodeId,
                            ),
                        )
                    }
                    save
                },
            )
        }

        else -> DesktopBackPage(onBack = onBack) {
            if (loaded != null) {
                MediaDetailScreen(
                    detail = loaded,
                    progress = if (loaded.disableProgress) emptyMap() else progress,
                    isFavorite = favorite?.getOrNull() == true,
                    favoriteMessage = favoriteError ?: "读取收藏状态失败".takeIf { favorite?.isFailure == true },
                    onToggleFavorite = if (favoriteStore != null && favorite?.isSuccess == true) {
                        {
                            favoriteError = null
                            scope.launch {
                                runCatchingCancellable {
                                    favoriteStore.toggle(
                                        FavoriteMedia(
                                            sourceId = target.sourceId,
                                            sourceName = target.sourceName,
                                            mediaId = target.mediaId,
                                            title = loaded.title,
                                            coverUrl = cover?.url,
                                            subtitle = loaded.status,
                                            coverAspect = cover?.aspect,
                                            coverHeaders = cover?.headers.orEmpty(),
                                        ),
                                    )
                                }.onFailure { failure ->
                                    logFailure("Library", failure) { "更新插件 ${target.sourceId} 的收藏状态失败" }
                                    favoriteError = "更新收藏失败，请重试"
                                }
                            }
                        }
                    } else null,
                    isTv = isTv,
                    initialEpisodeId = lastEpisodeId,
                    initialLineId = lastLineId,
                    episodeFocusHistory = episodeFocusHistory,
                    playbackMessage = if (resolving) "正在解析播放地址…" else playError,
                    hasPlaybackError = playError != null,
                    onPlay = { episode, lineId -> play(episode, lineId) },
                    onOpenMedia = onOpenRelated,
                    onDetailAction = if (pageGateway == null) null else { actionId, lineId ->
                        scope.launch { submitDetailAction(actionId, lineId) }
                    },
                    onPlaybackLogin = (actionAuth ?: playAuth)?.let { request ->
                        onAuthenticate?.let { login -> { request.open(login) } }
                    },
                )
            } else {
                DetailLoadingScreen(
                    isTv = isTv,
                    error = detailError,
                    onRetry = { retry++ },
                    onLogin = detailAuth?.let { auth -> onAuthenticate?.let { login -> { auth.open(login) } } },
                )
            }
        }
    }
}

private data class MediaPlayback(
    val episode: Episode,
    val lineId: String?,
    val descriptor: PlaybackDescriptor,
    val danmaku: List<DanmakuComment>,
    val danmakuStream: Flow<List<LiveDanmakuComment>>?,
)

/** 优先恢复原播放入口。跨线路续播只匹配插件明确声明的同一集。 */
internal fun MediaDetail.findEpisode(progress: EpisodeProgress): Pair<Episode, String?>? {
    val lineId = progress.lineId
    val canonicalId = progress.canonicalEpisodeId?.takeIf(String::isNotBlank)
    val originalEpisodes = if (lineId == null) episodes else playSources.firstOrNull { it.id == lineId }?.episodes.orEmpty()
    originalEpisodes.firstOrNull {
        it.id == progress.episodeId && (canonicalId == null || it.canonicalEpisodeId == canonicalId)
    }?.let { return it to lineId }

    if (canonicalId == null) return null
    originalEpisodes.firstOrNull { it.canonicalEpisodeId == canonicalId }?.let { return it to lineId }
    return playSources.firstNotNullOfOrNull { line ->
        line.episodes.firstOrNull { it.canonicalEpisodeId == canonicalId }?.let { it to line.id }
    } ?: episodes.firstOrNull { it.canonicalEpisodeId == canonicalId }?.let { it to null }
}

@Composable
private fun DetailLoadingScreen(
    isTv: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onLogin: (() -> Unit)?,
) {
    val actionRequester = remember { FocusRequester() }
    var focusAction by remember(isTv, error) { mutableStateOf(isTv && error != null) }
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            if (error == null) {
                CircularProgressIndicator()
                Text("正在加载详情…")
            } else {
                Text(error)
                Button(
                    onClick = onLogin ?: onRetry,
                    modifier = if (focusAction) {
                        Modifier.requestFocusOnPlacement(actionRequester) { focusAction = false }
                    } else {
                        Modifier
                    },
                ) { Text(if (onLogin != null) "登录此来源" else "重试") }
            }
        }
    }
}
