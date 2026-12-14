package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.muedsa.plugscape.ui.components.currentMediaImageLoader
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.EpisodeProgressKey
import com.muedsa.plugscape.core.progressFor
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.ImageRef
import com.muedsa.plugscape.plugin.api.MediaDetail
import com.muedsa.plugscape.ui.components.ActionPill
import com.muedsa.plugscape.ui.components.CompactPagePadding
import com.muedsa.plugscape.ui.components.EpisodeCard
import com.muedsa.plugscape.ui.components.MediaGridMode
import com.muedsa.plugscape.ui.components.MediaGridSpacing
import com.muedsa.plugscape.ui.components.PageActionButton
import com.muedsa.plugscape.ui.components.SectionHeader
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.mediaGridMode
import com.muedsa.plugscape.ui.components.mediaSection
import com.muedsa.plugscape.ui.components.withMediaSectionKeys
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberTvRowFocus
import com.muedsa.plugscape.ui.components.rememberMediaImage
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// 剧集区在详情惰性列表中的位置。调整上方区块时需要同步这里用于 TV 聚焦的索引。
private const val EPISODE_SECTION_INDEX = 2

/** 展示作品元信息、播放线路、剧集与相关推荐。地址解析和播放状态由外层媒体路由维护。 */
@Composable
fun MediaDetailScreen(
    detail: MediaDetail,
    modifier: Modifier = Modifier,
    progress: Map<EpisodeProgressKey, EpisodeProgress> = emptyMap(),
    isFavorite: Boolean = false,
    onPlay: (Episode, lineId: String?) -> Unit,
    onToggleFavorite: (() -> Unit)? = null,
    isTv: Boolean = false,
    initialEpisodeId: String? = null,
    playbackMessage: String? = null,
    hasPlaybackError: Boolean = false,
    onOpenMedia: (String) -> Unit = {},
    onPlaybackLogin: (() -> Unit)? = null,
    initialLineId: String? = null,
    favoriteMessage: String? = null,
    episodeFocusHistory: MutableMap<String?, Episode> = remember(detail.id) { mutableMapOf() },
    onDetailAction: ((actionId: String, lineId: String?) -> Unit)? = null,
) {
    val sources = detail.playSources
    var preferredLineId by remember(detail.id, initialLineId) { mutableStateOf(initialLineId) }
    val selectedSource = sources.firstOrNull { it.id == preferredLineId } ?: sources.firstOrNull()
    val selectedLineId = selectedSource?.id
    val canChooseLine = sources.size > 1
    var showLineDialog by remember(detail.id) { mutableStateOf(false) }
    var previousLineEpisode by remember(detail.id) { mutableStateOf<Episode?>(null) }
    val episodes = selectedSource?.episodes ?: detail.episodes
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val focusEpisode = remember(episodes, selectedLineId, initialLineId, initialEpisodeId, previousLineEpisode) {
        val remembered = episodeFocusHistory[selectedLineId]
        val canonicalId = (remembered ?: previousLineEpisode)?.canonicalEpisodeId?.takeIf(String::isNotBlank)
        // 同线路恢复上次聚焦。首次切换到其他线路时，按插件声明的跨线路标识定位同一集。
        episodes.firstOrNull { it.id == remembered?.id }
            ?: episodes.firstOrNull { selectedLineId == initialLineId && it.id == initialEpisodeId }
            ?: canonicalId?.let { id -> episodes.firstOrNull { it.canonicalEpisodeId == id } }
            ?: episodes.firstOrNull()
    }
    var needsInitialFocus by remember(detail.id, selectedLineId, focusEpisode?.id, isTv) {
        mutableStateOf(isTv && focusEpisode != null)
    }
    val initialFocusModifier = if (needsInitialFocus) {
        Modifier.requestFocusOnPlacement(focusRequester) { needsInitialFocus = false }
    } else {
        Modifier
    }

    // 剧集区可能尚未组合，等待列表获得项目数后先滚到该区，再由剧集卡片在放置时请求焦点。
    LaunchedEffect(needsInitialFocus, selectedLineId, focusEpisode?.id) {
        if (needsInitialFocus && focusEpisode != null) {
            val layout = snapshotFlow { listState.layoutInfo }.first { it.totalItemsCount > EPISODE_SECTION_INDEX }
            if (layout.visibleItemsInfo.none { it.index == EPISODE_SECTION_INDEX }) {
                listState.scrollToItem(EPISODE_SECTION_INDEX)
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    val compactWindow = !isTv && isCompactWindow()
    val mode = mediaGridMode(isTv)
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val image = detail.backdrop?.takeIf { it.url.isNotBlank() }
            ?: detail.cover?.takeIf { it.url.isNotBlank() }
        val landscape = maxWidth > maxHeight
        val compact = maxWidth < 700.dp
        val horizontalPadding = when {
            compactWindow -> CompactPagePadding
            compact -> 20.dp
            else -> 64.dp
        }
        val contentWidth = maxWidth - horizontalPadding * 2
        val episodeColumns = when {
            compact -> 2
            isTv -> 6
            else -> 8
        }
        val ranges = remember(isTv, episodes.size, episodeColumns) {
            if (isTv) tvEpisodeRanges(episodes.size, episodeColumns) else emptyList()
        }
        var selectedRangeIndex by remember(selectedLineId, episodes, ranges, focusEpisode?.id) {
            // 列数或剧集数量改变时，用剧集标识重新定位，旧区间的下标可能已经指向另一组。
            val rememberedId = episodeFocusHistory[selectedLineId]?.id
            val episodeIndex = episodes.indexOfFirst { it.id == rememberedId }.takeIf { it >= 0 }
                ?: episodes.indexOfFirst { it.id == focusEpisode?.id }
            mutableIntStateOf(ranges.indexOfFirst { episodeIndex in it }.coerceAtLeast(0))
        }
        val selectedRange = ranges.getOrNull(selectedRangeIndex)
        val visibleEpisodes = selectedRange?.let { episodes.subList(it.first, it.last + 1) } ?: episodes
        val rangeRequester = remember { FocusRequester() }
        val gridEntryRequester = remember { FocusRequester() }
        val topPadding = when {
            image == null -> if (compactWindow) 8.dp else 16.dp
            compactWindow -> (maxHeight * 0.08f).coerceIn(24.dp, 60.dp)
            else -> (maxHeight * 0.20f).coerceIn(48.dp, 128.dp)
        }
        val metadataWidth = if (image != null && landscape && !compact) {
            Modifier.widthIn(max = maxWidth * 0.60f)
        } else {
            Modifier
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.background,
            contentColor = colors.onBackground,
        ) {
            if (image != null) {
                // 横向窗口按 TvBox 的 16:9 图片区域计算，并为窄窗保留左侧空间。
                val imageHeight = if (landscape) maxHeight * 0.8f else minOf(maxHeight * 0.8f, maxWidth * 0.9f)
                val imageWidth = if (landscape) minOf(imageHeight * (16f / 9f), maxWidth * 0.82f) else maxWidth * 0.88f
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                    DetailBackdrop(image = image, modifier = Modifier.size(imageWidth, imageHeight))
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (isTv) Modifier else Modifier.safeDrawingPadding()),
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = topPadding,
                    bottom = if (compactWindow) CompactPagePadding else 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(
                    if (mode == MediaGridMode.DESKTOP || compactWindow) MediaGridSpacing else 18.dp,
                ),
            ) {
                item {
                    Column(modifier = metadataWidth.fillMaxWidth()) {
                        if (isTv) {
                            // 和标题放在同一项目内，锚点不产生列表间距，也不改变剧集区索引。
                            Spacer(
                                modifier = Modifier
                                    .size(0.dp)
                                    .rememberTvFocus(isTv)
                                    .onFocusChanged { focus ->
                                        if (focus.isFocused && !needsInitialFocus) {
                                            // 零尺寸节点获得焦点后显式复位滚动，露出标题上方的画面。
                                            scope.launch { listState.scrollToItem(0) }
                                        }
                                    }
                                    .focusable(),
                            )
                        }
                        Text(
                            text = detail.title,
                            style = if (compact) {
                                MaterialTheme.typography.headlineMedium
                            } else {
                                MaterialTheme.typography.displaySmall
                            },
                            color = colors.onBackground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        detail.status?.takeIf(String::isNotBlank)?.let { status ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = status,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (detail.tags.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = detail.tags.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        detail.description?.let {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = if (compact) 3 else 5,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                item {
                    Column {
                        // 插件动作使用独立前缀，避免与宿主的收藏或线路按钮使用同一个 ID。
                        val actionKeys = buildList {
                            if (onToggleFavorite != null) add("favorite")
                            if (canChooseLine) add("line")
                            if (onDetailAction != null) detail.actions.forEach { add("plugin:${it.id}") }
                        }
                        val focus = rememberTvRowFocus(isTv, actionKeys)
                        val buttons: @Composable () -> Unit = {
                            if (onToggleFavorite != null) {
                                ActionPill(
                                    text = if (isFavorite) "已收藏" else "收藏",
                                    selected = isFavorite,
                                    modifier = focus.item(0).rememberTvFocus(isTv),
                                    onClick = onToggleFavorite,
                                )
                            }
                            if (canChooseLine) {
                                ActionPill(
                                    text = "线路",
                                    modifier = focus.item(actionKeys.indexOf("line")).rememberTvFocus(isTv),
                                    onClick = { showLineDialog = true },
                                )
                            }
                            if (onDetailAction != null) {
                                val start = actionKeys.size - detail.actions.size
                                detail.actions.forEachIndexed { index, action ->
                                    key(action.id) {
                                        PageActionButton(action, isTv, modifier = focus.item(start + index)) {
                                            onDetailAction(action.id, selectedLineId)
                                        }
                                    }
                                }
                            }
                        }
                        if (isTv) {
                            // TV 始终保持一行动作，避免按钮自动换行后与剧集网格争抢上下键。
                            Row(
                                modifier = Modifier.fillMaxWidth().then(focus.group).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) { buttons() }
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) { buttons() }
                        }
                        favoriteMessage?.let {
                            Text(
                                text = it,
                                color = colors.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }

                item {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SectionHeader(
                                title = "剧集",
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = buildString {
                                    if (canChooseLine && selectedSource != null) {
                                        append(selectedSource.name).append(" · ")
                                    }
                                    append("${episodes.size} 集")
                                },
                                modifier = Modifier.widthIn(max = contentWidth.coerceAtLeast(0.dp) * 0.6f),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        playbackMessage?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hasPlaybackError) colors.error
                                    else colors.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        if (onPlaybackLogin != null) {
                            Button(
                                onClick = onPlaybackLogin,
                                modifier = Modifier.rememberTvFocus(isTv),
                            ) { Text("登录此来源") }
                        }
                        if (selectedRange != null) {
                            EpisodeRangePicker(
                                ranges = ranges,
                                selectedIndex = selectedRangeIndex,
                                width = contentWidth,
                                rangeRequester = rangeRequester,
                                episodeRequester = gridEntryRequester,
                                onSelect = { index ->
                                    if (index != selectedRangeIndex) {
                                        needsInitialFocus = false
                                        selectedRangeIndex = index
                                        episodeFocusHistory[selectedLineId] = episodes[ranges[index].first]
                                    }
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        // 切换区间和线路会更换剧集卡片，避免把旧卡片的焦点节点复用给其他剧集。
                        key(selectedLineId, selectedRange) {
                            EpisodeGrid(
                                episodes = visibleEpisodes,
                                lineId = selectedLineId,
                                columns = episodeColumns,
                                progress = progress,
                                focusEpisodeId = focusEpisode?.id,
                                lastEpisodeId = episodeFocusHistory[selectedLineId]?.id,
                                initialFocusModifier = initialFocusModifier,
                                rangeRequester = rangeRequester.takeIf { selectedRange != null },
                                gridEntryRequester = gridEntryRequester.takeIf { selectedRange != null },
                                showFocus = isTv,
                                onFocus = { episode -> episodeFocusHistory[selectedLineId] = episode },
                                onPlay = { episode -> onPlay(episode, selectedLineId) },
                            )
                        }
                    }
                }

                detail.rows.withMediaSectionKeys("related").forEach { (key, row) ->
                    mediaSection(
                        key = key,
                        row = row,
                        contentWidth = contentWidth,
                        mode = mode,
                        onItemClick = { onOpenMedia(it.id) },
                    )
                }
            }
        }
    }

    if (showLineDialog && canChooseLine && selectedLineId != null) {
        PlaybackChoiceDialog(
            title = "选择线路",
            labels = sources.map { it.name },
            selectedIndex = sources.indexOfFirst { it.id == selectedLineId },
            isTv = isTv,
            onSelect = { index ->
                val nextLineId = sources[index].id
                if (nextLineId != selectedLineId) {
                    previousLineEpisode = episodeFocusHistory[selectedLineId] ?: focusEpisode
                    preferredLineId = nextLineId
                }
                showLineDialog = false
            },
            onDismiss = { showLineDialog = false },
        )
    }
}

/** 图片起始侧和底部渐隐到详情页背景，渐变范围与图片区域对齐。 */
@Composable
private fun DetailBackdrop(image: ImageRef, modifier: Modifier) {
    val background = MaterialTheme.colorScheme.background
    val horizontalScrim = if (LocalLayoutDirection.current == LayoutDirection.Ltr) {
        Brush.horizontalGradient(0f to background, 0.8f to Color.Transparent)
    } else {
        Brush.horizontalGradient(0.2f to Color.Transparent, 1f to background)
    }
    Box(modifier) {
        AsyncImage(
            model = rememberMediaImage(image, crossfade = true),
            imageLoader = currentMediaImageLoader(),
            contentDescription = null,
            modifier = Modifier.matchParentSize(),
            contentScale = ContentScale.Crop,
        )
        Box(
            Modifier.matchParentSize()
                .background(horizontalScrim)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.5f to background.copy(alpha = 0.3f),
                        1f to background,
                    ),
                ),
        )
    }
}

@Composable
private fun EpisodeGrid(
    episodes: List<Episode>,
    lineId: String?,
    columns: Int,
    progress: Map<EpisodeProgressKey, EpisodeProgress>,
    focusEpisodeId: String?,
    lastEpisodeId: String?,
    initialFocusModifier: Modifier,
    rangeRequester: FocusRequester?,
    gridEntryRequester: FocusRequester?,
    showFocus: Boolean,
    onFocus: (Episode) -> Unit,
    onPlay: (Episode) -> Unit,
) {
    // 把整个剧集区作为一个入口，组内按位置上下移动。区间按钮的下键也指向同一集。
    val focus = rememberTvRowFocus(
        enabled = showFocus,
        keys = if (showFocus) episodes.map { it.id } else emptyList(),
        selectedKey = lastEpisodeId ?: focusEpisodeId,
        entryRequester = gridEntryRequester,
    )
    Column(modifier = focus.group, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        episodes.chunked(columns).forEachIndexed { rowIndex, chunk ->
            val returnToRange = if (rowIndex == 0 && rangeRequester != null) {
                Modifier.focusProperties { up = rangeRequester }
            } else Modifier
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                chunk.forEachIndexed { columnIndex, episode ->
                    val recordFocus = if (showFocus) {
                        Modifier.onFocusChanged { if (it.isFocused) onFocus(episode) }
                    } else Modifier
                    EpisodeCard(
                        episode = episode,
                        progress = progress.progressFor(episode, lineId),
                        modifier = Modifier.weight(1f)
                            .then(returnToRange)
                            .then(focus.item(rowIndex * columns + columnIndex))
                            .then(if (episode.id == focusEpisodeId) initialFocusModifier else Modifier)
                            .then(recordFocus),
                        showFocus = showFocus,
                        onClick = { onPlay(episode) },
                    )
                }
                repeat(columns - chunk.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
