package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.DandanplayEpisode
import com.muedsa.plugscape.core.DandanplayGateway
import com.muedsa.plugscape.core.DandanplaySearchResult
import com.muedsa.plugscape.core.DandanplayWork
import com.muedsa.plugscape.core.dandanplaySearchTitles
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.DanmakuMatch
import com.muedsa.plugscape.plugin.api.DanmakuMatchDb
import com.muedsa.plugscape.ui.components.PlugscapeTextField
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberTvRowFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import kotlinx.coroutines.launch

/** 先按作品名搜索，再从作品的剧集中选定弹幕库。关闭弹窗时取消当前查询。 */
@Composable
internal fun DandanplayMatchDialog(
    gateway: DandanplayGateway,
    initialTitle: String,
    initialDb: DanmakuMatchDb?,
    aliases: List<String>,
    isTv: Boolean,
    onDismiss: () -> Unit,
    onSelect: suspend (DandanplayEpisode) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val firstRequester = remember { FocusRequester() }
    val worksListState = rememberLazyListState()
    val titleChoices = remember(initialTitle, aliases) {
        dandanplaySearchTitles(initialTitle, aliases).takeIf { titles ->
            titles.any { it != initialTitle.trim() }
        }.orEmpty()
    }
    var focusFirst by remember { mutableStateOf(isTv) }
    var query by remember { mutableStateOf(initialTitle) }
    var db by remember { mutableStateOf(initialDb ?: DanmakuMatchDb.ANIME) }
    var result by remember { mutableStateOf<DandanplaySearchResult?>(null) }
    var selectedWork by remember { mutableStateOf<DandanplayWork?>(null) }
    var episodes by remember { mutableStateOf<List<DandanplayEpisode>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val work = selectedWork
    val works = result?.works.orEmpty()
    val canSearch = query.trim().length >= 2

    fun initialFocus(selected: Boolean): Modifier = if (selected && focusFirst && !busy) {
        Modifier.requestFocusOnPlacement(firstRequester) { focusFirst = false }
    } else Modifier

    fun request(load: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                runCatchingCancellable { load() }.onFailure { failure ->
                    logFailure("Dandanplay", failure) { "手动匹配弹幕失败" }
                    error = failure.message ?: "无法完成弹幕匹配"
                }
            } finally {
                busy = false
            }
        }
    }

    fun search(value: String = query) {
        val title = value.trim()
        if (busy || title.length < 2) return
        query = title
        keyboard?.hide()
        // 手动搜索只传作品名。返回的剧集由用户选择，方便修正站点和弹幕库的集号差异。
        val hint = DanmakuMatch(title = title, db = db)
        request {
            result = null
            result = gateway.search(hint)
            worksListState.requestScrollToItem(0)
            focusFirst = isTv
        }
    }

    fun backToWorks() {
        selectedWork = null
        episodes = emptyList()
        error = null
        worksListState.requestScrollToItem(0)
        focusFirst = isTv
    }

    AlertDialog(
        onDismissRequest = {
            if (work != null && !busy) backToWorks() else onDismiss()
        },
        title = { Text(if (work == null) "匹配弹幕" else "选择弹幕剧集") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (work == null) {
                    PlugscapeTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            result = null
                            error = null
                        },
                        enabled = !busy,
                        label = "作品名",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        fieldModifier = Modifier
                            .rememberTvFocus(isTv)
                            .then(initialFocus(!canSearch && works.isEmpty())),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                    )
                    val dbFocus = rememberTvRowFocus(isTv && !busy, DanmakuMatchDb.entries.map { it.name }, db.name)
                    Row(
                        modifier = Modifier.fillMaxWidth().then(dbFocus.group),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DanmakuMatchDb.entries.forEachIndexed { index, option ->
                            FilterChip(
                                selected = db == option,
                                enabled = !busy,
                                onClick = {
                                    if (db != option) {
                                        db = option
                                        result = null
                                        error = null
                                    }
                                },
                                label = { Text(if (option == DanmakuMatchDb.ANIME) "动画库" else "TMDB") },
                                modifier = dbFocus.item(index).rememberTvFocus(isTv),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            enabled = canSearch && !busy,
                            onClick = { search() },
                            modifier = Modifier.rememberTvFocus(isTv)
                                .then(initialFocus(canSearch && works.isEmpty())),
                        ) { Text("搜索") }
                    }
                } else {
                    Text(work.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

                if (work == null && result != null && works.isEmpty()) Text("未找到作品")
                if (work == null && result?.hasMore == true) Text("结果较多，可以用完整作品名缩小范围")
                if (work != null && episodes.isEmpty()) Text("该作品没有可匹配的剧集")

                // 切换作品时重建列表，从首集开始浏览，TV 焦点也落到当前列表首项。
                key(work?.id) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        state = if (work == null) worksListState else rememberLazyListState(),
                    ) {
                        if (work == null) {
                            itemsIndexed(works) { index, candidate ->
                                DandanplayMatchChoice(
                                    title = candidate.title,
                                    detail = candidate.subtitle.orEmpty(),
                                    enabled = !busy,
                                    modifier = Modifier.rememberTvFocus(isTv).then(initialFocus(index == 0)),
                                    onClick = {
                                        request {
                                            episodes = gateway.episodes(candidate)
                                            selectedWork = candidate
                                            focusFirst = isTv
                                        }
                                    },
                                )
                            }
                            if (titleChoices.isNotEmpty()) {
                                // 别名和结果共用受限高度的列表，长列表也能用遥控器逐项访问。
                                item { Text("可选搜索标题", style = MaterialTheme.typography.labelLarge) }
                                items(titleChoices, key = { title -> "search-title:$title" }) { title ->
                                    DandanplayMatchChoice(
                                        title = title,
                                        detail = if (title == initialTitle.trim()) "主标题" else "",
                                        enabled = !busy,
                                        modifier = Modifier.rememberTvFocus(isTv),
                                        onClick = { search(title) },
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(episodes) { index, episode ->
                                val detail = listOfNotNull(episode.season, episode.number?.let { "第 $it 集" })
                                    .joinToString(" · ")
                                DandanplayMatchChoice(
                                    title = episode.title,
                                    detail = detail,
                                    enabled = !busy,
                                    modifier = Modifier.rememberTvFocus(isTv).then(initialFocus(index == 0)),
                                    onClick = {
                                        request {
                                            onSelect(episode)
                                            onDismiss()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (work != null) {
                TextButton(
                    onClick = ::backToWorks,
                    enabled = !busy,
                    modifier = Modifier.rememberTvFocus(isTv).then(initialFocus(episodes.isEmpty())),
                ) { Text("返回作品") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.rememberTvFocus(isTv)) { Text("取消") }
        },
    )
}

@Composable
private fun DandanplayMatchChoice(
    title: String,
    detail: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
