package com.muedsa.plugscape.ui.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.SourceSearchGateway
import com.muedsa.plugscape.core.SourceSearchResult
import com.muedsa.plugscape.core.SourceSearchStatus
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.ui.components.MediaGridSpacing
import com.muedsa.plugscape.ui.components.mediaGridMode
import com.muedsa.plugscape.ui.components.mediaSection
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.navigation.AutoOpenPluginAuthentication
import com.muedsa.plugscape.ui.navigation.PluginAuthenticationRequest
import com.muedsa.plugscape.ui.screens.media.MediaTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/** 根据入口选择搜索范围。结果共用分端媒体布局，登录后用已提交的关键词重试。 */
@Composable
internal fun SearchScreen(
    gateway: SourceSearchGateway?,
    onOpenMedia: (MediaTarget) -> Unit,
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)?,
    modifier: Modifier = Modifier,
    isTv: Boolean = false,
    sourceId: String? = null,
    active: Boolean = true,
    phoneSearchInput: PhoneSearchInput? = null,
) {
    val scope = rememberCoroutineScope()
    val resultListState = rememberLazyListState()
    val searchControlRequester = remember { FocusRequester() }
    val resultRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }
    var submittedFromPhone by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<SearchGroup>?>(null) }
    val pageLoads = remember { mutableMapOf<String, Job>() }
    var searchVersion by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var focusResults by remember { mutableStateOf(false) }
    var focusSourceId by remember { mutableStateOf<String?>(null) }
    val remoteInput = phoneSearchInput.takeIf { isTv }
    // 搜索页仍可能留在导航栈中。失去前台后立即结束扫码会话。
    var showPhoneInput by remember(active, remoteInput) { mutableStateOf(false) }

    fun submitSearch(keyword: String = query.trim(), fromPhone: Boolean = false) {
        if (keyword.isEmpty() || searching) return
        pageLoads.values.forEach { it.cancel() }
        pageLoads.clear()
        submittedQuery = keyword
        submittedFromPhone = fromPhone
        searchVersion++
        resultListState.requestScrollToItem(0)
        results = emptyList()
        searching = true
        message = null
        focusResults = isTv
        focusSourceId = null
        if (isTv) keyboardController?.hide()
        scope.launch {
            try {
                val matches = if (sourceId == null) gateway?.search(keyword) else gateway?.searchSource(sourceId, keyword)
                // 聚合结果按来源实际完成的顺序发布，较慢的来源不会挡住已经可浏览的结果。
                matches?.collect { result ->
                    results = results.orEmpty() + SearchGroup(result)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (results.isNullOrEmpty()) results = null
                message = error.message?.let { "搜索失败：$it" } ?: "搜索失败"
            } finally {
                searching = false
            }
        }
    }

    /** 下一页与登录后重试只更新对应来源。新搜索会取消旧请求并拒收迟到的结果。 */
    fun loadPage(id: String, page: Int, version: Int = searchVersion) {
        if (version != searchVersion || pageLoads[id]?.isActive == true) return
        val group = results.orEmpty().firstOrNull { it.result.sourceId == id } ?: return
        if (page != 1 && page != group.nextPage) return
        val keyword = submittedQuery
        fun replace(next: SearchGroup) {
            if (version == searchVersion) {
                results = results.orEmpty().map { if (it.result.sourceId == id) next else it }
            }
        }
        replace(group.copy(loading = true, pageError = null))
        pageLoads[id] = scope.launch {
            val next = try {
                val matches = if (sourceId == null) {
                    gateway?.search(keyword, page = page, sourceId = id)
                } else {
                    gateway?.searchSource(id, keyword, page = page)
                }
                matches?.firstOrNull() ?: group.result.copy(
                    status = SourceSearchStatus.ERROR, error = "来源当前不可用",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                group.result.copy(status = SourceSearchStatus.ERROR, error = error.message ?: "加载失败")
            }
            replace(group.withPage(page, next))
            if (version == searchVersion && isTv && page == 1 && next.hasMatches) {
                focusSourceId = id
                focusResults = true
            }
        }
    }

    val current = results
    val canOpenAuth = active && !showPhoneInput && !resultListState.isScrollInProgress
    val authActions = current.orEmpty().associate { group ->
        val id = group.result.sourceId
        key(id) {
            val failure = group.pageError ?: group.result
            val page = group.nextPage?.takeIf { group.pageError != null } ?: 1
            val version = searchVersion
            val request = remember(failure, page, version) {
                failure.authPage?.takeIf { failure.status == SourceSearchStatus.NEEDS_AUTH }?.let {
                    PluginAuthenticationRequest(it) { loadPage(id, page, version) }
                }
            }
            AutoOpenPluginAuthentication(request, canOpenAuth && !group.loading, onAuthenticate)
            id to onAuthenticate?.let { authenticate -> request?.let { { it.open(authenticate) } } }
        }
    }
    val firstWithMatches = if (focusResults) {
        current?.firstOrNull { it.result.sourceId == focusSourceId && it.result.hasMatches }
            ?: current?.firstOrNull { it.result.hasMatches }
    } else {
        null
    }
    // TV 先把首个有结果的来源滚到可见区，再由已放置的结果控件接管焦点。
    LaunchedEffect(firstWithMatches?.result?.sourceId) {
        if (firstWithMatches != null && current != null) {
            // TV 栏目本身占一个惰性项目，分页控件另占一个项目。
            val sourceIndex = current.takeWhile { it != firstWithMatches }.sumOf { if (it.nextPage == null) 1 else 2 }
            if (resultListState.layoutInfo.visibleItemsInfo.none { it.key == firstWithMatches.result.sourceId }) {
                resultListState.scrollToItem(sourceIndex)
            }
        }
    }

    val returnToPhoneInput = submittedFromPhone && remoteInput != null
    val restoreSearchFocus = if (active && focusResults && firstWithMatches == null && !searching) {
        Modifier.requestFocusOnPlacement(searchControlRequester) { focusResults = false }
    } else {
        Modifier
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (remoteInput != null) {
                // 遥控器从导航进入搜索时，先到手机输入按钮，避免经过输入框时唤起电视键盘。
                OutlinedButton(
                    enabled = active && !searching,
                    onClick = {
                        keyboardController?.hide()
                        showPhoneInput = true
                    },
                    modifier = Modifier
                        .rememberTvFocus(isTv)
                        .then(if (returnToPhoneInput) restoreSearchFocus else Modifier),
                ) { Text("手机输入") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                label = { Text("搜索作品") },
                modifier = Modifier
                    .weight(1f)
                    .rememberTvFocus(isTv)
                    .then(if (returnToPhoneInput) Modifier else restoreSearchFocus),
                keyboardOptions = if (isTv) KeyboardOptions(imeAction = ImeAction.Search) else KeyboardOptions.Default,
                keyboardActions = if (isTv) KeyboardActions(onSearch = { submitSearch() }) else KeyboardActions.Default,
            )
            Button(
                enabled = query.isNotBlank() && !searching,
                onClick = { submitSearch() },
                modifier = Modifier.rememberTvFocus(isTv),
            ) {
                Text(if (searching) "搜索中…" else "搜索")
            }
        }

        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(12.dp))

        when {
            searching && current.isNullOrEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            current == null && message == null -> Text(
                text = if (sourceId == null) "输入关键词，聚合搜索已启用且允许聚合搜索的来源。" else "输入关键词搜索当前插件。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            current == null -> Unit
            current.isEmpty() -> Text(
                text = if (sourceId == null) "没有参与搜索的源。" else "当前插件无法搜索。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val contentWidth = maxWidth
                val mode = mediaGridMode(isTv)
                val sectionSpacing = if (isTv) 22.dp else MediaGridSpacing
                LazyColumn(
                    state = resultListState,
                    verticalArrangement = Arrangement.spacedBy(sectionSpacing),
                ) {
                    for (group in current) {
                        val source = group.result
                        if (source.hasMatches) {
                            mediaSection(
                                key = source.sourceId,
                                row = MediaRow(
                                    title = source.title?.takeIf { it.isNotBlank() }?.let { "${source.sourceName} · $it" }
                                        ?: source.sourceName,
                                    items = source.items,
                                    layout = source.layout,
                                ),
                                contentWidth = contentWidth,
                                mode = mode,
                                railContentKey = searchVersion,
                                firstCardModifier = if (firstWithMatches?.result?.sourceId == source.sourceId) {
                                    Modifier.requestFocusOnPlacement(resultRequester) { focusResults = false }
                                } else Modifier,
                                onItemClick = { media ->
                                    onOpenMedia(MediaTarget(source.sourceId, source.sourceName, media.id))
                                },
                            )
                        } else {
                            item(key = source.sourceId) {
                                SearchStatusCard(
                                    result = source,
                                    isTv = isTv,
                                    onLogin = authActions[source.sourceId],
                                    loginEnabled = !group.loading,
                                )
                            }
                        }
                        group.nextPage?.let { page ->
                            item(key = "search-more:${source.sourceId}") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    val error = group.pageError
                                    val login = authActions[source.sourceId]
                                    TextButton(
                                        onClick = login ?: { loadPage(source.sourceId, page) },
                                        enabled = !group.loading,
                                        modifier = Modifier.rememberTvFocus(isTv),
                                    ) {
                                        Text(
                                            when {
                                                group.loading -> "加载中…"
                                                login != null -> "登录此来源"
                                                error != null -> "重试加载"
                                                else -> "加载更多"
                                            },
                                        )
                                    }
                                    error?.let {
                                        Text(
                                            it.error ?: statusLabel(it.status),
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (active && showPhoneInput && remoteInput != null) {
        PhoneSearchInputDialog(
            input = remoteInput,
            onKeyword = { keyword ->
                showPhoneInput = false
                query = keyword
                submitSearch(keyword, fromPhone = true)
            },
            onDismiss = { showPhoneInput = false },
        )
    }
}

private data class SearchGroup(
    val result: SourceSearchResult,
    val nextPage: Int? = 2.takeIf { result.status == SourceSearchStatus.SUCCESS && result.hasMore },
    val loading: Boolean = false,
    val pageError: SourceSearchResult? = null,
) {
    fun withPage(page: Int, next: SourceSearchResult): SearchGroup {
        if (page == 1) return SearchGroup(next)
        if (next.status != SourceSearchStatus.SUCCESS) return copy(loading = false, pageError = next)
        return SearchGroup(
            // 相邻页可能重复返回作品，TV 的惰性列表要求每张卡片的键唯一。
            result = result.copy(items = (result.items + next.items).distinctBy { it.id }, hasMore = next.hasMore),
            nextPage = (page + 1).takeIf { next.hasMore },
        )
    }
}

private val SourceSearchResult.hasMatches: Boolean
    get() = status == SourceSearchStatus.SUCCESS && items.isNotEmpty()

@Composable
private fun SearchStatusCard(
    result: SourceSearchResult,
    isTv: Boolean,
    onLogin: (() -> Unit)?,
    loginEnabled: Boolean,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = result.sourceName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = when (result.status) {
                        SourceSearchStatus.SUCCESS -> MaterialTheme.colorScheme.secondaryContainer
                        SourceSearchStatus.NEEDS_AUTH -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.errorContainer
                    },
                ) {
                    Text(
                        text = statusLabel(result.status),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            result.error?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (onLogin != null) {
                Button(
                    onClick = onLogin,
                    enabled = loginEnabled,
                    modifier = Modifier.rememberTvFocus(isTv),
                ) { Text("登录此来源") }
            }
            if (result.status == SourceSearchStatus.SUCCESS) {
                Text(
                    text = "无结果",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun statusLabel(status: SourceSearchStatus): String = when (status) {
    SourceSearchStatus.SUCCESS -> "完成"
    SourceSearchStatus.ERROR -> "失败"
    SourceSearchStatus.NEEDS_AUTH -> "需登录"
    SourceSearchStatus.TIMEOUT -> "超时"
    SourceSearchStatus.RATE_LIMITED -> "限流"
}
