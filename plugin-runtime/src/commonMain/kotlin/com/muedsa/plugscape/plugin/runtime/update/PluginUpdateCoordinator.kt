package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.ReleaseOrigin
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.nowMillis
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 按插件计数。可更新数只包含本轮确认的版本，检查失败后仍可用的历史候选单独统计。 */
data class PluginUpdateCheckSummary(
    val succeeded: Int,
    val failed: Int,
    val available: Int,
    val cached: Int,
) {
    /** 自动检查成功时保持安静，同时让宿主清除上一次失败的提示。 */
    val automaticFailureMessage: String?
        get() = if (failed > 0) "自动检查时，${message()}" else null

    /** 手机、TV 和桌面共用提示，避免把缓存中的可更新标记误报成本次检查结果。 */
    fun message(): String = buildString {
        when {
            succeeded == 0 && failed == 0 -> append("暂无支持在线检查更新的插件")
            succeeded == 0 -> append("$failed 个插件检查失败，请稍后重试")
            failed > 0 -> append("$succeeded 个插件检查成功，$failed 个失败，本次发现 $available 个更新")
            available == 0 -> append("已检查 $succeeded 个插件，未发现更新")
            else -> append("已检查 $succeeded 个插件，$available 个可更新")
        }
        if (cached > 0) append("。仍显示此前查到的 $cached 个更新")
    }
}

/** 按安装来源检查发布附件或 npm。手动检查和 [UpdateScheduler] 的定时检查共用同一把锁。 */
class PluginUpdateCoordinator(
    private val manager: PluginManager,
    private val store: PluginUpdateStore,
    private val clock: () -> Long = { nowMillis() },
    private val releaseChecker: ReleaseUpdateChecker? = null,
    private val npmChecker: NpmUpdateChecker? = null,
) {

    private val checkLock = Mutex()
    private val stateLock = Mutex()

    suspend fun check(allowBeta: Boolean = false): PluginUpdateCheckSummary = checkLock.withLock {
        val now = clock()
        var succeeded = 0
        var failed = 0
        var available = 0
        var cached = 0
        for (plugin in manager.installed()) {
            // 本地 ZIP、未绑定来源或版本无法比较的插件没有发起远程检查，不计入成功或失败。
            if (SemVer.parse(plugin.version) == null) continue
            val release = plugin.releaseOrigin
            val state = if (release != null) {
                checkRelease(releaseChecker ?: continue, plugin, release, now)
            } else {
                val origin = plugin.npmOrigin ?: legacyNpmOrigin(plugin.sourceUrl) ?: continue
                checkNpm(npmChecker ?: continue, plugin, origin, now, allowBeta)
            }
            stateLock.withLock commit@{
                // 网络检查可能跨越一次删除或更新，丢弃旧安装实例的结果和计数。
                if (manager.installed(plugin.pluginId) != plugin) return@commit
                if (state == null) {
                    // 请求失败不改写检查时间和候选。过期、换源或已禁用的测试版不算可用缓存。
                    failed++
                    if (availableUpdate(plugin, allowBeta) != null) cached++
                } else {
                    store.putPlugin(state)
                    succeeded++
                    if (eligibleUpdate(plugin, state, allowBeta) != null) available++
                }
            }
        }
        PluginUpdateCheckSummary(succeeded, failed, available, cached)
    }

    /** 删除时与候选写入互斥，无需等待其他插件的远程检查。 */
    internal suspend fun whileUpdateWritesStopped(remove: suspend () -> Unit) = stateLock.withLock { remove() }

    private suspend fun checkRelease(
        checker: ReleaseUpdateChecker,
        plugin: InstalledPlugin,
        origin: ReleaseOrigin,
        now: Long,
    ): PluginUpdateState? {
        val repository = origin.asset.release.repository
        val update = runCatchingCancellable {
            checker.check(origin, plugin.version)
        }.getOrElse { failure ->
            logFailure("PluginUpdate/${plugin.manifest.id}", failure) {
                "检查发布附件更新失败，仓库 ${httpOriginForLog(repository.webUrl)}，本地版本 ${plugin.version}"
            }
            return null
        }
        // 成功查到无新版时清除此前的候选。网络失败时仍可使用上次成功检查所得的候选。
        return PluginUpdateState(
            pluginId = plugin.manifest.id,
            latestVersion = update?.version,
            sourceKind = "RELEASE",
            sourceUrl = repository.webUrl,
            sourceRef = update?.release?.tag,
            lastCheckedAt = now,
            releaseUpdate = update,
        )
    }

    private suspend fun checkNpm(
        checker: NpmUpdateChecker,
        plugin: InstalledPlugin,
        origin: NpmOrigin,
        now: Long,
        allowBeta: Boolean,
    ): PluginUpdateState? {
        val update = runCatchingCancellable {
            checker.check(
                packageName = origin.packageName,
                registryUrl = origin.registryUrl,
                installedVersion = plugin.version,
                allowBeta = allowBeta,
            )
        }.getOrElse { failure ->
            logFailure("PluginUpdate/${plugin.manifest.id}", failure) {
                "检查 npm 更新失败，registry ${httpOriginForLog(origin.registryUrl)}，本地版本 ${plugin.version}"
            }
            return null
        }
        // 成功检查但无合规新版时，覆盖旧候选；请求失败则保留上次成功结果。
        return PluginUpdateState(
            pluginId = plugin.manifest.id,
            latestVersion = update?.version,
            latestUrl = update?.tarballUrl,
            latestIntegrity = update?.integrity,
            sourceKind = "NPM",
            sourceUrl = plugin.sourceUrl,
            sourceRef = update?.version,
            lastCheckedAt = now,
            npmOrigin = origin,
        )
    }

    fun availableUpdates(
        installed: List<InstalledPlugin>,
        allowBeta: Boolean = false,
    ): Map<String, PluginUpdateState> = installed.mapNotNull { plugin ->
        availableUpdate(plugin, allowBeta)?.let { plugin.manifest.id to it }
    }.toMap()

    fun availableUpdate(plugin: InstalledPlugin, allowBeta: Boolean = false): PluginUpdateState? =
        store.plugin(plugin.pluginId)?.let { eligibleUpdate(plugin, it, allowBeta) }

    /** 检查摘要、展示和安装共用筛选规则。离线缓存也必须符合当前安装来源和预发行设置。 */
    private fun eligibleUpdate(
        plugin: InstalledPlugin,
        candidate: PluginUpdateState,
        allowBeta: Boolean,
    ): PluginUpdateState? {
        if (candidate.sourceUrl != plugin.sourceUrl) return null
        val version = candidate.latestVersion ?: return null
        val sameSource = when (candidate.sourceKind) {
            "RELEASE" -> plugin.releaseOrigin != null && candidate.releaseUpdate?.origin == plugin.releaseOrigin
            "NPM" -> {
                if (plugin.releaseOrigin != null) return null
                // 两个 registry 可以返回同一个归档地址，候选还必须匹配当前安装时绑定的来源。
                val installedOrigin = plugin.npmOrigin ?: legacyNpmOrigin(plugin.sourceUrl) ?: return null
                val candidateOrigin = candidate.npmOrigin ?: legacyNpmOrigin(candidate.sourceUrl)
                val parsed = SemVer.parse(version) ?: return null
                candidateOrigin == installedOrigin && (allowBeta || parsed.preRelease.isEmpty())
            }
            else -> false
        }
        return candidate.takeIf { sameSource && isNewer(version, plugin.version) }
    }

    private fun isNewer(candidate: String?, current: String): Boolean {
        if (candidate == null) return false
        val next = SemVer.parse(candidate) ?: return true
        val previous = SemVer.parse(current) ?: return true
        return next > previous
    }
}
