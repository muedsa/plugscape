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
        val expected = listOf("sample:heading", "sample:row:0:0", "sample:row:2:1", "sample:row:4:2")
        assertEquals(expected, sectionKeys(MediaGridMode.MOBILE, 328.dp))
        assertEquals(expected, sectionKeys(MediaGridMode.MOBILE, 948.dp))
    }

    @Test
    fun onlyTvCanRegisterTheSectionAsAHorizontallyScrollingItem() {
        assertEquals(listOf("sample"), sectionKeys(MediaGridMode.TV, 948.dp))
        val grid = listOf("sample:heading", "sample:row:0:0")
        assertEquals(grid, sectionKeys(MediaGridMode.TV, 948.dp, horizontalOnTv = false))
        assertEquals(grid, sectionKeys(MediaGridMode.DESKTOP, 948.dp))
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
