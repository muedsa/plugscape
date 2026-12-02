package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.muedsa.plugscape.core.RecentMedia
import com.muedsa.plugscape.plugin.api.ImageRef
import com.muedsa.plugscape.plugin.api.MediaSummary
import kotlin.math.ceil

/** 通用媒体卡片。aspect 为空时只显示文字，图片栏目按共享比例预留封面空间。 */
@Composable
fun MediaCard(
    item: MediaSummary,
    aspect: Float?,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    showFocus: Boolean = false,
    enabled: Boolean = true,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val colors = MaterialTheme.colorScheme
    val cardModifier = modifier.rememberTvFocus(showFocus && enabled)
    val cardColors = CardDefaults.cardColors(
        containerColor = colors.surfaceVariant,
        disabledContainerColor = colors.surfaceVariant,
        disabledContentColor = colors.onSurfaceVariant,
    )
    val content: @Composable ColumnScope.() -> Unit = {
        val badge = item.badge?.trim()?.takeIf { it.isNotEmpty() }
        if (aspect == null) {
            Box(Modifier.fillMaxWidth()) {
                MediaCardText(
                    item = item,
                    subtitle = listOfNotNull(badge, item.subtitle?.takeIf { it.isNotBlank() })
                        .joinToString(" · "),
                )
                if (progress != null && progress > 0f) {
                    // 进度条放入文字区底部留白，同一行的卡片仍然等高。
                    ProgressLine(
                        progress = progress,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 8.dp, end = 8.dp, bottom = 2.dp),
                    )
                }
            }
        } else {
            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(shape)
                        .background(placeholderBrush(item.cover?.color)),
                ) {
                    item.cover?.takeIf { it.url.isNotBlank() }?.let { cover ->
                        AsyncImage(
                            model = rememberMediaImage(cover),
                            imageLoader = currentMediaImageLoader(),
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (badge != null) {
                        CoverBadge(
                            text = badge,
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                    }
                    if (progress != null && progress > 0f) {
                        ProgressLine(
                            progress = progress,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
                MediaCardText(item)
            }
        }
    }
    if (onLongClick == null) {
        Card(onClick = onClick, modifier = cardModifier, enabled = enabled, shape = shape, colors = cardColors, content = content)
    } else {
        val contextAction = if (isDesktopPlatform && enabled) Modifier.onDesktopContextAction(onLongClick) else Modifier
        var pressedConfirmKey by remember { mutableStateOf<Key?>(null) }
        var openOnRelease by remember { mutableStateOf(false) }
        val tvKeyHandling = if (showFocus && enabled) {
            Modifier.onFocusChanged {
                if (!it.isFocused) {
                    pressedConfirmKey = null
                    openOnRelease = false
                }
            }.onPreviewKeyEvent { event ->
                val key = event.key
                if (key != Key.DirectionCenter && key != Key.Enter && key != Key.NumPadEnter) {
                    return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown && pressedConfirmKey == null) pressedConfirmKey = key
                if (event.type == KeyEventType.KeyUp && key == pressedConfirmKey) {
                    pressedConfirmKey = null
                    if (openOnRelease) {
                        openOnRelease = false
                        onLongClick()
                    }
                }
                false
            }
        } else Modifier
        Card(
            // 卡片只使用一个点击修饰符，短按、长按和焦点共享同一个目标。
            modifier = cardModifier
                .minimumInteractiveComponentSize()
                .clip(shape)
                .then(contextAction)
                .then(tvKeyHandling)
                .combinedClickable(
                    interactionSource = null,
                    indication = ripple(focusRingShape = shape),
                    enabled = enabled,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = {
                        // 等确认键释放后再弹窗，避免遥控器连发被弹窗按钮接收。
                        if (pressedConfirmKey == null) onLongClick() else openOnRelease = true
                    },
                    onClick = onClick,
                ),
            shape = shape,
            colors = if (enabled) cardColors else cardColors.copy(contentColor = colors.onSurfaceVariant),
            content = content,
        )
    }
}

/** 在普通点击处理之前拦截鼠标右键。键盘聚焦后也能用 Shift+F10 打开相同操作。 */
private fun Modifier.onDesktopContextAction(onAction: () -> Unit): Modifier =
    pointerInput(onAction) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed && !event.buttons.isPrimaryPressed) {
                    event.changes.forEach { it.consume() }
                    onAction()
                }
            }
        }
    }.onPreviewKeyEvent { event ->
        if (event.key != Key.F10 || !event.isShiftPressed) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyUp) onAction()
        true
    }

/** 最近观看的卡片保留单集名称和封面比例，方便识别续播记录。 */
internal fun RecentMedia.asSummary(): MediaSummary {
    val progress = episode
    val status = when {
        progress == null -> null
        progress.isWatched -> "已看"
        progress.resumePositionMs != null -> "继续 ${formatPlaybackTime(progress.positionMs)}"
        else -> null
    }
    return MediaSummary(
        id = mediaId,
        title = title,
        subtitle = listOfNotNull(status, progress?.episodeTitle).joinToString(" · ").ifBlank { subtitle },
        cover = coverUrl?.let { ImageRef(url = it, aspect = coverAspect, headers = coverHeaders) },
    )
}

/** 标题和副标题各预留一行。超宽标题横向滚动，同规格卡片保持等高。 */
@Composable
private fun MediaCardText(item: MediaSummary, subtitle: String = item.subtitle.orEmpty()) {
    val titleStyle = MaterialTheme.typography.bodyMedium
    val subtitleStyle = MaterialTheme.typography.labelSmall
    val density = LocalDensity.current
    // 按主题行高计算文字区，预留一个像素用于字形度量取整。
    val titleHeight = with(density) { (ceil(titleStyle.lineHeight.toPx()) + 1f).toDp() }
    val subtitleHeight = with(density) { (ceil(subtitleStyle.lineHeight.toPx()) + 1f).toDp() }
    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
        Text(
            text = item.title.lineSequence().joinToString(" "),
            modifier = Modifier
                .height(titleHeight)
                .wrapContentHeight(Alignment.Top, unbounded = true)
                .basicMarquee(),
            style = titleStyle,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = subtitle,
            modifier = Modifier
                .padding(top = 2.dp)
                .height(subtitleHeight)
                .wrapContentHeight(Alignment.Top, unbounded = true),
            style = subtitleStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CoverBadge(text: String, modifier: Modifier = Modifier) {
    val scrim = MaterialTheme.colorScheme.scrim
    Text(
        text = text,
        modifier = modifier
            .drawWithCache {
                // 将角落的渐变按文字区尺寸拉伸，让暗部在内侧与下沿一起融入封面。
                val shade = Brush.radialGradient(
                    0f to scrim.copy(alpha = 0.72f),
                    0.7f to scrim.copy(alpha = 0.62f),
                    1f to Color.Transparent,
                    center = Offset(if (layoutDirection == LayoutDirection.Ltr) 1f else 0f, 0f),
                    radius = 1f,
                )
                onDrawBehind {
                    scale(size.width, size.height, pivot = Offset.Zero) {
                        drawRect(shade, size = Size(1f, 1f))
                    }
                }
            }
            .padding(start = 18.dp, top = 6.dp, end = 9.dp, bottom = 14.dp),
        style = MaterialTheme.typography.labelSmall.copy(
            shadow = Shadow(color = scrim.copy(alpha = 0.6f), blurRadius = 2f),
        ),
        color = Color.White.copy(alpha = 0.94f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun ProgressLine(progress: Float, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp)
            .background(colors.outlineVariant, RoundedCornerShape(2.dp)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(3.dp)
                .background(colors.primary, RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun placeholderBrush(color: String?): Brush {
    val parsed = parseColor(color) ?: MaterialTheme.colorScheme.surfaceContainerHigh
    return Brush.linearGradient(
        listOf(parsed, parsed.copy(alpha = 0.55f)),
    )
}

private fun parseColor(value: String?): Color? {
    if (value.isNullOrBlank()) return null
    val hex = value.removePrefix("#")
    return runCatching {
        when (hex.length) {
            6 -> Color(0xFF000000 or hex.toLong(16))
            8 -> Color(hex.toLong(16))
            else -> null
        }
    }.getOrNull()
}
