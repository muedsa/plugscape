@file:OptIn(com.muedsa.js.runtime.module.ExperimentalModuleApi::class)

package com.muedsa.plugscape.plugin.runtime

import co.touchlab.kermit.Logger
import com.muedsa.js.builtins.BuiltinHelpers
import com.muedsa.js.host.HostModule
import com.muedsa.js.runtime.Console
import com.muedsa.js.runtime.CoroutineScheduler
import com.muedsa.js.runtime.DefaultHostEnvironment
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.EngineLimits
import com.muedsa.js.runtime.Interpreter
import com.muedsa.js.runtime.Scheduler
import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.js.runtime.exception.JSException
import com.muedsa.js.runtime.module.ModuleSource
import com.muedsa.js.runtime.module.ModuleTimingCollector
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.JSPromise
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSUndefined
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyKey
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPermission
import com.muedsa.plugscape.plugin.runtime.storage.PluginCookiesStorage
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.CookiesStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

/**
 * 一次插件会话持有独立的 JS 引擎、宿主桥、HTTP 客户端和协程作用域。
 * [initialize] 加载业务所需的 SDK 和插件入口，首次业务调用等待插件的可选 init 完成。
 * [initializeForVerification] 仅供安装器检查导出，校验结束后关闭独立会话。
 */
class PluginSession(
    private val pluginId: String,
    private val entrySource: String,
    private val entryName: String = "main.js",
    private val callTimeout: Duration = PluginExecutionSettings.Default.timeout,
    private val httpClientFactory: () -> HttpClient = ::createPlatformHttpClient,
    private val data: PluginDataStores = PluginDataStores(),
    private val cookies: CookiesStorage = PluginCookiesStorage(pluginId, data.cookies),
    private val settingDefaults: Map<String, String> = emptyMap(),
    private val permissions: Set<PluginPermission> = emptySet(),
    private val maxExecutionSteps: Long? = PluginExecutionSettings.Default.maxSteps,
    private val useSuspendingWebSockets: Boolean = false,
    private val readAsset: suspend (String) -> ByteArray? = { null },
) {

    private var engine: Engine? = null
    private var source: JSObject? = null
    private var invoke: JSValue? = null
    private var sessionScope: CoroutineScope? = null
    private var httpClient: PluginHttpClient? = null
    private var sdkModule: PluginSdkModule? = null
    private var started = false
    private val executionLock = Mutex()

    internal var hasInitializer: Boolean = false
        private set

    suspend fun initialize() = loadEntry(forVerification = false)

    /** 安装时仅执行入口及其显式依赖，既不强制导入 SDK，也不调用插件的 init 或业务函数。 */
    internal suspend fun initializeForVerification() = loadEntry(forVerification = true)

    private suspend fun loadEntry(forVerification: Boolean) {
        check(engine == null) { "PluginSession is already initialized" }

        val timing = currentCoroutineContext()[PluginCallTiming]
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val scheduler = CoroutineScheduler(scope)
        val timedScheduler = object : Scheduler {
            override fun schedule(delayMillis: Long, block: suspend () -> Unit) = scheduler.schedule(delayMillis) {
                // 定时任务可能在两次宿主调用之间运行，等到开始执行时再计时。
                try {
                    withPluginTimeoutOrNull(callTimeout) { block() }
                } catch (_: ExecutionLimitException) {
                    // 活跃的引擎入口会读取共享的超限状态，避免调度线程重复抛出。
                }
            }
        }
        // JS console 和 SDK log.write 统一带上插件 ID，便于与宿主侧的失败记录对照。
        val console = object : Console {
            override fun log(message: String) = Logger.i(message, tag = "Plugscape/Plugin/$pluginId")
            override fun error(message: String) = Logger.e(message, tag = "Plugscape/Plugin/$pluginId")
        }
        val createdEngine = measurePluginStage(timing != null, { timing?.engineCreateTime = it }) {
            Engine(
                host = DefaultHostEnvironment(
                    console = console,
                    scheduler = timedScheduler,
                    // 插件创建的后台 Promise 可能独立于当前调用失败，同样记录它的 JS 位置。
                    unhandledRejectionHandler = { reason ->
                        reportExecutionFailure("后台 Promise（未处理的拒绝）", JSException(reason))
                    },
                ),
                limits = EngineLimits(maxSteps = maxExecutionSteps),
            )
        }
        val http = PluginHttpClient(
            httpClientFactory(),
            cookies = cookies,
            pluginId = pluginId,
            useSuspendingWebSockets = useSuspendingWebSockets,
        )
        val sdk = PluginSdkModule(
            engine = createdEngine,
            http = http,
            scope = scope,
            pluginId = pluginId,
            data = data,
            settingDefaults = settingDefaults,
            permissions = permissions,
            readAsset = readAsset,
        )

        try {
            measurePluginStage(timing != null, { timing?.hostModuleInstallTime = it }) {
                createdEngine.install(HostModule(createdEngine.eventLoop, createdEngine.host.console))
                createdEngine.registry.defineGlobal(
                    name = HOST_CALLBACK,
                    value = BuiltinHelpers.method(createdEngine.intrinsics, HOST_CALLBACK, 0) { interpreter, _, _ ->
                        currentCoroutineContext()[HostInvocation]?.run(interpreter)
                        JSUndefined
                    },
                    writable = false,
                    configurable = false,
                )
                createdEngine.install(sdk)
            }

            val (defaultExport, invokeFunction, hasInit) = executeBounded("插件入口", client = http) {
                // runModule 包含解析、链接和顶层执行。读取导出另走一次宿主回调，单独计时。
                val namespace = measurePluginStage(timing != null, { timing?.entryModuleRunTime = it }) {
                    val provider = PluginModuleProvider(entrySource, entryName)
                    val entry = if (forVerification) provider.entry else RUNTIME_ENTRY
                    if (timing == null) {
                        createdEngine.runModule(entry, provider)
                    } else {
                        val timings = ModuleTimingCollector()
                        try {
                            createdEngine.runModule(entry, provider, timings)
                        } finally {
                            // 加载失败或取消时也保存已采集的阶段，由调用方记录原始结果。
                            timing.entryModulePhases = timings.snapshot()
                        }
                    }
                }
                measurePluginStage(timing != null, { timing?.entryExportCheckTime = it }) {
                    createdEngine.runHostCallback {
                        val exported = getProperty(namespace, PropertyKey.Str("default"))
                        require(exported is JSObject) { "plugin entry must export a default object" }
                        val initializer = getProperty(exported, PropertyKey.Str("init"))
                        require(initializer === JSUndefined || isCallable(initializer)) { "plugin 'init' must be a function" }
                        val dispatcher = if (forVerification) null else {
                            getProperty(createdEngine.globalObject, PropertyKey.Str("__plugscape_invoke"))
                        }
                        Triple(exported, dispatcher, initializer !== JSUndefined)
                    }
                }
            }

            engine = createdEngine
            source = defaultExport
            invoke = invokeFunction
            sessionScope = scope
            httpClient = http
            sdkModule = sdk
            hasInitializer = hasInit
        } catch (error: Throwable) {
            reportExecutionFailure("加载入口 $entryName", error)
            scope.cancel()
            sdk.close()
            http.close()
            withContext(NonCancellable) { createdEngine.close() }
            throw error
        }
    }

    /** 在同一次受限执行中读取默认导出，汇总缺失或不可调用的方法名。 */
    internal suspend fun missingMethods(names: List<String>): List<String> {
        if (names.isEmpty()) return emptyList()
        return executeBounded("检查入口导出") {
            checkNotNull(engine).runHostCallback {
                val exported = checkNotNull(source)
                names.filterNot { name -> isCallable(getProperty(exported, PropertyKey.Str(name))) }
            }
        }
    }

    /** 会话只有在 init 成功后才能被保留给后续业务调用。 */
    internal suspend fun start() {
        if (hasInitializer && !started) {
            invokeMethod("init", "[]")
            started = true
        }
    }

    /**
     * 通过 SDK 调用导出对象上的方法。参数是 JSON 数组，结果由 SDK 序列化为 JSON 字符串。
     * 统一等待同步返回值或 Promise。调用达到自身时限时抛出 [PluginError.Timeout]，上游取消继续传播。
     */
    suspend fun call(method: String, argsJson: String = "[]"): String {
        require(method != "init") { "'init' is managed by the session" }
        start()
        val timing = currentCoroutineContext()[PluginCallTiming]
        return measurePluginStage(timing != null, { timing?.executionTime = it }) { invokeMethod(method, argsJson) }
    }

    private suspend fun invokeMethod(method: String, argsJson: String): String {
        val currentSource = source ?: error("PluginSession is not initialized")
        val currentInvoke = invoke ?: error("PluginSession is not initialized")
        val args = listOf(currentSource, JSString(method), JSString(argsJson))
        return (callJs(method) { callFunction(currentInvoke, JSUndefined, args) } as? JSString)?.value
            ?: run {
                logFailure("Plugin/$pluginId") { "$method 没有返回 SDK 序列化后的 JSON 字符串" }
                error("plugin method '$method' did not return a JSON string")
            }
    }

    /** 订阅期间保留引擎，取消订阅后在时限内等待插件清理，随后交由调用方释放会话。 */
    internal suspend fun runDanmakuStream(episodeJson: String, onBatch: suspend (String) -> Unit) {
        start()
        val current = checkNotNull(engine)
        val interpreter = current.interpreter
        // 先取得清理函数再交付首批弹幕。消费较慢时保留最近的批次，避免堵塞 JS 定时器。
        val batches = Channel<String>(Channel.BUFFERED, BufferOverflow.DROP_OLDEST)
        val emit = BuiltinHelpers.method(interpreter.intrinsics, "emit", 1) { _, _, args ->
            (args.firstOrNull() as? JSString)?.value?.let { batches.trySend(it) }
            JSUndefined
        }
        var cleanup: JSValue = JSUndefined
        try {
            cleanup = callJs("getDanmakuStream") {
                val subscription = getProperty(current.globalObject, PropertyKey.Str("__plugscape_open_danmaku_stream"))
                callFunction(subscription, JSUndefined, listOf(checkNotNull(source), JSString(episodeJson), emit))
            }
            for (batch in batches) onBatch(batch)
        } finally {
            batches.cancel()
            withContext(NonCancellable) {
                if (interpreter.isCallable(cleanup)) {
                    // 单次调用设为无限制时，清理仍采用默认时限，确保卸载可以继续关闭连接和引擎。
                    val cleanupTimeout = callTimeout.takeIf { it.isFinite() } ?: PluginExecutionSettings.Default.timeout
                    // 外层时限覆盖整个清理过程，包括等待执行锁和解析插件抛出的错误。
                    val result = withPluginTimeoutOrNull(cleanupTimeout) {
                        runCatchingCancellable {
                            callJs("getDanmakuStream cleanup") { callFunction(cleanup, JSUndefined, emptyList()) }
                        }
                    }
                    if (result == null) {
                        logFailure("Plugin/$pluginId") {
                            "实时弹幕清理超过 ${cleanupTimeout.inWholeMilliseconds} 毫秒，继续释放会话"
                        }
                    }
                }
            }
        }
    }

    private suspend fun callJs(method: String, action: suspend Interpreter.() -> JSValue): JSValue {
        val currentEngine = checkNotNull(engine)
        return runCatchingCancellable {
            try {
                executeBounded(method) {
                    currentEngine.runHostCallback {
                        val raw = action()
                        if (raw is JSPromise) {
                            currentEngine.eventLoop.drainMicrotasks()
                            raw.awaitResult()
                        } else {
                            raw
                        }
                    }
                }
            } catch (error: JSException) {
                throw executeBounded(method) { currentEngine.runHostCallback { mapError(error) } }
            }
        }.onFailure { reportExecutionFailure(method, it) }.getOrThrow()
    }

    private fun reportExecutionFailure(operation: String, failure: Throwable) {
        // 登录和内容不存在属于插件协议的业务结果。其他失败保留脚本位置，但不展开错误对象。
        if (failure is PluginError.AuthRequired || failure is PluginError.NotFound) return
        logFailure("Plugin/$pluginId", failure) {
            val scriptError = (failure as? JSException) ?: (failure.cause as? JSException)
            buildString {
                append("执行 ").append(operation).append(" 失败")
                if (failure is PluginError.Timeout) {
                    val timeLimit = if (callTimeout == Duration.INFINITE) {
                        "无限制"
                    } else {
                        "${callTimeout.inWholeMilliseconds} 毫秒"
                    }
                    append("，会话时限 ").append(timeLimit)
                    // 引擎有多种预算。记录结构化上限可以区分步数耗尽、其他引擎限制和超时。
                    (failure.cause as? ExecutionLimitException)?.let { limit ->
                        append("，引擎限制 ").append(limit.limitName).append('=').append(limit.limitValue)
                        append("，触发值 ").append(limit.actualValue)
                    }
                }
                scriptError?.stack?.asReversed()?.take(8)?.forEach { frame ->
                    append("\n    JS ").append(frame.functionName).append(" (").append(frame.sourceInfo.name)
                    frame.range?.start?.let { start ->
                        append(':').append(start.line.toLong() + frame.sourceInfo.lineOffset)
                        append(':').append(start.column)
                    }
                    append(')')
                }
            }
        }
    }

    private suspend fun <T : Any> executeBounded(
        method: String,
        client: PluginHttpClient? = httpClient,
        block: suspend () -> T,
    ): T = withContext(Dispatchers.Default) {
        try {
            withPluginTimeoutOrNull(callTimeout) {
                executionLock.withLock {
                    // JS 异步回调通过事件循环运行，可能脱离调用协程。会话在有效执行区间内暴露计时归属。
                    client?.activeCallTiming = currentCoroutineContext()[PluginCallTiming]
                    try {
                        block()
                    } finally {
                        client?.activeCallTiming = null
                    }
                }
            } ?: throw PluginError.Timeout(method)
        } catch (error: ExecutionLimitException) {
            throw PluginError.Timeout(method, error)
        }
    }

    /**
     * Vibe 在模块执行期间持有步数预算并允许事件循环推进，因此异步结果也在预算内等待。
     * 待执行的函数只随宿主协程传入，并在调用前取出，脚本和其他定时任务无法重用该函数。
     */
    private suspend fun <T : Any> Engine.runHostCallback(action: suspend Interpreter.() -> T): T {
        var result: T? = null
        withContext(HostInvocation { interpreter -> result = interpreter.action() }) {
            runModule(HOST_CALLBACK_MODULE)
        }
        return checkNotNull(result) { "host callback did not complete" }
    }

    private class HostInvocation(
        private var callback: (suspend (Interpreter) -> Unit)?,
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<HostInvocation>

        suspend fun run(interpreter: Interpreter) {
            val action = callback ?: return
            callback = null
            action(interpreter)
        }
    }

    private suspend fun mapError(error: JSException): Throwable {
        val objectValue = error.value as? JSObject
            ?: return PluginError.PluginBug(error.stack.joinToString("\n"), error)
        val interpreter = engine?.interpreter
        suspend fun stringProperty(key: String): String? =
            (interpreter?.getProperty(objectValue, PropertyKey.Str(key)) as? JSString)?.value

        suspend fun numberProperty(key: String): Long? =
            (interpreter?.getProperty(objectValue, PropertyKey.Str(key)) as? JSNumber)?.value?.toLong()

        return when (stringProperty("code")) {
            "AUTH_REQUIRED" -> {
                val page = stringProperty("pageId")?.trim()?.takeIf(String::isNotEmpty)?.let { pageId ->
                    val args = runCatchingCancellable { authenticationArgs(objectValue) }
                        .onFailure { failure ->
                            logFailure("Plugin/$pluginId", failure) { "解析插件的验证页面参数失败" }
                        }.getOrDefault(emptyMap())
                    // 插件只能指定自己的页面和参数，来源身份取自当前会话。
                    PluginPageRef(pluginId, pageId, args)
                }
                PluginError.AuthRequired(page, stringProperty("message"))
            }
            "RATE_LIMITED" -> PluginError.RateLimited(numberProperty("retryAfterMs"))
            "NOT_FOUND" -> PluginError.NotFound()
            "PARSE" -> PluginError.Parse(error)
            "NETWORK" -> PluginError.Network(error)
            "PERMISSION_DENIED" -> PluginError.PermissionDenied(
                stringProperty("permission") ?: "unknown",
            )

            "TIMEOUT" -> PluginError.Timeout("plugin")
            else -> PluginError.PluginBug(error.stack.joinToString("\n"), error)
        }
    }

    /** 将认证错误携带的字符串参数读入页面引用，交给后续的 getPage 调用。 */
    private suspend fun authenticationArgs(error: JSObject): Map<String, String> {
        val current = engine ?: return emptyMap()
        val interpreter = current.interpreter
        val args = interpreter.getProperty(error, PropertyKey.Str("args")) as? JSObject ?: return emptyMap()
        val json = interpreter.getProperty(current.globalObject, PropertyKey.Str("JSON")) as? JSObject ?: return emptyMap()
        val stringify = interpreter.getProperty(json, PropertyKey.Str("stringify"))
        val encoded = interpreter.callFunction(stringify, json, listOf(args)) as? JSString ?: return emptyMap()
        return Json.decodeFromString(encoded.value)
    }

    /** 先停止宿主异步任务、连接和 HTTP，再在取消状态下也能清理 JS 引擎。 */
    suspend fun close() {
        sessionScope?.cancel()
        sessionScope = null
        sdkModule?.close()
        sdkModule = null
        httpClient?.close()
        httpClient = null
        engine?.let { withContext(NonCancellable) { it.close() } }
        engine = null
        source = null
        invoke = null
        started = false
        hasInitializer = false
    }

    private companion object {
        // 仅使用类型的插件打包后可能完全没有 import。由宿主先加载 SDK，确保普通调用和
        // 实时弹幕的分发函数已注册。两个模块在同一张模块图中，插件显式导入 SDK 也只求值一次。
        val RUNTIME_ENTRY = ModuleSource(
            id = "plugscape:bootstrap",
            source = """
                import "$SDK_SPECIFIER";
                export { default } from "$PLUGIN_ENTRY_ID";
            """.trimIndent(),
            sourceName = "<plugin bootstrap>",
        )

        const val HOST_CALLBACK = "__plugscape_host_callback"
        val HOST_CALLBACK_MODULE = ModuleSource(
            id = "plugscape:host-callback",
            source = "await $HOST_CALLBACK();",
            sourceName = "<plugin callback>",
        )
    }
}

/** 关闭时间限制时保留结构化的协程作用域，跳过计时器并继续支持上游取消。 */
internal suspend fun <T : Any> withPluginTimeoutOrNull(
    timeout: Duration,
    block: suspend CoroutineScope.() -> T,
): T? = if (timeout == Duration.INFINITE) coroutineScope(block) else withTimeoutOrNull(timeout, block)
