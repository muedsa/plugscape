package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.plugin.api.ImageRef
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.MediaSummary
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaSectionTest {
    @Test
    fun mobileAddsTwoColumnRowsToTheVerticalListAcrossWindowWidths() {
        val expected = listOf("media-heading:6:sample", "media-row:6:sample:0", "media-row:6:sample:1", "media-row:6:sample:2")
        assertEquals(expected, sectionKeys(MediaGridMode.MOBILE, 328.dp))
        assertEquals(expected, sectionKeys(MediaGridMode.MOBILE, 948.dp))
    }

    @Test
    fun onlyTvCanRegisterTheSectionAsAHorizontallyScrollingItem() {
        assertEquals(listOf("sample"), sectionKeys(MediaGridMode.TV, 948.dp))
        val grid = listOf("media-heading:6:sample", "media-row:6:sample:0")
        assertEquals(grid, sectionKeys(MediaGridMode.TV, 948.dp, horizontalOnTv = false))
        assertEquals(grid, sectionKeys(MediaGridMode.DESKTOP, 948.dp))
    }

    @Test
    fun tvRailKeepsFirstCardForEachIdWithinThatRailOnly() {
        val original = MediaSummary("same", "First")
        val duplicate = MediaSummary("same", "Second")
        val other = MediaSummary("other", "Other")
        assertEquals(listOf(original, other), listOf(original, duplicate, other).distinctTvRailItems())
        assertEquals(listOf(duplicate), listOf(duplicate).distinctTvRailItems())
    }

    @Test
    fun sameTitleAndExplicitIdDoNotDropOrMergeSections() {
        val item = MediaSummary("same", "Card")
        val noId = MediaRow(title = "Same", items = listOf(item))
        val explicit = noId.copy(id = "Same")
        val rows = listOf(noId, noId, explicit, explicit)
        val keyed = rows.withMediaSectionKeys("plugin-home")
        assertEquals(rows, keyed.map { it.second })
        assertEquals(4, keyed.map { it.first }.distinct().size)
        assertEquals(keyed, rows.withMediaSectionKeys("plugin-home"))
    }

    @Test
    fun gridKeysRemainDifferentWhenPluginIdsContainOldSeparators() {
        val scope = RecordingListScope()
        for ((section, mediaId) in listOf("a" to "b:row:c", "a:row:b" to "c")) {
            scope.mediaSection(
                key = section,
                row = MediaRow(title = "Title", items = listOf(MediaSummary(mediaId, "Card"))),
                contentWidth = 328.dp,
                mode = MediaGridMode.MOBILE,
                onItemClick = {},
            )
        }
        assertEquals(4, scope.keys.size)
        assertEquals(4, scope.keys.distinct().size)
    }

    private fun sectionKeys(mode: MediaGridMode, width: Dp, horizontalOnTv: Boolean = true): List<Any?> {
        val scope = RecordingListScope()
        scope.mediaSection(
            key = "sample",
            row = MediaRow(
                title = "示例栏目",
                items = List(5) { index ->
                    MediaSummary(index.toString(), "样片 $index", cover = ImageRef("image", aspect = 0.707))
                },
            ),
            contentWidth = width,
            mode = mode,
            horizontalOnTv = horizontalOnTv,
            onItemClick = {},
        )
        return scope.keys
    }

    private class RecordingListScope : LazyListScope {
        val keys = mutableListOf<Any?>()

        override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
            keys += key
        }

        override fun items(
            count: Int,
            key: ((Int) -> Any)?,
            contentType: (Int) -> Any?,
            itemContent: @Composable LazyItemScope.(Int) -> Unit,
        ) {
            repeat(count) { index -> keys += key?.invoke(index) }
        }
    }
}
