package com.muedsa.plugscape.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.ui.components.CompactPagePadding
import com.muedsa.plugscape.ui.components.isCompactWindow

internal enum class AppTab(val title: String) {
    HOME("首页"),
    SOURCES("插件源"),
    SEARCH("搜索"),
    SETTINGS("设置"),
}

/** 手机和桌面共用的标签页外壳。首页接管自己的横向边距，让通栏内容使用完整的安全区宽度。 */
@Composable
internal fun StandardAppShell(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    status: String,
    checkingUpdates: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val compact = isCompactWindow()
    val pagePadding = PaddingValues(horizontal = if (compact) CompactPagePadding else 40.dp)
    val bodyPadding = if (selected == AppTab.HOME) Modifier else Modifier.padding(pagePadding)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(vertical = if (compact) 8.dp else 32.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(pagePadding), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Plugscape",
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (!compact) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (checkingUpdates) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            }
        }
        Spacer(Modifier.height(if (compact) 4.dp else 20.dp))
        PrimaryTabRow(
            selectedTabIndex = selected.ordinal,
            containerColor = Color.Transparent,
            modifier = Modifier.padding(pagePadding),
        ) {
            for (tab in AppTab.entries) {
                Tab(selected = selected == tab, onClick = { onSelect(tab) }, text = { Text(tab.title) })
            }
        }
        Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
        Column(modifier = Modifier.weight(1f).fillMaxWidth().then(bodyPadding)) {
            content()
        }
        if (!compact) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "vibe-js · ESM 插件 · Desktop / Android / Android TV",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(pagePadding),
            )
        }
    }
}
