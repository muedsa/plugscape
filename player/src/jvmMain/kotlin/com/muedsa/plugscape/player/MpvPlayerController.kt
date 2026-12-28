package com.muedsa.plugscape.player

import androidx.compose.ui.unit.IntSize
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToLong

/** 同一线程分派异步命令、处理事件和渲染。原生回调只通知线程有新的工作。 */
internal class MpvPlayerController(
    private val httpDebugEnabled: () -> Boolean = { false },
    private val playbackConfig: () -> DesktopPlaybackConfig? = { null },
) : PlayerController {
    private val dispatcher = Executors.newSingleThreadExecutor { work ->
        Thread(work, "Plugscape libmpv").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val disposed = AtomicBoolean(false)
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val wakeup = MpvWakeup { signals.trySend(Unit) }
    private val viewport = AtomicReference(IntSize.Zero)
    private val playbackClock = DesktopPlaybackClock()
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state
    private val _mediaInfo = MutableStateFlow(PlaybackMediaInfo())
    override val mediaInfo: StateFlow<PlaybackMediaInfo> = _mediaInfo
    internal val frames = MpvVideoFrames()

    private var session: MpvPlaybackSession? = null
    private var speed = 1f
    private var volume = 1f
    private var mediaOrigin = ""

    override val currentPositionMs: Long
        get() {
            val current = state.value
            val playing = current.playing && !current.buffering && !current.ended && current.error == null
            val estimated = playbackClock.positionAt(
                reportedMs = current.positionMs,
                playbackSpeed = current.speed,
                playing = playing,
                nowNanos = System.nanoTime(),
            )
            // 暂停时切换地址应沿用播放器报告的实际位置，避免沿用上一帧的外推值。
            return (if (playing) estimated else current.positionMs).coerceIn(0, current.durationMs ?: Long.MAX_VALUE)
        }

    init {
        scope.launch {
            for (ignored in signals) {
                if (disposed.get()) break
                session?.let { active ->
                    try {
                        readEvents(active)
                        active.renderFrame(viewport.get(), frames)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        fail(error)
                    } catch (error: LinkageError) {
                        fail(error)
                    }
                }
                // 视频连续出帧时 signals 可能一直可读，接收操作不会挂起。让同一线程上排队的
                // 播放、暂停及释放命令先执行，避免打开弹幕验证页后视频仍持续前进。
                yield()
            }
        }
    }

    fun resize(size: IntSize) {
        if (viewport.getAndSet(size) != size) signals.trySend(Unit)
    }

    override suspend fun load(descriptor: PlaybackDescriptor, playWhenReady: Boolean) {
        if (disposed.get()) return
        withContext(dispatcher) {
            if (disposed.get()) return@withContext
            _mediaInfo.value = PlaybackMediaInfo()
            closeSession()
            playbackClock.reset()
            mediaOrigin = "${descriptor.kind} ${httpOriginForLog(descriptor.url)}"
            _state.value = PlayerState(live = descriptor.live, buffering = true, speed = speed, playWhenReady = playWhenReady)

            try {
                // 每次载入独立会话，备用地址和重试不继承上一条流的事件、请求头或缓冲区。
                val active = MpvPlaybackSession.open(
                    DesktopMpv.library, descriptor, playWhenReady, speed, volume, wakeup, httpDebugEnabled, playbackConfig(),
                )
                session = active
                currentCoroutineContext().ensureActive()
                if (disposed.get()) {
                    closeSession()
                    return@withContext
                }
                active.command(MpvCommand.LOAD, active.playUrl, "replace")
                signals.trySend(Unit)
            } catch (cancelled: CancellationException) {
                closeSession()
                throw cancelled
            } catch (error: Exception) {
                fail(error)
            } catch (error: LinkageError) {
                fail(error)
            }
        }
    }

    override fun play() = control { active ->
        if (state.value.ended && state.value.seekable) {
            active?.command(MpvCommand.SEEK, "0", "absolute+exact")
        }
        active?.command(MpvCommand.PAUSE, "pause", "no")
    }

    override fun pause() = control { active ->
        active?.command(MpvCommand.PAUSE, "pause", "yes")
    }

    override fun seekTo(positionMs: Long) = control { active ->
        if (active != null && state.value.seekable) {
            active.command(MpvCommand.SEEK, (positionMs.coerceAtLeast(0L) / 1000.0).toString(), "absolute+exact")
        }
    }

    override fun setSpeed(speed: Float) = control { active ->
        if (speed in 0.01f..100f) {
            active?.command(MpvCommand.SPEED, "speed", speed.toString())
            // 设置异步生效，快速切换流时新会话也应从用户已经选择的倍速开始。
            this.speed = speed
        }
    }

    override fun setVolume(volume: Float) = control { active ->
        if (volume.isFinite()) {
            val ratio = volume.coerceIn(0f, 1f)
            active?.command(MpvCommand.VOLUME, "volume", (ratio * 100).toString())
            this.volume = ratio
        }
    }

    override fun release() {
        if (!disposed.compareAndSet(false, true)) return
        scope.launch {
            try {
                closeSession()
            } finally {
                signals.close()
                scope.cancel()
                dispatcher.close()
            }
        }
    }

    private fun control(change: (MpvPlaybackSession?) -> Unit) {
        if (disposed.get()) return
        scope.launch {
            if (disposed.get()) return@launch
            try {
                change(session)
            } catch (error: Exception) {
                logMpvFailure(error, "执行播放控制失败")
            }
        }
    }

    private fun readEvents(active: MpvPlaybackSession) {
        var next = state.value
        var nextInfo = mediaInfo.value
        while (!disposed.get()) {
            // mpv 事件的数据仅可使用到下一次 wait_event。此处只把读出的 Kotlin 值保存到状态。
            val event = MpvEvent(active.api.mpv_wait_event(active.handle, 0.0))
            when (event.eventId) {
                MpvEvent.NONE -> break
                MpvEvent.SHUTDOWN -> error("mpv 会话已结束")
                MpvEvent.GET_PROPERTY_REPLY -> if (event.replyUserData == ExternalAudioCheckId && !next.ended) {
                    val value = event.data?.let(::MpvPropertyValue)
                    if (event.error < 0 || value?.format != 6 || value.data?.hasExternalAudioTrack() != true) {
                        throw MpvUnavailable("独立音频轨道不可用")
                    }
                }
                MpvEvent.COMMAND_REPLY -> {
                    if (event.error >= 0) continue
                    val command = MpvCommand.entries.getOrNull((event.replyUserData - 1).toInt()) ?: continue
                    if (command == MpvCommand.LOAD) active.api.checkStatus(event.error, command.label)
                    logFailure("Player/mpv") {
                        "${command.label}失败（${event.error}，${active.api.mpv_error_string(event.error)}），媒体 $mediaOrigin"
                    }
                }
                MpvEvent.END_FILE -> {
                    val data = requireNotNull(event.data)
                    // mpv_event_end_file 的前两个字段是 reason 和 error。
                    when (data.getInt(0)) {
                        0 -> {
                            // 已开始的 HTTP 直播读到 EOF 表示该连接结束，尝试重新走实时窗口。
                            if (next.live && active.httpStream && active.fileLoaded) {
                                throw MpvNativeFailure("直播连接已结束", PlaybackRecovery.LIVE_EDGE)
                            }
                            next = next.markEnded()
                        }
                        4 -> {
                            // 有些 libmpv 构建能打开 HTTP 连接，但没有对应的清单解析器（例如 Smooth Streaming）。
                            // 格式不受支持时无需重试相同地址，保留界面的手动换源入口。
                            val status = data.getInt(4)
                            if (status == MPV_ERROR_UNKNOWN_FORMAT || status == MPV_ERROR_UNSUPPORTED) {
                                throw MpvUnavailable("当前 libmpv 无法播放此媒体格式，请尝试其他播放地址")
                            }
                            // libmpv 只提供结束原因和原生错误码。仅为已建立的 HTTP 媒体流尝试恢复。
                            val recovery = if (active.httpStream && active.fileLoaded) {
                                if (next.live) PlaybackRecovery.LIVE_EDGE else PlaybackRecovery.RESUME_POSITION
                            } else null
                            active.api.checkStatus(status, "播放", recovery)
                        }
                        else -> active.fileLoaded = false
                    }
                }
                MpvEvent.FILE_LOADED -> {
                    active.fileLoaded = true
                    next = next.copy(started = true)
                    active.checkExternalAudio()
                }
                MpvEvent.PLAYBACK_RESTART -> {
                    // FILE_LOADED 只表示打开了文件。首帧准备完成（包括暂停预载）后才允许开始起播计时。
                    active.prepared = true
                    playbackClock.reset()
                }
                MpvEvent.PROPERTY_CHANGE -> {
                    val index = (event.replyUserData - 1).toInt()
                    val value = event.data?.let(::MpvPropertyValue)
                    val property = MpvProperty.entries.getOrNull(index)
                    if (property != null) {
                        val data = value?.data?.takeIf { value.format == property.format }
                        next = active.readProperty(property, data, next)
                    } else {
                        val infoProperty = MpvMediaInfoProperty.entries.getOrNull(index - MpvProperty.entries.size)
                            ?: continue
                        val data = value?.data?.takeIf { value.format == infoProperty.format }
                        nextInfo = infoProperty.read(nextInfo, data)
                    }
                }
            }
        }
        // FFmpeg 找不到 KID 时可能只返回 EOF，容器仍有宽高和编码信息。等本批属性事件处理完，
        // 再根据视频输出是否真的建立过判断，避免自动退出播放页并把解码失败记成已看完。
        if (next.ended && active.clearKeyVideo && !active.videoOutputSeen && nextInfo.video.codec != null) {
            throw MpvUnavailable("加密视频未能解码，请检查 ClearKey 密钥、KID 和 FFmpeg 版本")
        }
        val buffering = (!active.fileLoaded || active.waitingForCache || active.seeking) && !next.ended
        _state.value = next.copy(
            playing = active.fileLoaded && !active.paused && !next.ended,
            buffering = buffering,
            ready = active.prepared && !buffering && !next.ended,
            playWhenReady = !active.paused && !next.ended,
        )
        _mediaInfo.value = nextInfo
    }

    private fun fail(error: Throwable) {
        logMpvFailure(error, "桌面播放失败")
        val recovery = (error as? MpvNativeFailure)?.recovery
        closeSession()
        _state.value = state.value.copy(
            playing = false,
            buffering = false,
            ready = false,
            ended = false,
            recovery = recovery,
            error = (error as? MpvUnavailable)?.message ?: "视频播放失败",
        )
    }

    private fun logMpvFailure(error: Throwable, action: String) {
        logFailure("Player/mpv", error) {
            val detail = when (error) {
                is MpvNativeFailure, is MpvUnavailable -> "，${error.message}"
                else -> ""
            }
            "$action，媒体 $mediaOrigin$detail"
        }
    }

    private fun closeSession() {
        val previous = session
        session = null
        try {
            previous?.close()
        } finally {
            frames.clear()
        }
    }
}

private const val ExternalAudioCheckId = 1L

private enum class MpvCommand(val commandName: String, val label: String) {
    LOAD("loadfile", "载入媒体"),
    SEEK("seek", "跳转播放位置"),
    PAUSE("set", "切换暂停状态"),
    SPEED("set", "设置播放速度"),
    VOLUME("set", "设置音量"),
}

private enum class MpvProperty(val propertyName: String, val format: Int) {
    // 格式值来自 client.h：3 为 flag，4 为 int64，5 为 double。
    POSITION("time-pos", 5),
    DURATION("duration", 5),
    SPEED("speed", 5),
    PAUSE("pause", 3),
    SEEKABLE("seekable", 3),
    CACHE("paused-for-cache", 3),
    SEEKING("seeking", 3),
    EOF("eof-reached", 3),
    WIDTH("dwidth", 4),
    HEIGHT("dheight", 4),
    VIDEO_OUTPUT("vo-configured", 3),
}

private class MpvPlaybackSession(
    val api: LibMpv,
    val handle: Pointer,
    private val context: Pointer,
    private val openGl: MpvOpenGlRenderer?,
    private val shadersActive: Boolean,
    private val relays: List<PlaybackHttpRelay>,
    private val requiresExternalAudio: Boolean,
    val clearKeyVideo: Boolean,
    val httpStream: Boolean,
    val playUrl: String,
    var paused: Boolean,
) : AutoCloseable {
    var fileLoaded = false
    var prepared = false
    var waitingForCache = false
    var seeking = false
    var videoOutputSeen = false
        private set
    private var videoWidth = 0
    private var videoHeight = 0
    private var target: MpvRenderTarget? = null
    private var needsFrame = true

    fun command(command: MpvCommand, vararg arguments: String) {
        // 渲染线程不能同步等待 mpv 核心，否则核心可能正在等这一线程取帧。
        val args = StringArray(arrayOf(command.commandName, *arguments), "UTF-8")
        api.checkStatus(api.mpv_command_async(handle, command.ordinal + 1L, args), command.label)
    }

    fun checkExternalAudio() {
        if (!requiresExternalAudio) return
        // 音轨打开失败时 libmpv 仍可能准备好视频。检查已加载的轨道，避免把声卡不可用误认为音频源失败。
        val status = api.mpv_get_property_async(handle, ExternalAudioCheckId, "track-list", 6)
        api.checkStatus(status, "检查独立音轨")
    }

    fun readProperty(property: MpvProperty, data: Pointer?, current: PlayerState): PlayerState {
        return when (property) {
            MpvProperty.POSITION -> {
                val position = data.secondsToMillis()
                if (current.ended || position == null) current else current.copy(positionMs = position)
            }
            MpvProperty.DURATION -> current.copy(durationMs = data.secondsToMillis()?.takeIf { it > 0L })
            MpvProperty.SPEED -> current.copy(speed = data?.getDouble(0)?.toFloat() ?: current.speed)
            MpvProperty.SEEKABLE -> current.copy(seekable = data?.getInt(0) == 1)
            MpvProperty.EOF -> when (data?.getInt(0)) {
                1 -> current.markEnded()
                0 -> current.copy(ended = false)
                else -> current
            }
            MpvProperty.PAUSE -> {
                paused = data?.getInt(0)?.let { it != 0 } ?: paused
                current
            }
            MpvProperty.CACHE -> {
                waitingForCache = data?.getInt(0) == 1
                current
            }
            MpvProperty.SEEKING -> {
                seeking = data?.getInt(0) == 1
                current
            }
            MpvProperty.WIDTH -> {
                videoWidth = data?.getLong(0)?.toInt() ?: 0
                current
            }
            MpvProperty.HEIGHT -> {
                videoHeight = data?.getLong(0)?.toInt() ?: 0
                current
            }
            MpvProperty.VIDEO_OUTPUT -> {
                // 关闭输出、跳转和切换画质都可能暂时变为 false，仅在创建新播放会话时清零。
                if (data?.getInt(0) == 1) videoOutputSeen = true
                current
            }
        }
    }

    fun renderFrame(viewport: IntSize, frames: MpvVideoFrames) {
        // 更新事件可能先于视频尺寸到达。等目标尺寸可用再绘制，也支持暂停时调整窗口。
        if (api.mpv_render_context_update(context) and 1L != 0L) needsFrame = true
        val size = mpvFrameSize(IntSize(videoWidth, videoHeight), viewport, allowUpscale = shadersActive) ?: return
        if (target?.size != size) {
            target?.close()
            target = null
            target = MpvRenderTarget(size)
            needsFrame = true
        }
        if (needsFrame) {
            val output = requireNotNull(target)
            if (openGl != null) {
                openGl.render(output)
            } else {
                api.checkStatus(api.mpv_render_context_render(context, output.softwareParams), "渲染视频帧")
            }
            needsFrame = false
            frames.offer(output)
        }
    }

    override fun close() {
        try {
            api.mpv_set_wakeup_callback(handle, null, null)
            api.mpv_render_context_set_update_callback(context, null, null)
        } finally {
            try {
                if (openGl != null) openGl.close() else api.mpv_render_context_free(context)
            } finally {
                try {
                    // 退出或切源时先中断视频和独立音轨的回环请求，避免原生销毁等待上游正文超时。
                    relays.forEach(PlaybackHttpRelay::close)
                } finally {
                    try {
                        api.mpv_terminate_destroy(handle)
                    } finally {
                        target?.close()
                    }
                }
            }
        }
    }

    companion object {
        suspend fun open(
            api: LibMpv,
            descriptor: PlaybackDescriptor,
            playWhenReady: Boolean,
            speed: Float,
            volume: Float,
            wakeup: MpvWakeup,
            httpDebugEnabled: () -> Boolean,
            playbackConfig: DesktopPlaybackConfig?,
        ): MpvPlaybackSession {
            val relays = mutableListOf<PlaybackHttpRelay>()
            fun playbackUrl(source: PlaybackDescriptor): String {
                // 每路流保留自己的一组请求头和 Range 转发。调试模式也转发未指定请求头的请求。
                if (!source.url.isHttpStream() || (source.headers.isEmpty() && !httpDebugEnabled())) return source.url
                return PlaybackHttpRelay(source, httpDebugEnabled).also(relays::add).url
            }
            var handle: Pointer? = null
            var context: Pointer? = null
            var openGl: MpvOpenGlRenderer? = null
            try {
                val clearKeyOptions = descriptor.mpvClearKeyOptions()
                val videoUrl = playbackUrl(descriptor)
                val audio = descriptor.audio
                val audioUrl = audio?.let { playbackUrl(PlaybackDescriptor(it.url, it.kind, it.headers)) }
                val player = requireNotNull(api.mpv_create())
                handle = player
                val options = mapOf(
                    "config" to "no", "load-scripts" to "no", "ytdl" to "no",
                    "vo" to "libmpv", "hwdec" to "no", "terminal" to "no", "osc" to "no", "osd-level" to "0",
                    // 点播结束时保留最后一帧，直播结束后让 libmpv 发出断流事件。
                    "idle" to "yes", "keep-open" to if (descriptor.live) "no" else "yes",
                    "pause" to if (playWhenReady) "no" else "yes",
                    "speed" to speed.toString(), "volume" to (volume * 100).toString(),
                )
                for ((name, value) in options) {
                    api.checkStatus(api.mpv_set_option_string(player, name, value), "配置 $name")
                }
                if (clearKeyOptions != null) {
                    // 设置在本次播放独占的原生句柄上。错误提示只含操作名，绝不输出选项值。
                    val status = api.mpv_set_option_string(player, "demuxer-lavf-o", clearKeyOptions)
                    if (status < 0) throw MpvUnavailable("当前 libmpv 无法设置 CENC 解密选项")
                }
                audioUrl?.let { api.setAudioFile(player, it) }
                if (descriptor.startPositionMs > 0 && !descriptor.live) {
                    val position = (descriptor.startPositionMs / 1000.0).toString()
                    api.checkStatus(api.mpv_set_option_string(player, "start", position), "设置起播位置")
                }
                api.checkStatus(api.mpv_initialize(player), "初始化 mpv")
                for (property in MpvProperty.entries) {
                    if (property == MpvProperty.VIDEO_OUTPUT && descriptor.drm == null) continue
                    val id = property.ordinal + 1L
                    val status = api.mpv_observe_property(player, id, property.propertyName, property.format)
                    api.checkStatus(status, "观察 ${property.propertyName}")
                }
                // 格式字段随轨道或解码参数改变。缺少可选属性时，对应信息保持为空。
                MpvMediaInfoProperty.entries.forEachIndexed { index, property ->
                    val id = MpvProperty.entries.size + index + 1L
                    api.mpv_observe_property(player, id, property.propertyName, property.format)
                }
                if (playbackConfig?.settings?.hardwareDecoding == true) {
                    openGl = runCatchingCancellable { MpvOpenGlRenderer.open(api, player) }.getOrElse { failure ->
                        if (failure !is Exception && failure !is LinkageError) throw failure
                        logFailure("Player/mpv", failure) { "OpenGL 渲染器初始化失败，改用软件解码和渲染" }
                        null
                    }
                }
                val renderContext = openGl?.context ?: Memory(3).use { type ->
                    type.setString(0, "sw")
                    val result = PointerByReference()
                    // 1 是 render.h 中的 MPV_RENDER_PARAM_API_TYPE。
                    api.checkStatus(api.mpv_render_context_create(result, player, mpvRenderParams(1 to type)), "创建软件渲染器")
                    requireNotNull(result.value)
                }
                context = renderContext
                var shadersActive = false
                if (openGl != null && playbackConfig != null) {
                    // copy 模式由 libmpv 按平台选择硬解码器，免去驱动解码表面与 OpenGL 的共享要求。
                    api.checkStatus(api.mpv_set_property_string(player, "hwdec", "auto-copy"), "启用硬件解码")
                    shadersActive = applyShaderFiles(api, player, playbackConfig)
                }
                api.mpv_set_wakeup_callback(player, wakeup, null)
                api.mpv_render_context_set_update_callback(renderContext, wakeup, null)
                return MpvPlaybackSession(
                    api, player, renderContext, openGl, shadersActive, relays,
                    requiresExternalAudio = audioUrl != null,
                    clearKeyVideo = descriptor.drm != null,
                    httpStream = descriptor.url.isHttpStream() || audio?.url?.isHttpStream() == true,
                    playUrl = videoUrl,
                    paused = !playWhenReady,
                )
            } catch (error: Throwable) {
                try {
                    try {
                        if (openGl != null) openGl.close() else context?.let(api::mpv_render_context_free)
                    } finally {
                        handle?.let(api::mpv_terminate_destroy)
                    }
                } finally {
                    relays.forEach(PlaybackHttpRelay::close)
                }
                throw error
            }
        }

        private fun applyShaderFiles(api: LibMpv, player: Pointer, config: DesktopPlaybackConfig): Boolean {
            val fileNames = config.settings.shaderFiles
            if (fileNames.isEmpty()) return false
            return try {
                api.setShaderFiles(player, config.resolveShaderFiles(fileNames))
                true
            } catch (failure: IllegalArgumentException) {
                // 保存后移走任一文件时，跳过整组着色器并继续播放。
                logFailure("Player/mpv", failure) { "无法读取已配置的 GLSL 着色器，${failure.message}" }
                false
            } catch (failure: MpvNativeFailure) {
                logFailure("Player/mpv", failure) { "无法应用 GLSL 着色器，${failure.message}" }
                false
            }
        }
    }
}

private fun String.isHttpStream(): Boolean = startsWith("https://", ignoreCase = true) || startsWith("http://", ignoreCase = true)

private fun Pointer?.secondsToMillis(): Long? =
    this?.getDouble(0)?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it * 1000).roundToLong() }

private fun PlayerState.markEnded(): PlayerState =
    copy(ended = true, positionMs = maxOf(positionMs, durationMs ?: 0L))
