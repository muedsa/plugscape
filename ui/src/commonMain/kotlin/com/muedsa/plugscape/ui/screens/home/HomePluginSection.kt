package com.muedsa.plugscape.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.ui.components.SectionHeader
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberTvRowFocus
import com.muedsa.plugscape.ui.components.requestFocusOnPlacement

/** 按已保存的顺序展示插件入口。电视使用横向列表，手机和桌面随可用宽度换行。 */
@Composable
internal fun HomePluginSection(
    plugins: List<InstalledPlugin>,
    isTv: Boolean,
    onOpenSource: (String) -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val entryShape = RoundedCornerShape(10.dp)
    val spacing = Arrangement.spacedBy(8.dp)
    val entry: @Composable (InstalledPlugin, Modifier) -> Unit = { plugin, focus ->
        OutlinedButton(
            onClick = { onOpenSource(plugin.manifest.id) },
            modifier = focus.widthIn(max = 240.dp).rememberTvFocus(isTv),
            shape = entryShape,
        ) {
            Text(plugin.manifest.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(title = "插件")
        if (isTv) {
            val state = rememberLazyListState()
            val keys = remember(plugins) { plugins.map { it.manifest.id } }
            val focus = rememberTvRowFocus(true, keys, listState = state)
            LazyRow(
                modifier = Modifier.fillMaxWidth().then(focus.group),
                state = state,
                horizontalArrangement = spacing,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(plugins, key = { _, plugin -> "plugin:${plugin.manifest.id}" }) { index, plugin ->
                    entry(plugin, focus.item(index))
                }
                // 辅助操作只参与左右导航。弹层关闭后可恢复此按钮，但切行仍返回上次浏览的插件。
                item(key = "manage-home") {
                    TextButton(onClick = onManage, modifier = Modifier.rememberTvFocus(true)) { Text("管理首页") }
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = spacing) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = spacing,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    plugins.forEach { plugin -> key(plugin.manifest.id) { entry(plugin, Modifier) } }
                }
                if (plugins.size > 1) {
                    TextButton(onClick = onManage) { Text("排序") }
                }
            }
        }
    }
}

@Composable
internal fun HomeManagementDialog(
    canSort: Boolean,
    onSort: () -> Unit,
    onChannels: () -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    var initial by remember { mutableStateOf(true) }
    val focus = if (initial) Modifier.requestFocusOnPlacement(first) { initial = false } else Modifier
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理首页") },
        text = {
            Column {
                if (canSort) {
                    TextButton(onClick = onSort, modifier = Modifier.fillMaxWidth().then(focus)) { Text("插件排序") }
                }
                TextButton(
                    onClick = onChannels,
                    modifier = Modifier.fillMaxWidth().then(if (canSort) Modifier else focus),
                ) { Text("管理渠道") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
internal fun PluginOrderDialog(
    plugins: List<InstalledPlugin>,
    isTv: Boolean,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    val savedOrder = plugins.map { it.manifest.id }
    val names = plugins.associate { it.manifest.id to it.manifest.name }
    var draftOrder by remember(savedOrder) { mutableStateOf(savedOrder) }
    var focusFirstMove by remember { mutableStateOf(isTv) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("插件排序") },
        text = {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                itemsIndexed(draftOrder, key = { _, pluginId -> pluginId }) { index, pluginId ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = names.getValue(pluginId),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        HomeOrderButtons(
                            index = index,
                            count = draftOrder.size,
                            isTv = isTv,
                            focusDown = focusFirstMove && index == 0,
                            onFirstFocus = { focusFirstMove = false },
                            onMove = { offset -> draftOrder = draftOrder.moveInOrder(pluginId, offset) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(draftOrder) },
                enabled = draftOrder != savedOrder,
                modifier = Modifier.rememberTvFocus(isTv),
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.rememberTvFocus(isTv)) { Text("取消") }
        },
    )
}

/** 插件入口和渠道共用排序操作。当前按钮到达列表边界后，将 TV 焦点移给同一行的另一个按钮。 */
@Composable
internal fun HomeOrderButtons(
    index: Int,
    count: Int,
    isTv: Boolean,
    focusDown: Boolean,
    onFirstFocus: () -> Unit,
    onMove: (Int) -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    var focusOffset by remember { mutableIntStateOf(0) }
    val requester = remember { FocusRequester() }
    val moves = if (count > 1) listOf(-1 to "上移", 1 to "下移") else emptyList()
    val available = moves.filter { (offset, _) -> index + offset in 0 until count }.map { it.first.toString() }
    val row = rememberTvRowFocus(isTv, available)
    Row(modifier = row.group, verticalAlignment = Alignment.CenterVertically) {
        for ((offset, label) in moves) {
            val position = available.indexOf(offset.toString())
            val enabled = position >= 0
            val focus = if (enabled && (focusOffset == offset || (focusDown && offset == 1))) {
                Modifier.requestFocusOnPlacement(requester) {
                    focusOffset = 0
                    onFirstFocus()
                }
            } else Modifier
            TextButton(
                enabled = enabled,
                modifier = if (enabled) row.item(position).then(focus) else Modifier,
                onClick = {
                    if (isTv && index + 2 * offset !in 0 until count) focusOffset = -offset
                    onMove(offset)
                },
            ) { Text(label) }
        }
        // 失效渠道的“移除”允许向右访问，纵向优先进入可用的排序动作。
        trailing()
    }
}

internal fun <T> List<T>.moveInOrder(item: T, offset: Int): List<T> {
    val current = indexOf(item)
    val target = current + offset
    if (current !in indices || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(current)) }
}
