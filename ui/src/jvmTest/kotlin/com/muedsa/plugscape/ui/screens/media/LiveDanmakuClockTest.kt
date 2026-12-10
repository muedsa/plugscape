package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.player.PlayerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveDanmakuClockTest {
    private var nowNanos = 10_000_000_000L
    private val clock = LiveDanmakuClock { nowNanos }
    private val playing = PlayerState(live = true, started = true, playing = true, positionMs = 90_000L)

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
    fun appliesSpeedChangesFromTheirAnchorAndUsesFrameTime() {
        clock.update(playing)
        nowNanos += 100_000_000L
        clock.update(playing.copy(speed = 2f))
        assertEquals(100L, clock.positionMillis)

        nowNanos += 80_750_000L
        assertEquals(261L, clock.positionMillis)
        val frameTimeNanos = nowNanos - 500_000L
        assertEquals(260L, clock.positionAtFrame(frameTimeNanos))
        assertEquals(260.5, clock.precisePositionAtFrame(frameTimeNanos))
    }
}
