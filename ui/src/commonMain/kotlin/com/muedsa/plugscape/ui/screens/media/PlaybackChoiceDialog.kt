package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.ui.components.ActionPill
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement

/** 剧集线路、播放地址和剧集区间共用单选弹窗。打开时先显示当前项，TV 在放置后聚焦该项。 */
@Composable
internal fun PlaybackChoiceDialog(
    title: String,
    labels: List<String>,
    selectedIndex: Int,
    isTv: Boolean,
    grid: Boolean = false,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = selectedIndex.takeIf { it in labels.indices } ?: 0)
    val selectedRequester = remember { FocusRequester() }
    var focusSelected by remember(isTv) { mutableStateOf(isTv) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyVerticalGrid(
                columns = if (grid) GridCells.Adaptive(96.dp) else GridCells.Fixed(1),
                state = gridState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(if (grid) 8.dp else 0.dp),
            ) {
                itemsIndexed(labels) { index, label ->
                    val selected = index == selectedIndex
                    val focus = if (selected && focusSelected) {
                        Modifier.requestFocusOnPlacement(selectedRequester) { focusSelected = false }
                    } else Modifier
                    if (grid) {
                        ActionPill(
                            text = label,
                            modifier = focus.fillMaxWidth().rememberTvFocus(isTv),
                            selected = selected,
                            onClick = { onSelect(index) },
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .then(focus)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { onSelect(index) },
                                )
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
