package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.ui.components.ActionPill
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.tvVerticalEntry

private const val MaxRowsPerRange = 4

/** 根据当前 TV 网格可容纳的行数决定是否分段。区间包含列表下标，按整行均摊，避免最后一段只剩一集。 */
internal fun tvEpisodeRanges(episodeCount: Int, columns: Int): List<IntRange> {
    if (episodeCount <= columns * MaxRowsPerRange) return emptyList()

    val rowCount = (episodeCount - 1) / columns + 1
    val rangeCount = (rowCount - 1) / MaxRowsPerRange + 1
    val rowsPerRange = rowCount / rangeCount
    val extraRows = rowCount % rangeCount
    var start = 0
    return List(rangeCount) { index ->
        val rows = rowsPerRange + if (index < extraRows) 1 else 0
        val end = start + minOf(rows * columns, episodeCount - start)
        val range = start until end
        start = end
        range
    }
}

/** 可见区放得下时直接列出区间。剧集更多时，从同一入口打开可用方向键浏览的区间网格。 */
@Composable
internal fun EpisodeRangePicker(
    ranges: List<IntRange>,
    selectedIndex: Int,
    width: Dp,
    rangeRequester: FocusRequester,
    episodeRequester: FocusRequester,
    onSelect: (Int) -> Unit,
) {
    val buttonWidth = 96.dp
    val spacing = 8.dp
    val enterEpisodes = Modifier.focusProperties { down = episodeRequester }
    if ((buttonWidth + spacing) * ranges.size - spacing <= width) {
        Row(
            modifier = Modifier.tvVerticalEntry(true, rangeRequester),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            ranges.forEachIndexed { index, range ->
                val selected = index == selectedIndex
                val focus = if (selected) Modifier.focusRequester(rangeRequester) else Modifier
                ActionPill(
                    text = range.label(),
                    selected = selected,
                    modifier = enterEpisodes.then(focus).width(buttonWidth).rememberTvFocus(true),
                    onClick = { onSelect(index) },
                )
            }
        }
    } else {
        var showDialog by remember(ranges) { mutableStateOf(false) }
        ActionPill(
            text = "选集 · ${ranges[selectedIndex].label()}",
            modifier = enterEpisodes.focusRequester(rangeRequester).rememberTvFocus(true),
            onClick = { showDialog = true },
        )
        if (showDialog) {
            PlaybackChoiceDialog(
                title = "选择剧集区间",
                labels = ranges.map { it.label() },
                selectedIndex = selectedIndex,
                isTv = true,
                grid = true,
                onSelect = { index ->
                    onSelect(index)
                    showDialog = false
                },
                onDismiss = { showDialog = false },
            )
        }
    }
}

private fun IntRange.label(): String = "${first + 1}–${last + 1}"
