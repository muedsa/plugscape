package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.PlaybackAlternative
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackLoadRequestTest {

    @Test
    fun changesAddressAndPreservesPositionAndPlaybackState() {
        val playing = PlayerState(started = true, playing = true, positionMs = 17_000L)
        val first = PlaybackLoadRequest(startPositionMs = 3_000L)
        val switched = first.next(index = 1, previous = playing, positionMs = 17_250L)

        assertTrue(switched.playWhenReady)
        assertEquals(1, switched.addressIndex)
        assertEquals(
            primary.copy(url = alternative.url, kind = alternative.kind, headers = alternative.headers, startPositionMs = 17_250L),
            switched.descriptor(primary, alternative),
        )

        val paused = PlayerState(seekable = true, positionMs = 28_000L)
        val returned = switched.next(index = 0, previous = paused, positionMs = 28_000L)
        assertFalse(returned.playWhenReady)
        assertEquals(28_000L, returned.startPositionMs)
        assertEquals(primary.copy(startPositionMs = 28_000L), returned.descriptor(primary, null))

        val pausedAfterPlaying = paused.copy(started = true)
        assertFalse(switched.next(index = 0, previous = pausedAfterPlaying, positionMs = 28_000L).playWhenReady)
    }

    @Test
    fun retriesFailedAddressAtTheLastRequestedPosition() {
        val request = PlaybackLoadRequest(startPositionMs = 53_000L, addressIndex = 1, attempt = 2)
        val failed = PlayerState(error = "无法载入播放地址")
        val retry = request.next(index = 1, previous = failed, positionMs = 0L)
        val resumed = retry.descriptor(primary, alternative.copy(headers = emptyMap()))

        assertEquals(1, retry.addressIndex)
        assertEquals(3, retry.attempt)
        assertEquals(53_000L, resumed.startPositionMs)
        assertEquals(alternative.url, resumed.url)
        assertEquals(emptyMap(), resumed.headers)
    }

    @Test
    fun usesDefaultStartWhenSwitchingLiveOrCompletedPlayback() {
        val request = PlaybackLoadRequest(startPositionMs = 3_000L)
        for (previous in listOf(PlayerState(live = true, started = true), PlayerState(ended = true, started = true))) {
            val switched = request.next(index = 1, previous = previous, positionMs = 60_000L)
            assertEquals(0L, switched.startPositionMs)
        }
    }

    private val alternative = PlaybackAlternative(
        id = "backup",
        label = "备用地址",
        url = "https://backup.example.test/stream",
        kind = StreamKind.HLS,
        headers = mapOf("Referer" to "https://backup.example.test/"),
    )
    private val primary = PlaybackDescriptor(
        url = "https://primary.example.test/video.mp4",
        kind = StreamKind.MP4,
        headers = mapOf("Authorization" to "Bearer test-token"),
        alternatives = listOf(alternative),
    )
}
