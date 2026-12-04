package com.muedsa.plugscape.ui.platform

import androidx.compose.runtime.Composable

/** 将播放期间的系统栏与屏幕方向交给对应平台处理。 */
@Composable
expect fun ImmersivePlayerMode(enabled: Boolean, isTv: Boolean)
