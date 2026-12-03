package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.SkipSegment

/** 区间为左闭右开，已知实际时长时将终点限制在当前时间线内。 */
internal fun PlayerState.skipSegmentAt(segments: List<SkipSegment>, position: Long = positionMs): SkipSegment? {
    if (!started || live || ended || !seekable || error != null) return null
    val segment = segments.firstOrNull {
        it.startMs >= 0 && it.startMs <= position && position < it.endMs
    } ?: return null
    val end = durationMs?.let { segment.endMs.coerceAtMost(it) } ?: segment.endMs
    if (end <= position) return null
    return if (end == segment.endMs) segment else segment.copy(endMs = end)
}

/** 同一次经过区间只发出一次跳转。缓冲和暂停期间保留状态，等播放位置离开区间后再允许跳过。 */
internal class AutomaticSkipTracker {
    private var lastSkipped: SkipSegment? = null

    fun next(state: PlayerState, segments: List<SkipSegment>, position: Long = state.positionMs): SkipSegment? {
        if (!state.playing || state.buffering || !state.seekable) return null
        val previous = lastSkipped
        if (previous != null && position >= previous.startMs && position < previous.endMs) return null
        return state.skipSegmentAt(segments, position).also { lastSkipped = it }
    }
}

/** 仅在播放器报告点播已结束后返回详情。直播断流由重连或错误控件处理。 */
internal fun PlayerState.completedVod(): Boolean = started && ended && !live && error == null
