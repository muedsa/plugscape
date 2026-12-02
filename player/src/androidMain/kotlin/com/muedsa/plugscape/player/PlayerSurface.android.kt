package com.muedsa.plugscape.player

import android.content.Context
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
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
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
    val controller = remember(context) { Media3PlayerController(context) { enabled } }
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

    override val currentPositionMs: Long
        get() = if (player.playbackState == Player.STATE_IDLE) state.value.positionMs else player.currentPosition.coerceAtLeast(0L)

    init {
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                updatePlaybackState()
            }

            override fun onPlayerError(error: PlaybackException) {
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
                _state.update { it.copy(playing = false, error = error.message) }
            }
        })
        scope.launch {
            while (isActive) {
                if (player.isPlaying) updatePlaybackState()
                delay(500)
            }
        }
    }

    /** 暂停、跳转和播放结束也采样当前位置，离开时可保存最后一帧的进度。 */
    private fun updatePlaybackState() {
        val playbackState = player.playbackState
        val playing = player.isPlaying
        _state.update {
            it.copy(
                positionMs = if (playbackState == Player.STATE_IDLE) it.positionMs else player.currentPosition.coerceAtLeast(0L),
                durationMs = player.duration.takeIf { duration -> duration > 0L } ?: it.durationMs,
                playing = playing,
                buffering = playbackState == Player.STATE_BUFFERING,
                live = it.live || player.isCurrentMediaItemLive,
                started = it.started || playing,
                ended = if (playbackState == Player.STATE_IDLE) it.ended else playbackState == Player.STATE_ENDED,
                seekable = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) &&
                    player.isCurrentMediaItemSeekable,
            )
        }
    }

    override suspend fun load(descriptor: PlaybackDescriptor, playWhenReady: Boolean) {
        // 为当前播放地址创建独立数据源工厂，随该媒体源传递插件解析得到的请求头。
        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(descriptor.headers)
        val mediaItem = MediaItem.Builder().setUri(descriptor.url).apply {
            // 签名链接可能没有文件扩展名。插件明确声明的流类型优先于 Media3 的 URL 推断。
            when (descriptor.kind) {
                StreamKind.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8)
                StreamKind.DASH -> setMimeType(MimeTypes.APPLICATION_MPD)
                else -> Unit
            }
        }.build()
        val mediaSource = DefaultMediaSourceFactory(
            Media3HttpDebugDataSource.factory(dataSourceFactory, descriptor.headers, httpDebugEnabled),
        )
            .createMediaSource(mediaItem)
        _state.value = PlayerState(live = descriptor.live)
        // 初始位置随媒体源提交，Media3 在解析时间线后定位；未指定时使用流的默认起点。
        val startPosition = descriptor.startPositionMs.takeIf { it > 0L } ?: C.TIME_UNSET
        player.setMediaSource(mediaSource, startPosition)
        player.playWhenReady = playWhenReady
        player.prepare()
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
