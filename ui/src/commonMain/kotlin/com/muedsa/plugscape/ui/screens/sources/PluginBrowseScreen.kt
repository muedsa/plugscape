package com.muedsa.plugscape.ui.screens.sources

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.core.FavoriteStore
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.SourceSearchGateway
import com.muedsa.plugscape.core.WatchStore
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.CatalogConfig
import com.muedsa.plugscape.plugin.api.HomeResult
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.MediaSummary
import com.muedsa.plugscape.plugin.api.PageSpec
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageEntry
import com.muedsa.plugscape.plugin.api.SourceGateway
import com.muedsa.plugscape.ui.components.MediaCard
import com.muedsa.plugscape.ui.components.MediaGridMode
import com.muedsa.plugscape.ui.components.MediaGridRow
import com.muedsa.plugscape.ui.components.MediaGridSpacing
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.mediaGridMode
import com.muedsa.plugscape.ui.components.mediaGridRows
import com.muedsa.plugscape.ui.components.mediaPageHorizontalPadding
import com.muedsa.plugscape.ui.components.mediaSection
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.screens.library.LibraryContent
import com.muedsa.plugscape.ui.screens.library.LibraryPage
import com.muedsa.plugscape.ui.screens.search.SearchScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    onAuthenticate: ((PageSpec?, () -> Unit) -> Unit)?,
    isTv: Boolean = false,
) {
    val scope = rememberCoroutineScope()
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
    var catalogConfig by remember { mutableStateOf<CatalogConfig?>(null) }
    var selection by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var catalogItems by remember { mutableStateOf<List<MediaSummary>>(emptyList()) }
    var catalogNext by remember { mutableStateOf<String?>(null) }
    var resultSelection by remember { mutableStateOf<Map<String, List<String>>?>(null) }
    var catalogFocusItem by remember { mutableStateOf<Int?>(null) }
    var homeLoading by remember { mutableStateOf(capabilities.home) }
    var catalogLoadsInProgress by remember { mutableIntStateOf(0) }
    val catalogLoading = catalogLoadsInProgress > 0
    var homeError by remember { mutableStateOf<String?>(null) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var homeAuth by remember { mutableStateOf<BrowseAuthRequest?>(null) }
    var catalogAuth by remember { mutableStateOf<BrowseAuthRequest?>(null) }
    var homeRetry by remember { mutableIntStateOf(0) }
    var catalogRetry by remember { mutableIntStateOf(0) }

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
                    if (failure is PluginError.AuthRequired) homeAuth = BrowseAuthRequest(failure.page) { homeRetry++ }
                }
        } finally {
            homeLoading = false
        }
    }

    LaunchedEffect(tab, catalogRetry) {
        if (tab == BrowseTab.CATALOG && catalogConfig == null) {
            catalogLoadsInProgress += 1
            catalogError = null
            catalogAuth = null
            try {
                runCatchingCancellable { gateway.catalogConfig(sourceId) }
                    .onSuccess { config ->
                        catalogConfig = config
                        selection = config.groups.associate { group ->
                            group.key to group.options.filter { it.selected }.map { it.value }
                        }
                    }
                    .onFailure { failure ->
                        catalogError = failure.message ?: "目录配置加载失败"
                        if (failure is PluginError.AuthRequired) {
                            catalogAuth = BrowseAuthRequest(failure.page) { catalogRetry++ }
                        }
                    }
            } finally {
                catalogLoadsInProgress -= 1
            }
        }
    }

    /**
     * 查询时从空游标开始并替换结果，加载更多时按原样转交上一页返回的游标并追加结果。
     * TV 加载完成后记住首个新增条目，供目录列表滚动和恢复焦点。
     */
    fun loadCatalog(reset: Boolean) {
        if (catalogLoadsInProgress > 0) return
        val requestSelection = selection
        val cursor = if (reset) {
            null
        } else {
            catalogNext?.takeIf { resultSelection == requestSelection } ?: return
        }
        catalogLoadsInProgress += 1
        catalogError = null
        catalogAuth = null
        scope.launch {
            try {
                val page = gateway.catalog(sourceId, requestSelection, cursor)
                // 查询期间仍可调整筛选条件；只接收与当前筛选一致的响应。
                if (selection != requestSelection) return@launch
                val firstAddedIndex = if (reset) 0 else catalogItems.size
                catalogItems = if (reset) page.items else catalogItems + page.items
                catalogNext = page.next
                resultSelection = requestSelection
                if (isTv) {
                    catalogFocusItem = firstAddedIndex.coerceAtMost(catalogItems.lastIndex).takeIf { it >= 0 }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (selection != requestSelection) return@launch
                catalogError = failure.message ?: "目录加载失败"
                if (failure is PluginError.AuthRequired) {
                    catalogAuth = BrowseAuthRequest(failure.page) { loadCatalog(reset) }
                }
            } finally {
                catalogLoadsInProgress -= 1
            }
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
                modifier = Modifier.horizontalScroll(rememberScrollState()),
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
                BrowseTab.CATALOG -> catalogAuth
                else -> null
            }
            if (auth != null && onAuthenticate != null) {
                TextButton(
                    onClick = { onAuthenticate(auth.page, auth.retry) },
                    modifier = Modifier.rememberTvFocus(isTv),
                ) { Text("登录此来源") }
            }

            val showLoading = when (tab) {
                BrowseTab.HOME -> homeLoading && home == null
                BrowseTab.CATALOG -> catalogLoading && catalogConfig == null && catalogItems.isEmpty()
                else -> false
            }
            if (showLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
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
                            onOpenMedia = onOpenMedia,
                            onRemoved = {
                                // 删除当前条目后，将遥控器焦点交还给当前页签。
                                if (isTv) tabRequester.requestFocus()
                            },
                        )

                        BrowseTab.SEARCH -> SearchScreen(
                            gateway = searchGateway,
                            sourceId = sourceId,
                            isTv = isTv,
                            onOpenMedia = { onOpenMedia(it.mediaId, null) },
                            onAuthenticate = onAuthenticate?.let { authenticate ->
                                { _, page, onComplete -> authenticate(page, onComplete) }
                            },
                        )

                        BrowseTab.CATALOG -> CatalogContent(
                            config = catalogConfig,
                            selection = selection,
                            items = catalogItems,
                            next = catalogNext.takeIf { resultSelection == selection },
                            error = catalogError,
                            loading = catalogLoading,
                            onSelectionChange = { key, value, multiple ->
                                val current = selection[key].orEmpty()
                                val updated = if (multiple) {
                                    if (value in current) current - value else current + value
                                } else {
                                    listOf(value)
                                }
                                if (updated != current) {
                                    selection = selection + (key to updated)
                                    catalogError = null
                                    catalogAuth = null
                                }
                            },
                            onQuery = { loadCatalog(true) },
                            onLoadMore = { loadCatalog(false) },
                            isTv = isTv,
                            compact = compact,
                            focusItemIndex = catalogFocusItem,
                            onFocused = { catalogFocusItem = null },
                            onOpen = { onOpenMedia(it.id, null) },
                        )
                    }
                }
            }
        }
    }
}

private data class BrowseAuthRequest(val page: PageSpec?, val retry: () -> Unit)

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
            rows.forEach { row ->
                mediaSection(
                    key = "plugin-home:${row.id ?: row.title}",
                    row = row,
                    contentWidth = contentWidth,
                    mode = mode,
                    onItemClick = onOpen,
                )
            }
        }
    }
}

@Composable
private fun CatalogContent(
    config: CatalogConfig?,
    selection: Map<String, List<String>>,
    items: List<MediaSummary>,
    next: String?,
    error: String?,
    loading: Boolean,
    onSelectionChange: (key: String, value: String, multiple: Boolean) -> Unit,
    onQuery: () -> Unit,
    onLoadMore: () -> Unit,
    isTv: Boolean,
    compact: Boolean,
    focusItemIndex: Int?,
    onFocused: () -> Unit,
    onOpen: (MediaSummary) -> Unit,
) {
    val filters: @Composable () -> Unit = {
        Column {
            config?.groups?.forEach { group ->
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    group.options.forEach { option ->
                        FilterChip(
                            selected = selection[group.key].orEmpty().contains(option.value),
                            modifier = Modifier.rememberTvFocus(isTv),
                            onClick = {
                                onSelectionChange(group.key, option.value, group.multiple)
                            },
                            label = { Text(option.label) },
                        )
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
                    enabled = !loading,
                    modifier = Modifier.rememberTvFocus(isTv),
                ) { Text("查询") }
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.height(20.dp).width(20.dp))
                }
            }
            error?.let {
                Text(
                    text = it,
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
            val focusRowIndex = if (focusItemIndex == null) -1 else rows.indexOfFirst { row ->
                focusItemIndex - row.startIndex in row.items.indices
            }
            val listState = rememberLazyListState()
            val itemRequester = remember { FocusRequester() }
            var positioned by remember(focusItemIndex, focusRowIndex) { mutableStateOf(false) }
            LaunchedEffect(focusItemIndex, focusRowIndex) {
                if (focusRowIndex >= 0) {
                    // 列数随封面档位变化。先找到新增作品所在行，再计入列表内的筛选栏。
                    listState.scrollToItem(focusRowIndex + if (scrollFilters) 1 else 0)
                    positioned = true
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(MediaGridSpacing),
            ) {
                if (scrollFilters) item(key = "catalog-filters") { filters() }
                items(rows, key = { row -> "catalog-row:${row.startIndex}:${row.items.first().id}" }) { row ->
                    val entries = row.items.withIndex().toList()
                    MediaGridRow(entries, isTv = isTv, cardWidth = row.cardWidth) { (index, item), modifier ->
                        val focus = if (row.startIndex + index == focusItemIndex && positioned) {
                            Modifier.requestFocusOnPlacement(itemRequester, onFocused)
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
                if (next != null) {
                    item {
                        Button(
                            onClick = onLoadMore,
                            modifier = Modifier.rememberTvFocus(isTv),
                        ) { Text("加载更多") }
                    }
                }
            }
        }
    }
}
