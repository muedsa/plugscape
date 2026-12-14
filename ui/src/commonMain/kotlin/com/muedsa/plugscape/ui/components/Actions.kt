package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.EpisodeProgress
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.PageAction

@Composable
fun ActionPill(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(20.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)
        },
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
            )
        }
    }
}

/** 插件自定义页与视频详情共用按钮样式和 TV 焦点。 */
@Composable
internal fun PageActionButton(
    action: PageAction,
    isTv: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val focus = modifier.rememberTvFocus(isTv && enabled)
    if (action.style == "secondary") {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = focus) { Text(action.label) }
    } else {
        val colors = MaterialTheme.colorScheme
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = focus,
            colors = if (action.style == "danger") {
                ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
            } else {
                ButtonDefaults.buttonColors()
            },
        ) { Text(action.label) }
    }
}

/** 展示剧集进度和 TV 焦点。总时长未知时用已播时间提示可续播的位置。 */
@Composable
fun EpisodeCard(
    episode: Episode,
    progress: EpisodeProgress?,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    showFocus: Boolean = false,
    onClick: () -> Unit,
) {
    val ratio = progress?.ratio
    val colors = MaterialTheme.colorScheme
    val cornerRadius = 9.dp
    val status = when {
        progress?.isWatched == true -> "已看"
        ratio == null -> progress?.resumePositionMs?.let { "已播 ${formatPlaybackTime(it)}" }
        else -> null
    }
    Surface(
        onClick = onClick,
        modifier = modifier.rememberTvFocus(showFocus),
        shape = RoundedCornerShape(cornerRadius),
        color = if (selected) {
            colors.primaryContainer
        } else {
            colors.surfaceVariant.copy(alpha = 0.7f)
        },
        border = BorderStroke(
            1.dp,
            if (selected) colors.primary else colors.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (ratio != null && ratio > 0f) {
                        // 进度随卡片圆角裁切。短进度预留一个圆角半径，避免整段被裁掉。
                        val progressWidth = maxOf(size.width * ratio, cornerRadius.toPx()).coerceAtMost(size.width)
                        val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - progressWidth
                        drawRect(
                            color = colors.primary,
                            topLeft = Offset(left, 0f),
                            size = Size(progressWidth, 4.dp.toPx()),
                        )
                    }
                }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = episode.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (status != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun formatPlaybackTime(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0) / 1000).toInt()
    val seconds = totalSeconds % 60
    val minutes = (totalSeconds / 60) % 60
    val hours = totalSeconds / 3600
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
