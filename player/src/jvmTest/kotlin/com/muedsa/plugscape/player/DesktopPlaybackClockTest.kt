package com.muedsa.plugscape.player

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopPlaybackClockTest {
    @Test
    fun advancesBetweenNativeSamples() {
        val clock = DesktopPlaybackClock()
        for (wallMs in 0L..1_500L step 10L) {
            val reportedMs = when {
                wallMs < 250 -> 0L
                wallMs < 750 -> 250L
                wallMs < 1_250 -> 750L
                else -> 1_250L
            }
            assertEquals(wallMs, clock.positionAt(reportedMs, 1f, true, wallMs * 1_000_000L))
        }
    }

    @Test
    fun sampleJitterChangesRateWithoutJumping() {
        val clock = DesktopPlaybackClock()
        assertEquals(0L, clock.positionAt(0, 1f, true, 0))
        assertEquals(250L, clock.positionAt(290, 1f, true, 250_000_000L))
        assertEquals(354L, clock.positionAt(290, 1f, true, 350_000_000L))
    }

    @Test
    fun stalledPlaybackDoesNotExtrapolateIndefinitely() {
        val clock = DesktopPlaybackClock()
        assertEquals(2_000L, clock.positionAt(2_000, 1f, true, 0))
        assertEquals(2_600L, clock.positionAt(2_000, 1f, true, 600_000_000L))
        assertEquals(2_600L, clock.positionAt(2_000, 1f, true, 900_000_000L))
        assertEquals(2_600L, clock.positionAt(2_000, 1f, true, 1_500_000_000L))
    }

    @Test
    fun pauseResumeAndSeekUseTheCurrentRateAndPosition() {
        val clock = DesktopPlaybackClock()
        assertEquals(2_000L, clock.positionAt(2_000, 1f, true, 0))
        assertEquals(2_200L, clock.positionAt(2_000, 1f, false, 200_000_000L))
        assertEquals(2_200L, clock.positionAt(2_000, 1f, false, 900_000_000L))
        assertEquals(2_200L, clock.positionAt(2_000, 2f, true, 900_000_000L))
        assertEquals(2_400L, clock.positionAt(2_000, 2f, true, 1_000_000_000L))

        clock.reset()
        assertEquals(8_000L, clock.positionAt(8_000, 2f, true, 1_000_000_000L))
        assertEquals(8_200L, clock.positionAt(8_000, 2f, true, 1_100_000_000L))
        assertEquals(7_900L, clock.positionAt(7_900, 2f, true, 1_110_000_000L))
    }
}
