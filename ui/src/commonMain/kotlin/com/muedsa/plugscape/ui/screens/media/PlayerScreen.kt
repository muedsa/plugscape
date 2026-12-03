package com.muedsa.plugscape.ui.screens.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.player.PlaybackMediaInfo
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.player.VideoSurface
import com.muedsa.plugscape.player.rememberPlayerController
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import com.muedsa.plugscape.plugin.api.PlaybackAlternative
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.formatPlaybackTime
import com.muedsa.plugscape.ui.components.isDesktopPlatform
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.navigation.DesktopBackButton
import com.muedsa.plugscape.ui.platform.ImmersivePlayerMode
import com.muedsa.plugscape.ui.platform.PlatformBackHandler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 播放页负责控件、拖动进度和弹幕叠层，视频渲染与播放状态由当前平台的播放器控制器提供。 */
@Composable
fun PlayerScreen(
    title: String,
    descriptor: PlaybackDescriptor,
    onBack: () -> Unit,
    danmaku: List<DanmakuComment> = emptyList(),
    isTv: Boolean = false,
    active: Boolean = true,
    onProgress: (suspend (PlayerState) -> Unit)? = null,
    danmakuStream: Flow<List<LiveDanmakuComment>>? = null,
    danmakuSettings: DanmakuSettings = DanmakuSettings(),
    httpDebugLogging: Boolean = false,
) {
    ImmersivePlayerMode(enabled = true)

    val colors = MaterialTheme.colorScheme
    val controlsBackground = colors.surface.copy(alpha = 0.94f)
    val controller = rememberPlayerController(httpDebugLogging)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by controller.state.collectAsState()
    val duration = state.durationMs
    val canSeek = duration != null && state.seekable
    val scope = rememberCoroutineScope()
    val saveProgress by rememberUpdatedState(onProgress)
    val progressLock = remember(controller) { Mutex() }
    val playFocusRequester = remember { FocusRequester() }
    val videoFocusRequester = remember { FocusRequester() }
    val addressFocusRequester = remember { FocusRequester() }
    val infoFocusRequester = remember { FocusRequester() }
    val alternatives = remember(descriptor.alternatives) { descriptor.alternatives.filter { it.url.isNotBlank() } }
    var playbackRequest by remember(controller, descriptor) {
        mutableStateOf(PlaybackLoadRequest(startPositionMs = descriptor.startPositionMs))
    }
    var appliedAttempt by remember(controller, descriptor) { mutableIntStateOf(-1) }
    val request = playbackRequest
    val alternative = alternatives.getOrNull(request.addressIndex - 1)
    val applyingLoad = appliedAttempt != request.attempt
    var showAddressDialog by remember(descriptor) { mutableStateOf(false) }
    var focusAddress by remember { mutableStateOf(false) }
    var showVideoInfo by remember(controller, descriptor) { mutableStateOf(false) }
    var resumeAfterVideoInfo by remember(controller, descriptor) { mutableStateOf(false) }
    var focusVideoInfo by remember { mutableStateOf(false) }
    var savedCheckpoint by remember(controller) { mutableStateOf<PlaybackCheckpoint?>(null) }
    var progressSaveFailed by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var focusPlay by remember { mutableStateOf(isTv) }
    var dragging by remember { mutableStateOf(false) }
    var dragPosition by remember { mutableStateOf(0f) }
    var controlsVisible by remember { mutableStateOf(true) }
    var tvKeyActivity by remember { mutableIntStateOf(0) }
    var wakeKey by remember { mutableStateOf<Key?>(null) }
    var tvBackPressedAt by remember { mutableStateOf<TimeMark?>(null) }
    var danmakuEnabled by remember { mutableStateOf(true) }
    var danmakuDiscontinuity by remember(controller) { mutableIntStateOf(0) }
    var speed by remember { mutableStateOf(1f) }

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
        if (isTv && !controlsVisible) focusPlay = true
        controlsVisible = true
        tvBackPressedAt = null
    }

    fun openAddressDialog() {
        if (leaving || showVideoInfo || appliedAttempt != playbackRequest.attempt) return
        showControls()
        showAddressDialog = true
    }

    fun dismissAddressDialog() {
        showAddressDialog = false
        focusAddress = isTv
    }

    fun openVideoInfo() {
        if (leaving || showAddressDialog || showVideoInfo || appliedAttempt != playbackRequest.attempt) return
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
        val previous = controller.state.value
        playbackRequest = playbackRequest.next(index, previous, controller.currentPositionMs)
        dragging = false
        showControls()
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
        if (!controlsVisible && previous != null && previous.elapsedNow() < TvBackWindow) {
            tvBackPressedAt = null
            leave()
        } else {
            // 控件可见时先收起，并把这次返回记为双击的第一下。
            controlsVisible = false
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

    PlatformBackHandler(enabled = active && !showAddressDialog, onBack = ::requestBack)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        // Android 手机和 TV 进入后台时同时取消缓冲中的自动播放，再保存最新位置。
        if (!isDesktopPlatform) controller.pause()
        scope.launch { checkpointProgress() }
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

    LaunchedEffect(canSeek) {
        if (!canSeek) dragging = false
    }

    LaunchedEffect(controller, descriptor, request) {
        if (request.attempt > 0) {
            // 先保存旧地址的观看快照，切换后的记录仍归属当前剧集和线路。
            checkpointProgress()
            danmakuDiscontinuity++
        }
        if (leaving) return@LaunchedEffect
        val playWhenReady = request.playWhenReady &&
            (isDesktopPlatform || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        controller.load(request.descriptor(descriptor, alternative), playWhenReady = playWhenReady)
        if (playWhenReady && !isDesktopPlatform && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            controller.pause()
        }
        appliedAttempt = request.attempt
    }
    // 选择地址或查看信息时保持控件可见，返回控制层后重新开始倒计时。
    LaunchedEffect(active, state.playing, controlsVisible, dragging, tvKeyActivity, showAddressDialog, showVideoInfo, applyingLoad) {
        if (active && controlsVisible && state.playing && !dragging && !showAddressDialog && !showVideoInfo && !applyingLoad) {
            delay(3_000.milliseconds)
            controlsVisible = false
        }
    }
    LaunchedEffect(state.playing) {
        if (!state.playing) showControls()
    }

    val infoKeys = if (active && showVideoInfo) Modifier.onPreviewKeyEvent { event ->
        if (event.key == Key.Escape) {
            if (event.type == KeyEventType.KeyUp) dismissVideoInfo()
            true
        } else false
    } else Modifier
    val tvKeys = if (isTv && active && !showAddressDialog && !showVideoInfo) Modifier.onPreviewKeyEvent { event ->
        when (event.key) {
            Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                tvKeyActivity++
                tvBackPressedAt = null
                when {
                    event.key == wakeKey -> {
                        if (event.type == KeyEventType.KeyUp) wakeKey = null
                        true
                    }
                    !controlsVisible && event.type == KeyEventType.KeyDown -> {
                        // 吞掉唤出按键的按下、重复与松开，避免同时触发播放或跳转。
                        wakeKey = event.key
                        showControls()
                        true
                    }
                    else -> false
                }
            }
            else -> false
        }
    } else Modifier

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scrim)
            .then(infoKeys)
            .then(tvKeys)
            .pointerInput(isTv, showVideoInfo) {
                if (showVideoInfo) return@pointerInput
                detectTapGestures {
                    if (controlsVisible) {
                        controlsVisible = false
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

        DanmakuOverlay(
            comments = danmaku,
            stream = danmakuStream,
            player = controller,
            state = state,
            discontinuity = danmakuDiscontinuity,
            enabled = active && !leaving && danmakuEnabled,
            modifier = Modifier.fillMaxSize(),
            settings = danmakuSettings,
        )

        if (isTv && active && !controlsVisible) {
            // 控件退出组合后由画面接收遥控焦点，方向键仍能唤出控件。
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .requestFocusOnPlacement(videoFocusRequester) {}
                    .focusable(),
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            val reportedInfo by controller.mediaInfo.collectAsState()
            // 桌面载入新地址需要切到播放器线程，切换期间先隐藏前一条流的快照。
            val mediaInfo = if (applyingLoad) PlaybackMediaInfo() else reportedInfo
            val videoSummary = remember(mediaInfo.video) { mediaInfo.video.summaryLabel() }
            val headerActionsEnabled = !applyingLoad && !leaving && !showVideoInfo
            Column(modifier = Modifier.fillMaxSize()) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(controlsBackground)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    // 窄屏把摘要移到顶栏第二行，给剧集标题和两个操作入口留出宽度。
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
                            val infoFocus = if (focusVideoInfo && headerActionsEnabled) {
                                Modifier.requestFocusOnPlacement(infoFocusRequester) { focusVideoInfo = false }
                            } else Modifier
                            TextButton(
                                onClick = ::openVideoInfo,
                                modifier = Modifier.rememberTvFocus(isTv).then(infoFocus),
                                enabled = headerActionsEnabled,
                            ) { Text("视频信息", maxLines = 1) }
                        }
                        if (stackSummary) PlaybackFormatLabel(videoSummary, Modifier.align(Alignment.End))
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
                    val elapsed = formatPlaybackTime(duration?.let { position.coerceAtMost(it) } ?: position)
                    if (progressSaveFailed) {
                        Text("观看进度保存失败", color = colors.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (duration != null) {
                        Slider(
                            value = position.coerceIn(0L, duration).toFloat(),
                            onValueChange = {
                                dragging = true
                                dragPosition = it
                            },
                            // 松开时按播放器最新的时间线校验位置，直播窗口等媒体可能在拖动期间变化。
                            onValueChangeFinished = {
                                val latest = controller.state.value
                                val latestDuration = latest.durationMs
                                if (dragging && latest.seekable && latestDuration != null) {
                                    controller.seekTo(dragPosition.toLong().coerceIn(0L, latestDuration))
                                    danmakuDiscontinuity++
                                }
                                dragging = false
                            },
                            enabled = canSeek,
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
                                    if (focusPlay) {
                                        Modifier.requestFocusOnPlacement(playFocusRequester) { focusPlay = false }
                                    } else Modifier,
                                ),
                            onClick = {
                                if (state.playing) controller.pause() else controller.play()
                            },
                        ) {
                            Text(if (state.playing) "暂停" else "播放")
                        }
                        Text(
                            text = when {
                                duration != null -> "$elapsed / ${formatPlaybackTime(duration)}"
                                state.live -> "直播"
                                else -> elapsed
                            },
                            color = colors.onSurface,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (danmaku.isNotEmpty() || danmakuStream != null) {
                            TextButton(onClick = { danmakuEnabled = !danmakuEnabled }) {
                                Text(
                                    text = if (danmakuEnabled) "弹幕 开" else "弹幕 关",
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            speed = when (speed) {
                                1f -> 1.25f
                                1.25f -> 1.5f
                                1.5f -> 2f
                                else -> 1f
                            }
                            controller.setSpeed(speed)
                        }) {
                            Text("${speed}x")
                        }
                    }
                }
            }
        }

        if (exitRequest != null) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
                shape = MaterialTheme.shapes.medium,
                color = controlsBackground,
            ) {
                Text(
                    text = "再按一次返回键退出播放",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        state.error?.takeUnless { showVideoInfo }?.let { error ->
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
                        enabled = !applyingLoad && !leaving,
                        modifier = Modifier.rememberTvFocus(isTv),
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

        if (state.buffering && state.error == null && !showVideoInfo) {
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

private data class PlaybackCheckpoint(val positionMs: Long, val durationMs: Long?, val ended: Boolean)

/** 每次载入固定本次地址和起点。attempt 区分同一地址的重试。 */
internal data class PlaybackLoadRequest(
    val startPositionMs: Long,
    val addressIndex: Int = 0,
    val playWhenReady: Boolean = true,
    val attempt: Int = 0,
) {
    fun next(index: Int, previous: PlayerState, positionMs: Long): PlaybackLoadRequest = copy(
        addressIndex = index,
        startPositionMs = when {
            previous.live || previous.ended -> 0L
            // 新地址可能以暂停状态准备完成，用户也可以在起播前拖动进度条。
            previous.started || (previous.seekable && !previous.buffering && previous.error == null) ->
                positionMs.coerceAtLeast(0L)
            // 坏地址可能尚未起播，改用备用地址时仍从这一轮请求的续播位置开始。
            else -> startPositionMs
        },
        playWhenReady = when {
            previous.error != null || previous.ended -> true
            previous.started -> previous.playing || previous.buffering
            previous.seekable && !previous.buffering -> previous.playing
            else -> playWhenReady
        },
        attempt = attempt + 1,
    )

    fun descriptor(primary: PlaybackDescriptor, alternative: PlaybackAlternative?): PlaybackDescriptor = primary.copy(
        url = alternative?.url ?: primary.url,
        kind = alternative?.kind ?: primary.kind,
        // 播放地址可能属于不同来源，使用对应的整套请求头。
        headers = alternative?.headers ?: primary.headers,
        startPositionMs = startPositionMs,
    )
}
