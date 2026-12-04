package com.muedsa.plugscape.ui.platform

import androidx.compose.runtime.Composable

/** 将播放期间的系统栏、屏幕方向和常亮策略交给对应平台处理。 */
@Composable
expect fun ImmersivePlayerMode(enabled: Boolean, isTv: Boolean, keepScreenOn: Boolean)
