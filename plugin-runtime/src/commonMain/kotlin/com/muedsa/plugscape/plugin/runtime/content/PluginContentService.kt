package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.DandanplayGateway
import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.CatalogConfig
import com.muedsa.plugscape.plugin.api.CatalogPage
import com.muedsa.plugscape.plugin.api.ChannelContent
import com.muedsa.plugscape.plugin.api.DanmakuComment
import com.muedsa.plugscape.plugin.api.Episode
import com.muedsa.plugscape.plugin.api.HomeResult
import com.muedsa.plugscape.plugin.api.LiveDanmakuComment
import com.muedsa.plugscape.plugin.api.MediaDetail
import com.muedsa.plugscape.plugin.api.PageEvent
import com.muedsa.plugscape.plugin.api.PageField
import com.muedsa.plugscape.plugin.api.PageResult
import com.muedsa.plugscape.plugin.api.PageSpec
import com.muedsa.plugscape.plugin.api.PlaybackDescriptor
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageGateway
import com.muedsa.plugscape.plugin.api.PluginPageRef
import com.muedsa.plugscape.plugin.api.SearchResult
import com.muedsa.plugscape.plugin.api.SourceGateway
import com.muedsa.plugscape.plugin.runtime.PluginCallTiming
import com.muedsa.plugscape.plugin.runtime.PluginSession
import com.muedsa.plugscape.plugin.runtime.createPlatformHttpClient
import com.muedsa.plugscape.plugin.runtime.measurePluginStage
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/** 宿主使用的内容访问接口。每次调用都携带已安装插件，供运行时确定数据来源。 */
interface ContentGateway {
    suspend fun home(plugin: InstalledPlugin): HomeResult

    suspend fun catalogConfig(plugin: InstalledPlugin): CatalogConfig

    /** selection 按筛选组传入选项值。首次查询省略游标，后续传上一页的 next。 */
    suspend fun catalog(
        plugin: InstalledPlugin,
        selection: Map<String, List<String>>,
        cursor: String? = null,
    ): CatalogPage

    suspend fun search(plugin: InstalledPlugin, query: String, page: Int = 1): SearchResult

    suspend fun detail(plugin: InstalledPlugin, mediaId: String): MediaDetail

    suspend fun resolvePlay(
        plugin: InstalledPlugin,
        episode: Episode,
        lineId: String? = null,
    ): PlaybackDescriptor

    suspend fun danmaku(plugin: InstalledPlugin, episode: Episode): List<DanmakuComment>
}

/**
 * 将 Kotlin 内容请求转换为插件方法的 JSON 参数，并将返回值解析为领域模型。
 * 内容与页面复用同一条调用链。实现 init 的插件复用已就绪的会话，其余插件每次调用使用独立会话。
 */
class PluginContentService(
    private val manager: PluginManager,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    },
    private val executionSettings: PluginExecutionSettings = PluginExecutionSettings.Default,
    private val data: PluginDataStores = PluginDataStores(),
    private val httpClientFactory: () -> HttpClient = ::createPlatformHttpClient,
    private val dandanplayGateway: DandanplayGateway? = null,
) : ContentGateway, SourceGateway, PluginPageGateway {

    private val slotsLock = Mutex()
    private val slots = mutableMapOf<String, SessionSlot>()
    private val removing = mutableSetOf<String>()
    private var closed = false

    override suspend fun home(sourceId: String): HomeResult = home(installed(sourceId))

    override suspend fun getChannel(sourceId: String, channelId: String): ChannelContent = call(
        plugin = installed(sourceId),
        method = "getChannel",
        args = json.encodeToString(listOf(channelId)),
        validate = { active ->
            if (active.manifest.channels.none { it.id == channelId }) throw PluginError.NotFound()
        },
    )

    override suspend fun catalogConfig(sourceId: String): CatalogConfig = catalogConfig(installed(sourceId))

    override suspend fun catalog(sourceId: String, selection: Map<String, List<String>>, cursor: String?): CatalogPage =
        catalog(installed(sourceId), selection, cursor)

    override suspend fun search(sourceId: String, query: String, page: Int): SearchResult =
        search(installed(sourceId), query, page)

    override suspend fun getDetail(sourceId: String, mediaId: String): MediaDetail =
        detail(installed(sourceId), mediaId)

    override suspend fun resolvePlay(
        sourceId: String,
        episode: Episode,
        lineId: String?,
        routeId: String?,
    ): PlaybackDescriptor = resolvePlay(installed(sourceId), episode, lineId, routeId)

    override suspend fun getDanmaku(sourceId: String, episode: Episode): List<DanmakuComment> =
        danmaku(installed(sourceId), episode)

    override suspend fun getPage(page: PluginPageRef): PageSpec {
        val plugin = installed(page.pluginId)
        val saved = data.settings.read(page.pluginId)
        val settings = settingDefaults(plugin).mapValues { (key, default) -> saved[key] ?: default }
        if (usesManifestSettings(plugin, page.pageId)) {
            return PageSpec(
                id = page.pageId,
                type = "form",
                title = "插件设置",
                fields = plugin.manifest.settings.map { field ->
                    PageField(
                        key = field.key,
                        label = field.label,
                        type = field.type,
                        required = field.required,
                        placeholder = field.placeholder,
                        default = settings[field.key],
                        options = field.options,
                    )
                },
                savesSettingsOnChange = true,
            )
        }
        return call(
            plugin = plugin,
            method = "getPage",
            args = buildJsonArray {
                add(JsonPrimitive(page.pageId))
                add(json.encodeToJsonElement(page.args))
                add(buildJsonObject { put("settings", json.encodeToJsonElement(settings)) })
            }.toString(),
        )
    }

    override suspend fun onPageEvent(page: PluginPageRef, event: PageEvent): PageResult {
        val plugin = installed(page.pluginId)
        require(!usesManifestSettings(plugin, page.pageId)) { "此页面由宿主管理设置" }
        return call(
            plugin = plugin,
            method = "onPageEvent",
            args = buildJsonArray {
                add(JsonPrimitive(page.pageId))
                add(json.encodeToJsonElement(event))
            }.toString(),
        )
    }

    override suspend fun updateSetting(page: PluginPageRef, key: String, value: String) = withActiveSlot(page.pluginId) { slot ->
        slot.mutex.withLock {
            check(!slot.closed) { "插件运行时已关闭" }
            // 等待期间插件可能升级。按当前清单校验，存储只合并这一项。
            val plugin = installed(page.pluginId)
            require(usesManifestSettings(plugin, page.pageId)) { "此页面不支持自动保存设置" }
            require(plugin.manifest.settings.any { it.key == key }) { "当前清单中没有此设置项" }
            var changed = false
            try {
                data.settings.update(page.pluginId) { saved ->
                    changed = saved[key] != value
                    if (changed) saved + (key to value) else saved
                }
            } finally {
                // 持有会话锁直到回收完成，下次调用的 init 才能读取已写入的设置。
                if (changed) slot.release()
            }
        }
    }

    private fun usesManifestSettings(plugin: InstalledPlugin, pageId: String): Boolean =
        pageId == "settings" && plugin.manifest.settings.isNotEmpty() && plugin.manifest.pages.none { it.id == pageId }

    private fun settingDefaults(plugin: InstalledPlugin): Map<String, String> =
        plugin.manifest.settings.associate { field ->
            val default = field.default ?: when (field.type) {
                "switch", "checkbox" -> "false"
                "multiselect" -> "[]"
                else -> ""
            }
            field.key to default
        }

    private suspend fun installed(pluginId: String): InstalledPlugin = withContext(Dispatchers.IO) {
        manager.installed(pluginId) ?: error("插件未安装：$pluginId")
    }

    override suspend fun home(plugin: InstalledPlugin): HomeResult =
        call(
            plugin = plugin,
            method = "home",
            args = "[]",
        )

    override suspend fun catalogConfig(plugin: InstalledPlugin): CatalogConfig =
        call(
            plugin = plugin,
            method = "catalogConfig",
            args = "[]",
        )

    override suspend fun catalog(
        plugin: InstalledPlugin,
        selection: Map<String, List<String>>,
        cursor: String?,
    ): CatalogPage = call(
        plugin = plugin,
        method = "catalog",
        args = buildJsonArray {
            add(
                buildJsonObject {
                    selection.forEach { (key, values) ->
                        put(
                            key,
                            buildJsonArray {
                                values.forEach { add(JsonPrimitive(it)) }
                            },
                        )
                    }
                },
            )
            cursor?.let { add(JsonPrimitive(it)) }
        }.toString(),
    )

    override suspend fun search(plugin: InstalledPlugin, query: String, page: Int): SearchResult =
        call(
            plugin = plugin,
            method = "search",
            args = buildJsonArray {
                add(JsonPrimitive(query))
                add(buildJsonObject { put("page", page) })
            }.toString(),
        )

    override suspend fun detail(plugin: InstalledPlugin, mediaId: String): MediaDetail =
        call(
            plugin = plugin,
            method = "getDetail",
            args = buildJsonArray { add(JsonPrimitive(mediaId)) }.toString(),
        )

    override suspend fun resolvePlay(
        plugin: InstalledPlugin,
        episode: Episode,
        lineId: String?,
    ): PlaybackDescriptor = resolvePlay(plugin, episode, lineId, routeId = null)

    private suspend fun resolvePlay(
        plugin: InstalledPlugin,
        episode: Episode,
        lineId: String?,
        routeId: String?,
    ): PlaybackDescriptor = try {
        call(
            plugin = plugin,
            method = "resolvePlay",
            args = buildJsonArray {
                add(json.encodeToJsonElement(episode))
                add(
                    buildJsonObject {
                        if (lineId != null) put("lineId", lineId)
                        if (routeId != null) put("routeId", routeId)
                    },
                )
            }.toString(),
        )
    } catch (_: SerializationException) {
        // 详情页会展示异常消息。解码错误可能包含带密钥的原始 JSON，不将原文或异常链带出取流边界。
        throw IllegalArgumentException("插件返回的播放地址或密钥配置格式错误")
    }

    override suspend fun danmaku(plugin: InstalledPlugin, episode: Episode): List<DanmakuComment> =
        withContext(Dispatchers.IO) {
            val descriptor = episode.danmaku ?: return@withContext emptyList()
            if (descriptor.usesDandanplay) {
                val gateway = dandanplayGateway ?: return@withContext emptyList()
                return@withContext gateway.commentsFor(descriptor)
            }
            if (!descriptor.requestsStatic) return@withContext emptyList()
            call(
                plugin = plugin,
                method = "getDanmaku",
                args = json.encodeToString(listOf(episode)),
            )
        }

    override fun getDanmakuStream(sourceId: String, episode: Episode): Flow<List<LiveDanmakuComment>> = flow {
        if (episode.danmaku?.requestsStream != true) return@flow
        withActiveSlot(sourceId) { slot ->
            val job = currentCoroutineContext().job
            try {
                // 静态弹幕可能在复用会话中等待网络。登记独立引擎时只锁订阅表，让首批消息能在预缓冲期间到达。
                val plugin = slot.streamsMutex.withLock {
                    val active = installed(sourceId)
                    check(active.enabled) { "插件已禁用：$sourceId" }
                    slot.cancelInactiveStreams(active)
                    slot.streams[job] = active
                    active
                }
                // 实时订阅有独立引擎，长期收集期间可以继续调用插件的普通内容方法。
                val session = openSession(plugin, useSuspendingWebSockets = true)
                try {
                    var invalidBatchReported = false
                    session.runDanmakuStream(json.encodeToString(episode)) { raw ->
                        val batch = runCatchingCancellable { json.decodeFromString<List<LiveDanmakuComment>>(raw) }
                            .onFailure { failure ->
                                // 同一次订阅中的错误批次可能持续到达，首条日志已能定位结构问题。
                                if (!invalidBatchReported) {
                                    logFailure("Plugin/$sourceId", failure) { "getDanmakuStream 返回的弹幕批次无法解析" }
                                    invalidBatchReported = true
                                }
                            }.getOrNull()
                        if (!batch.isNullOrEmpty()) emit(batch)
                    }
                } finally {
                    session.close()
                }
            } finally {
                withContext(NonCancellable) { slot.streamsMutex.withLock { slot.streams.remove(job) } }
            }
        }
    }.flowOn(Dispatchers.IO).buffer(Channel.RENDEZVOUS)

    private suspend inline fun <reified T> call(
        plugin: InstalledPlugin,
        method: String,
        args: String,
        noinline validate: ((InstalledPlugin) -> Unit)? = null,
    ): T {
        val timing = PluginCallTiming(plugin.manifest.id, method)
        return withContext(timing) {
            var failure: Throwable? = null
            try {
                val raw = callRaw(plugin, method, args, validate, timing)
                measurePluginStage(onElapsed = { timing.decodeTime = it }) {
                    // JS 方法成功返回后还需要校验结果类型。这里只记录期望类型，避免输出插件数据。
                    runCatchingCancellable { json.decodeFromString<T>(raw) }
                        .onFailure { error ->
                            logFailure("Plugin/${plugin.manifest.id}", error) {
                                "$method 返回结果无法解析为 ${T::class.simpleName}"
                            }
                        }.getOrThrow()
                }
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                timing.logIfSlow(failure)
            }
        }
    }

    private suspend fun callRaw(
        plugin: InstalledPlugin,
        method: String,
        args: String,
        validate: ((InstalledPlugin) -> Unit)?,
        timing: PluginCallTiming,
    ): String = withContext(Dispatchers.IO) {
        val pluginId = plugin.manifest.id
        withActiveSlot(pluginId) { slot ->
            val transient = slot.mutex.withLock {
                timing.acquiredSessionLock()
                check(!slot.closed) { "插件运行时已关闭" }
                // 排队期间可能完成升级或禁用，使用当前激活实例的清单与入口。
                val active = manager.installed(pluginId)
                slot.releaseIfInactive(active)
                checkNotNull(active) { "插件未安装：$pluginId" }
                check(active.enabled) { "插件已禁用：$pluginId" }
                validate?.invoke(active)

                val reusable = slot.reusable?.session
                timing.sessionReused = reusable != null
                val session = reusable ?: openSession(active)
                if (!session.hasInitializer) return@withLock session

                slot.reusable = ReusableSession(active, session)
                try {
                    return@withActiveSlot session.call(method, args)
                } catch (error: Throwable) {
                    // 超时或取消后仍可能有挂起的 JS 任务，重建会话时才能安全开始新调用。
                    if (error is CancellationException || error is PluginError.Timeout) slot.releaseReusable()
                    throw error
                }
            }
            try {
                transient.call(method, args)
            } finally {
                transient.close()
            }
        }
    }

    private suspend fun <T> withActiveSlot(pluginId: String, block: suspend (SessionSlot) -> T): T = coroutineScope {
        // 只取消当前插件调用的子协程，避免连带取消聚合搜索等调用方的其他任务。
        val job = currentCoroutineContext().job
        val slot = slotsLock.withLock {
            check(!closed) { "插件运行时已关闭" }
            check(pluginId !in removing) { "正在删除插件：$pluginId" }
            slots.getOrPut(pluginId, ::SessionSlot).also { it.calls += job }
        }
        try {
            block(slot)
        } finally {
            withContext(NonCancellable) { slotsLock.withLock { slot.calls.remove(job) } }
        }
    }

    /** 暂停目标插件的新调用，等已排队和运行中的调用结束清理后，再删除它的持久数据。 */
    internal suspend fun whilePluginStopped(pluginId: String, remove: suspend () -> Unit) {
        val stopped = slotsLock.withLock {
            check(!closed) { "插件运行时已关闭" }
            check(removing.add(pluginId)) { "正在删除插件：$pluginId" }
            slots.remove(pluginId)?.let { it to it.calls.toList() }
        }
        withContext(NonCancellable + Dispatchers.IO) {
            try {
                stopped?.let { (slot, calls) -> stopSlot(slot, calls) }
                remove()
            } finally {
                slotsLock.withLock { removing.remove(pluginId) }
            }
        }
    }

    private suspend fun openSession(
        plugin: InstalledPlugin,
        useSuspendingWebSockets: Boolean = false,
    ): PluginSession {
        val timing = currentCoroutineContext()[PluginCallTiming]
        val entry = measurePluginStage(timing != null, { timing?.entryReadTime = it }) {
            manager.entrySource(plugin)
        }
        val session = PluginSession(
            pluginId = plugin.manifest.id,
            entrySource = entry,
            entryName = plugin.manifest.entry,
            callTimeout = executionSettings.timeout,
            httpClientFactory = httpClientFactory,
            data = data,
            settingDefaults = settingDefaults(plugin),
            permissions = plugin.manifest.permissions,
            maxExecutionSteps = executionSettings.maxSteps,
            useSuspendingWebSockets = useSuspendingWebSockets,
            readAsset = { relativePath -> manager.readAsset(plugin, relativePath) },
        )
        try {
            measurePluginStage(timing != null, { timing?.entryLoadTime = it }) { session.initialize() }
            measurePluginStage(timing != null && session.hasInitializer, { timing?.initTime = it }) { session.start() }
            return session
        } catch (error: Throwable) {
            session.close()
            throw error
        }
    }

    /** 禁用插件时释放其会话，插件数据仓库继续保管 Cookie 和凭据。 */
    suspend fun releaseSession(pluginId: String) = withContext(NonCancellable + Dispatchers.IO) {
        val slot = slotsLock.withLock { slots[pluginId] } ?: return@withContext
        slot.mutex.withLock { slot.release() }
    }

    /** 安装状态刷新后回收旧版本或已经移除的会话。读取当前记录，避免异步刷新拿到过时快照。 */
    suspend fun releaseInactiveSessions() = withContext(Dispatchers.IO) {
        val snapshot = slotsLock.withLock { slots.toList() }
        for ((pluginId, slot) in snapshot) {
            slot.mutex.withLock {
                slot.releaseIfInactive(manager.installed(pluginId))
            }
        }
    }

    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        val snapshot = slotsLock.withLock {
            closed = true
            slots.values.map { it to it.calls.toList() }.also { slots.clear() }
        }
        for ((slot, calls) in snapshot) stopSlot(slot, calls)
    }

    private suspend fun stopSlot(slot: SessionSlot, calls: List<Job>) {
        calls.forEach { it.cancel() }
        // 调用退出时也要获取会话锁，等待期间保持锁空闲。
        calls.joinAll()
        slot.mutex.withLock {
            slot.closed = true
            slot.release()
        }
    }

    private data class ReusableSession(val plugin: InstalledPlugin, val session: PluginSession)

    private class SessionSlot {
        val mutex = Mutex()
        val calls = mutableSetOf<Job>() // 由 slotsLock 保护，包含独立会话和复用会话的请求。
        // 普通调用可以在持有 mutex 时回收订阅。订阅路径不反向等待 mutex，卸载仍由 calls 统一取消并等待。
        val streamsMutex = Mutex()
        val streams = mutableMapOf<Job, InstalledPlugin>()
        var reusable: ReusableSession? = null
        var closed = false

        suspend fun releaseIfInactive(active: InstalledPlugin?) {
            streamsMutex.withLock { cancelInactiveStreams(active) }
            if (reusable?.plugin?.matches(active) == false) releaseReusable()
        }

        private fun InstalledPlugin.matches(active: InstalledPlugin?): Boolean =
            active?.enabled == true && active.installPath == installPath && active.version == version

        /** 调用方持有 streamsMutex，传入 null 时取消该插件的所有订阅。 */
        fun cancelInactiveStreams(active: InstalledPlugin?) {
            val jobs = streams.iterator()
            while (jobs.hasNext()) {
                val stream = jobs.next()
                if (!stream.value.matches(active)) {
                    stream.key.cancel()
                    jobs.remove()
                }
            }
        }

        suspend fun release() {
            // 设置写入被取消时也要完成旧会话回收，避免新请求复用读过旧配置的引擎。
            withContext(NonCancellable) {
                streamsMutex.withLock { cancelInactiveStreams(null) }
                releaseReusable()
            }
        }

        suspend fun releaseReusable() {
            val session = reusable?.session
            reusable = null
            session?.close()
        }
    }
}
