package com.muedsa.plugscape.ui.navigation

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.ui.components.LocalTvFocus
import com.muedsa.plugscape.ui.components.LocalTvRailFocus
import com.muedsa.plugscape.ui.components.TvFocusHistory
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement

/** TV 一级导航。左侧导览与右侧内容分别形成焦点组，方向键进入内容区时优先恢复当前栏目的焦点。 */
@Composable
internal fun TvAppShell(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val selectedRailItem = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }
    val screenFocus = LocalTvFocus.current
    // 栏目的内容焦点也会记录到外层页面，供关闭插件详情或媒体页面后恢复。
    val contentHistory = remember(selected, screenFocus) { TvFocusHistory(screenFocus) }
    var focusSelected by remember(selected) { mutableStateOf(true) }
    val pagePadding = PaddingValues(start = 24.dp, end = 32.dp)
    val bodyPadding = if (selected == AppTab.HOME) Modifier else Modifier.padding(pagePadding)
    Row(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxHeight().width(128.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 28.dp)
                    .onPreviewKeyEvent { event ->
                        event.key == Key.DirectionRight && event.type == KeyEventType.KeyDown &&
                            (contentHistory.restore() || contentFocus.requestFocus())
                    }
                    .focusProperties {
                        onEnter = {
                            if (requestedFocusDirection == FocusDirection.Left) {
                                selectedRailItem.requestFocus()
                            }
                        }
                    }
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Plugscape",
                    modifier = Modifier.padding(start = 8.dp, bottom = 16.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                for (tab in listOf(AppTab.HOME, AppTab.SEARCH, AppTab.SOURCES, AppTab.SETTINGS)) {
                    if (tab == AppTab.SETTINGS) Spacer(Modifier.weight(1f))
                    TvRailItem(
                        tab = tab,
                        selected = selected == tab,
                        modifier = when {
                            selected != tab -> Modifier
                            focusSelected -> Modifier.requestFocusOnPlacement(selectedRailItem) { focusSelected = false }
                            else -> Modifier.focusRequester(selectedRailItem)
                        },
                        onClick = { onSelect(tab) },
                    )
                }
            }
        }
        key(selected) {
            CompositionLocalProvider(
                LocalTvFocus provides contentHistory,
                LocalTvRailFocus provides selectedRailItem,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(vertical = 24.dp)
                        .then(bodyPadding)
                        .focusRequester(contentFocus)
                        .focusGroup(),
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun TvRailItem(
    tab: AppTab,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics { this.selected = selected }
            .rememberTvFocus(enabled = true),
        shape = shape,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
    ) {
        Text(
            text = tab.title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
        )
    }
}
