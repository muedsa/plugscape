package com.muedsa.plugscape.plugin.runtime.content

import com.muedsa.plugscape.core.PluginExecutionSettings
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.SourceHealth
import com.muedsa.plugscape.core.SourceSearchGateway
import com.muedsa.plugscape.core.SourceSearchResult
import com.muedsa.plugscape.core.SourceSearchStatus
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.runtime.withPluginTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.time.Duration

/**
 * 聚合搜索应用全局搜索设置，插件内搜索检查当前插件的搜索能力。两者都跳过禁用来源并限制并发。
 * 每个来源从取得并发许可时起计算超时，结果按完成顺序发出。取消收集时一并取消来源请求。
 */
class SearchCoordinator(
    private val manager: PluginManager,
    private val gateway: ContentGateway,
    private val concurrency: Int = 4,
    private val timeout: Duration = PluginExecutionSettings.Default.timeout,
) : SourceSearchGateway {

    override fun search(query: String, page: Int, sourceId: String?): Flow<SourceSearchResult> =
        search(query, page, sourceId, aggregate = true)

    override fun searchSource(sourceId: String, query: String, page: Int): Flow<SourceSearchResult> =
        search(query, page, sourceId, aggregate = false)

    private fun search(query: String, page: Int, sourceId: String?, aggregate: Boolean): Flow<SourceSearchResult> = channelFlow {
        val plugins = runCatchingCancellable { manager.installed() }.getOrElse { failure ->
            logFailure("Search", failure) { "读取可搜索的插件列表失败" }
            emptyList()
        }
            .filter { plugin ->
                val capabilities = plugin.manifest.capabilities
                val canSearch = if (aggregate) plugin.globalSearch && capabilities.globalSearch else capabilities.search
                (sourceId == null || plugin.manifest.id == sourceId) &&
                    plugin.enabled &&
                    plugin.health != SourceHealth.DISABLED &&
                    canSearch
            }

        val semaphore = Semaphore(concurrency)
        val jobs = plugins.map { plugin ->
            launch {
                val result = semaphore.withPermit {
                    runPlugin(plugin.manifest.id, plugin.manifest.name, query, page, plugin)
                }
                send(result)
            }
        }
        jobs.joinAll()
    }

    private suspend fun runPlugin(
        sourceId: String,
        sourceName: String,
        query: String,
        page: Int,
        plugin: com.muedsa.plugscape.core.InstalledPlugin,
    ): SourceSearchResult = try {
        withPluginTimeoutOrNull(timeout) {
            val search = gateway.search(plugin, query, page)
            SourceSearchResult(
                sourceId = sourceId,
                sourceName = sourceName,
                status = SourceSearchStatus.SUCCESS,
                items = search.items,
                hasMore = search.hasMore,
                layout = search.layout,
                title = search.title,
            )
        } ?: run {
            // 搜索的时限先于插件会话生效。只在本次等待真正超时时记录，不记录退出页面的取消。
            logFailure("Plugin/$sourceId") { "搜索超过 ${timeout.inWholeMilliseconds} 毫秒，页码 $page" }
            SourceSearchResult(
                sourceId = sourceId,
                sourceName = sourceName,
                status = SourceSearchStatus.TIMEOUT,
                error = "timeout",
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (auth: PluginError.AuthRequired) {
        SourceSearchResult(
            sourceId = sourceId,
            sourceName = sourceName,
            status = SourceSearchStatus.NEEDS_AUTH,
            error = auth.message,
            authPage = auth.page,
        )
    } catch (limited: PluginError.RateLimited) {
        SourceSearchResult(
            sourceId = sourceId,
            sourceName = sourceName,
            status = SourceSearchStatus.RATE_LIMITED,
            error = limited.message,
        )
    } catch (error: Throwable) {
        SourceSearchResult(
            sourceId = sourceId,
            sourceName = sourceName,
            status = SourceSearchStatus.ERROR,
            error = error.message,
        )
    }
}
