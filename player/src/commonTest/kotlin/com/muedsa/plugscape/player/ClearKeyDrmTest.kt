package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.ClearKey
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ClearKeyDrmTest {
    private val key = "00112233445566778899aabbccddeeff"
    private val kid = "0123456789abcdef0123456789abcdef"

    @Test
    fun plainPlaybackNeedsNoConfigurationAndDrmTypeIsRequired() {
        assertNull(Json.decodeFromString<PlaybackDescriptor>("""{"url":"movie.mp4"}""").drm)
        val drm = ClearKeyDrm(listOf(ClearKey(key)))
        assertEquals(drm, Json.decodeFromString<ClearKeyDrm>(Json.encodeToString(drm)))
        assertFalse(drm.keys.single().toString().contains(key))
        assertFalse(drm.toString().contains(key))
        assertFailsWith<IllegalArgumentException> {
            Json.decodeFromString<ClearKeyDrm>("""{"keys":[{"key":"$key"}]}""")
        }
        assertFailsWith<IllegalArgumentException> { drm.copy(type = "unknown") }
    }

    @Test
    fun rejectsInvalidKeyMaterialAndAmbiguousMappings() {
        for (invalid in listOf("", key.drop(1), key + "a", "0x$key", "g".repeat(32), "０".repeat(32))) {
            assertFailsWith<IllegalArgumentException> { ClearKey(invalid) }
            assertFailsWith<IllegalArgumentException> { ClearKey(key, invalid) }
        }
        val explicit = ClearKey(key, kid)
        assertFailsWith<IllegalArgumentException> { ClearKeyDrm(emptyList()) }
        assertFailsWith<IllegalArgumentException> { ClearKeyDrm(listOf(ClearKey(key), explicit)) }
        assertFailsWith<IllegalArgumentException> {
            ClearKeyDrm(listOf(explicit, ClearKey(key.reversed(), kid.uppercase())))
        }
    }
}
