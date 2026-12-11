package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
import dev.nihildigit.danmaku.DanmakuMode
import dev.nihildigit.danmaku.DanmakuOptions
import dev.nihildigit.danmaku.SmoothedDanmakuClock
import dev.nihildigit.danmaku.rememberDanmakuController
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive

private const val BASE_FONT_SIZE_SP = 25f
private const val MIN_RENDERER_OPACITY = 0.1f
private const val LIVE_LEAD_MS = 100L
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
    modifier: Modifier,
    settings: DanmakuSettings,
) {
    val visible = enabled && settings.visible && (comments.isNotEmpty() || stream != null)
    if (!visible && livePlaybackKey == null) return

    val fontScale = settings.scalePercent / 100f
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
    val renderer = if (visible) {
        rememberDanmakuController(
            clock = clock,
            options = DanmakuOptions(
                fontSizeSp = BASE_FONT_SIZE_SP * fontScale,
                opacity = opacity,
                scrollShowArea = settings.screenPercent / 100f,
                // 桌面跟随 Compose 的帧时钟，避免 144 Hz 等屏幕上出现不均匀的抽帧。
                frameRateCap = if (isDesktopPlatform) DanmakuFrameRateCap.DISPLAY else DanmakuFrameRateCap.FPS_60,
            ),
            baseTextStyle = TextStyle(fontWeight = FontWeight.Medium),
        )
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
    val mixedPool = remember(renderer, staticPool, stream) {
        if (stream != null && staticPool.isNotEmpty()) MixedDanmakuPool(staticPool) else null
    }

    LaunchedEffect(renderer, staticPool, mixedPool, discontinuity) {
        // 拖动或重试时从静态池恢复。实时弹幕只属于它到达时的那次播放。
        mixedPool?.reset()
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

    val streaming = state.started && !state.ended && state.error == null
    LaunchedEffect(renderer, mixedPool, streaming) {
        if (mixedPool == null || !streaming) return@LaunchedEffect
        // 无实时消息时也推进静态窗口，避免把弹幕加载进度绑在订阅更新频率上。
        while (isActive) {
            mixedPool.update(clock.positionMillis)?.let(renderer::setPool)
            delay(250)
        }
    }
    LaunchedEffect(renderer, stream, streaming, mixedPool) {
        if (stream == null || !streaming) return@LaunchedEffect
        var sequence = 0L
        stream.catch { error ->
            if (error is CancellationException) throw error
        }.collect { batch ->
            if (!clock.isPlaying) return@collect
            val position = clock.positionMillis
            val incoming = batch.filter { it.text.isNotBlank() }.map { comment ->
                renderComment(
                    id = "live:${comment.id.orEmpty()}:${sequence++}",
                    timeMs = position + LIVE_LEAD_MS,
                    mode = comment.mode,
                    color = comment.color,
                    size = comment.size,
                    text = comment.text,
                    fontScale = fontScale,
                )
            }
            if (incoming.isEmpty()) return@collect
            if (mixedPool == null) {
                incoming.forEach { renderer.appendNow(it) }
                renderer.trimBefore(position)
            } else {
                mixedPool.update(position, incoming)?.let(renderer::setPool)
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
private class MixedDanmakuPool(comments: List<Danmaku>) {
    private val sorted = comments.sortedBy { it.playTimeMillis }
    private val live = ArrayDeque<Danmaku>()
    private var anchor = Long.MIN_VALUE
    private var window = emptyList<Danmaku>()

    fun reset() {
        live.clear()
        anchor = Long.MIN_VALUE
    }

    fun update(position: Long, incoming: List<Danmaku> = emptyList()): List<Danmaku>? {
        val nextAnchor = position.coerceAtLeast(0L) / MIXED_WINDOW_STEP_MS * MIXED_WINDOW_STEP_MS
        if (anchor == nextAnchor && incoming.isEmpty()) return null
        if (anchor != nextAnchor) {
            anchor = nextAnchor
            val first = lowerBound(anchor - LIVE_WINDOW_MS)
            val end = lowerBound(anchor + LIVE_WINDOW_MS)
            window = sorted.subList(first, end)
        }
        while (live.firstOrNull()?.let { it.playTimeMillis < position - LIVE_WINDOW_MS } == true) {
            live.removeFirst()
        }
        live.addAll(incoming)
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
