package com.muedsa.plugscape.ui.screens.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EpisodeRangesTest {
    @Test
    fun leavesShortListsUngroupedAtEachWidth() {
        assertTrue(tvEpisodeRanges(0, columns = 6).isEmpty())
        assertTrue(tvEpisodeRanges(12, columns = 6).isEmpty())
        assertTrue(tvEpisodeRanges(24, columns = 6).isEmpty())
        assertTrue(tvEpisodeRanges(8, columns = 2).isEmpty())
    }

    @Test
    fun distributesRowsAcrossRangesWhenAnotherRangeIsNeeded() {
        assertEquals(listOf(0..17, 18..24), tvEpisodeRanges(25, columns = 6))
        assertEquals(listOf(0..7, 8..12), tvEpisodeRanges(13, columns = 2))
        assertEquals(listOf(0..23, 24..47, 48..71, 72..95, 96..119), tvEpisodeRanges(120, columns = 6))
    }

    @Test
    fun keepsPluginOrderAndIncludesEveryEpisodeInLongLists() {
        for (columns in listOf(2, 6)) {
            for (total in (columns * 4 + 1)..325) {
                val ranges = tvEpisodeRanges(total, columns)
                assertEquals((0 until total).toList(), ranges.flatMap { it.toList() })
                assertTrue(ranges.all { it.count() in 1..(columns * 4) })
            }
        }
    }
}
