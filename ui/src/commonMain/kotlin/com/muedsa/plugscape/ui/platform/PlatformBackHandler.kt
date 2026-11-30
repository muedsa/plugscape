package com.muedsa.plugscape.ui.platform

import androidx.compose.runtime.Composable

/** 在支持系统返回的平台注册当前界面的返回操作。 */
@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)
