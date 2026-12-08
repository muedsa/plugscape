package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.SourceHealth
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.ui.components.CompactPagePadding
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement
import kotlinx.coroutines.launch

/** 展示已安装插件及其更新和健康状态。启停、浏览和安装操作通过回调交给宿主。 */
@Composable
internal fun ColumnScope.SourcesScreen(
    sources: List<InstalledPlugin>,
    updateVersions: Map<String, String>,
    checkingUpdates: Boolean,
    updateMessage: String?,
    isTv: Boolean,
    onToggleSource: (String, Boolean) -> Unit,
    onOpenSource: (String) -> Unit,
    onRemoveSource: (suspend (InstalledPlugin) -> Unit)?,
    onCheckUpdates: () -> Unit,
    onInstall: (() -> Unit)?,
    onUpdateSource: ((String) -> Unit)?,
    rebindableSources: Set<String>,
    onRebindSource: (String) -> Unit,
) {
    val compact = !isTv && isCompactWindow()
    val scope = rememberCoroutineScope()
    val checkUpdatesRequester = remember { FocusRequester() }
    var restoreFocus by remember { mutableStateOf(false) }
    var removal by remember { mutableStateOf<InstalledPlugin?>(null) }
    var removing by remember { mutableStateOf(false) }
    var removalFailed by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "已安装",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        if (onInstall != null) {
            OutlinedButton(
                onClick = onInstall,
                modifier = Modifier.rememberTvFocus(isTv),
            ) {
                Text("安装插件")
            }
            Spacer(Modifier.width(8.dp))
        }
        Button(
            onClick = onCheckUpdates,
            enabled = !checkingUpdates,
            modifier = Modifier.rememberTvFocus(isTv).then(
                if (restoreFocus && !checkingUpdates) {
                    Modifier.requestFocusOnPlacement(checkUpdatesRequester) { restoreFocus = false }
                } else Modifier,
            ),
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
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(sources, key = { it.manifest.id }) { source ->
                SourceRow(
                    source = source,
                    updateVersion = updateVersions[source.manifest.id],
                    isTv = isTv,
                    compact = compact,
                    onToggle = { enabled -> onToggleSource(source.manifest.id, enabled) },
                    onOpen = { onOpenSource(source.manifest.id) },
                    onUpdate = onUpdateSource?.let { callback ->
                        { callback(source.manifest.id) }
                    },
                    onRebind = if (source.manifest.id in rebindableSources) {
                        { onRebindSource(source.manifest.id) }
                    } else null,
                    onRemove = if (onRemoveSource == null) null else {
                        {
                            removalFailed = false
                            removal = source
                        }
                    },
                    removeEnabled = !checkingUpdates,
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

    val selected = removal
    if (selected != null && onRemoveSource != null) {
        val cancelRequester = remember { FocusRequester() }
        var focusCancel by remember { mutableStateOf(isTv) }
        AlertDialog(
            onDismissRequest = { if (!removing) removal = null },
            title = { Text("删除插件？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("将删除「${selected.manifest.name}」的所有版本，并清理插件设置、登录数据、收藏、观看记录和首页订阅。")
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
                                        // 目标卡片已经移除，TV 将焦点交给页面顶部的可用操作。
                                        restoreFocus = isTv
                                    }.onFailure { error ->
                                        logFailure("Plugin/${selected.manifest.id}", error) { "删除插件失败" }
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
    source: InstalledPlugin,
    updateVersion: String?,
    isTv: Boolean,
    compact: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onUpdate: (() -> Unit)?,
    onRebind: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    removeEnabled: Boolean,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (compact) 12.dp else 18.dp, vertical = if (compact) 12.dp else 14.dp),
            horizontalArrangement = Arrangement.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            // 窄屏把操作放到下一行，留出完整宽度显示插件信息。
            Column(modifier = if (compact) Modifier.fillMaxWidth() else Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = source.manifest.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "v${source.version}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (updateVersion != null) {
                        Spacer(Modifier.width(8.dp))
                        val badgeShape = RoundedCornerShape(6.dp)
                        Surface(
                            shape = badgeShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.clickable(
                                interactionSource = null,
                                indication = ripple(focusRingShape = badgeShape),
                                enabled = onUpdate != null,
                            ) {
                                onUpdate?.invoke()
                            },
                        ) {
                            Text(
                                text = "可更新 $updateVersion",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = source.manifest.id,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = healthLabel(source.health),
                    style = MaterialTheme.typography.labelSmall,
                    color = healthColor(source.health),
                )
                if (onRebind != null) {
                    TextButton(onClick = onRebind, modifier = Modifier.rememberTvFocus(isTv)) {
                        Text("绑定发布来源")
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onOpen,
                    enabled = source.enabled,
                    modifier = Modifier.rememberTvFocus(isTv),
                ) { Text("进入") }
                Switch(
                    checked = source.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.rememberTvFocus(isTv),
                )
                if (onRemove != null) {
                    TextButton(
                        onClick = onRemove,
                        enabled = removeEnabled,
                        modifier = Modifier.rememberTvFocus(isTv),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("删除") }
                }
            }
        }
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
