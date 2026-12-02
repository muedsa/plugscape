package com.muedsa.plugscape.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.muedsa.plugscape.ui.components.currentMediaImageLoader
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.plugin.api.ImageRef
import com.muedsa.plugscape.ui.components.ProgressLine
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberMediaImage
import com.muedsa.plugscape.ui.components.formatPlaybackTime

/** 单条最近播放记录。横幅铺满首页，文字使用栏目的边距，整个横幅使用同一个续播操作。 */
@Composable
internal fun RecentPlaybackHero(
    record: RecentMedia,
    compact: Boolean,
    isTv: Boolean,
    contentPadding: PaddingValues,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val progress = record.episode
    val resumePosition = progress?.resumePositionMs
    val status = when {
        resumePosition != null -> "已播 ${formatPlaybackTime(resumePosition)}"
        progress?.isWatched == true -> "已看"
        else -> null
    }
    val episodeTitle = progress?.episodeTitle?.takeIf { it.isNotBlank() && it != record.title }
    val details = listOfNotNull(status, episodeTitle).joinToString(" · ")
    val backdrop = record.backdropUrl?.takeIf(String::isNotBlank)?.let {
        ImageRef(url = it, headers = record.backdropHeaders)
    }
    var backdropFailed by remember(backdrop) { mutableStateOf(false) }
    val showBackdrop = backdrop != null && !backdropFailed
    val artwork = if (showBackdrop) backdrop else record.coverUrl?.let {
        ImageRef(url = it, aspect = record.coverAspect, headers = record.coverHeaders)
    }
    val wideArtwork = showBackdrop || (record.coverAspect ?: 0.0) >= 1.2

    Surface(
        modifier = Modifier.fillMaxWidth().rememberTvFocus(isTv),
        onClick = onClick,
        color = colors.surfaceContainer,
        contentColor = colors.onSurface,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val height = if (compact) {
                (maxWidth * 0.54f).coerceIn(184.dp, 244.dp)
            } else {
                (maxWidth * 0.32f).coerceIn(232.dp, 356.dp)
            }
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = height),
                contentAlignment = Alignment.BottomStart,
            ) {
                val shade = colors.surfaceContainerLowest
                Box(
                    Modifier.matchParentSize().background(
                        Brush.horizontalGradient(listOf(shade, colors.secondaryContainer)),
                    ),
                )
                if (artwork != null) {
                    Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                        // 剧照铺满横幅。旧记录仅有竖版封面时，在右侧保留封面的完整构图。
                        AsyncImage(
                            model = rememberMediaImage(artwork),
                            imageLoader = currentMediaImageLoader(),
                            contentDescription = null,
                            contentScale = if (wideArtwork) ContentScale.Crop else ContentScale.Fit,
                            alignment = if (wideArtwork) Alignment.Center else Alignment.CenterEnd,
                            modifier = Modifier.fillMaxHeight().fillMaxWidth(if (wideArtwork) 1f else 0.56f),
                            onError = { if (showBackdrop) backdropFailed = true },
                        )
                    }
                }
                Box(
                    Modifier.matchParentSize()
                        .background(
                            Brush.horizontalGradient(
                                0f to shade.copy(alpha = 0.94f),
                                0.42f to shade.copy(alpha = if (compact) 0.60f else 0.84f),
                                0.92f to Color.Transparent,
                            ),
                        )
                        .background(
                            Brush.verticalGradient(
                                0.18f to Color.Transparent,
                                1f to shade.copy(alpha = if (compact) 0.94f else 0.76f),
                            ),
                        ),
                )
                Column(
                    modifier = Modifier.padding(contentPadding)
                        .padding(vertical = if (compact) 16.dp else 24.dp)
                        .fillMaxWidth(if (compact) 1f else 0.64f),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                ) {
                    Text("最近播放", style = typography.labelLarge, color = colors.onSurfaceVariant)
                    Text(
                        text = record.title,
                        style = when {
                            isTv -> typography.displaySmall
                            compact -> typography.headlineSmall
                            else -> typography.headlineLarge
                        },
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (details.isNotEmpty()) {
                        Text(
                            text = details,
                            style = if (compact) typography.bodySmall else typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    progress?.ratio?.takeIf { resumePosition != null && it > 0f }?.let { ratio ->
                        ProgressLine(progress = ratio, modifier = Modifier.widthIn(max = 220.dp))
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.primary,
                        contentColor = colors.onPrimary,
                    ) {
                        Text(
                            text = if (resumePosition != null) "继续播放" else "查看详情",
                            style = typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}
