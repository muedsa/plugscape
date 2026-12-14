package com.muedsa.plugscape.ui.screens.media

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.muedsa.plugscape.player.PlaybackRecovery
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackDanmakuTest {
    private val comment = DanmakuComment(timeMs = 17_000L, text = "静态")
    private val live = LiveDanmakuComment(text = "实时")
    private val login = PluginPageRef("test", "login", mapOf("from" to "danmaku"))

    @Test
    fun startsThreeSecondsAfterReadyAndKeepsTheOriginalRequestRunning() = runTest {
        val state = MutableStateFlow(PlayerState())
        var calls = 0
        val session = PlaybackDanmaku(loadComments = {
            calls++
            delay(15_000)
            listOf(comment)
        })
        val fetch = launch { session.loadStatic() }
        val start = async {
            awaitInitialDanmaku(state, snapshotFlow { session.staticLoading })
            currentTime
        }
        // 初始空闲、缓冲、仅已打开文件都不能提前消耗 3 秒。
        advanceTimeBy(4_000)
        state.value = PlayerState(started = true, buffering = true)
        advanceTimeBy(6_000)
        state.value = PlayerState(ready = true)
        advanceTimeBy(2_999)
        assertFalse(start.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(13_000L, start.await())
        assertTrue(fetch.isActive)
        assertEquals("弹幕 加载中", session.label(true))
        fetch.join()
        assertEquals(1, calls)
        assertEquals(listOf(comment), session.comments)
        assertEquals("弹幕 开", session.label(true))
    }

    @Test
    fun successEmptyFailureAndLoginAllReleaseWithoutUsingTheRemainingBudget() = runTest {
        val results = listOf<suspend () -> List<DanmakuComment>>(
            { listOf(comment) }, { emptyList() }, { throw PluginError.Network() },
            { throw PluginError.AuthRequired(login, "弹幕需要登录") },
        )
        for (load in results) {
            val session = PlaybackDanmaku(loadComments = load)
            val state = MutableStateFlow(PlayerState(ready = true))
            val start = async { awaitInitialDanmaku(state, snapshotFlow { session.staticLoading }) }
            advanceTimeBy(350)
            assertFalse(start.isCompleted)
            session.loadStatic()
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertTrue(start.isCompleted)
            assertFalse(session.staticLoading)
        }
    }

    @Test
    fun streamOnlyAndDisabledSourcesNeverWaitForMessages() = runTest {
        val disabled = PlaybackDanmaku()
        val streamOnly = PlaybackDanmaku(openStream = { flow { awaitCancellation() } })
        assertFalse(disabled.available)
        assertTrue(streamOnly.available)
        for (session in listOf(disabled, streamOnly)) {
            assertFalse(session.staticLoading)
            awaitInitialDanmaku(MutableStateFlow(PlayerState()), snapshotFlow { session.staticLoading })
        }
        assertEquals(0L, currentTime)
    }

    @Test
    fun initialWaitPreservesUserIntentForPauseSwitchAndRecovery() {
        val ready = PlayerState(ready = true)
        val pending = ready.withDanmakuWait(true)
        assertTrue(pending.shouldPauseOnToggle(isTv = true))
        assertTrue(pending.shouldPauseOnToggle(isTv = false))
        assertFalse(ready.withDanmakuWait(false).shouldPauseOnToggle(isTv = true))
        val request = PlaybackLoadRequest(1_500)
        assertTrue(request.next(1, pending, 0).playWhenReady)
        assertEquals(8_000L, request.next(1, pending.copy(seekable = true), 8_000L).startPositionMs)
        val failed = ready.copy(error = "断流", recovery = PlaybackRecovery.RESUME_POSITION)
        assertTrue(request.reconnect(failed.withDanmakuWait(true), 0).playWhenReady)
        assertFalse(request.reconnect(failed.withDanmakuWait(false), 0).playWhenReady)
    }

    @Test
    fun staticLoginOnlyRetriesOnCompletionAndLeavesTheStreamAlone() = runTest {
        var calls = 0
        val session = PlaybackDanmaku(
            loadComments = {
                if (++calls == 1) throw PluginError.AuthRequired(login, "请先验证")
                listOf(comment)
            },
            openStream = { flowOf(listOf(live)) },
        )
        val stream = requireNotNull(session.stream)
        session.loadStatic()
        val failure = session.failures.single()
        assertEquals("请先验证", failure.message)
        assertEquals("弹幕 需登录", session.label(true))
        assertEquals(listOf(live), stream.first())
        assertTrue(session.login(failure) { page, _ ->
            assertEquals(login, page)
            true // 系统返回没有完成回调。
        })
        assertSame(failure, session.failures.single())
        assertFalse(session.staticLoading)
        assertTrue(session.login(failure) { _, complete ->
            complete()
            true
        })
        assertTrue(session.staticLoading)
        session.loadStatic()
        session.retry(failure)
        assertFalse(session.staticLoading)
        assertSame(stream, session.stream)
        assertEquals(listOf(comment), session.comments)
        assertEquals(2, calls)
    }

    @Test
    fun streamCreationAndCollectionErrorsAreIsolatedAndRetryable() = runTest {
        var opened = 0
        val session = PlaybackDanmaku(
            loadComments = { listOf(comment) },
            openStream = {
                when (++opened) {
                    1 -> throw PluginError.Network()
                    2 -> flow { throw PluginError.AuthRequired(message = "登录后可看") }
                    3 -> flow { throw PluginError.AuthRequired(login) }
                    else -> flowOf(listOf(live))
                }
            },
        )
        session.loadStatic()
        assertTrue(requireNotNull(session.stream).toList().isEmpty())
        assertEquals("弹幕 加载失败", session.label(true))
        assertNull(session.stream)
        session.retry(session.failures.single())
        requireNotNull(session.stream).toList()
        val withoutPage = session.failures.single()
        assertEquals("登录后可看", withoutPage.message)
        assertFalse(session.login(withoutPage) { _, _ -> error("没有 pageId 不应跳转") })
        session.retry(withoutPage)
        requireNotNull(session.stream).toList()
        val withPage = session.failures.single()
        assertTrue(session.login(withPage) { page, complete ->
            assertEquals(login, page)
            complete()
            true
        })
        assertEquals(listOf(live), requireNotNull(session.stream).first())
        assertEquals(listOf(comment), session.comments)
        assertTrue(session.failures.isEmpty())
        assertEquals("弹幕 关", session.label(false))
    }

    @Test
    fun aSingleLoginCanRecoverBothSourcesWithoutRetryingAgainOnAStaleCallback() = runTest {
        var authenticated = false
        val session = PlaybackDanmaku(
            loadComments = {
                if (!authenticated) throw PluginError.AuthRequired(login)
                listOf(comment)
            },
            openStream = {
                if (!authenticated) throw PluginError.AuthRequired(login)
                flowOf(listOf(live))
            },
        )
        session.loadStatic()
        requireNotNull(session.stream).toList()
        assertEquals(2, session.failures.size)
        var complete: (() -> Unit)? = null
        assertTrue(session.login(session.failures.first()) { _, callback ->
            complete = callback
            true
        })
        authenticated = true
        requireNotNull(complete).invoke()
        assertTrue(session.staticLoading)
        session.loadStatic()
        val recovered = requireNotNull(session.stream)
        assertEquals(listOf(live), recovered.first())
        assertTrue(session.failures.isEmpty())
        requireNotNull(complete).invoke()
        assertFalse(session.staticLoading)
        assertSame(recovered, session.stream)
    }

    @Test
    fun manualMatchWinsEvenWhenTheAutomaticResultArrivesLater() = runTest {
        val late = CompletableDeferred<List<DanmakuComment>>()
        val session = PlaybackDanmaku(loadComments = { late.await() })
        val loading = launch { session.loadStatic() }
        runCurrent()
        session.applyMatch(listOf(comment))
        late.complete(emptyList())
        loading.join()
        assertEquals(listOf(comment), session.comments)
    }

    @Test
    fun cancellationIsNotReportedAsAPluginFailure() = runTest {
        val session = PlaybackDanmaku(
            loadComments = { awaitCancellation() },
            openStream = { flow { throw CancellationException() } },
        )
        val fetch = launch { session.loadStatic() }
        runCurrent()
        fetch.cancelAndJoin()
        assertFailsWith<CancellationException> { requireNotNull(session.stream).toList() }
        assertTrue(session.failures.isEmpty())
    }
}
