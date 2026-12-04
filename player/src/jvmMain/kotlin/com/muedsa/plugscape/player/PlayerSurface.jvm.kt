package com.muedsa.plugscape.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.layout.onSizeChanged

@Composable
actual fun rememberPlayerController(httpDebugLogging: Boolean): PlayerController {
    val enabled by rememberUpdatedState(httpDebugLogging)
    val desktopPlayback by rememberUpdatedState(LocalDesktopPlaybackConfig.current)
    val controller = remember { MpvPlayerController(httpDebugEnabled = { enabled }, playbackConfig = { desktopPlayback }) }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    return controller
}

/** 将 libmpv 帧绘入现有 Compose 图层，弹幕与播放器控件可以继续覆盖在画面上。 */
@Composable
actual fun VideoSurface(controller: PlayerController, modifier: Modifier) {
    val surface = modifier.fillMaxSize().background(Color.Black)
    if (controller is MpvPlayerController) {
        val frameVersion by controller.frames.version.collectAsState()
        Canvas(modifier = surface.onSizeChanged(controller::resize)) {
            if (frameVersion > 0) controller.frames.draw(drawContext.canvas.skiaCanvas, size)
        }
    } else {
        Box(modifier = surface)
    }
}
