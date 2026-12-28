package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.player.PlaybackRecovery
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.ClearKey
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import com.muedsa.plugscape.plugin.api.ExternalAudio
import com.muedsa.plugscape.plugin.api.PlaybackAlternative
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackLoadRequestTest {

    @Test
    fun liveEofAndNetworkFailureShareTwoAttemptsUntilTenSecondsOfStablePlayback() = runTest {
        val reconnect = PlaybackReconnect()
        val eof = PlayerState(
            started = true, live = true, playWhenReady = true, positionMs = 42_000L,
            error = "直播连接已结束", recovery = PlaybackRecovery.LIVE_EDGE,
        )
        val network = eof.copy(started = false, error = "连接超时")
        val initial = PlaybackLoadRequest(startPositionMs = 0L, addressIndex = 1)
        val pending = async { reconnect.awaitRetry(initial, { eof }, { eof.positionMs }) }
        advanceTimeBy(999)
        assertFalse(pending.isCompleted)
        assertEquals(0, reconnect.attempts)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(pending.isCompleted)
        val first = assertNotNull(pending.await())
        assertEquals(1, reconnect.attempts)
        assertEquals(1, first.addressIndex)
        assertEquals(0L, first.startPositionMs)
        assertTrue(first.knownLive)
        assertTrue(first.playWhenReady)
        assertEquals(alternative.headers, first.descriptor(primary, alternative).headers)
        assertEquals(alternative.audio, first.descriptor(primary, alternative).audio)

        // 短暂起播再次中断时，播放页取消本轮稳定播放计时。下一次网络失败仍然占用同一轮次数。
        val interrupted = launch { reconnect.resetAfterStablePlayback { true } }
        advanceTimeBy(9_999)
        interrupted.cancelAndJoin()
        val second = assertNotNull(reconnect.awaitRetry(first, { network }, { 0L }))
        assertEquals(2, reconnect.attempts)
        assertFalse(reconnect.canRetry(eof))
        assertFalse(reconnect.canRetry(network))
        assertNull(reconnect.awaitRetry(second, { eof }, { error("不应再发起第三次自动重连") }))
        assertEquals(2, reconnect.attempts)

        val stable = launch { reconnect.resetAfterStablePlayback { true } }
        advanceTimeBy(9_999)
        assertFalse(reconnect.canRetry(eof))
        advanceTimeBy(1)
        stable.join()
        assertEquals(0, reconnect.attempts)
        assertTrue(reconnect.canRetry(eof))
        assertNotNull(reconnect.awaitRetry(second, { eof }, { 0L }))
        assertEquals(1, reconnect.attempts)
        reconnect.reset()
        assertEquals(0, reconnect.attempts)
    }

    @Test
    fun delayedReconnectRechecksThePageAddressAndPlaybackIntent() = runTest {
        val reconnect = PlaybackReconnect()
        val request = PlaybackLoadRequest(startPositionMs = 0L)
        val live = PlayerState(
            started = true, live = true, playWhenReady = true,
            error = "直播连接已结束", recovery = PlaybackRecovery.LIVE_EDGE,
        )
        // 页面退出或改选地址会取消等待中的任务。若取消与计时结束同帧，latest 还会再次核对请求。
        val leaving = async { reconnect.awaitRetry(request, { live }, { 0L }) }
        advanceTimeBy(800)
        leaving.cancelAndJoin()
        assertEquals(0, reconnect.attempts)
        fun candidate(
            current: PlaybackLoadRequest = request,
            state: PlayerState = live,
            active: Boolean = true,
            foreground: Boolean = true,
            blocked: Boolean = false,
        ) = state.takeIf { request.canReconnectOnPage(current, active, foreground, blocked) }
        assertEquals(live, candidate())
        val changes = listOf(
            candidate(active = false),
            candidate(foreground = false),
            candidate(blocked = true),
            candidate(current = request.next(index = 1, previous = live, positionMs = 0L)),
            candidate(current = request.atLiveEdge()),
            candidate(state = live.copy(playWhenReady = false)),
            candidate(state = live.copy(recovery = null)),
        )
        for (latest in changes) {
            var current = candidate()
            val pending = async { reconnect.awaitRetry(request, { current }, { error("不应读取过期地址的位置") }) }
            advanceTimeBy(900)
            current = latest
            assertNull(pending.await())
            assertEquals(0, reconnect.attempts)
        }
        // 后台暂停后即使再次进入前台也不能自动拉流，首次等待弹幕的预缓冲则保留播放意图。
        val paused = live.copy(playWhenReady = false)
        assertFalse(reconnect.canRetry(paused))
        assertTrue(reconnect.canRetry(paused.withDanmakuWait(true)))
        assertTrue(reconnect.canRetry(paused.copy(live = false, recovery = PlaybackRecovery.RESUME_POSITION)))
        assertFalse(reconnect.canRetry(PlayerState(started = true, ended = true)))
    }

    @Test
    fun switchingAndRetryingUseOnlyTheSelectedVideoAndAudioKeys() {
        fun drm(digit: String) = ClearKeyDrm(listOf(ClearKey(digit.repeat(32))))
        val first = primary.copy(drm = drm("1"), audio = primary.audio?.copy(drm = drm("2")))
        val second = alternative.copy(drm = drm("3"), audio = alternative.audio?.copy(drm = drm("4")))
        val request = PlaybackLoadRequest(startPositionMs = 0L, addressIndex = 1)
        val switched = request.descriptor(first, second)
        assertEquals(drm("3"), switched.drm)
        assertEquals(drm("4"), switched.audio?.drm)
        val retried = request.reconnect(PlayerState(positionMs = 12L), 12L).descriptor(first, second)
        assertEquals(switched.drm, retried.drm)
        assertEquals(switched.audio?.drm, retried.audio?.drm)

        val clear = request.descriptor(first, alternative)
        assertNull(clear.drm)
        assertNull(clear.audio?.drm)
        val returned = request.descriptor(first, null)
        assertEquals(drm("1"), returned.drm)
        assertEquals(drm("2"), returned.audio?.drm)
    }

    @Test
    fun changesAddressAndPreservesPositionAndPlaybackState() {
        val playing = PlayerState(started = true, playing = true, playWhenReady = true, positionMs = 17_000L)
        val first = PlaybackLoadRequest(startPositionMs = 3_000L)
        val switched = first.next(index = 1, previous = playing, positionMs = 17_250L)

        assertTrue(switched.playWhenReady)
        assertEquals(1, switched.addressIndex)
        assertEquals(
            primary.copy(
                url = alternative.url,
                kind = alternative.kind,
                headers = alternative.headers,
                startPositionMs = 17_250L,
                audio = alternative.audio,
            ),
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
    fun bufferingToggleFollowsPlaybackIntentOnTvAndOtherDevices() {
        val waiting = PlayerState(buffering = true, playWhenReady = true)
        for (isTv in listOf(true, false)) {
            assertTrue(waiting.shouldPauseOnToggle(isTv))
            assertFalse(waiting.copy(playWhenReady = false).shouldPauseOnToggle(isTv))
        }
    }

    @Test
    fun staysPausedWhenSwitchingDuringInitialBufferingOrRebuffering() {
        val request = PlaybackLoadRequest(startPositionMs = 3_000L)
        val paused = PlayerState(buffering = true, seekable = true, playWhenReady = false)

        // 首帧之前用户按下暂停，保留请求的续播位置，但不能沿用请求发起时的自动播放设置。
        val initial = request.next(index = 1, previous = paused, positionMs = 0L)
        assertFalse(initial.playWhenReady)
        assertEquals(3_000L, initial.startPositionMs)

        // 播放中途再次缓冲时，播放器已能提供可信的位置，切换后同样要保持暂停。
        val rebuffering = request.next(index = 1, previous = paused.copy(started = true), positionMs = 12_000L)
        assertFalse(rebuffering.playWhenReady)
        assertEquals(12_000L, rebuffering.startPositionMs)
    }

    @Test
    fun followsResumeIntentEvenBeforePlaybackActuallyStarts() {
        val request = PlaybackLoadRequest(startPositionMs = 3_000L, playWhenReady = false)
        val resuming = PlayerState(buffering = true, playWhenReady = true)
        assertTrue(request.next(index = 1, previous = resuming, positionMs = 0L).playWhenReady)

        val ready = resuming.copy(buffering = false, seekable = true)
        assertTrue(request.next(index = 1, previous = ready, positionMs = 3_000L).playWhenReady)
    }

    @Test
    fun switchesToTheAlternativesEmbeddedAudioWhenNoExternalAudioIsDeclared() {
        val request = PlaybackLoadRequest(startPositionMs = 17_000L, addressIndex = 1)
        val merged = request.descriptor(primary, alternative.copy(audio = null))

        assertEquals(alternative.url, merged.url)
        assertNull(merged.audio)
        assertEquals(17_000L, merged.startPositionMs)
    }

    @Test
    fun retriesFailedAddressAtTheLastRequestedPosition() {
        val request = PlaybackLoadRequest(startPositionMs = 53_000L, addressIndex = 1, attempt = 2)
        val failed = PlayerState(error = "无法载入播放地址")
        val retry = request.next(index = 1, previous = failed, positionMs = 0L)
        val resumed = retry.descriptor(primary, alternative.copy(headers = emptyMap()))

        assertEquals(1, retry.addressIndex)
        assertEquals(3, retry.attempt)
        assertTrue(retry.playWhenReady)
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
            if (previous.ended) assertTrue(switched.playWhenReady)
        }
    }

    @Test
    fun synchronizesSelectedLiveAddressFromDefaultAndStartsPlayback() {
        val request = PlaybackLoadRequest(
            startPositionMs = 53_000L,
            addressIndex = 1,
            playWhenReady = false,
            attempt = 2,
        )
        val synced = request.atLiveEdge()

        assertEquals(1, synced.addressIndex)
        assertEquals(3, synced.attempt)
        assertTrue(synced.playWhenReady)
        assertEquals(
            primary.copy(
                url = alternative.url,
                kind = alternative.kind,
                headers = alternative.headers,
                live = true,
                startPositionMs = 0L,
                audio = alternative.audio,
            ),
            synced.descriptor(primary, alternative),
        )
        val retry = synced.next(index = 1, previous = PlayerState(error = "直播连接中断"), positionMs = 0L)
        assertTrue(retry.descriptor(primary, alternative).live)
        val switched = synced.next(index = 0, previous = PlayerState(live = true), positionMs = 0L)
        assertFalse(switched.descriptor(primary, null).live)
    }

    @Test
    fun reconnectsTheSameAddressUsingCurrentPositionOrLiveEdge() {
        val failed = PlayerState(
            started = true,
            positionMs = 37_000L,
            error = "连接中断",
            playWhenReady = true,
            recovery = PlaybackRecovery.RESUME_POSITION,
        )
        val request = PlaybackLoadRequest(startPositionMs = 3_000L, addressIndex = 1)
        val vod = request.reconnect(failed, failed.positionMs)

        assertEquals(1, vod.addressIndex)
        assertEquals(1, vod.attempt)
        assertEquals(37_000L, vod.startPositionMs)
        assertEquals(alternative.headers, vod.descriptor(primary, alternative).headers)
        assertEquals(alternative.audio, vod.descriptor(primary, alternative).audio)
        assertTrue(vod.playWhenReady)

        val pausedVod = request.reconnect(failed.copy(playWhenReady = false), failed.positionMs)
        assertFalse(pausedVod.playWhenReady)
        assertEquals(37_000L, pausedVod.startPositionMs)

        val live = vod.reconnect(failed.copy(recovery = PlaybackRecovery.LIVE_EDGE, playWhenReady = false), 60_000L)
        assertEquals(1, live.addressIndex)
        assertEquals(2, live.attempt)
        assertEquals(0L, live.startPositionMs)
        assertFalse(live.playWhenReady)
        assertTrue(live.descriptor(primary, alternative).live)
    }

    private val alternative = PlaybackAlternative(
        id = "backup",
        label = "备用地址",
        url = "https://backup.example.test/stream",
        kind = StreamKind.HLS,
        headers = mapOf("Referer" to "https://backup.example.test/"),
        audio = ExternalAudio(
            url = "https://audio.example.test/backup.m4s",
            kind = StreamKind.MP4,
            headers = mapOf("Referer" to "https://audio.example.test/"),
        ),
    )
    private val primary = PlaybackDescriptor(
        url = "https://primary.example.test/video.mp4",
        kind = StreamKind.MP4,
        headers = mapOf("Authorization" to "Bearer test-token"),
        alternatives = listOf(alternative),
        audio = ExternalAudio(url = "https://primary.example.test/audio.m4s", kind = StreamKind.MP4),
    )
}
