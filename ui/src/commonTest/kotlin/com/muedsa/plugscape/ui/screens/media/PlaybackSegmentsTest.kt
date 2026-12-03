package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.SkipSegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackSegmentsTest {
    @Test
    fun usesPlayerTimelineAndIgnoresInvalidIntervals() {
        val intro = SkipSegment(1_000L, 8_000L, "片头")
        val outro = SkipSegment(84_000L, 90_080L, "片尾")
        val segments = listOf(SkipSegment(-1L, 11_000L), SkipSegment(500L, 500L), intro, outro)
        val playing = PlayerState(started = true, seekable = true, durationMs = 90_040L)

        assertNull(playing.skipSegmentAt(segments, 999L))
        assertEquals(intro, playing.skipSegmentAt(segments, 1_000L))
        assertNull(playing.skipSegmentAt(segments, 8_000L))
        assertEquals(outro.copy(endMs = 90_040L), playing.skipSegmentAt(segments, 86_000L))
        assertNull(playing.skipSegmentAt(segments, 90_040L))
        assertEquals(intro, playing.copy(durationMs = null).skipSegmentAt(segments, 2_000L))
        assertNull(playing.copy(seekable = false).skipSegmentAt(segments, 2_000L))
        assertNull(playing.copy(live = true).skipSegmentAt(segments, 2_000L))
    }

    @Test
    fun automaticSkipWaitsForPlaybackAndDoesNotRepeatDuringTheSeek() {
        val intro = SkipSegment(1_000L, 8_000L, "片头")
        val segments = listOf(intro)
        val playing = PlayerState(started = true, playing = true, seekable = true, positionMs = 2_000L)
        val tracker = AutomaticSkipTracker()

        assertNull(tracker.next(playing.copy(playing = false), segments))
        assertEquals(intro, tracker.next(playing, segments))
        assertNull(tracker.next(playing, segments))
        assertNull(tracker.next(playing.copy(buffering = true), segments, intro.endMs))
        // 平台仍可能短暂报告跳转前的位置。确认离开该区间后，拖回同一段可以再次跳过。
        assertNull(tracker.next(playing, segments))
        assertNull(tracker.next(playing, segments, intro.endMs))
        assertEquals(intro, tracker.next(playing, segments))
    }

    @Test
    fun onlyCompletedVodRequestsAutomaticBack() {
        val completed = PlayerState(started = true, ended = true)

        assertTrue(completed.completedVod())
        assertFalse(completed.copy(ended = false, buffering = true).completedVod())
        assertFalse(completed.copy(started = false).completedVod())
        assertFalse(completed.copy(live = true).completedVod())
        assertFalse(completed.copy(error = "连接中断").completedVod())
    }
}
