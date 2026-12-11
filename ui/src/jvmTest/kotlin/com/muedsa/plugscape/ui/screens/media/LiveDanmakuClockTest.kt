package com.muedsa.plugscape.ui.screens.media

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import com.muedsa.plugscape.player.PlaybackMediaInfo
import com.muedsa.plugscape.player.PlayerController
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class LiveDanmakuClockTest {
    private var nowNanos = 10_000_000_000L
    private val clock = LiveDanmakuClock { nowNanos }
    private val playing = PlayerState(live = true, started = true, playing = true, positionMs = 90_000L)

    @Test
    fun overlayTracksLivePlaybackEvenWhenHiddenAndWithoutComments() = runBlocking {
        val player = object : PlayerController {
            override val state = MutableStateFlow(playing)
            override val mediaInfo = MutableStateFlow(PlaybackMediaInfo())
            override suspend fun load(descriptor: PlaybackDescriptor, playWhenReady: Boolean) = Unit
            override fun play() = Unit
            override fun pause() = Unit
            override fun seekTo(positionMs: Long) = Unit
            override fun setSpeed(speed: Float) = Unit
            override fun setVolume(volume: Float) = Unit
            override fun release() = Unit
        }
        val recomposer = Recomposer(coroutineContext)
        // 隐藏覆盖层时只运行时钟观察，不需要建立弹幕画布。
        val applier = object : AbstractApplier<Unit>(Unit) {
            override fun insertTopDown(index: Int, instance: Unit) = error("隐藏的弹幕层不应绘制")
            override fun insertBottomUp(index: Int, instance: Unit) = error("隐藏的弹幕层不应绘制")
            override fun remove(index: Int, count: Int) = Unit
            override fun move(from: Int, to: Int, count: Int) = Unit
            override fun onClear() = Unit
        }
        val composition = Composition(applier, recomposer)
        try {
            composition.setContent {
                DanmakuOverlay(
                    comments = emptyList(),
                    stream = null,
                    player = player,
                    state = playing,
                    livePlaybackKey = player,
                    discontinuity = 0,
                    enabled = false,
                )
            }
            assertEquals(1, withTimeout(5_000) { player.state.subscriptionCount.first { it == 1 } })
        } finally {
            composition.dispose()
            recomposer.cancel()
        }
    }

    @Test
    fun progressesIndependentlyOfTheSlidingPlaybackWindow() {
        clock.update(playing)
        assertEquals(0L, clock.positionMillis)

        nowNanos += 400_000_000L
        assertFalse(clock.update(playing.copy(positionMs = 32_000L)))
        assertEquals(400L, clock.positionMillis)

        nowNanos += 600_000_000L
        assertFalse(clock.update(playing.copy(positionMs = 120_000L)))
        assertEquals(1_000L, clock.positionMillis)
    }

    @Test
    fun freezesWhilePlaybackCannotPresentDanmaku() {
        val stoppedStates = listOf(
            playing.copy(buffering = true),
            playing.copy(playing = false),
            playing.copy(error = "断流"),
            playing.copy(ended = true),
        )
        for (stoppedState in stoppedStates) {
            clock.update(playing)
            nowNanos += 100_000_000L
            val position = clock.positionMillis

            clock.update(stoppedState)
            nowNanos += 1_000_000_000L
            assertFalse(clock.isPlaying)
            assertEquals(position, clock.positionMillis)

            clock.update(playing)
            nowNanos += 100_000_000L
            assertTrue(clock.isPlaying)
            assertEquals(position + 100L, clock.positionMillis)
        }
    }

    @Test
    fun appliesSpeedChangesFromTheirAnchorAndKeepsSubmillisecondPrecision() {
        clock.update(playing)
        nowNanos += 100_000_000L
        clock.update(playing.copy(speed = 2f))
        assertEquals(100L, clock.positionMillis)

        nowNanos += 80_750_000L
        assertEquals(261L, clock.positionMillis)
        assertEquals(261L, clock.positionAtFrame(nowNanos))
        assertEquals(261.5, clock.precisePositionAtFrame(nowNanos))
    }

    @Test
    fun samplesLivePositionWhenTheFrameClockUsesAnotherOrigin() {
        clock.update(playing)
        nowNanos += 800_750_000L

        // 桌面帧时间的起点可以早于或晚于直播计时，绘制位置应与入队的时间轴一致。
        for (frameTimeNanos in listOf(nowNanos - 5_000_000_000L, nowNanos + 5_000_000_000L)) {
            assertEquals(800L, clock.positionAtFrame(frameTimeNanos))
            assertEquals(800.75, clock.precisePositionAtFrame(frameTimeNanos))
        }
    }
}
