package com.muedsa.plugscape.ui.screens.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.FavoriteStore
import com.muedsa.plugscape.core.WatchStore
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.ImageRef
import com.muedsa.plugscape.plugin.api.MediaSummary
import com.muedsa.plugscape.ui.components.LocalTvFocus
import com.muedsa.plugscape.ui.components.MediaCard
import com.muedsa.plugscape.ui.components.MediaGridRow
import com.muedsa.plugscape.ui.components.MediaGridSpacing
import com.muedsa.plugscape.ui.components.asSummary
import com.muedsa.plugscape.ui.components.mediaGridMode
import com.muedsa.plugscape.ui.components.mediaGridRows
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.components.unchangedSince
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal enum class LibraryPage(
    val title: String,
    val emptyMessage: String,
    val removeLabel: String,
) {
    FAVORITES("收藏", "还没有收藏的作品", "取消收藏"),
    HISTORY("最近观看", "还没有观看记录", "删除记录"),
}

/** 展示当前插件的收藏或最近观看。观看记录按集展示，打开卡片时同时传递续播信息。 */
@Composable
internal fun LibraryContent(
    page: LibraryPage,
    sourceId: String,
    favoriteStore: FavoriteStore?,
    watchStore: WatchStore?,
    isTv: Boolean,
    active: Boolean,
    onOpenMedia: (String, EpisodeProgress?) -> Unit,
    onEmpty: () -> Unit,
) {
    val updates = remember(page, sourceId, favoriteStore, watchStore) {
        val entries = when (page) {
            LibraryPage.FAVORITES -> favoriteStore?.favorites(sourceId)?.map { records ->
                records.map { record ->
                    LibraryEntry(
                        media = MediaSummary(
                            id = record.mediaId,
                            title = record.title,
                            subtitle = record.subtitle,
                            cover = record.coverUrl?.let {
                                ImageRef(url = it, aspect = record.coverAspect, headers = record.coverHeaders)
                            },
                        ),
                    )
                }
            }

            LibraryPage.HISTORY -> watchStore?.history(sourceId)?.map { records ->
                records.map { record ->
                    LibraryEntry(record.asSummary(), record.episode)
                }
            }
        } ?: flowOf(emptyList())
        entries.map { Result.success(it) }.catch { error ->
            if (error is CancellationException) throw error
            logFailure("Library", error) { "读取插件 $sourceId 的${page.title}失败" }
            emit(Result.failure(error))
        }
    }
    val result by updates.collectAsState(null)
    val snapshot = result
    val entries = snapshot?.getOrNull().orEmpty()
    val scope = rememberCoroutineScope()
    var removal by remember { mutableStateOf<LibraryEntry?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val history = LocalTvFocus.current
    var anchor by remember { mutableStateOf<LibraryFocusAnchor?>(null) }

    fun saveAnchor(entry: LibraryEntry) {
        if (!isTv) return
        anchor = LibraryFocusAnchor(entry.key, entries.indexOfFirst { it.key == entry.key }, history?.generation)
    }

    // 操作成功与数据库通知的先后顺序不固定。只在新快照确实改变了位置、用户没有移走时恢复。
    // 从详情返回时，同一条历史可能已移到最前面，取消收藏则选原下标处的新卡片。
    val restore = if (active && snapshot?.isSuccess == true && history.unchangedSince(anchor?.generation)) anchor else null
    val restoreIndex = remember(restore, entries) { restore?.targetIndex(entries) }
    LaunchedEffect(restore, restoreIndex) {
        if (restore != null && restoreIndex != null && entries.isEmpty()) {
            anchor = null
            onEmpty()
        }
    }

    fun remove(entry: LibraryEntry) {
        error = null
        saveAnchor(entry)
        scope.launch {
            runCatchingCancellable {
                when (page) {
                    LibraryPage.FAVORITES -> checkNotNull(favoriteStore).remove(sourceId, entry.media.id)
                    LibraryPage.HISTORY -> checkNotNull(watchStore).removeProgress(
                        sourceId, entry.media.id, checkNotNull(entry.episode).progressKey,
                    )
                }
            }.onFailure { failure ->
                anchor = null
                logFailure("Library", failure) { "插件 $sourceId 的${page.removeLabel}操作失败" }
                error = "${page.removeLabel}失败，请重试"
            }
        }
    }

    val showHistory = page == LibraryPage.HISTORY
    val mode = mediaGridMode(isTv)
    Column(Modifier.fillMaxSize()) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            snapshot == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }

            snapshot.isFailure -> Text(
                text = "读取${page.title}失败，请切换页签后重试",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 16.dp),
            )

            entries.isEmpty() -> Text(
                text = page.emptyMessage,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )

            else -> BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                val rows = remember(entries, maxWidth, mode) {
                    mediaGridRows(entries, maxWidth, mode) { it.media }
                }
                val listState = rememberLazyListState()
                val requester = remember { FocusRequester() }
                val target = restoreIndex?.let { entries.getOrNull(it) }
                LaunchedEffect(restoreIndex, rows) {
                    if (restoreIndex == null) return@LaunchedEffect
                    val index = rows.indexOfLast { it.startIndex <= restoreIndex }
                    if (index >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                        listState.scrollToItem(index)
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(MediaGridSpacing),
                ) {
                    items(rows, key = { row -> row.items.first().key }) { row ->
                        MediaGridRow(row.items, isTv = isTv, cardWidth = row.cardWidth) { entry, modifier ->
                            key(entry.key) {
                                val focus = if (target?.key == entry.key) {
                                    Modifier.requestFocusOnPlacement(requester) { anchor = null }
                                } else Modifier
                                MediaCard(
                                    item = entry.media,
                                    aspect = row.aspect,
                                    modifier = modifier.then(focus),
                                    progress = entry.episode?.ratio,
                                    showFocus = isTv,
                                    onLongClickLabel = page.removeLabel,
                                    onLongClick = { removal = entry },
                                    onClick = {
                                        saveAnchor(entry)
                                        onOpenMedia(entry.media.id, entry.episode)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    removal?.let { entry ->
        val cancelFocusRequester = remember { FocusRequester() }
        var focusCancel by remember { mutableStateOf(isTv) }
        val title = "《${entry.media.title}》"
        val episode = entry.episode?.episodeTitle?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text(if (showHistory) "删除观看记录？" else "取消收藏？") },
            text = {
                Text(
                    if (showHistory) "$title$episode\n删除后将清除该集的续播位置。"
                    else "将${title}移出收藏。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        removal = null
                        remove(entry)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(page.removeLabel) }
            },
            dismissButton = {
                TextButton(
                    onClick = { removal = null },
                    modifier = if (focusCancel) {
                        Modifier.requestFocusOnPlacement(cancelFocusRequester) { focusCancel = false }
                    } else Modifier,
                ) { Text("取消") }
            },
        )
    }
}

private data class LibraryFocusAnchor(val key: String, val index: Int, val generation: Long?) {
    /** 原位未变时由页面自身恢复；空列表用 -1 表示应退回当前页签。 */
    fun targetIndex(entries: List<LibraryEntry>): Int? {
        val current = entries.indexOfFirst { it.key == key }
        if (current == index) return null
        return if (current >= 0) current else minOf(index, entries.lastIndex)
    }
}

private data class LibraryEntry(
    val media: MediaSummary,
    val episode: EpisodeProgress? = null,
) {
    // 插件可自定义作品和剧集 ID，长度前缀可避免组合键发生碰撞。
    val key: String get() = "${media.id.length}:${media.id}${episode?.progressKey?.value.orEmpty()}"
}
