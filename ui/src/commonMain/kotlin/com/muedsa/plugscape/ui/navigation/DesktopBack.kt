package com.muedsa.plugscape.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.ui.components.isDesktopPlatform

/** 桌面页面在内容下方留出返回操作，滚动到末尾时仍能完整看到内容。 */
@Composable
internal fun DesktopBackPage(onBack: () -> Unit, content: @Composable () -> Unit) {
    if (!isDesktopPlatform) {
        content()
        return
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        DesktopBackButton(onBack = onBack, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
    }
}

/** 播放器也复用同一按钮，随底部播放控件一起出现和收起。 */
@Composable
internal fun DesktopBackButton(onBack: () -> Unit, modifier: Modifier = Modifier) {
    if (!isDesktopPlatform) return
    val colors = MaterialTheme.colorScheme
    TextButton(
        onClick = onBack,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = colors.surfaceVariant.copy(alpha = 0.48f),
            contentColor = colors.onSurfaceVariant,
        ),
    ) {
        Text("← 返回", style = MaterialTheme.typography.labelMedium)
    }
}
