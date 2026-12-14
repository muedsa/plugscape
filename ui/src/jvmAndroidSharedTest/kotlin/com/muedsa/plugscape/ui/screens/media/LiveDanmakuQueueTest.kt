package com.muedsa.plugscape.ui.screens.media

import dev.nihildigit.danmaku.Danmaku
import dev.nihildigit.danmaku.DanmakuDensity
import dev.nihildigit.danmaku.DanmakuLayoutConfig
import dev.nihildigit.danmaku.DanmakuMode
import dev.nihildigit.danmaku.DanmakuTextSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveDanmakuQueueTest {
    // 真实的标准避碰调度器，画布仅有一条滚动轨，能稳定复现同时间入池就丢弃的情形。
    private val layout = DanmakuLayoutConfig(1_000f, 40f, 40f, scrollDurationMillis = 6_500L)
    private val size = DanmakuTextSize(100f, 25f)
    private val scheduler = DanmakuDensity.STANDARD.createScheduler(layout)
    private val queue = LiveDanmakuQueue()
    private fun item(id: String, mode: DanmakuMode = DanmakuMode.SCROLL) =
        Danmaku(id, 0L, mode, 0xFFFFFF, id)

    @Test
    fun burstUsesTheNextSafeSlotsAndOtherModesDoNotBlock() {
        val burst = listOf(item("1"), item("2"), item("3"), item("顶部", DanmakuMode.TOP))
        val direct = DanmakuDensity.STANDARD.createScheduler(layout)
        assertEquals(2, burst.count { direct.schedule(it, size, 0) != null })
        burst.forEach(queue::offer)
        val scheduled = (0L..2_500L step 100L).flatMap { time ->
            queue.drain(time, scheduler) { size }
        }
        assertEquals(listOf("1", "顶部", "2", "3"), scheduled.map { it.id })
        assertEquals(100L, scheduled.first().playTimeMillis)
        assertTrue(scheduled.last().playTimeMillis > scheduled[2].playTimeMillis)
        assertFalse(queue.hasPending)
    }

    @Test
    fun fixedMessagesWaitForThePreviousMessageToLeave() {
        for (mode in listOf(DanmakuMode.TOP, DanmakuMode.BOTTOM)) {
            queue.offer(item("第一条", mode))
            queue.offer(item("第二条", mode))
            assertEquals("第一条", queue.drain(0L, scheduler) { size }.single().id)
            assertTrue(queue.drain(3_999L, scheduler) { size }.isEmpty())
            assertEquals("第二条", queue.drain(4_000L, scheduler) { size }.single().id)
        }
    }

    @Test
    fun buffersOnlyRecentMessagesAndDoesNotReplayExpiredOrClearedOnes() {
        repeat(100) { queue.offer(item(it.toString(), DanmakuMode.TOP)) }
        assertEquals("36", queue.drain(60_000L, scheduler) { size }.single().id)
        assertTrue(queue.hasPending)
        assertTrue(queue.drain(64_501L, scheduler) { size }.isEmpty())
        assertFalse(queue.hasPending)
        queue.offer(item("滚动一"))
        queue.offer(item("滚动二"))
        assertEquals("滚动一", queue.drain(65_000L, scheduler) { size }.single().id)
        assertTrue(queue.drain(67_501L, scheduler) { size }.isEmpty())
        assertFalse(queue.hasPending)
        queue.offer(item("暂停之前"))
        queue.clear()
        assertTrue(queue.drain(70_000L, scheduler) { size }.isEmpty())
    }

    @Test
    fun lateStaticResultUsesCurrentPositionAndPreservesRecentLiveComments() {
        val mixed = MixedDanmakuPool()
        mixed.appendLive(2_000L, listOf(item("旧实时").copy(playTimeMillis = 2_100)))
        mixed.appendLive(60_000L, listOf(item("当前实时").copy(playTimeMillis = 60_100)))
        mixed.replaceStatic(listOf(item("片头"), item("当前静态").copy(playTimeMillis = 60_500)))
        val window = requireNotNull(mixed.update(60_000L))
        assertEquals(listOf("当前静态", "当前实时"), window.map { it.id })
        assertEquals(60_500L, window.first().playTimeMillis)
    }
}
