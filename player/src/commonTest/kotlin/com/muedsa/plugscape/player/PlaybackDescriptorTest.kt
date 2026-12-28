package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.StreamKind
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackDescriptorTest {
    @Test
    fun smoothStreamingCanBeDeclaredOnEveryPlaybackAddress() {
        val playback = Json.decodeFromString<PlaybackDescriptor>(
            """
            {
              "url": "https://example.test/play", "kind": "smoothstreaming",
              "audio": { "url": "https://example.test/audio", "kind": "smoothstreaming" },
              "alternatives": [{
                "id": "alt", "label": "备用", "url": "https://example.test/alt", "kind": "smoothstreaming",
                "audio": { "url": "https://example.test/alt-audio", "kind": "smoothstreaming" }
              }]
            }
            """.trimIndent(),
        )
        val alternate = playback.alternatives.single()
        assertEquals(StreamKind.SMOOTH_STREAMING, playback.kind)
        assertEquals(StreamKind.SMOOTH_STREAMING, playback.audio?.kind)
        assertEquals(StreamKind.SMOOTH_STREAMING, alternate.kind)
        assertEquals(StreamKind.SMOOTH_STREAMING, alternate.audio?.kind)
        assertEquals(playback, Json.decodeFromString<PlaybackDescriptor>(Json.encodeToString(playback)))
    }
}
