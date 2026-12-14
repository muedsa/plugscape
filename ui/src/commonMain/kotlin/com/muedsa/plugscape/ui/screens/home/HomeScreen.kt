package com.muedsa.plugscape.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInventory
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.core.WatchStore
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.plugin.api.ChannelRef
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.SourceGateway
import com.muedsa.plugscape.ui.components.CompactPagePadding
import com.muedsa.plugscape.ui.components.LocalTvFocus
import com.muedsa.plugscape.ui.components.MediaGridMode
import com.muedsa.plugscape.ui.components.MediaGridSpacing
import com.muedsa.plugscape.ui.components.SectionHeader
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.mediaGridMode
import com.muedsa.plugscape.ui.components.mediaPageHorizontalPadding
import com.muedsa.plugscape.ui.components.mediaSection
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.navigation.AutoOpenPluginAuthentication
import com.muedsa.plugscape.ui.navigation.PluginAuthenticationRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

private enum class HomeDialog { MANAGE, ORDER, CHANNELS }

/** 展示最近播放、已启用插件的快捷入口和用户订阅的渠道。 */
@Composable
fun HomeScreen(
    inventory: PluginInventory,
    pluginOrder: List<String>,
    channelSubscriptions: List<ChannelRef>,
    modifier: Modifier = Modifier,
    gateway: SourceGateway?,
    isTv: Boolean = false,
    onOpenMedia: (sourceId: String, mediaId: String) -> Unit,
    onOpenSource: (String) -> Unit,
    onSavePluginOrder: (List<String>) -> Unit,
    onSaveChannelSubscriptions: (List<ChannelRef>) -> Unit,
    onSearch: () -> Unit = {},
    onManageSources: () -> Unit = {},
    onAuthenticate: ((PluginPageRef, () -> Unit) -> Boolean)? = null,
    active: Boolean = true,
    onInstall: (() -> Unit)? = null,
    watchStore: WatchStore? = null,
    onOpenRecent: (RecentMedia) -> Unit = { onOpenMedia(it.sourceId, it.mediaId) },
) {
    var dialog by remember { mutableStateOf<HomeDialog?>(null) }
    val listState = rememberLazyListState()
    val sources = inventory.installed
    val needsRepair = sources.isEmpty() && inventory.entries.isNotEmpty()
    val orderedPlugins = remember(inventory, pluginOrder) {
        val positions = pluginOrder.withIndex().associate { (index, id) -> id to index }
        inventory.entries.sortedBy { positions[it.pluginId] ?: Int.MAX_VALUE }
    }
    val enabledPlugins = remember(orderedPlugins) {
        orderedPlugins.filterIsInstance<InstalledPlugin>().filter { it.enabled }
    }
    val available = remember(sources) { availableHomeChannels(sources) }
    val subscribed = remember(available, channelSubscriptions) { subscribedHomeChannels(available, channelSubscriptions) }
    val channelLoads = if (gateway == null) emptyList() else rememberHomeChannelLoads(subscribed, gateway)
    val canOpenAuth = active && dialog == null && !listState.isScrollInProgress
    val authActions = channelLoads.mapNotNull { load ->
        val authPage = (load.result?.exceptionOrNull() as? PluginError.AuthRequired)?.page
        authPage?.let { it to load }
    }.groupBy({ it.first }, { it.second }).mapValues { (page, loads) ->
        key(page) {
            // 同一验证码页可能解锁多个渠道。关闭后重试仍在等待该验证的渠道。
            val affectedLoads by rememberUpdatedState(loads)
            val request = remember { PluginAuthenticationRequest(page) { affectedLoads.forEach { it.retry() } } }
            AutoOpenPluginAuthentication(request, canOpenAuth, onAuthenticate)
            onAuthenticate?.let { authenticate -> { request.open(authenticate) } }
        }
    }
    val recentUpdates = remember(watchStore) {
        watchStore?.recent(1)?.map { it.firstOrNull() }?.catch { error ->
            if (error is CancellationException) throw error
            logFailure("Library", error) { "读取首页最近播放记录失败" }
            emit(null)
        } ?: flowOf(null)
    }
    val latest by recentUpdates.collectAsState(null)
    val recent = latest?.takeIf { record -> enabledPlugins.any { it.manifest.id == record.sourceId } }

    val compactWindow = !isTv && isCompactWindow()
    val mode = mediaGridMode(isTv)
    val sectionSpacing = if (isTv) 22.dp else MediaGridSpacing
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val horizontalPadding = mediaPageHorizontalPadding(compactWindow)
        val sectionPadding = PaddingValues(horizontal = horizontalPadding)
        val sectionModifier = Modifier.padding(sectionPadding)
        val contentWidth = (maxWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
        val showHeading = recent == null && mode == MediaGridMode.MOBILE && !compactWindow
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                top = if (compactWindow) 4.dp else 12.dp,
                bottom = if (compactWindow) CompactPagePadding else 100.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(sectionSpacing),
        ) {
            if (showHeading || enabledPlugins.isNotEmpty()) {
                // 横幅和插件入口共用首项，异步读到观看记录时横幅仍在首屏。
                item(key = "home-header") {
                    Column(verticalArrangement = Arrangement.spacedBy(sectionSpacing)) {
                        recent?.let { record ->
                            RecentPlaybackHero(
                                record = record,
                                compact = compactWindow,
                                isTv = isTv,
                                contentPadding = sectionPadding,
                                onClick = { onOpenRecent(record) },
                            )
                        }
                        if (showHeading) {
                            Text("Plugscape", modifier = sectionModifier, style = MaterialTheme.typography.headlineSmall)
                        }
                        if (enabledPlugins.isNotEmpty()) {
                            HomePluginSection(
                                plugins = enabledPlugins,
                                modifier = sectionModifier,
                                isTv = isTv,
                                onOpenSource = onOpenSource,
                                onManage = { dialog = if (isTv) HomeDialog.MANAGE else HomeDialog.ORDER },
                            )
                        }
                    }
                }
            }

            if (sources.isEmpty()) {
                item(key = "no-sources") {
                    EmptyHome(
                        isTv = isTv,
                        compact = compactWindow,
                        needsRepair = needsRepair,
                        onAction = if (needsRepair) onManageSources else onInstall,
                        modifier = sectionModifier,
                    )
                }
            }

            if (!needsRepair && (sources.isNotEmpty() || channelSubscriptions.isNotEmpty())) {
                item(key = "channel-settings") {
                    Column(modifier = sectionModifier) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("首页渠道", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            // TV 有插件行时将管理操作集中到行尾，保留没有可用插件时的独立入口。
                            if (!isTv || enabledPlugins.isEmpty()) {
                                TextButton(
                                    onClick = { dialog = HomeDialog.CHANNELS },
                                    modifier = Modifier.rememberTvFocus(isTv),
                                ) { Text("管理渠道") }
                            }
                        }
                        if (channelLoads.isEmpty()) {
                            val anyAvailable = available.values.any { it.plugin.enabled }
                            val message = when {
                                enabledPlugins.isEmpty() -> "启用插件后可加载订阅渠道。"
                                !anyAvailable -> "已启用的插件没有声明渠道。"
                                channelSubscriptions.isEmpty() -> "选择想在首页展示的渠道。"
                                else -> "当前没有可展示的订阅渠道。"
                            }
                            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (isTv && !anyAvailable && sources.isNotEmpty()) {
                                val canSearch = enabledPlugins.isNotEmpty()
                                TextButton(
                                    onClick = if (canSearch) onSearch else onManageSources,
                                    modifier = Modifier.rememberTvFocus(true),
                                ) { Text(if (canSearch) "去搜索" else "去启用") }
                            }
                        }
                    }
                }
            }
            for (load in channelLoads) {
                val channel = load.channel
                val content = load.result?.getOrNull()
                val key = channel.ref.homeItemKey()
                if (content == null || content.items.isEmpty()) {
                    item(key = key) {
                        val page = (load.result?.exceptionOrNull() as? PluginError.AuthRequired)?.page
                        HomeChannelFeedback(load, isTv, sectionModifier, page?.let(authActions::get))
                    }
                } else {
                    mediaSection(
                        key = key,
                        row = MediaRow(
                            title = channel.title,
                            items = content.items,
                            layout = content.layout,
                            aspect = content.aspect,
                        ),
                        contentWidth = contentWidth,
                        mode = mode,
                        modifier = sectionModifier,
                        onItemClick = { onOpenMedia(channel.ref.sourceId, it.id) },
                    )
                }
            }
        }
    }

    // 弹层有自己的焦点窗口，不能用弹层里的临时按钮覆盖首页入口的焦点历史。
    CompositionLocalProvider(LocalTvFocus provides null) {
        when (dialog) {
            HomeDialog.MANAGE -> HomeManagementDialog(
                canSort = enabledPlugins.size > 1,
                onSort = { dialog = HomeDialog.ORDER },
                onChannels = { dialog = HomeDialog.CHANNELS },
                onDismiss = { dialog = null },
            )
            HomeDialog.ORDER -> PluginOrderDialog(
                plugins = enabledPlugins,
                isTv = isTv,
                onDismiss = { dialog = null },
                onSave = { order ->
                    // 只重排可见入口，禁用及暂时损坏的插件恢复后仍保留原来的位置。
                    val reordered = order.iterator()
                    onSavePluginOrder(orderedPlugins.map { plugin ->
                        if (plugin is InstalledPlugin && plugin.enabled) reordered.next() else plugin.pluginId
                    })
                    dialog = null
                },
            )
            HomeDialog.CHANNELS -> HomeChannelDialog(
                available = available,
                subscriptions = channelSubscriptions,
                isTv = isTv,
                onDismiss = { dialog = null },
                onSave = {
                    onSaveChannelSubscriptions(it)
                    dialog = null
                },
            )
            null -> Unit
        }
    }
}

/** 单个渠道的加载、空列表与错误提示共用标题。 */
@Composable
private fun HomeChannelFeedback(
    load: HomeChannelLoad,
    isTv: Boolean,
    modifier: Modifier,
    onAuthenticate: (() -> Unit)?,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = load.channel.title)
        if (load.result == null) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        } else {
            val failure = load.result.exceptionOrNull()
            val message = when (failure) {
                null -> "这个渠道暂无内容。"
                is PluginError.AuthRequired -> failure.message ?: "需要登录或验证"
                is PluginError.Timeout -> "渠道加载超时。"
                else -> "渠道加载失败。"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    message,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (onAuthenticate != null) {
                    TextButton(
                        onClick = onAuthenticate,
                        modifier = Modifier.rememberTvFocus(isTv),
                    ) { Text("登录") }
                } else if (failure != null) {
                    TextButton(onClick = load.retry, modifier = Modifier.rememberTvFocus(isTv)) { Text("重试") }
                }
            }
        }
    }
}

@Composable
private fun EmptyHome(
    isTv: Boolean,
    compact: Boolean,
    needsRepair: Boolean,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
            .padding(if (compact) CompactPagePadding else 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(if (needsRepair) "暂无可用插件" else "还没有插件源", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            if (needsRepair) "已安装的插件无法加载，请前往插件源查看原因。" else "安装一个插件，开始你的媒体库。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onAction != null) {
            Spacer(Modifier.height(16.dp))
            TextButton(
                onClick = onAction,
                modifier = Modifier.rememberTvFocus(isTv),
            ) { Text(if (needsRepair) "管理插件" else "去安装插件") }
        }
    }
}
