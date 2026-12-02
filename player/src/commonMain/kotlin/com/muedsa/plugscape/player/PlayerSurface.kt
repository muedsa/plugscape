package com.muedsa.plugscape.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** 在当前组合中复用平台播放器，离开组合时释放。 */
@Composable
expect fun rememberPlayerController(httpDebugLogging: Boolean = false): PlayerController

/** 承载当前控制器对应的原生视频画面，播放控件由共享界面绘制。 */
@Composable
expect fun VideoSurface(controller: PlayerController, modifier: Modifier = Modifier)
