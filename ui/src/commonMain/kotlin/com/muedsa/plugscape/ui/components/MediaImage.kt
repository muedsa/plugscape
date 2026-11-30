package com.muedsa.plugscape.ui.components

import androidx.compose.runtime.Composable
import com.muedsa.plugscape.plugin.api.ImageRef

/** 卡片、详情和续播横幅使用同一种带请求头的 Coil 请求。 */
@Composable
internal expect fun rememberMediaImage(image: ImageRef, crossfade: Boolean = false): Any
