package com.muedsa.plugscape.ui.components

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.resolveCoverAspect
import com.muedsa.plugscape.plugin.api.CardLayout
import com.muedsa.plugscape.plugin.api.MediaSummary

internal val MediaGridSpacing = 12.dp

private const val NEAR_SQUARE_SIDE_RATIO = 1.15f

internal enum class MediaGridMode { TV, MOBILE, DESKTOP }

internal fun mediaGridMode(isTv: Boolean): MediaGridMode = when {
    isTv -> MediaGridMode.TV
    isDesktopPlatform -> MediaGridMode.DESKTOP
    else -> MediaGridMode.MOBILE
}

private enum class MediaCardShape(val tvWidth: Dp, val desktopMinWidth: Dp) {
    POSTER(140.dp, 144.dp),
    SQUARE(168.dp, 168.dp),
    WIDE(208.dp, 208.dp),
    TEXT(200.dp, 180.dp),
}

/** 图片栏目允许个别条目缺少封面，栏目内仍使用同一种卡片。 */
internal fun Iterable<MediaSummary>.hasMediaCovers(layout: CardLayout? = null): Boolean =
    layout != CardLayout.TEXT && any { !it.cover?.url.isNullOrBlank() }

/** 返回这一组卡片的封面比例。纯文字布局无需封面比例。 */
internal fun Iterable<MediaSummary>.mediaCardAspect(
    layout: CardLayout? = null,
    declared: Double? = null,
): Float? = if (hasMediaCovers(layout)) resolveCoverAspect(declared) else null

/**
 * 按已解析的封面宽高比分档。纯文字卡片使用独立档位，长边最多比短边长 15% 时使用近方形档位。
 * 档位只决定宽度，封面仍按该行的原始比例绘制。
 */
private fun mediaCardShape(aspect: Float?): MediaCardShape = when {
    aspect == null -> MediaCardShape.TEXT
    aspect < 1f / NEAR_SQUARE_SIDE_RATIO -> MediaCardShape.POSTER
    aspect <= NEAR_SQUARE_SIDE_RATIO -> MediaCardShape.SQUARE
    else -> MediaCardShape.WIDE
}

private fun mediaGridColumns(contentWidth: Dp, cardWidth: Dp): Int =
    ((contentWidth + MediaGridSpacing) / (cardWidth + MediaGridSpacing)).toInt().coerceAtLeast(1)

internal data class MediaGridSize(val columns: Int, val cardWidth: Dp)

/** 栏目和网格共用卡片宽度。TV 固定档位，手机双栏，桌面按各档位的最小宽度计算列数。 */
internal fun mediaGridSize(contentWidth: Dp, aspect: Float?, mode: MediaGridMode): MediaGridSize {
    val shape = mediaCardShape(aspect)
    val available = contentWidth.takeIf { it.value.isFinite() }?.coerceAtLeast(0.dp)
    val columns = when {
        available == null -> 1
        mode == MediaGridMode.TV -> mediaGridColumns(available, shape.tvWidth)
        mode == MediaGridMode.MOBILE -> 2
        else -> mediaGridColumns(available, shape.desktopMinWidth)
    }
    val cardWidth = when {
        mode == MediaGridMode.TV -> available?.let { shape.tvWidth.coerceAtMost(it) } ?: shape.tvWidth
        available == null -> shape.desktopMinWidth
        else -> ((available - MediaGridSpacing * (columns - 1)) / columns).coerceAtLeast(0.dp)
    }
    return MediaGridSize(columns, cardWidth)
}

internal data class MediaGridRowLayout<T>(
    val startIndex: Int,
    val items: List<T>,
    val aspect: Float?,
    val cardWidth: Dp,
)

/** 平铺列表保留原顺序，相邻同档的条目共用一行。遇到不同档位时从下一行开始。 */
internal fun <T> mediaGridRows(
    items: List<T>,
    contentWidth: Dp,
    mode: MediaGridMode,
    summary: (T) -> MediaSummary,
): List<MediaGridRowLayout<T>> = buildList {
    val summaries = items.map(summary)
    val aspects = summaries.map { media ->
        if (media.cover?.url.isNullOrBlank()) null else media.resolveCoverAspect()
    }
    var startIndex = 0
    while (startIndex < items.size) {
        val aspect = aspects[startIndex]
        val shape = mediaCardShape(aspect)
        val size = mediaGridSize(contentWidth, aspect, mode)
        val limit = startIndex + minOf(size.columns, items.size - startIndex)
        var endIndex = startIndex + 1
        while (endIndex < limit && mediaCardShape(aspects[endIndex]) == shape) endIndex++
        val rowAspect = if (aspect == null) null else summaries.subList(startIndex, endIndex).resolveCoverAspect()
        add(
            MediaGridRowLayout(
                startIndex = startIndex,
                items = items.subList(startIndex, endIndex),
                aspect = rowAspect,
                cardWidth = size.cardWidth,
            ),
        )
        startIndex = endIndex
    }
}
