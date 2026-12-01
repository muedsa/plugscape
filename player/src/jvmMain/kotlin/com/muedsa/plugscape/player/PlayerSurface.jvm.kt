package com.muedsa.plugscape.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.skiaCanvas
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.base.State
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallbackAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.awt.EventQueue
import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Composable
actual fun rememberPlayerController(): PlayerController {
    val controller = remember {
        runCatching { VlcjPlayerController() }.getOrElse { error ->
            logFailure("Player/VLC", error) { "初始化 VLC 播放器失败" }
            ErrorPlayerController(error.message ?: "VLC 初始化失败")
        }
    }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    return controller
}

@Composable
actual fun VideoSurface(controller: PlayerController, modifier: Modifier) {
    val surface = modifier.fillMaxSize().background(Color.Black)
    if (controller is VlcjPlayerController) {
        val frameVersion by controller.frameVersion.collectAsState()
        Canvas(modifier = surface) {
            if (frameVersion > 0) controller.drawFrame(drawContext.canvas.skiaCanvas, size)
        }
    } else {
        // 播放器不可用时渲染黑底，错误信息由共享播放页显示。
        Box(modifier = surface)
    }
}

/** 将 VLC 解码帧绘入 Compose，让弹幕、控件与视频画面共享绘制和输入层。 */
class VlcjPlayerController : PlayerController {

    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state

    private val playbackClock = VlcPlaybackClock()

    override val currentPositionMs: Long
        get() {
            val current = state.value
            val reportedMs = mediaPlayer.status().time().takeIf { it >= 0L } ?: current.positionMs
            val positionMs = playbackClock.positionAt(
                reportedMs = reportedMs,
                playbackSpeed = current.speed,
                playing = current.playing && !current.buffering && !current.ended && current.error == null,
                nowNanos = System.nanoTime(),
            )
            return positionMs.coerceAtMost(current.durationMs ?: Long.MAX_VALUE)
        }

    private val frameLock = ReentrantLock()
    private var frame: Image? = null
    private var frameBytes = ByteArray(0)
    private var pendingFrame: PendingFrame? = null
    private val _frameVersion = MutableStateFlow(0L)
    internal val frameVersion: StateFlow<Long> = _frameVersion

    private val factory = MediaPlayerFactory("--no-video-title-show", "--no-snapshot-preview", "--intf=dummy")
    private val mediaPlayer = factory.mediaPlayers().newEmbeddedMediaPlayer()
    private var httpRelay: VlcHttpRelay? = null
    private var released = false
    @Volatile
    private var loadGeneration = 0L
    private var playbackTargetForLog = ""
    @Volatile
    private var pendingStart: VlcStart? = null

    init {
        val formatCallback = object : BufferFormatCallbackAdapter() {
            override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int) =
                RV32BufferFormat(sourceWidth, sourceHeight)
        }
        val renderCallback = object : RenderCallback {
            override fun lock(mediaPlayer: MediaPlayer) = Unit

            override fun unlock(mediaPlayer: MediaPlayer) = Unit

            override fun display(
                mediaPlayer: MediaPlayer,
                nativeBuffers: Array<ByteBuffer>,
                bufferFormat: BufferFormat,
                displayWidth: Int,
                displayHeight: Int,
            ) {
                // 只保留一份待绘制数据。界面繁忙时直接跳过新帧，避免在解码线程等待或复制。
                if (!frameLock.tryLock()) return
                try {
                    if (pendingFrame != null) return
                    val pitch = bufferFormat.pitches[0]
                    val byteCount = pitch * displayHeight
                    if (frameBytes.size != byteCount) frameBytes = ByteArray(byteCount)
                    // VLC 回调结束后会复用原生缓冲区，只对即将绘制的帧取快照。
                    nativeBuffers[0].duplicate().rewind().get(frameBytes)
                    pendingFrame = PendingFrame(displayWidth, displayHeight, pitch)
                    _frameVersion.value++
                } finally {
                    frameLock.unlock()
                }
            }
        }
        mediaPlayer.videoSurface().set(factory.videoSurfaces().newVideoSurface(formatCallback, renderCallback, true))
        mediaPlayer.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
            override fun playing(mediaPlayer: MediaPlayer) {
                val ready = pendingStart == null
                _state.update { it.copy(playing = ready, error = null, started = it.started || ready, ended = false) }
            }

            override fun paused(mediaPlayer: MediaPlayer) {
                _state.update { it.copy(playing = false) }
            }

            override fun stopped(mediaPlayer: MediaPlayer) {
                // 原生播放器释放时可能先停止，保留实际播放位置供离开页面时保存。
                _state.update { it.copy(playing = false) }
            }

            override fun finished(mediaPlayer: MediaPlayer) {
                _state.update {
                    it.copy(playing = false, ended = true, positionMs = maxOf(it.positionMs, it.durationMs ?: 0L))
                }
            }

            override fun timeChanged(mediaPlayer: MediaPlayer, newTime: Long) {
                if (newTime >= 0) _state.update { if (it.ended) it else it.copy(positionMs = newTime) }
                if (newTime <= 0L || pendingStart == null) return
                val generation = loadGeneration
                EventQueue.invokeLater {
                    if (released || generation != loadGeneration) return@invokeLater
                    val start = pendingStart ?: return@invokeLater
                    pendingStart = null
                    val status = mediaPlayer.status()
                    // start-time 让 VLC 先从该片段加载，原生就绪后再用毫秒位置校准。
                    val position = if (status.isSeekable) {
                        mediaPlayer.controls().setTime(start.positionMs)
                        start.positionMs
                    } else status.time().coerceAtLeast(0L)
                    if (!start.playWhenReady) mediaPlayer.controls().setPause(true)
                    playbackClock.reset()
                    _state.update { it.copy(positionMs = position, playing = start.playWhenReady, started = true) }
                }
            }

            override fun lengthChanged(mediaPlayer: MediaPlayer, newLength: Long) {
                if (newLength > 0) _state.update { it.copy(durationMs = newLength) }
            }

            override fun seekableChanged(mediaPlayer: MediaPlayer, newSeekable: Int) {
                _state.update { it.copy(seekable = newSeekable > 0) }
            }

            override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) {
                _state.update { it.copy(buffering = newCache in 0f..99f) }
            }

            override fun error(mediaPlayer: MediaPlayer) {
                val generation = loadGeneration
                EventQueue.invokeLater {
                    if (released || generation != loadGeneration) return@invokeLater
                    // VLC 报错后可能已经停止。只跳过旧错误到达时新媒体仍在加载或播放的情况。
                    if (mediaPlayer.status().state() in activePlaybackStates) return@invokeLater
                    logFailure("Player/VLC") { "VLC 报告播放失败，媒体 $playbackTargetForLog" }
                    closeHttpRelay()
                    pendingStart = null
                    _state.update { it.copy(playing = false, buffering = false, error = "视频播放失败") }
                }
            }
        })
    }

    /** 仅在绘制时构造 Skia 图像，窗口重绘可复用上一帧。 */
    internal fun drawFrame(canvas: SkiaCanvas, size: Size) {
        frameLock.withLock {
            pendingFrame?.let { pending ->
                val info = ImageInfo(pending.width, pending.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                val next = Image.makeRaster(info, frameBytes, pending.pitch)
                frame?.close()
                frame = next
                pendingFrame = null
            }
            val image = frame ?: return
            val scale = minOf(size.width / image.width, size.height / image.height)
            val width = image.width * scale
            val height = image.height * scale
            val bounds = Rect.makeXYWH((size.width - width) / 2, (size.height - height) / 2, width, height)
            canvas.drawImageRect(image, bounds)
        }
    }

    override suspend fun load(descriptor: PlaybackDescriptor, playWhenReady: Boolean) {
        if (released) return
        // 先结束旧媒体，再释放它的 HTTP 转发与待绘制帧。重试会创建新的播放会话。
        mediaPlayer.controls().stop()
        loadGeneration++
        playbackTargetForLog = "${descriptor.kind} ${httpOriginForLog(descriptor.url)}"
        closeHttpRelay()
        clearFrame()
        playbackClock.reset()
        _state.value = PlayerState(live = descriptor.live)
        // VLC 在暂停起播时可能忽略定位。带时间的请求先准备并校准位置，再应用播放状态。
        pendingStart = descriptor.startPositionMs.takeIf { it > 0L && !descriptor.live }?.let { VlcStart(it, playWhenReady) }
        try {
            val url = descriptor.url
            val isHttp = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
            val needsRelay = isHttp && descriptor.headers.keys.any { it.lowercase() !in nativeHttpOptions }
            val relay = if (needsRelay) VlcHttpRelay(descriptor) else null
            httpRelay = relay
            val options = buildList {
                if (relay == null) {
                    descriptor.headers.forEach { (key, value) ->
                        nativeHttpOptions[key.lowercase()]?.let { add(":$it=$value") }
                    }
                }
                if (descriptor.startPositionMs > 0) {
                    add(":start-time=${descriptor.startPositionMs / 1000.0}")
                }
                if (!playWhenReady && pendingStart == null) add(":start-paused")
            }
            check(mediaPlayer.media().play(relay?.url ?: url, *options.toTypedArray()))
        } catch (cancelled: CancellationException) {
            pendingStart = null
            closeHttpRelay()
            throw cancelled
        } catch (error: Exception) {
            logFailure("Player/VLC", error) { "VLC 无法载入媒体 $playbackTargetForLog" }
            pendingStart = null
            closeHttpRelay()
            _state.update { it.copy(playing = false, buffering = false, error = "无法载入播放地址") }
        }
    }

    override fun play() {
        pendingStart = pendingStart?.copy(playWhenReady = true)
        mediaPlayer.controls().play()
    }

    override fun pause() {
        pendingStart?.let {
            pendingStart = it.copy(playWhenReady = false)
            return
        }
        mediaPlayer.controls().setPause(true)
    }

    override fun seekTo(positionMs: Long) {
        if (!state.value.seekable) return
        val position = positionMs.coerceAtLeast(0L)
        pendingStart?.let {
            pendingStart = it.copy(positionMs = position)
            return
        }
        mediaPlayer.controls().setTime(position)
        playbackClock.reset()
    }

    override fun setSpeed(speed: Float) {
        if (mediaPlayer.controls().setRate(speed)) {
            _state.update { it.copy(speed = speed) }
        }
    }

    override fun setVolume(volume: Float) {
        mediaPlayer.audio().setVolume((volume.coerceIn(0f, 1f) * 100).toInt())
    }

    override fun release() {
        if (released) return
        released = true
        runCatching { mediaPlayer.release() }
        runCatching { factory.release() }
        closeHttpRelay()
        clearFrame()
    }

    private fun closeHttpRelay() {
        httpRelay?.close()
        httpRelay = null
    }

    private fun clearFrame() {
        frameLock.withLock {
            pendingFrame = null
            frameBytes = ByteArray(0)
            frame?.close()
            frame = null
            _frameVersion.value++
        }
    }

    private companion object {
        val activePlaybackStates = setOf(State.OPENING, State.BUFFERING, State.PLAYING, State.PAUSED)
        val nativeHttpOptions = mapOf(
            "referer" to "http-referrer",
            "referrer" to "http-referrer",
            "user-agent" to "http-user-agent",
        )
    }
}

private data class PendingFrame(val width: Int, val height: Int, val pitch: Int)
private data class VlcStart(val positionMs: Long, val playWhenReady: Boolean)

/** VLC 初始化失败后的占位控制器。共享播放页从同一状态流显示错误。 */
class ErrorPlayerController(message: String) : PlayerController {
    private val _state = MutableStateFlow(PlayerState(error = message))
    override val state: StateFlow<PlayerState> = _state

    override suspend fun load(descriptor: PlaybackDescriptor, playWhenReady: Boolean) = Unit

    override fun play() = Unit

    override fun pause() = Unit

    override fun seekTo(positionMs: Long) = Unit

    override fun setSpeed(speed: Float) = Unit

    override fun setVolume(volume: Float) = Unit

    override fun release() = Unit
}
