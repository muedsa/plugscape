package com.muedsa.plugscape.ui.components

import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.plugin.api.CardLayout
import com.muedsa.plugscape.plugin.api.ImageRef
import com.muedsa.plugscape.plugin.api.MediaSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaCardSizingTest {
    @Test
    fun nearSquareIncludesBothSideRatioBoundaries() {
        assertEquals(140.dp, mediaGridSize(912.dp, 2f / 3f, MediaGridMode.TV).cardWidth)
        assertEquals(140.dp, mediaGridSize(912.dp, 0.85f, MediaGridMode.TV).cardWidth)
        assertEquals(168.dp, mediaGridSize(912.dp, 1f / 1.15f, MediaGridMode.TV).cardWidth)
        assertEquals(168.dp, mediaGridSize(912.dp, 1f, MediaGridMode.TV).cardWidth)
        assertEquals(168.dp, mediaGridSize(912.dp, 1.15f, MediaGridMode.TV).cardWidth)
        assertEquals(208.dp, mediaGridSize(912.dp, 1.16f, MediaGridMode.TV).cardWidth)
        assertEquals(208.dp, mediaGridSize(912.dp, 16f / 9f, MediaGridMode.TV).cardWidth)
    }

    @Test
    fun rowsUseTheirOwnWidthAndKeepItemOrder() {
        val media = (List(6) { 0.707 } + List(5) { 1.08 } + List(4) { 1.5 }).mapIndexed(::media)
        val rows = mediaGridRows(media, 912.dp, MediaGridMode.TV) { it }

        assertEquals(listOf(0, 6, 11), rows.map { it.startIndex })
        assertEquals(listOf(0.707f, 1.08f, 1.5f), rows.map { it.aspect })
        assertEquals(listOf(140.dp, 168.dp, 208.dp), rows.map { it.cardWidth })
        assertEquals(media, rows.flatMap { it.items })
    }

    @Test
    fun fallbackUsesOnlyItemsInTheCurrentRow() {
        val media = listOf(null, 0.0, null, Double.NaN, 16.0 / 9.0, 1.5).mapIndexed(::media)
        val rows = mediaGridRows(media, 912.dp, MediaGridMode.TV) { it }

        assertEquals(listOf(0, 4), rows.map { it.startIndex })
        assertEquals(listOf(2f / 3f, 16f / 9f), rows.map { it.aspect })
        assertEquals(listOf(140.dp, 208.dp), rows.map { it.cardWidth })
        assertEquals(media, rows.flatMap { it.items })
    }

    @Test
    fun textLayoutTakesPrecedenceAndMixedRowsKeepTheirCovers() {
        val media = listOf(media(0, null).copy(cover = null), media(1, 0.707))

        assertNull(media.mediaCardAspect(CardLayout.TEXT, declared = 1.5))
        assertEquals(1.5f, media.mediaCardAspect(declared = 1.5))
        assertEquals(0.707f, media.mediaCardAspect())
    }

    @Test
    fun gridOfItemsWithoutCoverUrlsUsesTextCardWidth() {
        val media = List(5) { index -> media(index, null).copy(cover = null) }.toMutableList()
        media[0] = media[0].copy(cover = ImageRef(url = "", aspect = 1.5))
        val rows = mediaGridRows(media, 912.dp, MediaGridMode.TV) { it }

        assertEquals(listOf(0, 4), rows.map { it.startIndex })
        assertEquals(listOf(null, null), rows.map { it.aspect })
        assertEquals(listOf(200.dp, 200.dp), rows.map { it.cardWidth })
        assertEquals(media, rows.flatMap { it.items })
    }

    @Test
    fun startsNewRowsWhenCoverShapesChangeWithoutReordering() {
        val media = listOf(0.707, 0.75, 16.0 / 9.0, 1.5, 1.08, 0.707).mapIndexed(::media) +
            media(6, null).copy(cover = null)
        val rows = mediaGridRows(media, 912.dp, MediaGridMode.TV) { it }

        assertEquals(listOf(0, 2, 4, 5, 6), rows.map { it.startIndex })
        assertEquals(listOf(140.dp, 208.dp, 168.dp, 140.dp, 200.dp), rows.map { it.cardWidth })
        assertEquals(listOf(0.707f, 16f / 9f, 1.08f, 0.707f, null), rows.map { it.aspect })
        assertEquals(media, rows.flatMap { it.items })
    }

    @Test
    fun usesValidPosterRatioFromWithinTheRowWhenTheFirstItemHasNone() {
        val media = listOf(null, 0.707, 16.0 / 9.0).mapIndexed(::media)
        val rows = mediaGridRows(media, 912.dp, MediaGridMode.TV) { it }

        assertEquals(listOf(0, 2), rows.map { it.startIndex })
        assertEquals(listOf(0.707f, 16f / 9f), rows.map { it.aspect })
    }

    @Test
    fun mobileKeepsTwoColumnWidthForShortRows() {
        val media = listOf(0.707, 0.75, 0.8, 1.5).mapIndexed(::media)
        val rows = mediaGridRows(media, 328.dp, MediaGridMode.MOBILE) { it }

        assertEquals(listOf(2, 1, 1), rows.map { it.items.size })
        assertEquals(listOf(158.dp, 158.dp, 158.dp), rows.map { it.cardWidth })
        assertEquals(MediaGridSize(2, 158.dp), mediaGridSize(328.dp, aspect = null, mode = MediaGridMode.MOBILE))
        rows.forEach { row ->
            assertEquals(row.cardWidth, mediaGridSize(328.dp, row.aspect, MediaGridMode.MOBILE).cardWidth)
        }
    }

    @Test
    fun desktopFitsColumnsByCoverShapeAndDoesNotStretchTheLastRow() {
        val width = 948.dp
        assertEquals(MediaGridSize(6, 148.dp), mediaGridSize(width, 0.707f, MediaGridMode.DESKTOP))
        assertEquals(MediaGridSize(5, 180.dp), mediaGridSize(width, 1.08f, MediaGridMode.DESKTOP))
        assertEquals(MediaGridSize(4, 228.dp), mediaGridSize(width, 1.5f, MediaGridMode.DESKTOP))
        assertEquals(MediaGridSize(5, 180.dp), mediaGridSize(width, null, MediaGridMode.DESKTOP))

        val media = List(7) { media(it, 1.5) }
        val rows = mediaGridRows(media, width, MediaGridMode.DESKTOP) { it }
        assertEquals(listOf(4, 3), rows.map { it.items.size })
        assertEquals(listOf(228.dp, 228.dp), rows.map { it.cardWidth })
    }

    private fun media(index: Int, aspect: Double?) = MediaSummary(
        id = index.toString(),
        title = "样片 $index",
        cover = ImageRef(url = "https://example.com/cover/$index", aspect = aspect),
    )
}
