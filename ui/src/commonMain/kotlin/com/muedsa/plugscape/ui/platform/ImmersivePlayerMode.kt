package com.muedsa.plugscape.ui.platform

import androidx.compose.runtime.Composable

/** 将播放期间系统栏的显示策略交给平台实现。Android 隐藏系统栏，桌面在应用窗口内播放。 */
@Composable
expect fun ImmersivePlayerMode(enabled: Boolean)
