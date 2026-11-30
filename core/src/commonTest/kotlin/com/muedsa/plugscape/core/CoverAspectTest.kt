package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.ImageRef
import com.muedsa.plugscape.plugin.api.MediaSummary
import kotlin.test.Test
import kotlin.test.assertEquals

class CoverAspectTest {
    @Test
    fun declaredAspectControlsTheWholeRow() {
        val row = listOf(media(0.707), media(16.0 / 9.0))
        assertEquals(1.37f, row.resolveCoverAspect(1.37))
    }

    @Test
    fun usesTheFirstValidCoverAspectWhenTheRowHasNoUsableValue() {
        val row = listOf(media(null), media(-0.4), media(0.731), media(1.5))
        assertEquals(0.731f, row.resolveCoverAspect())
        assertEquals(0.731f, row.resolveCoverAspect(Double.POSITIVE_INFINITY))
    }

    @Test
    fun usesAStablePlaceholderAspectForOldItemsWithoutValidMetadata() {
        val row = listOf(media(null), media(0.0), media(Double.NaN))
        assertEquals(2f / 3f, row.resolveCoverAspect())
    }

    private fun media(aspect: Double?) = MediaSummary(
        id = "media",
        title = "样片",
        cover = ImageRef(url = "https://example.com/poster", aspect = aspect),
    )
}
