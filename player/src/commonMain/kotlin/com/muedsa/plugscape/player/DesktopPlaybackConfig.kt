package com.muedsa.plugscape.player

import androidx.compose.runtime.staticCompositionLocalOf
import com.muedsa.plugscape.core.DesktopPlaybackSettings

/** 桌面宿主提供实际目录和校验方法，设置页与播放器使用相同的路径解析规则。 */
data class DesktopPlaybackConfig(
    val settings: DesktopPlaybackSettings,
    val shaderDirectory: String,
    val resolveShaderFiles: (List<String>) -> List<String>,
)

val LocalDesktopPlaybackConfig = staticCompositionLocalOf<DesktopPlaybackConfig?> { null }
