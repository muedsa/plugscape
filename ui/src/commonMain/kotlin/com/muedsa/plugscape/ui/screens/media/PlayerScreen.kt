package com.muedsa.plugscape.ui.screens.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.player.PlaybackMediaInfo
import com.muedsa.plugscape.player.PlaybackRecovery
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.player.VideoSurface
import com.muedsa.plugscape.player.rememberPlayerController
import com.muedsa.plugscape.plugin.api.PlaybackAlternative
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.SkipSegment
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.isDesktopPlatform
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.navigation.DesktopBackButton
import com.muedsa.plugscape.ui.platform.ImmersivePlayerMode
import com.muedsa.plugscape.ui.platform.PlatformBackHandler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 播放页负责控件、拖动进度和弹幕叠层。宿主注入的匹配弹窗与当前媒体载入独立。 */
@Composable
internal fun PlayerScreen(
    title: String,
    descriptor: PlaybackDescriptor,
    onBack: () -> Unit,
    danmaku: PlaybackDanmaku,
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)?,
    isTv: Boolean = false,
    active: Boolean = true,
    onProgress: (suspend (PlayerState) -> Unit)? = null,
    danmakuSettings: DanmakuSettings = DanmakuSettings(),
    httpDebugLogging: Boolean = false,
    skipSegmentsEnabled: Boolean = true,
    danmakuMatchDialog: (@Composable (onDismiss: () -> Unit) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val controlsBackground = colors.surface.copy(alpha = 0.94f)
    val controller = rememberPlayerController(httpDebugLogging)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val playerState by controller.state.collectAsState()
    // 只在进入播放页时决定一次。手动重试弹幕、切换地址、重连都不能重新拦住视频。
    var waitingForDanmaku by remember(controller, descriptor) { mutableStateOf(danmaku.staticLoading) }
    val state = playerState.withDanmakuWait(waitingForDanmaku)
    val duration = state.durationMs
    val scope = rememberCoroutineScope()
    val saveProgress by rememberUpdatedState(onProgress)
    val progressLock = remember(controller) { Mutex() }
    val playFocusRequester = remember { FocusRequester() }
    val videoFocusRequester = remember { FocusRequester() }
    val speedFocusRequester = remember { FocusRequester() }
    val addressFocusRequester = remember { FocusRequester() }
    val infoFocusRequester = remember { FocusRequester() }
    val danmakuMatchRequester = remember { FocusRequester() }
    val danmakuRequester = remember { FocusRequester() }
    val alternatives = remember(descriptor.alternatives) { descriptor.alternatives.filter { it.url.isNotBlank() } }
    var playbackRequest by remember(controller, descriptor) {
        mutableStateOf(PlaybackLoadRequest(startPositionMs = descriptor.startPositionMs))
    }
    var appliedAttempt by remember(controller, descriptor) { mutableIntStateOf(-1) }
    val request = playbackRequest
    fun isLivePlayback(playback: PlayerState): Boolean = descriptor.live || playbackRequest.knownLive || playback.live
    val live = isLivePlayback(state)
    val alternative = alternatives.getOrNull(request.addressIndex - 1)
    val applyingLoad = appliedAttempt != request.attempt
    val skipTracker = remember(controller, descriptor, request.attempt, skipSegmentsEnabled) { AutomaticSkipTracker() }
    var skipNotice by remember(skipTracker) { mutableStateOf<SkipSegment?>(null) }
    var headerHeight by remember { mutableIntStateOf(0) }
    val canSeek = !applyingLoad && !live && state.seekableDurationMs() != null
    val reconnect = remember(controller, descriptor) { PlaybackReconnect() }
    var showAddressDialog by remember(descriptor) { mutableStateOf(false) }
    var focusAddress by remember { mutableStateOf(false) }
    var showDanmakuMatch by remember(descriptor) { mutableStateOf(false) }
    var focusDanmakuMatch by remember { mutableStateOf(false) }
    var showDanmakuFailure by remember(descriptor) { mutableStateOf(false) }
    var focusDanmaku by remember { mutableStateOf(false) }
    var resumeAfterLogin by remember(controller, descriptor) { mutableStateOf(false) }
    val dialogOpen = showAddressDialog || showDanmakuFailure || (showDanmakuMatch && danmakuMatchDialog != null)
    var showVideoInfo by remember(controller, descriptor) { mutableStateOf(false) }
    var resumeAfterVideoInfo by remember(controller, descriptor) { mutableStateOf(false) }
    var focusVideoInfo by remember { mutableStateOf(false) }
    var savedCheckpoint by remember(controller) { mutableStateOf<PlaybackCheckpoint?>(null) }
    var progressSaveFailed by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var focusPlay by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragPosition by remember { mutableStateOf(0f) }
    var controlsVisible by remember(isTv) { mutableStateOf(!isTv) }
    val tvShortcuts = remember(controller) { TvPlaybackShortcuts() }
    val tvSeekPreview = tvShortcuts.preview
    var tvProgressVisible by remember { mutableStateOf(false) }
    var tvKeyActivity by remember { mutableIntStateOf(0) }
    var tvBackPressedAt by remember { mutableStateOf<TimeMark?>(null) }
    var danmakuEnabled by remember { mutableStateOf(true) }
    val currentDanmaku by rememberUpdatedState(danmaku)
    val pageActive by rememberUpdatedState(active)
    var danmakuDiscontinuity by remember(controller) { mutableIntStateOf(0) }
    var speed by remember { mutableStateOf(1f) }
    val foreground = isDesktopPlatform || lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    // 缓冲期间保留播放意图，用户暂停或退到后台后让系统恢复休眠计时。
    val keepScreenOn = foreground && !leaving && state.error == null &&
        (state.playing || (state.buffering && state.playWhenReady))
    ImmersivePlayerMode(enabled = active, isTv = isTv, keepScreenOn = keepScreenOn)

    val autoSkipReady = skipSegmentsEnabled && descriptor.skipSegments.isNotEmpty() && active && foreground &&
        !applyingLoad && !leaving && !dragging && tvSeekPreview == null && !showVideoInfo &&
        state.playing && !state.buffering && state.seekable
    val skipSegment = if (autoSkipReady) state.skipSegmentAt(descriptor.skipSegments) else null
    val completed = !applyingLoad && state.completedVod()
    // 计时结束和真正加载之间还有一次重组。两处都读取当前页面和生命周期，避免使用断流那一帧的状态。
    fun reconnectAllowed(
        inForeground: Boolean = isDesktopPlatform || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
    ) = request.canReconnectOnPage(
        current = playbackRequest,
        active = pageActive && !leaving,
        foreground = inForeground,
        blocked = showAddressDialog || showVideoInfo,
    )
    val reconnectAttempts = reconnect.attempts
    val shouldReconnect = !applyingLoad && reconnectAllowed(foreground) && reconnect.canRetry(state)
    val reconnectNumber = when {
        shouldReconnect -> reconnectAttempts + 1
        reconnectAttempts > 0 && (applyingLoad || (state.buffering && !state.started && state.error == null)) ->
            reconnectAttempts
        else -> null
    }
    val playbackError = state.error?.takeUnless { showVideoInfo || reconnectNumber != null }
    fun isWatchingTv() = isTv && active && foreground && !leaving && !controlsVisible && !dialogOpen &&
        !showVideoInfo && playbackError == null
    val tvWatching = isWatchingTv()

    suspend fun checkpointProgress() {
        val save = saveProgress ?: return
        progressLock.withLock {
            val latest = controller.state.value
            if (!latest.started || latest.live || (latest.positionMs <= 0 && !latest.ended)) return@withLock
            val checkpoint = PlaybackCheckpoint(latest.positionMs, latest.durationMs, latest.ended)
            if (savedCheckpoint == checkpoint) return@withLock
            val result = runCatchingCancellable { save(latest) }.onFailure { failure ->
                // 进度会周期性重试，连续写入失败期间只报告一次。
                if (!progressSaveFailed) logFailure("Library", failure) { "保存播放进度失败" }
            }
            progressSaveFailed = result.isFailure
            if (result.isSuccess) savedCheckpoint = checkpoint
        }
    }

    fun leave() {
        if (leaving) return
        leaving = true
        scope.launch {
            checkpointProgress()
            onBack()
        }
    }

    fun showControls() {
        if (isTv && !controlsVisible) {
            focusPlay = true
            tvShortcuts.cancel()
            tvProgressVisible = false
        }
        controlsVisible = true
        tvBackPressedAt = null
    }

    fun hideControls() {
        controlsVisible = false
        if (isTv) {
            focusPlay = false
            focusAddress = false
            focusVideoInfo = false
            focusDanmakuMatch = false
            focusDanmaku = false
            dragging = false
            tvShortcuts.cancel()
            tvProgressVisible = false
        }
    }

    fun seekableDurationMs(): Long? {
        val latest = controller.state.value
        if (leaving || appliedAttempt != playbackRequest.attempt || isLivePlayback(latest)) return null
        return latest.seekableDurationMs()
    }

    fun seekToPosition(positionMs: Long) {
        // 释放按键或滑块时按当前时间线校验，期间可能已切换地址或更新直播窗口。
        val durationMs = seekableDurationMs() ?: return
        controller.seekTo(positionMs.coerceIn(0L, durationMs))
        danmakuDiscontinuity++
    }

    fun performPlaybackAction() {
        val latest = controller.state.value.withDanmakuWait(waitingForDanmaku)
        if (leaving || appliedAttempt != playbackRequest.attempt || latest.error != null) return
        // 手动暂停或同步直播后，即使旧请求刚好返回也不再自动起播。
        waitingForDanmaku = false
        if (isLivePlayback(latest)) {
            // 与断流重连共用载入流程，重新建立当前地址的直播窗口，无时移能力的流也能同步。
            reconnect.reset()
            playbackRequest = playbackRequest.atLiveEdge()
            return
        }
        if (latest.shouldPauseOnToggle(isTv)) controller.pause() else controller.play()
    }

    fun openAddressDialog() {
        if (leaving || showVideoInfo || appliedAttempt != playbackRequest.attempt) return
        // TV 也能从错误提示切换播放地址，关闭弹窗后由错误提示恢复焦点。
        if (!isTv || controlsVisible) showControls()
        showAddressDialog = true
    }

    fun dismissAddressDialog() {
        showAddressDialog = false
        focusAddress = isTv && controlsVisible
    }

    fun openVideoInfo() {
        if (leaving || dialogOpen || showVideoInfo || appliedAttempt != playbackRequest.attempt) return
        resumeAfterVideoInfo = controller.state.value.shouldResumeAfterVideoInfo()
        showVideoInfo = true
        showControls()
        if (resumeAfterVideoInfo) controller.pause()
    }

    fun dismissVideoInfo() {
        val resume = resumeAfterVideoInfo
        resumeAfterVideoInfo = false
        showVideoInfo = false
        showControls()
        focusVideoInfo = isTv || isDesktopPlatform
        val playback = controller.state.value
        val foreground = isDesktopPlatform || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (resume && active && foreground && !leaving && !playback.ended && playback.error == null) {
            controller.play()
        }
    }

    fun loadAddress(index: Int) {
        if (leaving || appliedAttempt != playbackRequest.attempt) return
        val previous = controller.state.value.withDanmakuWait(waitingForDanmaku)
        waitingForDanmaku = false
        reconnect.reset()
        playbackRequest = playbackRequest.next(index, previous, controller.currentPositionMs)
        dragging = false
        tvShortcuts.cancel()
        if (!isTv || controlsVisible) showControls()
        tvBackPressedAt = null
    }

    fun dismissDanmakuFailure() {
        showDanmakuFailure = false
        showControls()
        focusDanmaku = isTv || isDesktopPlatform
    }

    fun requestBack() {
        if (leaving) return
        if (showVideoInfo) {
            dismissVideoInfo()
            return
        }
        if (!isTv) {
            leave()
            return
        }
        val previous = tvBackPressedAt
        if (!controlsVisible && !tvProgressVisible && previous != null && previous.elapsedNow() < TvBackWindow) {
            tvBackPressedAt = null
            leave()
        } else {
            // 控件可见时先收起，并把这次返回记为双击的第一下。
            hideControls()
            tvBackPressedAt = TimeSource.Monotonic.markNow()
        }
    }

    val exitRequest = tvBackPressedAt
    LaunchedEffect(exitRequest) {
        if (exitRequest != null) {
            delay(TvBackWindow)
            if (tvBackPressedAt == exitRequest) tvBackPressedAt = null
        }
    }

    PlatformBackHandler(enabled = active && !dialogOpen, onBack = ::requestBack)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        // Android 手机和 TV 进入后台时同时取消缓冲中的自动播放，再保存最新位置。
        tvShortcuts.reset()
        if (!isDesktopPlatform) {
            waitingForDanmaku = false
            resumeAfterLogin = false
            controller.pause()
        }
        scope.launch { checkpointProgress() }
    }
    LaunchedEffect(active) {
        // 仅用户主动打开验证页才暂停点播。验证成功或取消均回到原位置，原本暂停的继续暂停。
        if (!active || !resumeAfterLogin) return@LaunchedEffect
        resumeAfterLogin = false
        val latest = controller.state.value
        if (foreground && !leaving && !latest.ended && latest.error == null) controller.play()
    }
    LaunchedEffect(controller, onProgress != null) {
        if (onProgress == null) return@LaunchedEffect
        // 定时检查点覆盖直接关闭进程，正常返回和暂停时另存最新快照。
        try {
            while (true) {
                delay(5_000)
                checkpointProgress()
            }
        } finally {
            withContext(NonCancellable) { checkpointProgress() }
        }
    }
    LaunchedEffect(controller, state.playing, state.ended, duration) {
        if (!state.playing || state.ended) checkpointProgress()
    }
    LaunchedEffect(active, completed, request.attempt, leaving, tvSeekPreview != null) {
        if (!active || !completed || leaving || tvSeekPreview != null) return@LaunchedEffect
        delay(3_000.milliseconds)
        // 手动重播、切地址或离开页面都会让这次结束事件失效。
        if (playbackRequest.attempt == request.attempt && controller.state.value.completedVod()) leave()
    }

    LaunchedEffect(canSeek, live) {
        if (!canSeek) {
            dragging = false
            if (tvShortcuts.preview != null) tvShortcuts.cancel()
        }
        if (live) tvProgressVisible = false
    }

    LaunchedEffect(controller, descriptor, request) {
        // 先保存旧地址的观看快照，切换后的记录仍归属当前剧集和线路。
        if (request.attempt > 0) checkpointProgress()
        if (leaving || playbackRequest != request) return@LaunchedEffect
        if (reconnect.attempts > 0 &&
            (!reconnectAllowed() || !controller.state.value.withDanmakuWait(waitingForDanmaku).allowsRecovery())
        ) {
            // 自动重连仍指向同一地址。此时旧播放器保留断流信息，解锁重试和切源按钮即可。
            appliedAttempt = request.attempt
            return@LaunchedEffect
        }
        if (request.attempt > 0) danmakuDiscontinuity++
        val playWhenReady = request.playWhenReady &&
            (isDesktopPlatform || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        // 预缓冲时播放器处于暂停状态。保留用户的播放意图，直到载入协程真正接手本次重连。
        if (!playWhenReady || request.attempt > 0) waitingForDanmaku = false
        controller.load(request.descriptor(descriptor, alternative), playWhenReady = playWhenReady && !waitingForDanmaku)
        if (playWhenReady && !isDesktopPlatform && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            controller.pause()
        }
        appliedAttempt = request.attempt
    }
    LaunchedEffect(controller, request, applyingLoad, waitingForDanmaku, leaving) {
        if (!waitingForDanmaku || applyingLoad || leaving) return@LaunchedEffect
        awaitInitialDanmaku(controller.state, snapshotFlow { currentDanmaku.staticLoading && danmakuEnabled })
        // 等待期间可能打开视频信息或主动进入验证页。回到播放页仍沿用已消耗的等待时间。
        snapshotFlow { pageActive && (!showVideoInfo || isLivePlayback(controller.state.value)) }.first { it }
        val latest = controller.state.value
        if (!waitingForDanmaku || leaving || playbackRequest != request || latest.ended || latest.error != null ||
            (!isDesktopPlatform && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        ) return@LaunchedEffect
        controller.play()
        // libmpv 异步执行播放命令。确认意图生效再撤掉预缓冲标记，避免中间一帧被当成用户暂停而清空首批弹幕。
        val accepted = controller.state.first { it.playWhenReady || it.ended || it.error != null }
        if (accepted.error == null) waitingForDanmaku = false
    }
    LaunchedEffect(reconnect, request, shouldReconnect) {
        if (!shouldReconnect) return@LaunchedEffect
        val next = reconnect.awaitRetry(
            request,
            latest = { if (reconnectAllowed()) controller.state.value.withDanmakuWait(waitingForDanmaku) else null },
            positionMs = { controller.currentPositionMs },
        ) ?: return@LaunchedEffect
        tvShortcuts.cancel()
        playbackRequest = next
        dragging = false
    }
    val recovered = active && foreground && !leaving && !applyingLoad && state.isStablePlayback()
    LaunchedEffect(reconnect, request, recovered, reconnectAttempts) {
        if (reconnectAttempts > 0 && recovered) {
            reconnect.resetAfterStablePlayback { playbackRequest == request && controller.state.value.isStablePlayback() }
        }
    }
    LaunchedEffect(skipTracker, autoSkipReady, skipSegment) {
        if (!autoSkipReady || leaving || dragging || tvShortcuts.preview != null ||
            appliedAttempt != playbackRequest.attempt
        ) return@LaunchedEffect
        // 状态快照用于感知区间变化，真正跳转前再从播放器时钟读取位置。
        val segment = skipTracker.next(controller.state.value, descriptor.skipSegments, controller.currentPositionMs)
            ?: return@LaunchedEffect
        skipNotice = segment
        controller.seekTo(segment.endMs)
        danmakuDiscontinuity++
    }
    LaunchedEffect(skipNotice) {
        if (skipNotice != null) {
            delay(1_800.milliseconds)
            skipNotice = null
        }
    }
    // 操作弹窗或查看信息时保持控件可见，关闭后为恢复的焦点重新开始倒计时。
    LaunchedEffect(active, state.playing, controlsVisible, dragging, tvKeyActivity, dialogOpen, showVideoInfo, applyingLoad) {
        if (active && controlsVisible && state.playing && !dragging && !dialogOpen && !showVideoInfo && !applyingLoad) {
            delay(ControlsTimeout)
            hideControls()
        }
    }
    LaunchedEffect(isTv, state.playing, state.playWhenReady, state.ended) {
        // 跳转可能短暂中断播放或直接到达片尾。自动跳过期间，只有实际暂停才唤起控件。
        val paused = !state.playWhenReady && !state.ended
        if (!isTv && !state.playing && (paused || skipNotice == null)) showControls()
    }
    LaunchedEffect(isTv, playbackError != null) {
        if (isTv && playbackError != null) hideControls()
    }
    LaunchedEffect(tvWatching, active, foreground) {
        if (!tvWatching) {
            if (active && foreground) tvShortcuts.cancel() else tvShortcuts.reset()
            tvProgressVisible = false
        }
    }
    LaunchedEffect(tvSeekPreview) {
        if (tvSeekPreview == null) return@LaunchedEffect
        // 长按以固定节奏更新预览。遥控器的自动重复速度不会转成连续的播放器跳转。
        delay(TvSeekHoldDelay)
        while (tvShortcuts.preview === tvSeekPreview) {
            val durationMs = seekableDurationMs() ?: break
            tvSeekPreview.advance(durationMs)
            delay(TvSeekRepeatInterval)
        }
    }
    LaunchedEffect(tvWatching, tvProgressVisible, tvSeekPreview, state.playWhenReady, tvKeyActivity) {
        if (tvWatching && tvProgressVisible && tvSeekPreview == null && state.playWhenReady) {
            delay(ControlsTimeout)
            tvProgressVisible = false
        }
    }

    val infoKeys = if (active && showVideoInfo) Modifier.onPreviewKeyEvent { event ->
        if (event.key == Key.Escape) {
            if (event.type == KeyEventType.KeyUp) dismissVideoInfo()
            true
        } else false
    } else Modifier
    val tvKeys = if (isTv && active) Modifier.onPreviewKeyEvent { event ->
        if (!event.key.isTvPlaybackNavigation) return@onPreviewKeyEvent false
        if (!dialogOpen && !showVideoInfo) {
            tvKeyActivity++
            tvBackPressedAt = null
        }
        val liveNow = isLivePlayback(controller.state.value)
        val command = tvShortcuts.handle(event.key, event.type, isWatchingTv(), liveNow, seekableDurationMs()) {
            controller.currentPositionMs
        }
        when (command) {
            TvPlaybackCommand.ShowProgress -> tvProgressVisible = true
            TvPlaybackCommand.PrimaryAction -> {
                performPlaybackAction()
                tvProgressVisible = !liveNow
            }
            TvPlaybackCommand.OpenControls -> showControls()
            is TvPlaybackCommand.Seek -> seekToPosition(command.positionMs)
            TvPlaybackCommand.Consumed, null -> Unit
        }
        command != null
    } else Modifier

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scrim)
            .then(infoKeys)
            .then(tvKeys)
            .pointerInput(isTv, showVideoInfo, dialogOpen, playbackError != null) {
                if (showVideoInfo || dialogOpen || (isTv && playbackError != null)) return@pointerInput
                detectTapGestures {
                    if (controlsVisible) {
                        hideControls()
                    } else {
                        showControls()
                    }
                    tvBackPressedAt = null
                }
            },
    ) {
        VideoSurface(
            controller = controller,
            modifier = Modifier.fillMaxSize(),
        )

        // 直播载入生效后才记录时间，避免把重连前的播放器状态算进新时间轴。
        val livePlaybackKey = if (live && !applyingLoad) {
            remember(descriptor, request.attempt) { Any() }
        } else null
        DanmakuOverlay(
            comments = danmaku.comments,
            stream = danmaku.stream.takeIf { danmakuEnabled && !leaving && !state.ended && state.error == null },
            player = controller,
            state = state,
            livePlaybackKey = livePlaybackKey,
            discontinuity = danmakuDiscontinuity,
            enabled = active && !leaving && danmakuEnabled,
            preparing = if (applyingLoad) request.playWhenReady else state.playWhenReady && !state.playing,
            modifier = Modifier.fillMaxSize(),
            settings = danmakuSettings,
        )

        if (tvWatching) {
            // 进度提示与画面共用一个焦点，退出完整面板后遥控器立即恢复快捷操作。
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .requestFocusOnPlacement(videoFocusRequester) {}
                    .focusable(),
            )
        }

        if (isTv && !live) {
            AnimatedVisibility(
                visible = tvWatching && tvProgressVisible && !completed,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(20.dp),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                TvPlaybackProgress(state, previewPositionMs = tvSeekPreview?.positionMs)
            }
        }

        val panelVisible = controlsVisible && (!isTv || playbackError == null)
        AnimatedVisibility(
            visible = panelVisible,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            val reportedInfo by controller.mediaInfo.collectAsState()
            // 桌面载入新地址需要切到播放器线程，切换期间先隐藏前一条流的快照。
            val mediaInfo = if (applyingLoad) PlaybackMediaInfo() else reportedInfo
            val videoSummary = remember(mediaInfo.video) { mediaInfo.video.summaryLabel() }
            // 退出动画中的 TV 面板仍可见，控件在画面拿回焦点时同步退出导航。
            val panelInteractive = !isTv || (panelVisible && active)
            val headerActionsEnabled = panelInteractive && !applyingLoad && !leaving && !showVideoInfo && !dialogOpen
            val matchAction: @Composable () -> Unit = {
                if (danmakuMatchDialog != null) {
                    val focus = if (focusDanmakuMatch && headerActionsEnabled) {
                        Modifier.requestFocusOnPlacement(danmakuMatchRequester) { focusDanmakuMatch = false }
                    } else Modifier
                    TextButton(
                        onClick = {
                            showControls()
                            showDanmakuMatch = true
                        },
                        modifier = Modifier.rememberTvFocus(isTv).then(focus),
                        enabled = headerActionsEnabled,
                    ) { Text("匹配弹幕", maxLines = 1) }
                }
            }
            Column(modifier = Modifier.fillMaxSize()) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { headerHeight = it.height }
                        .background(controlsBackground)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    // 窄屏把摘要和弹幕操作放到第二行，保留剧集标题的宽度。
                    val stackSummary = maxWidth < 520.dp
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (!stackSummary) PlaybackFormatLabel(videoSummary, Modifier.widthIn(max = 252.dp))
                            if (alternatives.isNotEmpty()) {
                                val focus = if (focusAddress && headerActionsEnabled) {
                                    Modifier.requestFocusOnPlacement(addressFocusRequester) { focusAddress = false }
                                } else Modifier
                                TextButton(
                                    onClick = ::openAddressDialog,
                                    modifier = Modifier.rememberTvFocus(isTv).then(focus),
                                    enabled = headerActionsEnabled,
                                ) { Text("播放地址", maxLines = 1) }
                            }
                            if (!stackSummary) matchAction()
                            val infoFocus = if (focusVideoInfo && headerActionsEnabled) {
                                Modifier.requestFocusOnPlacement(infoFocusRequester) { focusVideoInfo = false }
                            } else Modifier
                            TextButton(
                                onClick = ::openVideoInfo,
                                modifier = Modifier.rememberTvFocus(isTv).then(infoFocus),
                                enabled = headerActionsEnabled,
                            ) { Text("视频信息", maxLines = 1) }
                        }
                        if (stackSummary && danmakuMatchDialog != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.weight(1f)) { PlaybackFormatLabel(videoSummary) }
                                matchAction()
                            }
                        } else if (stackSummary) {
                            PlaybackFormatLabel(videoSummary, Modifier.align(Alignment.End))
                        }
                    }
                }

                if (showVideoInfo) {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f).padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlaybackInfoPanel(
                            info = mediaInfo,
                            loading = applyingLoad || state.buffering,
                            isTv = isTv,
                            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                            onClose = ::dismissVideoInfo,
                        )
                    }
                    return@Column
                }

                Spacer(Modifier.weight(1f))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(controlsBackground)
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    val position = if (dragging && canSeek) dragPosition.toLong() else state.positionMs
                    val playEnabled = panelInteractive && !applyingLoad && state.error == null
                    if (progressSaveFailed) {
                        Text("观看进度保存失败", color = colors.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (!live && duration != null) {
                        Slider(
                            value = position.coerceIn(0L, duration).toFloat(),
                            onValueChange = {
                                dragging = true
                                dragPosition = it
                            },
                            onValueChangeFinished = {
                                if (dragging) seekToPosition(dragPosition.toLong())
                                dragging = false
                            },
                            enabled = panelInteractive && canSeek,
                            valueRange = 0f..duration.toFloat(),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DesktopBackButton(onBack = ::requestBack)
                        Button(
                            modifier = Modifier
                                .rememberTvFocus(isTv)
                                .then(
                                    if (focusPlay && playEnabled) {
                                        Modifier.requestFocusOnPlacement(playFocusRequester) { focusPlay = false }
                                    } else Modifier,
                                ),
                            onClick = ::performPlaybackAction,
                            enabled = playEnabled,
                        ) {
                            Text(
                                when {
                                    live -> "同步直播"
                                    state.shouldPauseOnToggle(isTv) -> "暂停"
                                    else -> "播放"
                                },
                            )
                        }
                        Text(
                            text = if (live) "直播" else state.positionLabel(position),
                            color = colors.onSurface,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (danmaku.available) {
                            val focus = if (focusDanmaku && active && panelInteractive) {
                                Modifier.requestFocusOnPlacement(danmakuRequester) { focusDanmaku = false }
                            } else Modifier
                            TextButton(
                                onClick = {
                                    if (danmakuEnabled && danmaku.failures.isNotEmpty()) {
                                        showControls()
                                        showDanmakuFailure = true
                                    } else {
                                        danmakuEnabled = !danmakuEnabled
                                    }
                                },
                                modifier = Modifier.rememberTvFocus(isTv).then(focus),
                                enabled = panelInteractive && !dialogOpen,
                            ) {
                                Text(danmaku.label(danmakuEnabled), maxLines = 1)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        // 载入时播放按钮不可用，下键打开面板仍有可导航的入口。
                        val speedFocus = if (focusPlay && panelInteractive && !playEnabled) {
                            Modifier.requestFocusOnPlacement(speedFocusRequester) { focusPlay = false }
                        } else Modifier
                        TextButton(
                            onClick = {
                                speed = when (speed) {
                                    1f -> 1.25f
                                    1.25f -> 1.5f
                                    1.5f -> 2f
                                    else -> 1f
                                }
                                controller.setSpeed(speed)
                            },
                            modifier = speedFocus,
                            enabled = panelInteractive,
                        ) {
                            Text("${speed}x")
                        }
                    }
                }
            }
        }

        skipNotice?.let { segment ->
            // 提示属于画面叠层。顶栏展开时，用它的实际高度腾出通知的位置。
            val headerInset = if (controlsVisible) with(LocalDensity.current) { headerHeight.toDp() } else 0.dp
            AutoSkipNotice(
                segment = segment,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = headerInset + 12.dp, end = 16.dp),
            )
        }

        val exitMessage = when {
            completed -> "播放结束，即将返回"
            exitRequest != null -> "再按一次返回键退出播放"
            else -> null
        }
        if (exitMessage != null) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
                shape = MaterialTheme.shapes.medium,
                color = controlsBackground,
            ) {
                Text(
                    text = exitMessage,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        playbackError?.let { error ->
            val retryRequester = remember { FocusRequester() }
            var focusRetry by remember(isTv, active, dialogOpen, error) { mutableStateOf(isTv && active && !dialogOpen) }
            val retryEnabled = !applyingLoad && !leaving
            val retryFocus = if (focusRetry && retryEnabled) {
                Modifier.requestFocusOnPlacement(retryRequester) { focusRetry = false }
            } else Modifier
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                shape = MaterialTheme.shapes.large,
                color = colors.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = error,
                        color = colors.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = { loadAddress(request.addressIndex) },
                        enabled = retryEnabled,
                        modifier = Modifier.rememberTvFocus(isTv).then(retryFocus),
                    ) {
                        Text("重试")
                    }
                    if (alternatives.isNotEmpty()) {
                        TextButton(
                            onClick = ::openAddressDialog,
                            enabled = !applyingLoad && !leaving,
                            modifier = Modifier.rememberTvFocus(isTv),
                        ) { Text("切换播放地址") }
                    }
                }
            }
        }

        if (reconnectNumber != null && !showVideoInfo) {
            Surface(
                modifier = Modifier.align(Alignment.Center),
                shape = MaterialTheme.shapes.medium,
                color = controlsBackground,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Text("正在重连（$reconnectNumber/$MaxReconnectAttempts）")
                }
            }
        } else if (state.buffering && state.error == null && !showVideoInfo) {
            Surface(
                modifier = Modifier.align(Alignment.Center),
                shape = CircleShape,
                color = controlsBackground,
            ) {
                CircularProgressIndicator(modifier = Modifier.padding(12.dp))
            }
        }
    }

    if (showAddressDialog && alternatives.isNotEmpty()) {
        PlaybackChoiceDialog(
            title = "选择播放地址",
            labels = listOf("主地址") + alternatives.mapIndexed { index, address ->
                address.label.ifBlank { "备用地址 ${index + 1}" }
            },
            selectedIndex = request.addressIndex,
            isTv = isTv,
            onSelect = { index ->
                dismissAddressDialog()
                if (index != request.addressIndex) loadAddress(index)
            },
            onDismiss = ::dismissAddressDialog,
        )
    }
    if (showDanmakuMatch && danmakuMatchDialog != null) {
        danmakuMatchDialog {
            showDanmakuMatch = false
            showControls()
            focusDanmakuMatch = isTv || isDesktopPlatform
        }
    }
    if (showDanmakuFailure) {
        DanmakuFailureDialog(
            failures = danmaku.failures,
            isTv = isTv,
            onDismiss = ::dismissDanmakuFailure,
            onDisable = {
                danmakuEnabled = false
                dismissDanmakuFailure()
            },
            onRetry = { failure ->
                danmaku.retry(failure)
                dismissDanmakuFailure()
            },
            onLogin = onAuthenticate?.let { login ->
                { failure ->
                    if (active && !leaving && danmaku.login(failure, login)) {
                        resumeAfterLogin = controller.state.value.shouldResumeAfterVideoInfo()
                        if (resumeAfterLogin) controller.pause()
                        dismissDanmakuFailure()
                    }
                }
            },
        )
    }
}

@Composable
private fun AutoSkipNotice(segment: SkipSegment, modifier: Modifier = Modifier) {
    val label = segment.label?.trim()?.takeIf(String::isNotEmpty) ?: "片段"
    Text(
        text = "已自动跳过$label",
        modifier = modifier
            .widthIn(max = 240.dp)
            .border(1.dp, Color.White.copy(alpha = 0.68f), MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        color = Color.White,
        style = MaterialTheme.typography.bodySmall.copy(shadow = Shadow(color = Color.Black, blurRadius = 4f)),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PlaybackFormatLabel(summary: String, modifier: Modifier = Modifier) {
    if (summary.isNotEmpty()) {
        Text(
            text = summary,
            modifier = modifier,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val TvBackWindow = 1_500.milliseconds
private val ControlsTimeout = 3_000.milliseconds
private val TvSeekHoldDelay = 450.milliseconds
private val TvSeekRepeatInterval = 200.milliseconds
private const val MaxReconnectAttempts = 2

private fun PlayerState.seekableDurationMs(): Long? = durationMs?.takeIf { seekable && error == null && it > 0L }

/** 缓冲时画面可能还没开始播放。按钮文案和点击行为都要允许用户取消缓冲结束后的自动播放。 */
internal fun PlayerState.shouldPauseOnToggle(isTv: Boolean): Boolean =
    if (isTv || buffering) playWhenReady else playing

private data class PlaybackCheckpoint(val positionMs: Long, val durationMs: Long?, val ended: Boolean)

/** 直播失去播放意图后不再自动拉流。点播仍可在暂停时恢复到原位置并保持暂停。 */
internal fun PlayerState.allowsRecovery(): Boolean =
    recovery != null && (playWhenReady || (!live && recovery == PlaybackRecovery.RESUME_POSITION))

private fun PlayerState.isStablePlayback(): Boolean = playing && !buffering && !ended && error == null

/** 同一地址的正常断流和网络错误共用计数。切换地址、手动重试或同步直播时单独开始一轮。 */
internal class PlaybackReconnect {
    var attempts by mutableIntStateOf(0)
        private set

    fun canRetry(state: PlayerState): Boolean = attempts < MaxReconnectAttempts && state.allowsRecovery()

    /** latest 返回空表示原页面或地址已失效。延迟期间的退出、切源和暂停都不消耗重试次数。 */
    suspend fun awaitRetry(
        request: PlaybackLoadRequest,
        latest: () -> PlayerState?,
        positionMs: () -> Long,
    ): PlaybackLoadRequest? {
        delay(1_000.milliseconds)
        val failure = latest()?.takeIf(::canRetry) ?: return null
        val next = request.reconnect(failure, positionMs())
        attempts++
        return next
    }

    /** 播放中断会取消对应的 LaunchedEffect，下一次恢复后重新计满 10 秒。 */
    suspend fun resetAfterStablePlayback(stillPlaying: () -> Boolean) {
        delay(10_000.milliseconds)
        if (stillPlaying()) reset()
    }

    fun reset() {
        attempts = 0
    }
}

/** 每次载入固定本次地址和起点。attempt 区分同一地址的重试。 */
internal data class PlaybackLoadRequest(
    val startPositionMs: Long,
    val addressIndex: Int = 0,
    val playWhenReady: Boolean = true,
    val attempt: Int = 0,
    val knownLive: Boolean = false,
) {
    /** 同一地址的手动重试也会生成新请求，旧定时器不能凭地址相同就恢复播放。 */
    fun canReconnectOnPage(current: PlaybackLoadRequest, active: Boolean, foreground: Boolean, blocked: Boolean): Boolean =
        this == current && active && foreground && !blocked

    fun next(index: Int, previous: PlayerState, positionMs: Long): PlaybackLoadRequest = copy(
        addressIndex = index,
        startPositionMs = when {
            previous.live || knownLive || previous.ended -> 0L
            // 新地址可能以暂停状态准备完成，用户也可以在起播前拖动进度条。
            previous.started || (previous.seekable && (previous.ready || !previous.buffering) && previous.error == null) ->
                positionMs.coerceAtLeast(0L)
            // 坏地址可能尚未起播，改用备用地址时仍从这一轮请求的续播位置开始。
            else -> startPositionMs
        },
        // 手动重试或播完后换地址会重新起播。正常换地址始终沿用最新播放意图，
        // 首次加载和中途缓冲时，用户都可能已经改变了本次载入时的选择。
        playWhenReady = previous.error != null || previous.ended || previous.playWhenReady,
        attempt = attempt + 1,
        // Media3 解析得到的直播状态随同一地址的重试保留，切换地址后由播放器重新识别。
        knownLive = index == addressIndex && (knownLive || previous.live),
    )

    /** 载入同一地址的直播默认位置，并让重新缓冲期间的控制层继续显示为直播。 */
    fun atLiveEdge(playWhenReady: Boolean = true): PlaybackLoadRequest =
        copy(
            startPositionMs = 0L,
            playWhenReady = playWhenReady,
            attempt = attempt + 1,
            knownLive = true,
        )

    /** 断流重连沿用失败前的播放意图，直播从默认位置恢复。 */
    fun reconnect(previous: PlayerState, positionMs: Long): PlaybackLoadRequest =
        if (previous.recovery == PlaybackRecovery.LIVE_EDGE) atLiveEdge(previous.playWhenReady)
        else next(addressIndex, previous, positionMs).copy(playWhenReady = previous.playWhenReady)

    fun descriptor(primary: PlaybackDescriptor, alternative: PlaybackAlternative?): PlaybackDescriptor = primary.copy(
        url = alternative?.url ?: primary.url,
        kind = alternative?.kind ?: primary.kind,
        live = primary.live || knownLive,
        // 播放地址可能属于不同来源，使用对应的整套请求头。
        headers = alternative?.headers ?: primary.headers,
        // 备用地址可能自带内置音轨。切换时用该组合声明的音轨，包括显式清空的情况。
        audio = if (alternative == null) primary.audio else alternative.audio,
        // 备用地址没有声明 DRM 时就是普通流，不能回退到主地址的密钥。
        drm = if (alternative == null) primary.drm else alternative.drm,
        startPositionMs = startPositionMs,
    )
}
