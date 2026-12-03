package com.muedsa.plugscape.plugin.runtime

import co.touchlab.kermit.Logger
import com.muedsa.js.runtime.module.ExperimentalModuleApi
import com.muedsa.js.runtime.module.ModulePhaseTiming
import com.muedsa.js.runtime.module.ModuleTimingPhase
import com.muedsa.plugscape.plugin.api.PluginError
import kotlinx.coroutines.CancellationException
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * 一次插件业务调用的阶段计时。主流程按顺序填写会话和执行时间，HTTP 协程只更新请求计数与累计值。
 * 全程使用单调时钟，并仅在慢调用结束时格式化摘要。摘要不依赖全量 HTTP 调试日志。
 */
@OptIn(ExperimentalAtomicApi::class, ExperimentalModuleApi::class)
internal class PluginCallTiming(
    private val pluginId: String,
    private val method: String,
) : AbstractCoroutineContextElement(Key) {
    private val started = TimeSource.Monotonic.markNow()
    private var queueTime: Duration? = null
    var sessionReused: Boolean? = null
    var entryReadTime: Duration? = null
    var entryLoadTime: Duration? = null
    // 入口加载中途失败时，只记录已经开始的子阶段。
    var engineCreateTime: Duration? = null
    var hostModuleInstallTime: Duration? = null
    var entryModuleRunTime: Duration? = null
    var entryModulePhases: List<ModulePhaseTiming> = emptyList()
    var entryExportCheckTime: Duration? = null
    var initTime: Duration? = null
    var executionTime: Duration? = null
    var decodeTime: Duration? = null

    private val requestsStarted = AtomicInt(0)
    private val http = AtomicReference(HttpTotals())

    fun acquiredSessionLock() {
        queueTime = started.elapsedNow()
    }

    fun startedHttpRequest() {
        requestsStarted.addAndFetch(1)
    }

    fun finishedHttpRequest(headerWait: Duration, bodyRead: Duration, responseEncoding: Duration, bytes: Int) {
        http.update { totals ->
            HttpTotals(
                finished = totals.finished + 1,
                headerWait = totals.headerWait + headerWait,
                bodyRead = totals.bodyRead + bodyRead,
                responseEncoding = totals.responseEncoding + responseEncoding,
                bytes = totals.bytes + bytes,
            )
        }
    }

    fun logIfSlow(failure: Throwable?) {
        val total = started.elapsedNow()
        if (total < slowCallThreshold) return

        val outcome = when (failure) {
            null -> "完成"
            is CancellationException -> "取消"
            is PluginError.Timeout -> "超时"
            else -> "失败"
        }
        val session = when (sessionReused) {
            true -> "复用"
            false -> "新建"
            null -> "未获取"
        }
        // 优先读取已结束请求的快照。未等到的请求在调用结束后仍可能结算，不能把未完成的时间当成已测量段。
        val totals = http.load()
        val requests = requestsStarted.load()
        Logger.i(tag = "Plugscape/Plugin/Perf") {
            buildString {
                append("$pluginId $method $outcome，总耗时 ${total.inWholeMilliseconds} ms，会话 $session")
                // 取消发生在锁外时，调用的整个已用时间都是调度和排队等待。
                appendTime("排队", queueTime ?: total)
                entryReadTime?.let { appendTime("读取入口", it) }
                entryLoadTime?.let { elapsed ->
                    appendTime("加载入口", elapsed)
                    engineCreateTime?.let { engineTime ->
                        appendTime("创建引擎", engineTime, separator = "（")
                        hostModuleInstallTime?.let { appendTime("安装宿主模块", it) }
                        entryModuleRunTime?.let {
                            appendTime("运行入口模块", it)
                            appendModulePhases()
                        }
                        entryExportCheckTime?.let { appendTime("检查入口导出", it) }
                        append('）')
                    }
                }
                initTime?.let { appendTime("init", it) }
                executionTime?.let { appendTime("业务执行", it) }
                decodeTime?.let { appendTime("结果解码", it) }
                append("，HTTP $requests 次")
                if (requests > 0) {
                    // 并行请求的累计耗时可能超过业务执行耗时，日志中明确标出统计口径。
                    append("（已结束 ${totals.finished} 次，按请求累计")
                    appendTime("等待响应头", totals.headerWait)
                    appendTime("正文读取", totals.bodyRead)
                    appendTime("响应封装", totals.responseEncoding)
                    append("，${totals.bytes} 字节）")
                }
            }
        }
    }

    private fun StringBuilder.appendModulePhases() {
        val (parsing, graphPhases) = entryModulePhases.partition {
            it.phase == ModuleTimingPhase.LEX || it.phase == ModuleTimingPhase.PARSE
        }
        if (graphPhases.isEmpty()) return
        graphPhases.forEachIndexed { index, timing ->
            appendTime(timing.phase.logLabel, timing.elapsedMs.milliseconds, if (index == 0) "（" else "，")
            // 词法和语法耗时已计入加载模块图，因此随该段嵌套展示。
            if (timing.phase == ModuleTimingPhase.LOAD_GRAPH) appendModuleParsing(parsing)
        }
        append('）')
    }

    private fun StringBuilder.appendModuleParsing(timings: List<ModulePhaseTiming>) {
        if (timings.isEmpty()) return
        timings.groupBy { it.moduleId ?: it.sourceName }.entries.forEachIndexed { index, (module, stages) ->
            append(if (index == 0) '［' else '，')
            append(stages.first().sourceName ?: module ?: "模块")
            stages.forEachIndexed { stageIndex, timing ->
                appendTime(timing.phase.logLabel, timing.elapsedMs.milliseconds, if (stageIndex == 0) " " else "、")
            }
        }
        append('］')
    }

    private val ModuleTimingPhase.logLabel: String
        get() = when (this) {
            ModuleTimingPhase.LOAD_GRAPH -> "加载模块图"
            ModuleTimingPhase.LEX -> "词法"
            ModuleTimingPhase.PARSE -> "语法"
            ModuleTimingPhase.LINK -> "模块链接"
            ModuleTimingPhase.EVALUATE -> "顶层求值"
            ModuleTimingPhase.DRAIN_MICROTASKS -> "清空微任务"
        }

    private fun StringBuilder.appendTime(label: String, elapsed: Duration, separator: String = "，") {
        append("$separator$label ${elapsed.inWholeMilliseconds} ms")
    }

    private data class HttpTotals(
        val finished: Int = 0,
        val headerWait: Duration = Duration.ZERO,
        val bodyRead: Duration = Duration.ZERO,
        val responseEncoding: Duration = Duration.ZERO,
        val bytes: Long = 0,
    )

    companion object Key : CoroutineContext.Key<PluginCallTiming> {
        private val slowCallThreshold = 1.seconds
    }
}

/** 失败或取消也记录已消耗的时间，并沿原路径传播异常。 */
internal inline fun <T> measurePluginStage(
    enabled: Boolean = true,
    onElapsed: (Duration) -> Unit,
    block: () -> T,
): T {
    if (!enabled) return block()
    val started = TimeSource.Monotonic.markNow()
    try {
        return block()
    } finally {
        onElapsed(started.elapsedNow())
    }
}
