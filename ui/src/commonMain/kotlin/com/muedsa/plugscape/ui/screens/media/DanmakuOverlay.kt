package com.muedsa.plugscape.ui.screens.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.player.PlayerController
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import kotlinx.coroutines.flow.Flow

/** [livePlaybackKey] 标识已应用的直播载入。同一载入期间，时钟可以独立于弹幕内容和显示开关运行。 */
@Composable
internal expect fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    stream: Flow<List<LiveDanmakuComment>>?,
    player: PlayerController,
    state: PlayerState,
    livePlaybackKey: Any?,
    discontinuity: Int,
    enabled: Boolean,
    preparing: Boolean = false,
    modifier: Modifier = Modifier,
    settings: DanmakuSettings = DanmakuSettings(),
)
