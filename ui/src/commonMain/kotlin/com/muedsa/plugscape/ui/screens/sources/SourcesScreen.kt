package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginInstallation
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.SourceHealth
import com.muedsa.plugscape.core.UnavailablePlugin
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.ui.components.CompactPagePadding
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberTvRowFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import com.muedsa.plugscape.ui.components.tvVerticalEntry
import kotlinx.coroutines.launch

/** 管理弹层打开时记住来源卡片和入口，关闭后把 TV 焦点还给同一个控件。 */
private data class SourceManagementTarget(val pluginId: String, val fromMore: Boolean)

/** 插件卡片用于进入插件，管理操作从独立弹层交给宿主。 */
@Composable
internal fun ColumnScope.SourcesScreen(
    sources: List<PluginInstallation>,
    updateVersions: Map<String, String>,
    checkingUpdates: Boolean,
    updateMessage: String?,
    isTv: Boolean,
    onToggleSource: (String, Boolean) -> Unit,
    onToggleSourceGlobalSearch: ((String, Boolean) -> Unit)?,
    onOpenSource: (String) -> Unit,
    onRemoveSource: (suspend (PluginInstallation) -> Unit)?,
    onRecoverSourceState: (suspend (String) -> Unit)?,
    onReinstall: ((String) -> Unit)?,
    onCheckUpdates: () -> Unit,
    onInstall: (() -> Unit)?,
    onUpdateSource: ((String) -> Unit)?,
    releaseCatalog: PluginReleaseCatalog?,
    onRebindSource: ((String, ReleaseRepositoryRef) -> Unit)?,
) {
    val compact = !isTv && isCompactWindow()
    val origins = remember(sources, releaseCatalog) {
        sources.associate { it.pluginId to it.installationSourceInfo(releaseCatalog) }
    }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val headerRequester = remember { FocusRequester() }
    var restoreHeaderFocus by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf<SourceManagementTarget?>(null) }
    var restoreSourceFocus by remember { mutableStateOf<SourceManagementTarget?>(null) }
    var removal by remember { mutableStateOf<PluginInstallation?>(null) }
    var removing by remember { mutableStateOf(false) }
    var removalFailed by remember { mutableStateOf(false) }

    fun openManagement(pluginId: String, fromMore: Boolean) {
        restoreSourceFocus = null
        managing = SourceManagementTarget(pluginId, fromMore)
    }

    fun closeManagement() {
        restoreSourceFocus = managing.takeIf { isTv }
        managing = null
    }

    val headerKeys = buildList {
        if (onInstall != null) add("install")
        if (!checkingUpdates) add("check")
    }
    val header = rememberTvRowFocus(isTv, headerKeys)
    val headerEntry = if (restoreHeaderFocus && headerKeys.isNotEmpty()) {
        Modifier.requestFocusOnPlacement(headerRequester) { restoreHeaderFocus = false }
    } else Modifier
    Row(modifier = header.group, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "已安装",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        if (onInstall != null) {
            OutlinedButton(
                onClick = onInstall,
                modifier = header.item(0).then(headerEntry).rememberTvFocus(isTv),
            ) {
                Text("安装插件")
            }
            Spacer(Modifier.width(8.dp))
        }
        Button(
            onClick = onCheckUpdates,
            enabled = !checkingUpdates,
            modifier = (if (checkingUpdates) Modifier else header.item(headerKeys.lastIndex))
                .then(if (onInstall == null) headerEntry else Modifier)
                .rememberTvFocus(isTv),
        ) {
            Text(if (checkingUpdates) "检查中…" else "检查更新")
        }
    }

    Spacer(Modifier.height(12.dp))

    if (sources.isEmpty()) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Column(modifier = Modifier.padding(if (compact) CompactPagePadding else 20.dp)) {
                Text("尚未安装插件", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (onInstall != null) {
                        "点击“安装插件”，选择 ZIP、发布附件或 NPM 包。"
                    } else {
                        "安装入口还在接线中；当前可通过安装器 API 安装 zip。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        // 删除末项时前一张卡片可能已经在视口之外。仅在目标未布局时才调整滚动位置。
        LaunchedEffect(restoreSourceFocus, sources) {
            val target = restoreSourceFocus ?: return@LaunchedEffect
            val index = sources.indexOfFirst { it.pluginId == target.pluginId }
            if (index >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.key == target.pluginId }) {
                listState.scrollToItem(index)
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(sources, key = { it.pluginId }) { source ->
                val pluginId = source.pluginId
                val restoreTarget = restoreSourceFocus?.takeIf { it.pluginId == pluginId }
                val restoreModifier = if (restoreTarget != null) {
                    val requester = remember { FocusRequester() }
                    Modifier.requestFocusOnPlacement(requester) { restoreSourceFocus = null }
                } else Modifier

                SourceRow(
                    source = source,
                    originLabel = origins.getValue(pluginId).label,
                    hasUpdate = source is InstalledPlugin && updateVersions[pluginId] != null,
                    isTv = isTv,
                    compact = compact,
                    cardFocus = if (restoreTarget?.fromMore == false) restoreModifier else Modifier,
                    moreFocus = if (restoreTarget?.fromMore == true) restoreModifier else Modifier,
                    onOpen = {
                        if (source is InstalledPlugin && source.enabled) onOpenSource(pluginId)
                        else openManagement(pluginId, fromMore = false)
                    },
                    onManage = { openManagement(pluginId, fromMore = true) },
                )
            }
        }
    }

    updateMessage?.let { message ->
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }

    // 只记住打开的是哪个插件，弹层随保存结果读取最新的启用状态和搜索偏好。
    val managedSource = managing?.let { target -> sources.firstOrNull { it.pluginId == target.pluginId } }
    if (managedSource != null && removal == null) {
        val pluginId = managedSource.pluginId
        val updateVersion = updateVersions[pluginId]
        val origin = origins.getValue(pluginId)
        val repository = origin.rebindRepository
        SourceManagementDialog(
            source = managedSource,
            origin = origin,
            updateVersion = updateVersion,
            isTv = isTv,
            onToggle = { enabled -> onToggleSource(pluginId, enabled) },
            onToggleGlobalSearch = onToggleSourceGlobalSearch
                ?.takeIf { managedSource is InstalledPlugin && managedSource.manifest.capabilities.globalSearch }
                ?.let { toggle -> { enabled -> toggle(pluginId, enabled) } },
            onRecoverState = onRecoverSourceState,
            onReinstall = onReinstall?.let { reinstall ->
                {
                    closeManagement()
                    reinstall(pluginId)
                }
            },
            onUpdate = onUpdateSource?.takeIf { updateVersion != null }?.let { update ->
                {
                    closeManagement()
                    update(pluginId)
                }
            },
            onRebind = if (repository != null && onRebindSource != null) {
                {
                    closeManagement()
                    onRebindSource(pluginId, repository)
                }
            } else null,
            onRemove = onRemoveSource?.let {
                {
                    removalFailed = false
                    removal = managedSource
                }
            },
            removeEnabled = !checkingUpdates,
            onDismiss = ::closeManagement,
        )
    }

    val selected = removal
    if (selected != null && onRemoveSource != null) {
        val cancelRequester = remember { FocusRequester() }
        var focusCancel by remember { mutableStateOf(isTv) }
        AlertDialog(
            onDismissRequest = { if (!removing) removal = null },
            title = { Text("删除插件？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("将删除「${selected.name}」的所有版本，并清理插件设置、登录数据、收藏、观看记录和首页订阅。")
                    if (removalFailed) Text("清理未完成，请重试。", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !removing,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = confirm@{
                        if (removing) return@confirm
                        removing = true
                        removalFailed = false
                        scope.launch {
                            try {
                                runCatchingCancellable { onRemoveSource(selected) }
                                    .onSuccess {
                                        removal = null
                                        managing = null
                                        if (isTv) {
                                            // 回调可能早于清单重组，按删除前的顺序确定相邻插件，用 ID 等待布局。
                                            val index = sources.indexOfFirst { it.pluginId == selected.pluginId }
                                            val neighbor = sources.getOrNull(index + 1) ?: sources.getOrNull(index - 1)
                                            restoreSourceFocus = neighbor?.let {
                                                SourceManagementTarget(it.pluginId, fromMore = false)
                                            }
                                            restoreHeaderFocus = neighbor == null
                                        }
                                    }.onFailure { error ->
                                        logFailure("Plugin/${selected.pluginId}", error) { "删除插件失败" }
                                        removalFailed = true
                                        focusCancel = isTv
                                    }
                            } finally {
                                removing = false
                            }
                        }
                    },
                ) { Text(if (removing) "删除中…" else "删除") }
            },
            dismissButton = {
                TextButton(
                    enabled = !removing,
                    onClick = { removal = null },
                    modifier = if (focusCancel && !removing) {
                        Modifier.requestFocusOnPlacement(cancelRequester) { focusCancel = false }
                    } else Modifier,
                ) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SourceRow(
    source: PluginInstallation,
    originLabel: String,
    hasUpdate: Boolean,
    isTv: Boolean,
    compact: Boolean,
    cardFocus: Modifier,
    moreFocus: Modifier,
    onOpen: () -> Unit,
    onManage: () -> Unit,
) {
    val shape = MaterialTheme.shapes.medium
    val primary = remember { FocusRequester() }
    val health = when (source) {
        is InstalledPlugin -> if (source.enabled) source.health else SourceHealth.DISABLED
        is UnavailablePlugin -> SourceHealth.UNAVAILABLE
    }
    Card(modifier = Modifier.fillMaxWidth(), shape = shape) {
        // 主体和管理入口是同一行的两个焦点，状态文字随主体一起阅读。
        Row(
            modifier = Modifier.fillMaxWidth().tvVerticalEntry(isTv, primary).padding(end = if (compact) 4.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onOpen,
                modifier = Modifier.weight(1f)
                    .then(if (isTv) Modifier.focusRequester(primary) else Modifier)
                    .rememberTvFocus(isTv)
                    .then(cardFocus),
                shape = shape,
                color = Color.Transparent,
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = if (compact) 12.dp else 18.dp,
                        vertical = if (compact) 10.dp else 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = source.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "v${source.version} · $originLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (health != SourceHealth.OK) {
                            Text(
                                text = "· ${healthLabel(health)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = healthColor(health),
                            )
                        }
                        if (hasUpdate) {
                            Text(
                                text = "· 可更新",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onManage, modifier = Modifier.rememberTvFocus(isTv).then(moreFocus)) {
                val color = LocalContentColor.current
                Canvas(Modifier.size(24.dp).semantics { contentDescription = "管理 ${source.name}" }) {
                    for (dot in -1..1) {
                        drawCircle(color, radius = 1.6.dp.toPx(), center = center.copy(x = center.x + dot * 6.dp.toPx()))
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceManagementDialog(
    source: PluginInstallation,
    origin: InstallationSourceInfo,
    updateVersion: String?,
    isTv: Boolean,
    onToggle: (Boolean) -> Unit,
    onToggleGlobalSearch: ((Boolean) -> Unit)?,
    onRecoverState: (suspend (String) -> Unit)?,
    onReinstall: (() -> Unit)?,
    onUpdate: (() -> Unit)?,
    onRebind: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    removeEnabled: Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var recovering by remember { mutableStateOf(false) }
    var recoveryFailed by remember(source) { mutableStateOf(false) }
    val primaryRequester = remember { FocusRequester() }
    var focusPrimary by remember(isTv, source is UnavailablePlugin) { mutableStateOf(isTv) }
    val primaryFocus = if (focusPrimary) {
        Modifier.requestFocusOnPlacement(primaryRequester) { focusPrimary = false }
    } else Modifier

    fun recoverState() {
        if (recovering || onRecoverState == null) return
        recovering = true
        recoveryFailed = false
        scope.launch {
            try {
                runCatchingCancellable { onRecoverState(source.pluginId) }.onFailure { error ->
                    logFailure("Plugin/${source.pluginId}", error) { "重置插件开关失败" }
                    recoveryFailed = true
                    focusPrimary = isTv
                }
            } finally {
                recovering = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!recovering) onDismiss() },
        title = {
            val title = if (source is UnavailablePlugin && source.name == source.pluginId) "插件不可用" else source.name
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${source.pluginId} · v${source.version}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SourceDetail("安装来源", origin.label)
                    origin.details.forEach { (label, value) -> SourceDetail(label, value) }
                }
                if (source is InstalledPlugin) {
                    ManagementSwitch("启用插件", source.enabled, onToggle, primaryFocus)
                    if (onToggleGlobalSearch != null) {
                        ManagementSwitch("参与聚合搜索", source.globalSearch, onToggleGlobalSearch)
                    }
                    if (onUpdate != null) {
                        OutlinedButton(onClick = onUpdate, modifier = Modifier.fillMaxWidth()) {
                            Text(updateVersion?.takeIf(String::isNotBlank)?.let { "更新至 $it" } ?: "更新插件")
                        }
                    }
                    if (onRebind != null) {
                        OutlinedButton(onClick = onRebind, modifier = Modifier.fillMaxWidth()) {
                            Text("绑定发布来源")
                        }
                    }
                } else if (source is UnavailablePlugin) {
                    // 异常记录不提供运行、启用或更新入口。TV 默认落在非破坏性操作上。
                    Text(
                        when (source.reason) {
                            UnavailablePlugin.Reason.PACKAGE -> "插件文件缺失或损坏，请重新安装。"
                            UnavailablePlugin.Reason.UNSUPPORTED_API -> "此版本与当前应用不兼容，请安装兼容版本。"
                            UnavailablePlugin.Reason.STATE -> "无法读取插件开关。重置后插件和聚合搜索均关闭，其他数据保留。"
                        },
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (source.reason == UnavailablePlugin.Reason.STATE && onRecoverState != null) {
                        OutlinedButton(
                            onClick = ::recoverState,
                            enabled = !recovering,
                            modifier = Modifier.fillMaxWidth().then(primaryFocus),
                        ) { Text(if (recovering) "重置中…" else "重置开关") }
                        if (recoveryFailed) Text("重置失败，请重试。", color = MaterialTheme.colorScheme.error)
                    } else if (onReinstall != null) {
                        OutlinedButton(onClick = onReinstall, modifier = Modifier.fillMaxWidth().then(primaryFocus)) {
                            Text("重新安装")
                        }
                    }
                }
                if (onRemove != null) {
                    TextButton(
                        onClick = onRemove,
                        enabled = removeEnabled && !recovering,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("删除插件") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !recovering) { Text("关闭") } },
    )
}

/** 只读信息不新增遥控器焦点。长仓库名和镜像路径在值列内换行，避免挤掉左侧标签。 */
@Composable
private fun SourceDetail(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 60.dp).alignByBaseline(),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f).alignByBaseline(),
        )
    }
}

/** 整行承接键盘和遥控器焦点，右侧开关跟随同一个选中语义。 */
@Composable
private fun ManagementSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                interactionSource = null,
                indication = ripple(focusRingShape = MaterialTheme.shapes.small),
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun healthLabel(health: SourceHealth): String = when (health) {
    SourceHealth.OK -> "可用"
    SourceHealth.NEEDS_AUTH -> "需要登录"
    SourceHealth.RATE_LIMITED -> "触发限流"
    SourceHealth.UNAVAILABLE -> "不可用"
    SourceHealth.CRASHED -> "已崩溃"
    SourceHealth.DISABLED -> "已禁用"
}

@Composable
private fun healthColor(health: SourceHealth): Color = when (health) {
    SourceHealth.OK -> MaterialTheme.colorScheme.primary
    SourceHealth.NEEDS_AUTH, SourceHealth.DISABLED -> MaterialTheme.colorScheme.onSurfaceVariant
    SourceHealth.RATE_LIMITED -> MaterialTheme.colorScheme.tertiary
    SourceHealth.UNAVAILABLE, SourceHealth.CRASHED -> MaterialTheme.colorScheme.error
}
