package com.muedsa.plugscape.player

import com.muedsa.plugscape.plugin.api.ClearKey
import com.muedsa.plugscape.plugin.api.ClearKeyDrm
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ClearKeyResponsesTest {
    private val video = ClearKey("00112233445566778899AABBCCDDEEFF", "0123456789abcdef0123456789abcdef")
    private val audio = ClearKey("112233445566778899aabbccddeeff00", "0123456789ABCDEF0123456789ABCDEA")
    private val videoId = "ASNFZ4mrze8BI0VniavN7w"
    private val audioId = "ASNFZ4mrze8BI0VniavN6g"

    @Test
    fun singleKeyBindsOnceAndAllowsRepeatedRequestsOnlyForThatId() {
        val drm = ClearKeyDrm(listOf(video.copy(kid = null)))
        val responses = ClearKeyResponses(drm)
        assertFailsWith<ClearKeyRequestException> { responses.answer(request(videoId, audioId)) }
        val first = responses.answer(request(videoId, "$videoId=="))
        assertEquals(
            Json.parseToJsonElement(
                """{"type":"temporary","keys":[{"kty":"oct","kid":"$videoId","k":"ABEiM0RVZneImaq7zN3u_w"}]}""",
            ),
            Json.parseToJsonElement(first.decodeToString()),
        )
        assertEquals(first.decodeToString(), responses.answer(request(videoId)).decodeToString())
        assertFailsWith<ClearKeyRequestException> { responses.answer(request(audioId)) }
        // 新媒体源使用相同配置时仍要独立绑定。
        ClearKeyResponses(drm).answer(request(audioId))
    }

    @Test
    fun answersOnlyRequestedIdsAndRejectsPartialMatches() {
        val responses = ClearKeyResponses(ClearKeyDrm(listOf(video, audio)))
        val onlyAudio = responses.answer(request(audioId)).decodeToString()
        assertEquals(
            Json.parseToJsonElement(
                """{"type":"temporary","keys":[{"kty":"oct","kid":"$audioId","k":"ESIzRFVmd4iZqrvM3e7_AA"}]}""",
            ),
            Json.parseToJsonElement(onlyAudio),
        )
        val both = responses.answer(request(audioId, videoId)).decodeToString()
        assertEquals(
            Json.parseToJsonElement(
                """
                {"type":"temporary","keys":[
                  {"kty":"oct","kid":"$audioId","k":"ESIzRFVmd4iZqrvM3e7_AA"},
                  {"kty":"oct","kid":"$videoId","k":"ABEiM0RVZneImaq7zN3u_w"}
                ]}
                """.trimIndent(),
            ),
            Json.parseToJsonElement(both),
        )
        assertFailsWith<ClearKeyRequestException> { responses.answer(request(videoId, "_____________________w")) }
        assertFailsWith<ClearKeyRequestException> {
            ClearKeyResponses(ClearKeyDrm(listOf(video))).answer(request(audioId))
        }
    }

    @Test
    fun malformedRequestsDoNotEchoInputOrBindAKey() {
        val responses = ClearKeyResponses(ClearKeyDrm(listOf(audio.copy(kid = null))))
        for (bad in listOf(
            "not-json", "{}", """{"kids":[]}""", """{"kids":[true]}""", """{"kids":["AA"]}""",
            """{"kids":["$videoId","invalid!"]}""", """{"kids":["${video.key}"]}""",
        )) {
            val error = assertFailsWith<ClearKeyRequestException> { responses.answer(bad.encodeToByteArray()) }
            assertFalse(error.toString().contains(video.key))
        }
        responses.answer(request(audioId))
    }

    private fun request(vararg ids: String): ByteArray =
        """{"kids":[${ids.joinToString(",") { "\"$it\"" }}],"type":"temporary"}""".encodeToByteArray()
}
