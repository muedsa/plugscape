package com.muedsa.plugscape.player

import kotlin.math.abs

/** 在播放器事件之间外推播放位置，供界面逐帧采样弹幕时使用。 */
internal class DesktopPlaybackClock {
    private var lastFrameNanos: Long? = null
    private var lastSampleNanos = 0L
    private var lastReportedMs = 0L
    private var estimatedMs = 0.0
    private var speed = 0.0
    private var rate = 0.0

    @Synchronized
    fun positionAt(reportedMs: Long, playbackSpeed: Float, playing: Boolean, nowNanos: Long): Long {
        val nextSpeed = if (playing && playbackSpeed.isFinite() && playbackSpeed > 0) {
            playbackSpeed.toDouble()
        } else {
            0.0
        }
        val lastFrame = lastFrameNanos
        if (lastFrame != null) {
            // 长时间收不到原生位置时停止外推，避免缓冲期间弹幕继续前进。
            val advanceNanos = (minOf(nowNanos, lastSampleNanos + MAX_SAMPLE_GAP_NANOS) - lastFrame)
                .coerceAtLeast(0L)
            estimatedMs += advanceNanos / 1_000_000.0 * rate
        }

        val hasSample = reportedMs != lastReportedMs
        val errorMs = reportedMs - estimatedMs
        val discontinuity = lastFrame == null || hasSample && (
            reportedMs < lastReportedMs || abs(errorMs) > SEEK_THRESHOLD_MS * maxOf(1.0, nextSpeed)
        )
        if (discontinuity) estimatedMs = reportedMs.toDouble()
        if (discontinuity || hasSample || speed == 0.0 && nextSpeed > 0.0) lastSampleNanos = nowNanos

        if (discontinuity || nextSpeed != speed) {
            rate = nextSpeed
        } else if (hasSample) {
            // 新读数带来的小偏差通过调速逐步消化，避免每次更新时弹幕突然跳动。
            val maxCorrection = nextSpeed * 0.1
            rate = nextSpeed + (errorMs / 1_000.0).coerceIn(-maxCorrection, maxCorrection)
        }
        lastFrameNanos = nowNanos
        lastReportedMs = reportedMs
        speed = nextSpeed
        return estimatedMs.toLong()
    }

    /** 载入和跳转在播放器线程发起，与界面的采样互斥。 */
    @Synchronized
    fun reset() {
        lastFrameNanos = null
    }

    private companion object {
        const val MAX_SAMPLE_GAP_NANOS = 600_000_000L
        const val SEEK_THRESHOLD_MS = 120.0
    }
}
