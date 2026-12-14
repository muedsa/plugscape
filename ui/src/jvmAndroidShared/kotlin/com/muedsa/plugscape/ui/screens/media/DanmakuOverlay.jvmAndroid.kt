package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.player.PlayerController
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import com.muedsa.plugscape.ui.components.isDesktopPlatform
import dev.nihildigit.danmaku.Danmaku
import dev.nihildigit.danmaku.DanmakuClock
import dev.nihildigit.danmaku.DanmakuFrameRateCap
import dev.nihildigit.danmaku.DanmakuLayer
import dev.nihildigit.danmaku.DanmakuLayoutConfig
import dev.nihildigit.danmaku.DanmakuMode
import dev.nihildigit.danmaku.DanmakuOptions
import dev.nihildigit.danmaku.DanmakuTextSize
import dev.nihildigit.danmaku.DanmakuViewport
import dev.nihildigit.danmaku.SmoothedDanmakuClock
import dev.nihildigit.danmaku.rememberDanmakuController
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive

private const val BASE_FONT_SIZE_SP = 25f
private const val MIN_RENDERER_OPACITY = 0.1f
private const val LIVE_WINDOW_MS = 15_000L
private const val MIXED_WINDOW_STEP_MS = 5_000L

/** 入队和绘制共用选定的弹幕时钟与轨道。关闭覆盖层会同时停止绘制和实时订阅。 */
@Composable
internal actual fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    stream: Flow<List<LiveDanmakuComment>>?,
    player: PlayerController,
    state: PlayerState,
    livePlaybackKey: Any?,
    discontinuity: Int,
    enabled: Boolean,
    preparing: Boolean,
    modifier: Modifier,
    settings: DanmakuSettings,
) {
    val visible = enabled && settings.visible && (comments.isNotEmpty() || stream != null)
    val fontScale = settings.scalePercent / 100f
    // 订阅只跟随来源，预缓冲时就接收首批弹幕。手动验证另一来源、静态弹幕迟到或画布变化均不重连。
    val queue = remember(stream, discontinuity, visible) {
        if (stream != null && visible) LiveDanmakuQueue() else null
    }
    val receiving by rememberUpdatedState(queue?.takeIf { preparing || state.isDanmakuPlaying })
    val currentScale by rememberUpdatedState(fontScale)
    LaunchedEffect(stream) {
        var sequence = 0L
        stream?.collect { batch ->
            val target = receiving ?: return@collect
            for (comment in batch) {
                if (comment.text.isBlank()) continue
                target.offer(
                    renderComment(
                        id = "live:${comment.id.orEmpty()}:${sequence++}",
                        timeMs = 0L, // 预缓冲阶段尚无可靠的播放位置，在实际出队时打时间戳。
                        mode = comment.mode,
                        color = comment.color,
                        size = comment.size,
                        text = comment.text,
                        fontScale = currentScale,
                    ),
                )
            }
        }
    }
    if (!visible && livePlaybackKey == null) return

    val opacity = settings.opacityPercent / 100f

    val clock = remember(player, livePlaybackKey) {
        if (livePlaybackKey != null) {
            LiveDanmakuClock()
        } else {
            val playbackClock = object : DanmakuClock {
                override val positionMillis: Long get() = player.currentPositionMs
                override val isPlaying: Boolean get() = player.state.value.isDanmakuPlaying
                override val playbackSpeed: Float get() = player.state.value.speed
            }
            if (isDesktopPlatform) SmoothedDanmakuClock(playbackClock) else playbackClock
        }
    }
    val options = DanmakuOptions(
        fontSizeSp = BASE_FONT_SIZE_SP * fontScale,
        opacity = opacity,
        scrollShowArea = settings.screenPercent / 100f,
        // 桌面跟随 Compose 的帧时钟，避免 144 Hz 等屏幕上出现不均匀的抽帧。
        frameRateCap = if (isDesktopPlatform) DanmakuFrameRateCap.DISPLAY else DanmakuFrameRateCap.FPS_60,
    )
    val textStyle = TextStyle(fontWeight = FontWeight.Medium)
    val renderer = if (visible) {
        rememberDanmakuController(clock = clock, options = options, baseTextStyle = textStyle)
    } else null
    if (clock is LiveDanmakuClock) {
        val currentRenderer by rememberUpdatedState(renderer)
        LaunchedEffect(player, clock) {
            // 先跟踪直播状态。弹幕尚未返回或用户关闭显示时，仍要累计播放时间和记录缓冲。
            player.state.collect { playback ->
                if (clock.update(playback)) currentRenderer?.notifyChanged()
            }
        }
    }
    if (renderer == null) return

    val staticPool = remember(comments, fontScale) {
        comments.mapIndexedNotNull { index, comment ->
            if (comment.timeMs < 0 || comment.text.isBlank()) null else renderComment(
                id = "static:${comment.id.orEmpty()}:$index",
                timeMs = comment.timeMs,
                mode = comment.mode,
                color = comment.color,
                size = comment.size,
                text = comment.text,
                fontScale = fontScale,
            )
        }
    }
    val mixedPool = remember(renderer, stream, discontinuity) {
        if (stream != null) MixedDanmakuPool() else null
    }

    LaunchedEffect(renderer, staticPool, mixedPool, discontinuity) {
        // 拖动和重试会重建混合池。迟到的静态结果按当前时钟接入，保留仍在屏幕上滚动的实时弹幕。
        mixedPool?.replaceStatic(staticPool)
        renderer.setPool(mixedPool?.update(clock.positionMillis) ?: staticPool)
        renderer.notifyDiscontinuity()
    }
    if (clock !is LiveDanmakuClock) {
        LaunchedEffect(renderer, state.playing, state.buffering, state.ended, state.error) {
            renderer.notifyDiscontinuity()
        }
        LaunchedEffect(renderer, state.speed) {
            renderer.notifyChanged()
        }
    }

    val playing = state.isDanmakuPlaying
    LaunchedEffect(renderer, mixedPool, playing, staticPool.isNotEmpty()) {
        if (mixedPool == null || !playing || staticPool.isEmpty()) return@LaunchedEffect
        // 无实时消息时也推进静态窗口，避免把弹幕加载进度绑在订阅更新频率上。
        while (isActive) {
            mixedPool.update(clock.positionMillis)?.let(renderer::setPool)
            delay(250)
        }
    }
    var canvas by remember { mutableStateOf(IntSize.Zero) }
    if (queue != null && mixedPool != null) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        // 使用扣除上下留白后的实际画布，与 tdanmaku 共用轨道规则和字体。试排只处理实时消息。
        val scheduler = remember(renderer, density, canvas, discontinuity) {
            options.density.createScheduler(
                DanmakuLayoutConfig(
                    canvasWidthPx = canvas.width.toFloat(),
                    canvasHeightPx = canvas.height.toFloat(),
                    trackHeightPx = options.fontSizeSp * density.density * density.fontScale * options.lineHeightRatio,
                    viewport = DanmakuViewport.topAnchored(options.scrollShowArea),
                    scrollDurationMillis = options.scrollDurationMillis,
                ),
            )
        }
        LaunchedEffect(queue, scheduler, playing, preparing, mixedPool) {
            if (!playing) {
                if (!preparing) queue.clear()
                return@LaunchedEffect
            }
            if (canvas == IntSize.Zero) return@LaunchedEffect
            while (isActive) {
                queue.awaitPending()
                if (!clock.isPlaying) {
                    delay(32)
                    continue
                }
                val position = clock.positionMillis
                val incoming = queue.drain(position, scheduler) { item ->
                    val fontSize = item.fontSize?.toFloat() ?: options.fontSizeSp
                    val size = measurer.measure(item.text, style = textStyle.copy(fontSize = fontSize.sp)).size
                    DanmakuTextSize(size.width.toFloat(), size.height.toFloat())
                }
                if (incoming.isNotEmpty()) {
                    mixedPool.appendLive(position, incoming)
                    if (mixedPool.hasStatic) {
                        mixedPool.update(position, force = true)?.let(renderer::setPool)
                    } else {
                        incoming.forEach { renderer.appendNow(it) }
                        renderer.trimBefore(position)
                    }
                }
                // 仅有待发消息时轮询空轨，避免为每条弹幕启动延迟协程。
                if (queue.hasPending) delay(100)
            }
        }
    }

    BoxWithConstraints(modifier = modifier) {
        // 先扣除上下留白再测量弹幕画布，底部固定弹幕也随画布上移。裁剪限制在留白后的画布内。
        val canvasModifier = Modifier
            .padding(
                top = maxHeight * (settings.insetTopPercent / 100f),
                bottom = maxHeight * (settings.insetBottomPercent / 100f),
            )
            .onSizeChanged { canvas = it }
            .clipToBounds()
        // 绘制库最低采用 10% 不透明度，更低的值由 Compose 图层补足。
        val layerModifier = if (opacity < MIN_RENDERER_OPACITY) {
            canvasModifier.alpha(opacity / MIN_RENDERER_OPACITY)
        } else canvasModifier
        DanmakuLayer(controller = renderer, modifier = layerModifier)
    }
}

/**
 * 静态弹幕只排序一次。合并时只取附近的评论，保留足够长的历史供渲染器恢复轨道；
 * 静态与实时数据仍由同一个渲染器避让。
 */
internal class MixedDanmakuPool {
    private var sorted = emptyList<Danmaku>()
    val hasStatic get() = sorted.isNotEmpty()
    private val live = ArrayDeque<Danmaku>()
    private var anchor = Long.MIN_VALUE
    private var window = emptyList<Danmaku>()

    fun replaceStatic(comments: List<Danmaku>) {
        sorted = comments.sortedBy { it.playTimeMillis }
        anchor = Long.MIN_VALUE
    }

    fun appendLive(position: Long, incoming: List<Danmaku>) {
        trimLive(position)
        live.addAll(incoming)
    }

    private fun trimLive(position: Long) {
        while (live.firstOrNull()?.let { it.playTimeMillis < position - LIVE_WINDOW_MS } == true) {
            live.removeFirst()
        }
    }

    fun update(position: Long, force: Boolean = false): List<Danmaku>? {
        val nextAnchor = position.coerceAtLeast(0L) / MIXED_WINDOW_STEP_MS * MIXED_WINDOW_STEP_MS
        if (anchor == nextAnchor && !force) return null
        if (anchor != nextAnchor) {
            anchor = nextAnchor
            val first = lowerBound(anchor - LIVE_WINDOW_MS)
            val end = lowerBound(anchor + LIVE_WINDOW_MS)
            window = sorted.subList(first, end)
        }
        trimLive(position)
        return window + live
    }

    private fun lowerBound(position: Long): Int {
        var first = 0
        var end = sorted.size
        while (first < end) {
            val middle = first + (end - first) / 2
            if (sorted[middle].playTimeMillis < position) first = middle + 1 else end = middle
        }
        return first
    }
}

private fun renderComment(
    id: String,
    timeMs: Long,
    mode: String,
    color: Int,
    size: Int?,
    text: String,
    fontScale: Float,
): Danmaku = Danmaku(
    id = id,
    playTimeMillis = timeMs,
    mode = when (mode) {
        "top" -> DanmakuMode.TOP
        "bottom" -> DanmakuMode.BOTTOM
        else -> DanmakuMode.SCROLL
    },
    color = color and 0xFFFFFF,
    text = text,
    // 渲染器的单条字号为整数 sp。缩小后的有效字号至少为 1 sp。
    fontSize = size?.takeIf { it > 0 }?.let { (it * fontScale).roundToInt().coerceAtLeast(1) },
)
