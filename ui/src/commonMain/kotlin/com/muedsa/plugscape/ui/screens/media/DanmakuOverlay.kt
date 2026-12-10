package com.muedsa.plugscape.ui.screens.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.muedsa.plugscape.core.DanmakuSettings
import com.muedsa.plugscape.player.PlayerController
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import kotlinx.coroutines.flow.Flow

/** 播放页传入统一的弹幕数据与时钟，各平台使用自己的渲染依赖。 */
@Composable
internal expect fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    stream: Flow<List<LiveDanmakuComment>>?,
    player: PlayerController,
    state: PlayerState,
    live: Boolean,
    discontinuity: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    settings: DanmakuSettings = DanmakuSettings(),
)
