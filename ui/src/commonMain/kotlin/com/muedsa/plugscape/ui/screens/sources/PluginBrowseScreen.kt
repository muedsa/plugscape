package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.FavoriteStore
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.SourceSearchGateway
import com.muedsa.plugscape.core.WatchStore
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.CatalogGroup
import com.muedsa.plugscape.plugin.api.HomeResult
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.MediaSummary
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageEntry
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.SourceGateway
import com.muedsa.plugscape.ui.components.LocalTvFocus
import com.muedsa.plugscape.ui.components.MediaCard
import com.muedsa.plugscape.ui.components.MediaGridMode
import com.muedsa.plugscape.ui.components.MediaGridRow
import com.muedsa.plugscape.ui.components.MediaGridRowLayout
import com.muedsa.plugscape.ui.components.MediaGridSpacing
import com.muedsa.plugscape.ui.components.TvFocusHistory
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.mediaGridMode
import com.muedsa.plugscape.ui.components.mediaGridRows
import com.muedsa.plugscape.ui.components.mediaPageHorizontalPadding
import com.muedsa.plugscape.ui.components.mediaSection
import com.muedsa.plugscape.ui.components.withMediaSectionKeys
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberTvRowFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.components.tvVerticalEntry
import com.muedsa.plugscape.ui.components.unchangedSince
import com.muedsa.plugscape.ui.navigation.AutoOpenPluginAuthentication
import com.muedsa.plugscape.ui.navigation.PluginAuthenticationRequest
import com.muedsa.plugscape.ui.platform.PlatformBackHandler
import com.muedsa.plugscape.ui.screens.library.LibraryContent
import com.muedsa.plugscape.ui.screens.library.LibraryPage
import com.muedsa.plugscape.ui.screens.search.SearchScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val CATALOG_PREFETCH_ROWS = 2
private const val CATALOG_FILTERS_KEY = "catalog-filters"

private enum class BrowseTab(val title: String) {
    HOME("首页"),
    FAVORITES(LibraryPage.FAVORITES.title),
    HISTORY(LibraryPage.HISTORY.title),
    SEARCH("搜索"),
    CATALOG("目录"),
}

/** 插件内固定提供首页、收藏和最近观看，搜索、目录与自定义页面由当前插件的声明决定。 */
@Composable
internal fun PluginBrowseScreen(
    plugin: InstalledPlugin,
    gateway: SourceGateway,
    searchGateway: SourceSearchGateway?,
    favoriteStore: FavoriteStore?,
    watchStore: WatchStore?,
    onOpenMedia: (String, EpisodeProgress?) -> Unit,
    onOpenPage: ((String) -> Unit)?,
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)?,
    active: Boolean,
    isTv: Boolean = false,
) {
    val sourceId = plugin.manifest.id
    val capabilities = plugin.manifest.capabilities
    val tabs = BrowseTab.entries.filter { tab ->
        when (tab) {
            BrowseTab.SEARCH -> capabilities.search && searchGateway != null
            BrowseTab.CATALOG -> capabilities.catalog
            else -> true
        }
    }
    val pages = plugin.manifest.pages.let { entries ->
        if (plugin.manifest.settings.isNotEmpty() && entries.none { it.id == "settings" }) {
            entries + PluginPageEntry("settings", "插件设置")
        } else {
            entries
        }
    }
    val compact = !isTv && isCompactWindow()
    var selectedTab by remember { mutableStateOf(BrowseTab.HOME) }
    val tab = selectedTab.takeIf { it in tabs } ?: BrowseTab.HOME
    val tabRequester = remember { FocusRequester() }
    var home by remember { mutableStateOf<HomeResult?>(null) }
    var homeLoading by remember { mutableStateOf(capabilities.home) }
    var homeError by remember { mutableStateOf<String?>(null) }
    var homeAuth by remember { mutableStateOf<PluginAuthenticationRequest?>(null) }
    var homeRetry by remember { mutableIntStateOf(0) }

    // 插件更新可能改变筛选组和游标，两者与旧查询结果一起失效。
    val catalogFilters = remember(sourceId, plugin.version) { CatalogFilters() }
    var catalogItems by remember(catalogFilters) { mutableStateOf<List<MediaSummary>>(emptyList()) }
    var catalogNext by remember(catalogFilters) { mutableStateOf<String?>(null) }
    val consumedCatalogCursors = remember(catalogFilters) { mutableSetOf<String>() }
    var resultSelection by remember(catalogFilters) { mutableStateOf<Map<String, List<String>>?>(null) }
    val catalogListState = key(sourceId, plugin.version) { rememberLazyListState() }
    val history = LocalTvFocus.current
    var pendingCatalogFocus by remember(catalogFilters) { mutableStateOf<Long?>(null) }
    var catalogRequest by remember(catalogFilters) { mutableStateOf<CatalogRequest?>(null) }
    var catalogFailure by remember(catalogFilters) { mutableStateOf<CatalogFailure?>(null) }

    LaunchedEffect(sourceId, plugin.version, capabilities.home, homeRetry) {
        homeError = null
        homeAuth = null
        if (!capabilities.home) {
            home = null
            return@LaunchedEffect
        }
        homeLoading = true
        try {
            runCatchingCancellable { gateway.home(sourceId) }
                .onSuccess { home = it }
                .onFailure { failure ->
                    homeError = failure.message ?: "首页加载失败"
                    homeAuth = (failure as? PluginError.AuthRequired)?.page?.let {
                        PluginAuthenticationRequest(it) { homeRetry++ }
                    }
                }
        } finally {
            homeLoading = false
        }
    }

    /** 新查询可以打断正在进行的预取，同一查询同时只请求一页。 */
    fun loadCatalog(reset: Boolean, generation: Long? = history?.generation) {
        // 首次自动查询、手动查询、认证后重试及分页共用这道检查。
        val selection = catalogFilters.querySelection ?: return
        val pending = catalogRequest
        if (pending != null && (!reset || pending.cursor == null)) return
        val cursor = if (reset) null else {
            catalogNext?.takeIf { resultSelection == selection } ?: return
        }
        if (reset) {
            resultSelection = null
            catalogNext = null
            pendingCatalogFocus = null
            catalogListState.requestScrollToItem(0)
        }
        catalogFailure = null
        catalogRequest = CatalogRequest(selection, cursor, generation)
    }

    LaunchedEffect(tab, catalogFilters, catalogFilters.attempt) {
        if (tab != BrowseTab.CATALOG) return@LaunchedEffect
        // 配置请求也可能较慢，从进入目录开始记录，避免返回后抢走其他页签或筛选项的焦点。
        val generation = history?.generation
        if (catalogFilters.loadConfig { gateway.catalogConfig(sourceId) }) {
            loadCatalog(reset = true, generation = generation)
        }
    }

    val request = catalogRequest
    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        val cursor = request.cursor
        try {
            val page = gateway.catalog(sourceId, request.selection, cursor)
            // 筛选改动或新查询会取消旧协程。再核对请求身份，避免迟到的响应回写界面。
            if (catalogRequest !== request || catalogFilters.selection != request.selection) return@LaunchedEffect
            if (cursor == null) {
                catalogItems = page.items
                consumedCatalogCursors.clear()
                pendingCatalogFocus = request.generation.takeIf { isTv && page.items.isNotEmpty() }
            } else {
                catalogItems = catalogItems + page.items
                consumedCatalogCursors += cursor
            }
            resultSelection = request.selection
            // 自动预取会沿游标继续。插件重复给出已消费的游标时，到此结束分页。
            catalogNext = page.next?.takeUnless(consumedCatalogCursors::contains)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (catalogRequest !== request || catalogFilters.selection != request.selection) return@LaunchedEffect
            val auth = (failure as? PluginError.AuthRequired)?.page?.let {
                PluginAuthenticationRequest(it) {
                    if (catalogFilters.selection == request.selection && (cursor == null || catalogNext == cursor)) {
                        loadCatalog(reset = cursor == null)
                    }
                }
            }
            catalogFailure = CatalogFailure(
                message = failure.message ?: if (cursor == null) "目录加载失败" else "下一页加载失败",
                append = cursor != null,
                auth = auth,
            )
        } finally {
            if (catalogRequest === request) catalogRequest = null
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isTv) Modifier else Modifier.safeDrawingPadding())
                .padding(
                    horizontal = mediaPageHorizontalPadding(compact),
                    vertical = if (compact) 8.dp else 24.dp,
                ),
        ) {
            Text(
                text = plugin.manifest.name,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
            Row(
                modifier = Modifier.tvVerticalEntry(isTv, tabRequester).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                tabs.forEach { page ->
                    key(page) {
                        val selected = tab == page
                        FilterChip(
                            selected = selected,
                            modifier = (if (isTv && selected) Modifier.focusRequester(tabRequester) else Modifier)
                                .rememberTvFocus(isTv),
                            onClick = { selectedTab = page },
                            label = { Text(page.title) },
                        )
                    }
                }
                if (onOpenPage != null) {
                    pages.forEach { page ->
                        FilterChip(
                            selected = false,
                            modifier = Modifier.rememberTvFocus(isTv),
                            onClick = { onOpenPage(page.id) },
                            label = { Text(page.title) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))

            val auth = when (tab) {
                BrowseTab.HOME -> homeAuth
                BrowseTab.CATALOG -> catalogFilters.auth ?: catalogFailure?.auth
                else -> null
            }
            // 分页可能在惯性滚动中返回，先让列表完成当前滚动再切换页面。
            val canOpenAuth = active && (tab != BrowseTab.CATALOG || !catalogListState.isScrollInProgress)
            AutoOpenPluginAuthentication(auth, canOpenAuth, onAuthenticate)
            if (auth != null && onAuthenticate != null && (tab != BrowseTab.CATALOG || catalogFailure?.append != true)) {
                TextButton(
                    onClick = { auth.open(onAuthenticate) },
                    modifier = Modifier.rememberTvFocus(isTv),
                ) { Text("登录此来源") }
            }

            val configError = catalogFilters.error
            val showLoading = when (tab) {
                BrowseTab.HOME -> homeLoading && home == null
                BrowseTab.CATALOG -> catalogFilters.config == null && configError == null
                else -> false
            }
            if (showLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (tab == BrowseTab.CATALOG && configError != null) {
                // 配置缺失时不展示筛选和查询按钮，认证完成后也由同一个入口重试配置。
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(configError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = catalogFilters::retryConfig,
                        modifier = Modifier.rememberTvFocus(isTv),
                    ) { Text("重新加载目录配置") }
                }
            } else {
                key(tab) {
                    when (tab) {
                        BrowseTab.HOME -> HomeContent(
                            rows = home?.rows.orEmpty(),
                            error = if (home == null) homeError else null,
                            isTv = isTv,
                            onOpen = { onOpenMedia(it.id, null) },
                        )

                        BrowseTab.FAVORITES, BrowseTab.HISTORY -> LibraryContent(
                            page = if (tab == BrowseTab.FAVORITES) LibraryPage.FAVORITES else LibraryPage.HISTORY,
                            sourceId = sourceId,
                            favoriteStore = favoriteStore,
                            watchStore = watchStore,
                            isTv = isTv,
                            active = active,
                            onOpenMedia = onOpenMedia,
                            onEmpty = { tabRequester.requestFocus() },
                        )

                        BrowseTab.SEARCH -> SearchScreen(
                            gateway = searchGateway,
                            sourceId = sourceId,
                            isTv = isTv,
                            active = active,
                            onOpenMedia = { onOpenMedia(it.mediaId, null) },
                            onAuthenticate = onAuthenticate,
                        )

                        BrowseTab.CATALOG -> CatalogContent(
                            catalogFilters = catalogFilters,
                            items = catalogItems,
                            next = catalogNext.takeIf { resultSelection == catalogFilters.selection },
                            failure = catalogFailure,
                            querying = request != null && request.cursor == null,
                            appending = request?.cursor != null,
                            listState = catalogListState,
                            active = active,
                            onSelectionChange = { group, value ->
                                if (catalogFilters.select(group, value)) {
                                    catalogRequest = null
                                    catalogFailure = null
                                    pendingCatalogFocus = null
                                }
                            },
                            onQuery = { loadCatalog(true) },
                            onLoadNext = { loadCatalog(false) },
                            onAuthenticate = onAuthenticate,
                            isTv = isTv,
                            compact = compact,
                            focusFirstResult = history.unchangedSince(pendingCatalogFocus),
                            onFirstResultFocused = { pendingCatalogFocus = null },
                            onFocusTab = { tabRequester.requestFocus() },
                            onOpen = { onOpenMedia(it.id, null) },
                        )
                    }
                }
            }
        }
    }
}

private class CatalogRequest(
    val selection: Map<String, List<String>>,
    val cursor: String?,
    val generation: Long?,
)

private data class CatalogFailure(
    val message: String,
    val append: Boolean = false,
    val auth: PluginAuthenticationRequest? = null,
)

@Composable
private fun HomeContent(
    rows: List<MediaRow>,
    error: String?,
    isTv: Boolean,
    onOpen: (MediaSummary) -> Unit,
) {
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = error ?: "该插件没有提供首页数据",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val mode = mediaGridMode(isTv)
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val contentWidth = maxWidth
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(if (isTv) 20.dp else MediaGridSpacing),
        ) {
            rows.withMediaSectionKeys("plugin-home").forEach { (key, row) ->
                mediaSection(
                    key = key,
                    row = row,
                    contentWidth = contentWidth,
                    mode = mode,
                    onItemClick = onOpen,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CatalogContent(
    catalogFilters: CatalogFilters,
    items: List<MediaSummary>,
    next: String?,
    failure: CatalogFailure?,
    querying: Boolean,
    appending: Boolean,
    listState: LazyListState,
    active: Boolean,
    onSelectionChange: (group: CatalogGroup, value: String) -> Unit,
    onQuery: () -> Unit,
    onLoadNext: () -> Unit,
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)?,
    isTv: Boolean,
    compact: Boolean,
    focusFirstResult: Boolean,
    onFirstResultFocused: () -> Unit,
    onFocusTab: () -> Unit,
    onOpen: (MediaSummary) -> Unit,
) {
    val config = catalogFilters.config ?: return
    val queryRequester = remember { FocusRequester() }
    val appendFailure = failure?.takeIf { it.append }
    val missing = catalogFilters.missingRequired
    val queryEnabled = !querying && missing == null
    val filters: @Composable () -> Unit = {
        Column {
            config.groups.forEach { group ->
                key(group.key) {
                    val selection = catalogFilters.selection[group.key].orEmpty()
                    val keys = group.options.map { it.value }
                    val focus = rememberTvRowFocus(isTv, keys, keys.firstOrNull { it in selection })
                    Text(
                        text = if (group.required) "${group.title}（必选）" else group.title,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().then(focus.group).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        group.options.forEachIndexed { index, option ->
                            key(option.value) {
                                FilterChip(
                                    selected = option.value in selection,
                                    modifier = focus.item(index).rememberTvFocus(isTv),
                                    onClick = { onSelectionChange(group, option.value) },
                                    label = { Text(option.label) },
                                )
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.padding(vertical = if (compact) 8.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onQuery,
                    // TV 查询期间保留按钮焦点，loadCatalog 会忽略重复请求。
                    enabled = queryEnabled || (isTv && querying),
                    modifier = (if (isTv) Modifier.focusRequester(queryRequester) else Modifier)
                        .rememberTvFocus(isTv),
                ) { Text(if (failure != null && !failure.append) "重新查询" else "查询") }
                if (querying) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                } else if (missing != null) {
                    Text(
                        text = "请在「${missing.title}」中至少选择一项",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            failure?.takeUnless { it.append }?.let {
                Text(
                    text = it.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
    }
    val mode = mediaGridMode(isTv)
    // 桌面、TV 与紧凑窗口可把筛选区滚出视口，为媒体卡片腾出显示空间。
    val scrollFilters = mode != MediaGridMode.MOBILE || compact
    Column(modifier = Modifier.fillMaxSize()) {
        if (!scrollFilters) filters()
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val rows = remember(items, maxWidth, mode) { mediaGridRows(items, maxWidth, mode) { it } }
            val firstRowKey = rows.firstOrNull()?.catalogRowKey()
            val tailRowKeys = remember(rows) { rows.takeLast(CATALOG_PREFETCH_ROWS).map { it.catalogRowKey() } }
            val firstCardRequester = remember { FocusRequester() }
            var focusedRow by remember { mutableStateOf<String?>(null) }
            val currentLoadNext by rememberUpdatedState(onLoadNext)

            val canPrefetch = active && next != null && !querying && !appending && appendFailure == null
            LaunchedEffect(canPrefetch, next, isTv, tailRowKeys) {
                if (!canPrefetch) return@LaunchedEffect
                // 手机和桌面观察视口，TV 观察焦点。仅用结果行的键，筛选栏和页尾状态都不计入。
                // 空页只要还有新游标也会继续，首屏无需等用户产生一次滚动或焦点移动。
                if (tailRowKeys.isNotEmpty()) {
                    snapshotFlow {
                        if (isTv) {
                            focusedRow in tailRowKeys
                        } else {
                            val layout = listState.layoutInfo
                            layout.visibleItemsInfo.any { item ->
                                item.key in tailRowKeys && item.offset < layout.viewportEndOffset &&
                                    item.offset + item.size > layout.viewportStartOffset
                            }
                        }
                    }.first { it }
                }
                currentLoadNext()
            }

            var firstResultPositioned by remember(focusFirstResult, firstRowKey) { mutableStateOf(false) }
            LaunchedEffect(active, focusFirstResult, firstRowKey) {
                if (active && focusFirstResult && firstRowKey != null) {
                    // 主动查询后定位到第一张卡片，后续追加不会改变当前焦点。
                    listState.scrollToItem(if (scrollFilters) 1 else 0)
                    firstResultPositioned = true
                }
            }

            val scope = rememberCoroutineScope()
            val pageFocusHistory = LocalTvFocus.current
            val resultFocusHistory = remember(pageFocusHistory) { pageFocusHistory?.let { TvFocusHistory(it) } }
            val platformScrollSpec = LocalBringIntoViewSpec.current
            val catalogScrollSpec = remember(platformScrollSpec, isTv, listState) {
                if (!isTv) platformScrollSpec else object : BringIntoViewSpec by platformScrollSpec {
                    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                        // TV 会对齐已可见的控件。回到顶部后的焦点已在首屏内，保持当前视口。
                        if (!listState.canScrollBackward && offset >= 0f && offset + size <= containerSize) return 0f
                        return platformScrollSpec.calculateScrollDistance(offset, size, containerSize)
                    }
                }
            }

            fun focusQueryOrTab() {
                // 筛选区高于首屏或查询暂不可用时，页签仍是顶部可达的焦点。
                val queryVisible = queryEnabled && listState.layoutInfo.isFullyVisible(CATALOG_FILTERS_KEY)
                if (!queryVisible || !queryRequester.requestFocus()) onFocusTab()
            }

            PlatformBackHandler(enabled = isTv && active && listState.canScrollBackward) {
                scope.launch {
                    listState.scrollToItem(0)
                    // 只给完整可见的首卡落焦，避免焦点的自动滚动把筛选栏再次带出屏幕。
                    if (listState.layoutInfo.isFullyVisible(firstRowKey) && firstCardRequester.requestFocus()) {
                        return@launch
                    }
                    focusQueryOrTab()
                }
            }

            CompositionLocalProvider(LocalBringIntoViewSpec provides catalogScrollSpec) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(MediaGridSpacing),
                ) {
                    if (scrollFilters) item(key = CATALOG_FILTERS_KEY) {
                        // 筛选项的横向滚动继续使用平台焦点策略。
                        CompositionLocalProvider(LocalBringIntoViewSpec provides platformScrollSpec, content = filters)
                    }
                    items(rows, key = { it.catalogRowKey() }) { row ->
                        val rowKey = row.catalogRowKey()
                        val rowFocus = if (isTv) Modifier.onFocusChanged {
                            if (it.hasFocus) focusedRow = rowKey
                            else if (focusedRow == rowKey) focusedRow = null
                        } else Modifier
                        CompositionLocalProvider(LocalTvFocus provides resultFocusHistory) {
                            MediaGridRow(
                                items = row.items.withIndex().toList(),
                                modifier = rowFocus,
                                isTv = isTv,
                                cardWidth = row.cardWidth,
                            ) { (index, item), modifier ->
                                val focus = if (isTv && row.startIndex == 0 && index == 0) {
                                    if (active && firstResultPositioned) {
                                        Modifier.requestFocusOnPlacement(firstCardRequester, onFirstResultFocused)
                                    } else Modifier.focusRequester(firstCardRequester)
                                } else Modifier
                                MediaCard(
                                    item = item,
                                    aspect = row.aspect,
                                    modifier = modifier.then(focus),
                                    showFocus = isTv,
                                    onClick = { onOpen(item) },
                                )
                            }
                        }
                    }
                    if (appending || appendFailure != null) {
                        item(key = "catalog-append") {
                            if (appending) {
                                Row(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                                    Text("正在加载下一页", style = MaterialTheme.typography.bodySmall)
                                }
                            } else if (appendFailure != null) {
                                val auth = appendFailure.auth?.takeIf { onAuthenticate != null }
                                Column {
                                    Text(
                                        text = appendFailure.message,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    TextButton(
                                        modifier = Modifier.rememberTvFocus(isTv),
                                        onClick = {
                                            // 重试后按钮会移除，先把遥控器焦点交还给结果区。
                                            if (isTv && resultFocusHistory?.restore() != true) focusQueryOrTab()
                                            if (auth != null && onAuthenticate != null) {
                                                auth.open(onAuthenticate)
                                            } else {
                                                onLoadNext()
                                            }
                                        },
                                    ) {
                                        Text(if (auth != null) "登录后重试" else "重试")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun MediaGridRowLayout<MediaSummary>.catalogRowKey(): String = "catalog-row:${startIndex}:${items.first().id}"

private fun LazyListLayoutInfo.isFullyVisible(key: String?): Boolean = visibleItemsInfo.any {
    it.key == key && it.offset >= viewportStartOffset && it.offset + it.size <= viewportEndOffset
}
