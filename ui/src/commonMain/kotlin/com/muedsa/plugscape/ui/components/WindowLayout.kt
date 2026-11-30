package com.muedsa.plugscape.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 紧凑窗口的常用页面边距，由一级外壳和独立覆盖页分别使用。 */
internal val CompactPagePadding = 16.dp

/** 首页频道和插件内列表使用相同的横向边距，计算列宽时以内容区为准。 */
internal fun mediaPageHorizontalPadding(compact: Boolean): Dp = if (compact) CompactPagePadding else 24.dp

/** 桌面窄窗也使用桌面媒体布局，列数由内容区宽度决定。 */
internal expect val isDesktopPlatform: Boolean

/** 按窗口当前宽高判断紧凑模式。窄屏、低高度的横屏窗口和调整大小后的桌面窗口共用同一判断。 */
@Composable
internal fun isCompactWindow(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) {
        size.width < 600.dp.roundToPx() || size.height < 480.dp.roundToPx()
    }
}
