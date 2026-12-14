package com.muedsa.plugscape.ui.screens.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.player.PlayerState
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** 原生播放器以暂停方式预缓冲。给控件、切源和断线重连保留用户的自动播放意图。 */
internal fun PlayerState.withDanmakuWait(waiting: Boolean): PlayerState =
    if (waiting) copy(playWhenReady = true, buffering = !ended && error == null) else this

/**
 * 首次起播只观察加载状态，静态请求由播放页独立持有。任意一侧先结束就停止观察，
 * 视频就绪后满 3 秒也只结束等待，原请求仍能将迟到的弹幕交给当前播放时钟。
 */
internal suspend fun awaitInitialDanmaku(playback: StateFlow<PlayerState>, loading: Flow<Boolean>) {
    merge(
        loading.filter { !it }.map { Unit },
        flow {
            playback.first { it.ready }
            delay(3_000)
            emit(Unit)
        },
    ).first()
}

/** 同一错误即使文案相同，也按请求实例区分，旧验证页的回调不能重试新的失败。 */
internal class DanmakuFailure(val source: String, error: Throwable) {
    val needsLogin = error is PluginError.AuthRequired
    val page = (error as? PluginError.AuthRequired)?.page?.takeIf { it.pageId.isNotBlank() }
    val message = error.message?.takeIf(String::isNotBlank) ?: "加载失败，请稍后重试"
}

/** 每次进入播放页创建一份。静态和实时各自报告失败、接受重试，不改变播放器载入请求。 */
internal class PlaybackDanmaku(
    private val loadComments: (suspend () -> List<DanmakuComment>)? = null,
    private val openStream: (() -> Flow<List<LiveDanmakuComment>>)? = null,
) {
    var comments by mutableStateOf(emptyList<DanmakuComment>())
        private set
    var staticLoading by mutableStateOf(loadComments != null)
        private set
    private var staticFailure by mutableStateOf<DanmakuFailure?>(null)
    private var streamFailure by mutableStateOf<DanmakuFailure?>(null)
    var stream by mutableStateOf(newStream())
        private set

    val failures get() = listOfNotNull(staticFailure, streamFailure)
    val available get() = staticLoading || comments.isNotEmpty() || stream != null ||
        staticFailure != null || streamFailure != null

    fun label(enabled: Boolean): String = when {
        !enabled -> "弹幕 关"
        staticFailure?.needsLogin == true || streamFailure?.needsLogin == true -> "弹幕 需登录"
        staticFailure != null || streamFailure != null -> "弹幕 加载失败"
        staticLoading -> "弹幕 加载中"
        else -> "弹幕 开"
    }

    suspend fun loadStatic() {
        val load = loadComments ?: return
        if (!staticLoading) return
        val result = runCatchingCancellable { load() }
        currentCoroutineContext().ensureActive()
        // 手动匹配可能在自动搜索期间完成。即使上游没有响应取消，也保留用户所选的弹幕库。
        if (!staticLoading) return
        result.onSuccess { comments = it }.onFailure { staticFailure = failure("静态弹幕", it) }
        staticLoading = false
    }

    fun applyMatch(matched: List<DanmakuComment>) {
        comments = matched
        staticFailure = null
        staticLoading = false
    }

    /** 创建和收集都可能抛出插件错误。关闭弹幕、离开播放页时的正常取消仍向上传递。 */
    private fun newStream(): Flow<List<LiveDanmakuComment>>? {
        val open = openStream ?: return null
        return flow { emitAll(open()) }.catch { error ->
            if (error is CancellationException) throw error
            currentCoroutineContext().ensureActive()
            streamFailure = failure("实时弹幕", error)
            stream = null
        }
    }

    private fun failure(source: String, error: Throwable): DanmakuFailure {
        if (error !is PluginError.AuthRequired) logFailure("Danmaku", error) { "加载${source}失败" }
        return DanmakuFailure(source, error)
    }

    fun retry(failure: DanmakuFailure) {
        when (failure) {
            staticFailure -> {
                staticFailure = null
                staticLoading = true
            }
            streamFailure -> {
                streamFailure = null
                stream = newStream()
            }
        }
    }

    /** 仅用户点击登录才调用。同一验证页能解决的两路失败共用一次登录，普通返回不触发回调。 */
    fun login(
        failure: DanmakuFailure,
        authenticate: (PluginPageRef, () -> Unit) -> Boolean,
    ): Boolean {
        val page = failure.page ?: return false
        val pending = failures.filter { it.page == page }
        if (failure !in pending) return false
        return authenticate(page) { pending.forEach(::retry) }
    }
}
