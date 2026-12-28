package com.muedsa.plugscape.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.muedsa.plugscape.plugin.api.StreamKind
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Media3PlaybackSourceTest {
    @Test
    fun liveEofAfterPlaybackRequestsOneLiveEdgeRecovery() {
        // 到达末帧时 Media3 已不再 playing，started 仍然记录本次载入曾实际起播。
        val sample = PlayerState(live = true, started = true, playWhenReady = true, positionMs = 42_000L)
        val interrupted = sample.withMedia3EndState(Player.STATE_ENDED)
        assertEquals(PlaybackRecovery.LIVE_EDGE, interrupted.recovery)
        assertEquals("直播连接已结束", interrupted.error)
        assertTrue(interrupted.playWhenReady)
        assertFalse(interrupted.ended)
        assertEquals(42_000L, interrupted.positionMs)
        assertSame(interrupted, interrupted.withMedia3EndState(Player.STATE_ENDED))
        assertSame(interrupted, interrupted.withMedia3EndState(Player.STATE_IDLE))
    }

    @Test
    fun skipsLiveEofRecoveryWhilePausedOrBeforeFirstPlaybackAndPreservesVodCompletion() {
        val live = PlayerState(live = true, started = true, playWhenReady = true)
        val vod = live.copy(live = false)
        for (state in listOf(live.copy(started = false), live.copy(playWhenReady = false), vod)) {
            val ended = state.withMedia3EndState(Player.STATE_ENDED)
            assertTrue(ended.ended)
            assertNull(ended.recovery)
            assertNull(ended.error)
            assertSame(ended, ended.withMedia3EndState(Player.STATE_IDLE))
            assertFalse(ended.withMedia3EndState(Player.STATE_BUFFERING).ended)
        }
        assertSame(live, live.withMedia3EndState(Player.STATE_READY))
        val failed = live.copy(error = "无法解码")
        assertSame(failed, failed.withMedia3EndState(Player.STATE_ENDED))
    }

    @Test
    fun networkErrorsAndNormalLiveEofUseTheSameRecoveryMode() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )) {
            assertEquals(PlaybackRecovery.LIVE_EDGE, media3PlaybackRecovery(code, live = true, parserFailure = false))
            assertEquals(PlaybackRecovery.RESUME_POSITION, media3PlaybackRecovery(code, live = false, parserFailure = false))
        }
        val behind = PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        assertEquals(PlaybackRecovery.LIVE_EDGE, media3PlaybackRecovery(behind, live = false, parserFailure = false))
        val malformed = PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        assertNull(media3PlaybackRecovery(malformed, live = false, parserFailure = false))
        assertEquals(PlaybackRecovery.RESUME_POSITION, media3PlaybackRecovery(malformed, live = false, parserFailure = true))
        assertNull(media3PlaybackRecovery(PlaybackException.ERROR_CODE_DECODING_FAILED, live = true, parserFailure = false))
    }

    @Test
    fun selectsTransportBySchemeAndHttpManifestsByKind() {
        assertEquals(Media3Protocol.HTTP, media3Protocol("https://host.test/watch?sig=a%2Fb", true))
        assertEquals(Media3Protocol.HTTP, media3Protocol("http://host.test/video.ism/Manifest", false))
        assertEquals(Media3Protocol.RTSP, media3Protocol("rtsp://user:pass@host.test:554/camera", false))
        assertEquals(Media3Protocol.RTSP, media3Protocol("RTSPT://host.test/live.m3u8", false))
        assertEquals(Media3Protocol.UDP, media3Protocol("udp://239.0.0.1:1234", false))
        assertEquals(Media3Protocol.UDP, media3Protocol("udp://0.0.0.0:4321", false))
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamKind.HLS.manifestMimeType())
        assertEquals(MimeTypes.APPLICATION_MPD, StreamKind.DASH.manifestMimeType())
        assertEquals(MimeTypes.APPLICATION_SS, StreamKind.SMOOTH_STREAMING.manifestMimeType())
        assertNull(StreamKind.OTHER.manifestMimeType())
        assertNull(StreamKind.MP4.manifestMimeType())
        assertNull(StreamKind.FLV.manifestMimeType())
    }

    @Test
    fun invalidNetworkSourceDoesNotExposeCredentialsOrEnableLocalFiles() {
        for (url in listOf(
            "", "file:///private/file", "content://app/file", "https://", "rtsp:///stream",
            "udp://239.1.1.1", "udp://localhost:0", "udp://localhost:65536", "rtsp://user:secret@host:bad",
        )) {
            val failure = assertFailsWith<IllegalArgumentException> { media3Protocol(url, false) }
            assertFalse("secret" in media3LoadError(failure))
        }
        assertFailsWith<IllegalArgumentException> { media3Protocol("rtsp://host.test/live", true) }
    }

    @Test
    fun convertsSourceFailuresButRethrowsCancellationAndFatalErrors() {
        val missing = IllegalStateException(ClassNotFoundException("factory"))
        assertEquals("无法创建媒体源，请检查播放格式或切换地址", media3LoadError(missing))
        assertEquals("当前设备无法加载所需的播放组件", media3LoadError(UnsatisfiedLinkError()))
        assertEquals("不支持此播放清单格式", media3PlaybackError(PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED))
        assertNull(media3PlaybackError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        val cancelled = CancellationException()
        assertSame(cancelled, assertFailsWith<CancellationException> { media3LoadError(cancelled) })
        val fatal = OutOfMemoryError()
        assertSame(fatal, assertFailsWith<OutOfMemoryError> { media3LoadError(fatal) })
    }
}
