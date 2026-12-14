package com.muedsa.plugscape.ui.screens.media

import dev.nihildigit.danmaku.Danmaku
import dev.nihildigit.danmaku.DanmakuMode
import dev.nihildigit.danmaku.DanmakuScheduler
import dev.nihildigit.danmaku.DanmakuTextSize
import kotlinx.coroutines.channels.Channel

/**
 * 收集和绘制都运行在界面协程。只保留最近一小批实时消息，防止慢设备在礼物高峰持续积压。
 * appendNow 会覆盖传入的时间戳，成功也只表示入池，因此在实际提交给渲染器前等待安全轨道。
 */
internal class LiveDanmakuQueue {
    private class Pending(val item: Danmaku) {
        var firstAttemptMs: Long? = null
    }

    private val pending = ArrayDeque<Pending>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    val hasPending get() = pending.isNotEmpty()

    fun offer(item: Danmaku) {
        if (pending.size == Capacity) pending.removeFirst()
        pending.addLast(Pending(item))
        if (pending.size == 1) wake.trySend(Unit)
    }

    suspend fun awaitPending() {
        while (!hasPending) wake.receive()
    }

    fun clear() = pending.clear()

    /** 预缓冲时间不计入排队时间。各模式独立保序，固定弹幕占满时滚动弹幕仍可进场。 */
    fun drain(
        positionMs: Long,
        scheduler: DanmakuScheduler,
        measure: (Danmaku) -> DanmakuTextSize,
    ): List<Danmaku> = buildList {
        var blockedModes = 0
        repeat(pending.size) {
            val next = pending.removeFirst()
            val since = next.firstAttemptMs ?: positionMs.also { next.firstAttemptMs = it }
            // 顶部和底部固定弹幕默认占用轨道 4 秒，给同批下一条留出一次完整的换轨机会。
            val maxWait = if (next.item.mode == DanmakuMode.SCROLL) ScrollWaitMs else FixedWaitMs
            if (positionMs - since > maxWait) return@repeat
            val mode = 1 shl next.item.mode.ordinal
            if (blockedModes and mode == 0) {
                // 与 appendNow 的提前量一致，混合弹幕池也使用该时间。拥挤时只测量每种模式的队首。
                val candidate = next.item.copy(playTimeMillis = positionMs + 100L)
                if (!scheduler.rejectsRegardlessOfSize(candidate) &&
                    scheduler.schedule(candidate, measure(candidate), sequence = 0) != null
                ) {
                    add(candidate)
                    return@repeat
                }
                blockedModes = blockedModes or mode
            }
            pending.addLast(next)
        }
    }

    private companion object {
        const val Capacity = 64
        const val ScrollWaitMs = 2_500L
        const val FixedWaitMs = 4_500L
    }
}
