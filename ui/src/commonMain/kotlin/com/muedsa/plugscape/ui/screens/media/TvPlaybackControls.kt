package com.muedsa.plugscape.ui.screens.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.ui.components.formatPlaybackTime

internal val Key.isTvPlaybackNavigation: Boolean
    get() = when (this) {
        Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> true
        else -> false
    }

internal sealed interface TvPlaybackCommand {
    data object Consumed : TvPlaybackCommand
    data object ShowProgress : TvPlaybackCommand
    data object PrimaryAction : TvPlaybackCommand
    data object OpenControls : TvPlaybackCommand
    data class Seek(val positionMs: Long) : TvPlaybackCommand
}

/** 同一次遥控器按键由观看区接收至松手。即使期间展开面板，按键重复与松开也不会落到按钮上。 */
internal class TvPlaybackShortcuts {
    private val heldKeys = mutableSetOf<Key>()
    private var activeKey: Key? = null
    var preview by mutableStateOf<SeekPreview?>(null)
        private set

    fun handle(
        key: Key,
        type: KeyEventType,
        watching: Boolean,
        live: Boolean,
        durationMs: Long?,
        currentPositionMs: () -> Long,
    ): TvPlaybackCommand? {
        if (!key.isTvPlaybackNavigation) return null
        return when (type) {
            KeyEventType.KeyDown -> {
                if (key in heldKeys) return TvPlaybackCommand.Consumed
                if (!watching) return null
                heldKeys += key
                if (activeKey != null) return TvPlaybackCommand.Consumed
                activeKey = key
                // 直播的方向键仍由观看区接收，以免焦点离开画面，且不会创建进度预览。
                if (!live && (key == Key.DirectionLeft || key == Key.DirectionRight)) {
                    preview = durationMs?.let { SeekPreview(currentPositionMs(), it, key == Key.DirectionRight) }
                    TvPlaybackCommand.ShowProgress
                } else TvPlaybackCommand.Consumed
            }

            KeyEventType.KeyUp -> {
                if (!heldKeys.remove(key)) return null
                if (activeKey != key) return TvPlaybackCommand.Consumed
                val target = preview?.positionMs
                cancel()
                if (!watching) return TvPlaybackCommand.Consumed
                when (key) {
                    Key.DirectionLeft, Key.DirectionRight -> if (!live && target != null && durationMs != null) {
                        TvPlaybackCommand.Seek(target.coerceIn(0L, durationMs))
                    } else TvPlaybackCommand.Consumed
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> TvPlaybackCommand.PrimaryAction
                    Key.DirectionDown -> TvPlaybackCommand.OpenControls
                    else -> TvPlaybackCommand.Consumed
                }
            }

            else -> null
        }
    }

    fun cancel() {
        activeKey = null
        preview = null
    }

    /** 离开活跃窗口时，系统可能不会再派发之前那次按键的松开事件。 */
    fun reset() {
        cancel()
        heldKeys.clear()
    }

    class SeekPreview(currentPositionMs: Long, durationMs: Long, private val forward: Boolean) {
        var positionMs by mutableLongStateOf(currentPositionMs)
            private set

        init {
            advance(durationMs)
        }

        fun advance(durationMs: Long) {
            val current = positionMs.coerceIn(0L, durationMs)
            positionMs = if (forward) {
                current + minOf(SeekStepMs, durationMs - current)
            } else {
                (current - SeekStepMs).coerceAtLeast(0L)
            }
        }
    }
}

private const val SeekStepMs = 10_000L

internal fun PlayerState.positionLabel(position: Long): String {
    val duration = durationMs ?: return if (live) "直播" else formatPlaybackTime(position)
    return "${formatPlaybackTime(position.coerceAtMost(duration))} / ${formatPlaybackTime(duration)}"
}

/** 观看时只显示位置反馈。焦点留在画面锚点，连续操作进度时仍由观看区接收按键。 */
@Composable
internal fun TvPlaybackProgress(state: PlayerState, previewPositionMs: Long?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val positionMs = previewPositionMs ?: state.positionMs
    Surface(
        modifier = modifier,
        color = colors.surface.copy(alpha = 0.84f),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.durationMs?.takeIf { it > 0L }?.let { duration ->
                LinearProgressIndicator(
                    progress = { positionMs.coerceIn(0L, duration).toFloat() / duration.toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val position = state.positionLabel(positionMs)
                val status = when {
                    previewPositionMs != null -> "跳转至 $position"
                    !state.playWhenReady -> "已暂停 · $position"
                    else -> position
                }
                Text(status, style = MaterialTheme.typography.bodySmall)
                Text("↓ 控制面板", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
