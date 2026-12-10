package com.muedsa.plugscape.ui.screens.media

import com.muedsa.plugscape.player.PlayerState
import dev.nihildigit.danmaku.DanmakuClock

internal val PlayerState.isDanmakuPlaying: Boolean
    get() = playing && !buffering && !ended && error == null

/** 直播窗口会滑动，弹幕按本轮播放期间的单调时间累计。 */
internal class LiveDanmakuClock(private val nowNanos: () -> Long = System::nanoTime) : DanmakuClock {
    private var anchorNanos = 0L
    private var anchorPositionMillis = 0.0

    override var isPlaying: Boolean = false
        private set
    override var playbackSpeed: Float = 1f
        private set

    override val positionMillis: Long get() = positionAt(nowNanos()).toLong()

    override fun positionAtFrame(frameTimeNanos: Long): Long = positionAt(frameTimeNanos).toLong()

    override fun precisePositionAtFrame(frameTimeNanos: Long): Double = positionAt(frameTimeNanos)

    /** 只在暂停、恢复或变速时重设锚点，先按原状态结算此前的播放时间。 */
    fun update(state: PlayerState): Boolean {
        val playing = state.isDanmakuPlaying
        val speed = state.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
        if (playing == isPlaying && speed == playbackSpeed) return false

        val now = nowNanos()
        anchorPositionMillis = positionAt(now)
        anchorNanos = now
        isPlaying = playing
        playbackSpeed = speed
        return true
    }

    private fun positionAt(nanos: Long): Double {
        if (!isPlaying) return anchorPositionMillis
        val elapsedMillis = (nanos - anchorNanos).coerceAtLeast(0L) / 1_000_000.0
        return anchorPositionMillis + elapsedMillis * playbackSpeed
    }
}
