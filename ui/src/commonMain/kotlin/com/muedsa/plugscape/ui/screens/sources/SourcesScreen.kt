package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.SourceHealth
import com.muedsa.plugscape.ui.components.CompactPagePadding
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.rememberTvFocus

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
    onCheckUpdates: () -> Unit,
    onInstall: (() -> Unit)?,
    onUpdateSource: ((String) -> Unit)?,
    rebindableSources: Set<String>,
    onRebindSource: (String) -> Unit,
) {
    val compact = !isTv && isCompactWindow()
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
            modifier = Modifier.rememberTvFocus(isTv),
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
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (compact) 12.dp else 18.dp, vertical = if (compact) 12.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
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
            OutlinedButton(
                onClick = onOpen,
                enabled = source.enabled,
                modifier = Modifier.rememberTvFocus(isTv),
            ) {
                Text("进入")
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = source.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.rememberTvFocus(isTv),
            )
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
