package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.MediaSummary

/** 媒体栏目按平台排版，手机双栏和桌面自适应网格的各行加入页面的垂直惰性列表。 */
internal fun LazyListScope.mediaSection(
    key: String,
    row: MediaRow,
    contentWidth: Dp,
    mode: MediaGridMode,
    modifier: Modifier = Modifier,
    horizontalOnTv: Boolean = true,
    railContentKey: Any? = null,
    firstCardModifier: Modifier = Modifier,
    onItemClick: (MediaSummary) -> Unit,
) {
    if (row.items.isEmpty()) return
    val aspect = row.items.mediaCardAspect(row.layout, row.aspect)
    val size = mediaGridSize(contentWidth, aspect, mode)
    val isTv = mode == MediaGridMode.TV
    if (isTv && horizontalOnTv) {
        item(key = key) {
            key(railContentKey) {
                TvMediaRail(
                    title = row.title,
                    items = row.items,
                    modifier = modifier,
                    aspect = aspect,
                    cardWidth = size.cardWidth,
                    firstCardModifier = firstCardModifier,
                    onItemClick = onItemClick,
                )
            }
        }
        return
    }

    if (row.title.isNotBlank()) {
        item(key = "${key}:heading") {
            SectionHeader(title = row.title, modifier = modifier.padding(top = 8.dp))
        }
    }
    // 按实际内容区平分列宽，末行保留空列。TV 网格按封面档位使用固定宽度。
    val rowWidth = modifier.widthIn(max = contentWidth.coerceAtLeast(0.dp))
    val rows = row.items.chunked(size.columns)
    itemsIndexed(rows, key = { index, items -> "${key}:row:${items.first().id}:$index" }) { _, items ->
        MediaGridRow(
            items = items,
            modifier = rowWidth,
            isTv = isTv,
            columns = size.columns,
            cardWidth = size.cardWidth.takeIf { isTv },
        ) { item, cardModifier ->
            MediaCard(
                item = item,
                aspect = aspect,
                modifier = cardModifier,
                showFocus = isTv,
                onClick = { onItemClick(item) },
            )
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onAction)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }
}

/** TV 栏目按卡片 ID 保持惰性列表状态，切行时恢复上次聚焦的卡片。 */
@Composable
private fun TvMediaRail(
    title: String,
    items: List<MediaSummary>,
    modifier: Modifier,
    aspect: Float?,
    cardWidth: Dp,
    firstCardModifier: Modifier,
    onItemClick: (MediaSummary) -> Unit,
) {
    val (rowFocus, firstCardFocus) = rememberTvRowFocus(enabled = true, lazy = true)
    Column(modifier = modifier.fillMaxWidth()) {
        if (title.isNotBlank()) {
            SectionHeader(title = title)
            Spacer(Modifier.height(8.dp))
        }
        LazyRow(
            modifier = rowFocus,
            horizontalArrangement = Arrangement.spacedBy(MediaGridSpacing),
        ) {
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                val focus = if (index == 0) firstCardFocus.then(firstCardModifier) else Modifier
                MediaCard(
                    item = item,
                    aspect = aspect,
                    modifier = focus.width(cardWidth),
                    showFocus = true,
                    onClick = { onItemClick(item) },
                )
            }
        }
    }
}

@Composable
internal fun <T> MediaGridRow(
    items: List<T>,
    modifier: Modifier = Modifier,
    isTv: Boolean = false,
    cardWidth: Dp? = null,
    columns: Int = items.size,
    content: @Composable (T, Modifier) -> Unit,
) {
    val (rowFocus, firstCardFocus) = rememberTvRowFocus(isTv && items.isNotEmpty())
    Row(
        modifier = modifier.fillMaxWidth().then(rowFocus),
        horizontalArrangement = Arrangement.spacedBy(MediaGridSpacing),
    ) {
        val itemSize = if (cardWidth == null) Modifier.weight(1f) else Modifier.width(cardWidth)
        items.forEachIndexed { index, item ->
            val cardFocus = if (index == 0) firstCardFocus else Modifier
            content(item, itemSize.then(cardFocus))
        }
        if (cardWidth == null) {
            repeat(columns - items.size) {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}
