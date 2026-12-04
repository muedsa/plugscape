package com.muedsa.plugscape.ui.platform

import androidx.compose.runtime.Composable

@Composable
actual fun ImmersivePlayerMode(enabled: Boolean, isTv: Boolean, keepScreenOn: Boolean) {
    // 桌面阶段 1 使用窗口内播放，不接管系统全屏。
}
