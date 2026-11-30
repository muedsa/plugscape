package com.muedsa.plugscape.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.plugin.api.ChannelRef
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement

/** 勾选清单中的渠道并编辑全局顺序，保存后首页才应用订阅变更。 */
@Composable
internal fun HomeChannelDialog(
    available: Map<ChannelRef, HomeChannel>,
    subscriptions: List<ChannelRef>,
    isTv: Boolean,
    onDismiss: () -> Unit,
    onSave: (List<ChannelRef>) -> Unit,
) {
    val savedOrder = remember(subscriptions) { subscriptions.distinct() }
    var draftOrder by remember(savedOrder) { mutableStateOf(savedOrder) }
    val groups = remember(available) { available.values.groupBy { it.ref.sourceId } }
    val firstAvailable = available.keys.firstOrNull()
    var focusFirst by remember { mutableStateOf(isTv) }
    val firstAction = remember { FocusRequester() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理首页渠道") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                if (draftOrder.isNotEmpty()) {
                    item(key = "subscribed-title") {
                        Text("已订阅", style = MaterialTheme.typography.titleSmall)
                    }
                    itemsIndexed(draftOrder, key = { _, ref -> "subscribed:${ref.homeItemKey()}" }) { index, ref ->
                        val channel = available[ref]
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    channel?.title ?: "${ref.sourceId} · ${ref.channelId}",
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val status = when {
                                    channel == null -> "渠道不可用"
                                    !channel.plugin.enabled -> "插件已禁用"
                                    else -> null
                                }
                                if (status != null) {
                                    Text(status, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (draftOrder.size > 1) {
                                HomeOrderButtons(
                                    index = index,
                                    count = draftOrder.size,
                                    isTv = isTv,
                                    focusDown = focusFirst && index == 0,
                                    onFirstFocus = { focusFirst = false },
                                    onMove = { offset -> draftOrder = draftOrder.moveInOrder(ref, offset) },
                                )
                            }
                            if (channel == null) {
                                val focus = if (focusFirst && draftOrder.size == 1 && firstAvailable == null) {
                                    Modifier.requestFocusOnPlacement(firstAction) { focusFirst = false }
                                } else Modifier
                                TextButton(
                                    onClick = { draftOrder = draftOrder - ref },
                                    modifier = focus.rememberTvFocus(isTv),
                                ) { Text("移除") }
                            }
                        }
                    }
                }
                if (groups.isEmpty()) {
                    item(key = "unavailable") {
                        Text(
                            "已安装的插件没有声明渠道。",
                            modifier = Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                groups.forEach { (sourceId, channels) ->
                    item(key = "source:$sourceId") {
                        val plugin = channels.first().plugin
                        val title = plugin.manifest.name + if (plugin.enabled) "" else "（已禁用）"
                        Text(
                            title,
                            modifier = Modifier.padding(top = 12.dp),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    items(channels, key = { "available:${it.ref.homeItemKey()}" }) { channel ->
                        val checked = channel.ref in draftOrder
                        val focus = if (focusFirst && draftOrder.size < 2 && channel.ref == firstAvailable) {
                            Modifier.requestFocusOnPlacement(firstAction) { focusFirst = false }
                        } else Modifier
                        Row(
                            modifier = focus
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .rememberTvFocus(isTv)
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    interactionSource = null,
                                    indication = ripple(focusRingShape = RoundedCornerShape(8.dp)),
                                    onValueChange = { subscribe ->
                                        draftOrder = if (subscribe) (draftOrder + channel.ref).distinct()
                                        else draftOrder - channel.ref
                                    },
                                )
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Text(channel.declaration.title)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = draftOrder != savedOrder,
                onClick = { onSave(draftOrder) },
                modifier = Modifier.rememberTvFocus(isTv),
            ) { Text("保存") }
        },
        dismissButton = {
            val focus = if (focusFirst && draftOrder.isEmpty() && firstAvailable == null) {
                Modifier.requestFocusOnPlacement(firstAction) { focusFirst = false }
            } else Modifier
            TextButton(onClick = onDismiss, modifier = focus.rememberTvFocus(isTv)) { Text("取消") }
        },
    )
}
