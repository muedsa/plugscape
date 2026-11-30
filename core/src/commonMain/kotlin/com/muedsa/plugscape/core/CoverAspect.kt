package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.MediaSummary

private const val DEFAULT_COVER_ASPECT = 2f / 3f

/**
 * 先使用插件声明的整行比例，再使用该行首张提供有效比例的封面。
 * 旧插件和旧记录缺少比例时采用统一占位尺寸，图片加载不会改变这一行的高度。
 */
fun Iterable<MediaSummary>.resolveCoverAspect(declared: Double? = null): Float =
    declared.usableAspect()
        ?: firstNotNullOfOrNull { it.cover?.aspect.usableAspect() }
        ?: DEFAULT_COVER_ASPECT

/** 平铺条目在分行前使用单张封面的比例，缺失时采用相同的海报占位比例。 */
fun MediaSummary.resolveCoverAspect(): Float = cover?.aspect.usableAspect() ?: DEFAULT_COVER_ASPECT

private fun Double?.usableAspect(): Float? = this?.toFloat()?.takeIf { it.isFinite() && it > 0f }
