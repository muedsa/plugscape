package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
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
        item(key = "media-heading:${key.length}:$key") {
            SectionHeader(title = row.title, modifier = modifier.padding(top = 8.dp))
        }
    }
    // 按实际内容区平分列宽，末行保留空列。TV 网格按封面档位使用固定宽度。
    val rowWidth = modifier.widthIn(max = contentWidth.coerceAtLeast(0.dp))
    val rows = row.items.chunked(size.columns)
    // 栏目键加长度边界，插件 ID 内的分隔符不会串到行号。
    itemsIndexed(rows, key = { index, _ -> "media-row:${key.length}:$key:$index" }) { _, items ->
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

/** 栏目标题可以重复，缺失的 ID 也不能与恰好同名的显式 ID 共用身份。 */
internal fun List<MediaRow>.withMediaSectionKeys(scope: String): List<Pair<String, MediaRow>> {
    val occurrences = mutableMapOf<String, Int>()
    return map { row ->
        val id = row.id?.takeIf(String::isNotBlank)
        val identity = id ?: row.title
        val kind = if (id == null) "title" else "id"
        val base = "$scope:$kind:${identity.length}:$identity"
        val occurrence = occurrences.getOrElse(base) { 0 }
        occurrences[base] = occurrence + 1
        "$base:$occurrence" to row
    }
}

/** TV 横栏只显示同一作品的第一张卡；不同横栏各自处理，不改变点击用的 ID。 */
internal fun List<MediaSummary>.distinctTvRailItems(): List<MediaSummary> = distinctBy(MediaSummary::id)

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
    val visibleItems = remember(items) { items.distinctTvRailItems() }
    val listState = rememberLazyListState()
    val keys = remember(visibleItems) { visibleItems.map { it.id } }
    val focus = rememberTvRowFocus(enabled = true, keys = keys, listState = listState)
    Column(modifier = modifier.fillMaxWidth()) {
        if (title.isNotBlank()) {
            SectionHeader(title = title)
            Spacer(Modifier.height(8.dp))
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().then(focus.group),
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(MediaGridSpacing),
        ) {
            itemsIndexed(visibleItems, key = { _, item -> item.id }) { index, item ->
                val explicitFocus = if (index == 0) firstCardModifier else Modifier
                MediaCard(
                    item = item,
                    aspect = aspect,
                    modifier = focus.item(index).then(explicitFocus).width(cardWidth),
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
    // 保留行级焦点通知供目录预取使用，纵向移动按卡片位置选列，末行不足时就近落焦。
    val rowFocus = if (isTv) Modifier.focusGroup() else Modifier
    Row(
        modifier = modifier.fillMaxWidth().then(rowFocus),
        horizontalArrangement = Arrangement.spacedBy(MediaGridSpacing),
    ) {
        val itemSize = if (cardWidth == null) Modifier.weight(1f) else Modifier.width(cardWidth)
        items.forEach { item -> content(item, itemSize) }
        if (cardWidth == null) {
            repeat(columns - items.size) {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}
