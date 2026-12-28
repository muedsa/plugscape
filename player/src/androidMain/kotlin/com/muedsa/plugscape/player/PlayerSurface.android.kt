package com.muedsa.plugscape.player

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.UdpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.platform.rememberLocalNetworkPermission
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
actual fun rememberPlayerController(httpDebugLogging: Boolean): PlayerController {
    val context = LocalContext.current
    val enabled by rememberUpdatedState(httpDebugLogging)
    val ensureAccess = rememberLocalNetworkPermission()
    val controller = remember(context, ensureAccess) {
        Media3PlayerController(context, ensureAccess) { enabled }
    }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    return controller
}

@OptIn(UnstableApi::class)
@Composable
actual fun VideoSurface(controller: PlayerController, modifier: Modifier) {
    val media3 = controller as? Media3PlayerController ?: return
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PlayerView(context).apply {
                player = media3.player
                useController = false
            }
        },
    )
}

/** Android 播放实现。Media3 监听器更新即时状态，主线程协程在播放期间定时采样位置和时长。 */
@OptIn(UnstableApi::class)
class Media3PlayerController(
    context: Context,
    private val requestLocalNetwork: suspend () -> Boolean,
    private val httpDebugEnabled: () -> Boolean = { false },
) : PlayerController {

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setRenderersFactory(
            DefaultRenderersFactory(context).apply {
                // 允许在首选解码器（硬件）失败时，自动回退到备用解码器（软件）
                setEnableDecoderFallback(true)
            }
        )
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state
    private val _mediaInfo = MutableStateFlow(PlaybackMediaInfo())
    override val mediaInfo: StateFlow<PlaybackMediaInfo> = _mediaInfo
    private var loadSequence = 0L
    private var requiresExternalAudio = false
    private val eventWindow = Timeline.Window()

    override val currentPositionMs: Long
        get() = if (player.playbackState == Player.STATE_IDLE) state.value.positionMs else player.currentPosition.coerceAtLeast(0L)

    init {
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                updatePlaybackState()
            }

            override fun onTracksChanged(tracks: Tracks) {
                // 音视频轨道从播放列表移除时同步清空对应的信息。
                _mediaInfo.update { info ->
                    info.copy(
                        video = if (tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) info.video else VideoTrackInfo(),
                        audio = if (tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) info.audio else AudioTrackInfo(),
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val keyError = generateSequence<Throwable>(error) { it.cause }.take(8)
                    .filterIsInstance<ClearKeyRequestException>().firstOrNull()
                logFailure("Player/Media3", error) {
                    val origin = player.currentMediaItem?.localConfiguration?.uri?.toString()?.let(::httpOriginForLog)
                    val status = generateSequence<Throwable>(error) { it.cause }.take(8)
                        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                        .firstOrNull()?.responseCode
                    buildString {
                        append("播放失败，错误码 ").append(error.errorCodeName)
                        origin?.let { append("，目标 ").append(it) }
                        status?.let { append("，HTTP ").append(it) }
                    }
                }
                _state.update { current ->
                    // TvBox 在直播窗口过期和容器解析异常时重新准备媒体。保留播放意图和已知位置。
                    val recovery = when (error.errorCode) {
                        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> PlaybackRecovery.LIVE_EDGE
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                            PlaybackRecovery.RESUME_POSITION.takeIf { error.cause is ParserException }
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                            if (current.live) PlaybackRecovery.LIVE_EDGE else PlaybackRecovery.RESUME_POSITION
                        else -> null
                    }
                    current.copy(
                        playing = false,
                        buffering = false,
                        ready = false,
                        error = keyError?.message ?: media3PlaybackError(error.errorCode) ?: error.message ?: "视频播放失败",
                        playWhenReady = player.playWhenReady,
                        recovery = recovery,
                    )
                }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                // 自适应流会保持同一组选轨，实际投入解码的 Format 会随清晰度切换。
                if (isCurrentLoad(eventTime)) _mediaInfo.update { it.copy(video = format.videoTrackInfo()) }
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                if (isCurrentLoad(eventTime)) {
                    _mediaInfo.update {
                        it.copy(
                            audio = AudioTrackInfo(
                                codec = codecDisplayName(format.sampleMimeType ?: format.codecs),
                                channelCount = format.channelCount.takeIf { count -> count > 0 },
                                sampleRateHz = format.sampleRate.takeIf { rate -> rate > 0 },
                                languageTag = format.language.knownLanguageTag(),
                            ),
                        )
                    }
                }
            }

            override fun onVideoSizeChanged(eventTime: AnalyticsListener.EventTime, videoSize: VideoSize) {
                if (!isCurrentLoad(eventTime) || videoSize.width <= 0 || videoSize.height <= 0) return
                _mediaInfo.update { info ->
                    // 部分解复用器直到首帧才提供尺寸，始终优先保留 Format 中的视频帧尺寸。
                    val video = info.video
                    if (video.width != null && video.height != null) info
                    else info.copy(video = video.copy(width = videoSize.width, height = videoSize.height))
                }
            }
        })
        scope.launch {
            while (isActive) {
                if (player.isPlaying) updatePlaybackState()
                delay(500)
            }
        }
    }

    /** 每次重试或切换地址使用独立的 MediaItem；忽略旧轨道已经排队的回调。 */
    private fun isCurrentLoad(eventTime: AnalyticsListener.EventTime): Boolean {
        val index = eventTime.windowIndex
        val timeline = eventTime.timeline
        return index in 0 until timeline.windowCount &&
            timeline.getWindow(index, eventWindow).mediaItem.mediaId == loadSequence.toString()
    }

    /** 暂停、跳转和播放结束也采样当前位置，离开时可保存最后一帧的进度。 */
    private fun updatePlaybackState() {
        val playbackState = player.playbackState
        if (requiresExternalAudio && playbackState == Player.STATE_READY && !player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
            // 两路都准备完成后，空轨道或不受支持的音频也应提示失败，防止继续无声播放。
            player.stop()
            _state.update {
                it.copy(playing = false, buffering = false, ready = false, seekable = false, error = "独立音频轨道不可用")
            }
            return
        }
        val playing = player.isPlaying
        _state.update {
            it.copy(
                positionMs = if (playbackState == Player.STATE_IDLE) it.positionMs else player.currentPosition.coerceAtLeast(0L),
                durationMs = player.duration.takeIf { duration -> duration > 0L } ?: it.durationMs,
                playing = playing,
                playWhenReady = player.playWhenReady,
                buffering = playbackState == Player.STATE_BUFFERING,
                ready = playbackState == Player.STATE_READY && it.error == null,
                live = it.live || player.isCurrentMediaItemLive,
                started = it.started || playing,
                ended = if (playbackState == Player.STATE_IDLE) it.ended else playbackState == Player.STATE_ENDED,
                seekable = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) &&
                    player.isCurrentMediaItemSeekable,
                // 弹幕时钟按真实倍速推进。setPlaybackSpeed 可能由 setSpeed 之外的路径触发，统一从这里同步。
                speed = player.playbackParameters.speed,
            )
        }
    }

    override suspend fun load(descriptor: PlaybackDescriptor, playWhenReady: Boolean) {
        val mediaId = (++loadSequence).toString()
        _mediaInfo.value = PlaybackMediaInfo()
        // 创建媒体源和合并独立音轨都可能在 prepare 前同步失败，此时没有 onPlayerError 回调。
        // 由控制器统一收尾，确保界面能结束本次加载并继续使用重试、切换地址和返回操作。
        runCatchingCancellable { prepare(mediaId, descriptor, playWhenReady) }.onFailure { failure ->
            val message = media3LoadError(failure)
            logFailure("Player/Media3", failure) { "无法加载媒体，格式 ${descriptor.kind}" }
            requiresExternalAudio = false
            // 新地址构建失败时，旧地址可能仍在播放。停止它并移除旧时间轴，避免污染下一次续播。
            runCatchingCancellable {
                player.stop()
                player.clearMediaItems()
            }.onFailure { error ->
                if (error !is Exception && error !is LinkageError) throw error
                logFailure("Player/Media3", error) { "加载失败后清理播放状态失败" }
            }
            _state.value = PlayerState(live = descriptor.live, speed = state.value.speed, error = message)
        }
    }

    private suspend fun prepare(mediaId: String, descriptor: PlaybackDescriptor, playWhenReady: Boolean) {
        val videoSource = mediaSource(mediaId, descriptor.url, descriptor.kind, descriptor.headers, descriptor.drm)
        val audio = descriptor.audio
        val source = if (audio == null) {
            videoSource
        } else {
            val audioSource = mediaSource("$mediaId-audio", audio.url, audio.kind, audio.headers, audio.drm)
            // 组合共用视频时间轴。明确选择外置音轨，避免主地址自带音轨时被 Media3 自动选中。
            MergingMediaSource(
                FilteringMediaSource(videoSource, C.TRACK_TYPE_VIDEO),
                FilteringMediaSource(audioSource, C.TRACK_TYPE_AUDIO),
            )
        }
        // 创建工厂还不会联网。先确认两路地址均有效，避免为无效的 UDP 端口等情况弹出权限请求。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            (needsLocalNetwork(descriptor.url) || (audio != null && needsLocalNetwork(audio.url)))
        ) {
            // 等待系统弹窗时不让上一条流在后台继续播放。
            if (player.mediaItemCount > 0) player.pause()
            if (!requestLocalNetwork()) throw InvalidMediaSource("请在系统设置中允许 Plugscape 访问局域网后重试")
        }
        requiresExternalAudio = audio != null
        // 换源不会清除 Media3 的 playbackParameters，沿用真实倍速避免界面与弹幕时钟回退到 1×。
        _state.value = PlayerState(
            live = descriptor.live,
            playWhenReady = playWhenReady,
            speed = player.playbackParameters.speed,
        )
        // 初始位置随媒体源提交，Media3 在解析时间线后定位；未指定时使用流的默认起点。
        val startPosition = descriptor.startPositionMs.takeIf { it > 0L } ?: C.TIME_UNSET
        player.setMediaSource(source, startPosition)
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    private fun mediaSource(
        mediaId: String,
        url: String,
        kind: StreamKind,
        headers: Map<String, String>,
        drm: ClearKeyDrm?,
    ): MediaSource {
        val protocol = media3Protocol(url, drm != null)
        // Media3 部分 RTSP 路径区分大小写，只规范化协议名，保留原始路径和签名参数。
        val uri = Uri.parse(url).normalizeScheme()
        val item = MediaItem.Builder().setMediaId(mediaId).setUri(uri)
        // 专用网络协议不能走 OkHttp，也不继承 HTTP 凭据。直接指定工厂，避免流名后缀被误判为 HTTP 清单。
        when (protocol) {
            Media3Protocol.RTSP -> return RtspMediaSource.Factory().createMediaSource(item.build())
            Media3Protocol.UDP -> return ProgressiveMediaSource.Factory { UdpDataSource() }.createMediaSource(item.build())
            Media3Protocol.HTTP -> Unit
        }
        // 主视频和外置音轨各自绑定入口与凭据，换源后由新工厂处理对应地址的子请求。
        val http = PlaybackHttpClient(url, headers, httpDebugEnabled)
        val dataSourceFactory = OkHttpDataSource.Factory(http).setDefaultRequestProperties(http.defaultHeaders)
        val upstream = Media3HttpDebugDataSource.factory(dataSourceFactory, httpDebugEnabled)
        // 普通 MP4 的解析器会直接读取 NAL 长度，需要在此之前处理整样本加密。
        // 和 DefaultMediaSourceFactory 一样识别扩展名，避免把 kind=other 的清单及其分片当作单个文件。
        val source = if (drm != null && (kind == StreamKind.MP4 || kind == StreamKind.OTHER) &&
            Util.inferContentType(uri) == C.CONTENT_TYPE_OTHER
        ) {
            CencMp4DataSource.factory(upstream, drm)
        } else upstream
        val factory = DefaultMediaSourceFactory(source)
        val mediaItem = item.apply {
            if (drm != null) {
                setDrmConfiguration(MediaItem.DrmConfiguration.Builder(C.CLEARKEY_UUID).setMultiSession(true).build())
                factory.setDrmSessionManagerProvider { drm.sessionManager() }
            }
            // 签名链接可能没有文件扩展名。未声明清单类型时交给 Media3 从地址或内容识别。
            kind.manifestMimeType()?.let { setMimeType(it) }
        }.build()
        return factory.createMediaSource(mediaItem)
    }

    override fun play() {
        player.play()
    }

    override fun pause() {
        player.pause()
        // 后台监听器会紧接着保存进度，此处同步采样暂停位置，不依赖之后派发的事件。
        updatePlaybackState()
    }

    override fun seekTo(positionMs: Long) {
        if (state.value.seekable) player.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun setSpeed(speed: Float) {
        player.setPlaybackSpeed(speed)
        // 播放信息面板和弹幕时钟读取该字段，立即同步，不等待播放器事件回调。
        _state.update { it.copy(speed = speed) }
    }

    override fun setVolume(volume: Float) {
        player.volume = volume.coerceIn(0f, 1f)
    }

    /** 先停止采样协程，再释放播放器，避免继续读取已释放的对象。 */
    override fun release() {
        scope.cancel()
        player.release()
    }
}

@OptIn(UnstableApi::class)
private fun Format.videoTrackInfo(): VideoTrackInfo {
    val dolbyVision = sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
    val transfer = colorInfo?.colorTransfer
    return VideoTrackInfo(
        width = width.takeIf { it > 0 },
        height = height.takeIf { it > 0 },
        frameRate = frameRate.toDouble().takeIf { it > 0 && it.isFinite() },
        // 杜比视界表示动态范围，用 RFC 6381 字段确定它所用的基础编码。
        codec = codecDisplayName(if (dolbyVision) codecs else sampleMimeType ?: codecs),
        dynamicRange = when {
            dolbyVision -> VideoDynamicRange.DOLBY_VISION
            transfer == C.COLOR_TRANSFER_ST2084 -> VideoDynamicRange.HDR_PQ
            transfer == C.COLOR_TRANSFER_HLG -> VideoDynamicRange.HLG
            transfer == C.COLOR_TRANSFER_SDR -> VideoDynamicRange.SDR
            else -> null
        },
    )
}
