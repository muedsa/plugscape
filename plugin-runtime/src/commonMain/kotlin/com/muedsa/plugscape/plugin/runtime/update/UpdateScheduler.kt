package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

interface UpdateScheduler {
    fun start()

    fun stop()

    fun requestCheck(force: Boolean = false)
}

/**
 * 在宿主传入的作用域内延迟启动，每次检查结束后再等待下一间隔。
 * 定时循环和通过 requestCheck 发起的请求共用互斥锁。检查失败交给 onError，取消随作用域传播。
 */
class CoroutineUpdateScheduler(
    private val scope: CoroutineScope,
    private val startupDelay: Duration = 60.seconds,
    private val interval: Duration = 12.hours,
    private val onError: (Throwable) -> Unit = {},
    private val check: suspend () -> Unit,
) : UpdateScheduler {

    private val mutex = Mutex()
    private var loopJob: Job? = null

    override fun start() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            delay(startupDelay)
            runCheck()
            while (isActive) {
                delay(interval)
                runCheck()
            }
        }
    }

    override fun stop() {
        loopJob?.cancel()
        loopJob = null
    }

    override fun requestCheck(force: Boolean) {
        scope.launch { runCheck() }
    }

    private suspend fun runCheck() {
        mutex.withLock {
            runCatchingCancellable { check() }
                .onFailure { failure ->
                    logFailure("PluginUpdate", failure) { "自动检查插件更新失败" }
                    onError(failure)
                }
        }
    }
}
