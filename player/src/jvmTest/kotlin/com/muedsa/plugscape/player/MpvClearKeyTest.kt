package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.ClearKey
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import com.muedsa.plugscape.plugin.api.ExternalAudio
import com.muedsa.plugscape.plugin.api.PlaybackAlternative
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MpvClearKeyTest {
    private val kid = "0123456789abcdef0123456789abcdef"
    private val key = "00112233445566778899aabbccddeeff"
    private val audioKid = "0123456789abcdef0123456789abcdea"
    private val audioKey = "112233445566778899aabbccddeeff00"
    private val video = ClearKey(key.uppercase(), kid.uppercase())
    private val audio = ClearKey(audioKey, audioKid)
    private val primary = PlaybackDescriptor("https://example.test/video", StreamKind.MP4)

    @Test
    fun onlySelectedStreamsConfigureTheCurrentHandle() {
        val backup = PlaybackAlternative(
            "backup", "备用", "https://backup.test/", StreamKind.DASH, drm = ClearKeyDrm(listOf(video)),
        )
        assertNull(primary.copy(alternatives = listOf(backup)).mpvClearKeyOptions())
        val single = primary.copy(drm = ClearKeyDrm(listOf(video.copy(kid = null))))
        assertEquals("decryption_key=$key", single.mpvClearKeyOptions())
        assertEquals("cenc_decryption_key=$key", single.copy(kind = StreamKind.DASH).mpvClearKeyOptions())
        assertEquals(
            "decryption_key=$key,cenc_decryption_key=$key",
            single.copy(kind = StreamKind.OTHER).mpvClearKeyOptions(),
        )
        assertEquals("decryption_keys=$kid=$key", primary.copy(drm = backup.drm).mpvClearKeyOptions())
    }

    @Test
    fun rejectsClearKeyOnSmoothStreamingForVideoAndExternalAudio() {
        val drm = ClearKeyDrm(listOf(video))
        val smooth = primary.copy(kind = StreamKind.SMOOTH_STREAMING, drm = drm)
        val audio = ExternalAudio("https://example.test/audio", StreamKind.SMOOTH_STREAMING, drm = drm)
        assertFailsWith<MpvUnavailable> { smooth.mpvClearKeyOptions() }
        assertFailsWith<MpvUnavailable> { primary.copy(audio = audio).mpvClearKeyOptions() }
        assertNull(smooth.copy(drm = null).mpvClearKeyOptions())
    }

    @Test
    fun mapsMultipleKeysByKidAcrossVideoAndExternalAudio() {
        val two = ClearKeyDrm(listOf(video, audio))
        val dash = primary.copy(kind = StreamKind.DASH, drm = two)
        assertEquals("cenc_decryption_keys=$kid=$key:$audioKid=$audioKey", dash.mpvClearKeyOptions())
        val external = ExternalAudio("https://example.test/audio", StreamKind.MP4, drm = ClearKeyDrm(listOf(audio)))
        val split = primary.copy(drm = ClearKeyDrm(listOf(video)), audio = external)
        assertEquals("decryption_keys=$kid=$key:$audioKid=$audioKey", split.mpvClearKeyOptions())
        assertEquals("decryption_keys=$audioKid=$audioKey", primary.copy(audio = external).mpvClearKeyOptions())
        assertEquals(
            "cenc_decryption_keys=$kid=$key,decryption_keys=$audioKid=$audioKey",
            split.copy(kind = StreamKind.DASH).mpvClearKeyOptions(),
        )
        assertEquals(
            "decryption_keys=$kid=$key",
            split.copy(audio = external.copy(drm = ClearKeyDrm(listOf(ClearKey(key, kid))))).mpvClearKeyOptions(),
        )
    }

    @Test
    fun rejectsConflictsWithoutExposingValues() {
        for ((v, a) in listOf(
            video to audio.copy(kid = kid),
            video to audio.copy(kid = null),
            video.copy(kid = null) to audio.copy(kid = null),
        )) {
            val external = ExternalAudio("audio", StreamKind.MP4, drm = ClearKeyDrm(listOf(a)))
            val split = primary.copy(drm = ClearKeyDrm(listOf(v)), audio = external)
            val error = assertFailsWith<MpvUnavailable> { split.mpvClearKeyOptions() }
            assertFalse(error.toString().contains(key, ignoreCase = true))
            assertFalse(error.toString().contains(audioKey, ignoreCase = true))
        }
    }
}
