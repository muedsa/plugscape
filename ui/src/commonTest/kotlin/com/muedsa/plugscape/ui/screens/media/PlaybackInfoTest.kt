package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.player.VideoDynamicRange
import com.muedsa.plugscape.player.VideoTrackInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackInfoTest {
    @Test
    fun summaryUsesActualDimensionsAndNominalFrameRate() {
        val video = VideoTrackInfo(1920, 800, 24_000.0 / 1_001, "HEVC", VideoDynamicRange.HDR_PQ)

        assertEquals("1920×800 · 23.976 fps · HEVC", video.summaryLabel())
        assertEquals("1920×800 · 24 fps · HEVC", video.copy(frameRate = 24.0).summaryLabel())
        assertEquals("HEVC", video.copy(height = null, frameRate = null).summaryLabel())
        assertEquals("", VideoTrackInfo(frameRate = Double.NaN).summaryLabel())
    }

    @Test
    fun infoPausesAndResumesOnlyVodWithPlaybackIntent() {
        val bufferingVod = PlayerState(buffering = true, playWhenReady = true)

        assertTrue(bufferingVod.shouldResumeAfterVideoInfo())
        assertFalse(bufferingVod.copy(playWhenReady = false).shouldResumeAfterVideoInfo())
        assertFalse(bufferingVod.copy(live = true).shouldResumeAfterVideoInfo())
        assertFalse(bufferingVod.copy(ended = true).shouldResumeAfterVideoInfo())
        assertFalse(bufferingVod.copy(error = "视频播放失败").shouldResumeAfterVideoInfo())
    }
}
