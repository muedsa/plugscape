package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.ReleaseOrigin
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.nowMillis
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

    suspend fun check(allowBeta: Boolean = false) = checkLock.withLock {
        val now = clock()
        for (plugin in manager.installed()) {
            val origin = plugin.releaseOrigin
            val state = if (origin == null) checkNpm(plugin, now, allowBeta) else checkRelease(plugin, origin, now)
            if (state != null) {
                stateLock.withLock {
                    // 网络检查可能跨越一次删除或更新，只提交仍对应当前安装实例的结果。
                    if (manager.installed(plugin.manifest.id) == plugin) store.putPlugin(state)
                }
            }
        }
    }

    /** 删除时与候选写入互斥，无需等待其他插件的远程检查。 */
    internal suspend fun whileUpdateWritesStopped(remove: suspend () -> Unit) = stateLock.withLock { remove() }

    private suspend fun checkRelease(plugin: InstalledPlugin, origin: ReleaseOrigin, now: Long): PluginUpdateState? {
        val checker = releaseChecker ?: return null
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

    private suspend fun checkNpm(plugin: InstalledPlugin, now: Long, allowBeta: Boolean): PluginUpdateState? {
        val checker = npmChecker ?: return null
        val origin = plugin.npmOrigin ?: legacyNpmOrigin(plugin.sourceUrl) ?: return null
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

    /** 展示和安装共用筛选规则；离线缓存也必须符合当前安装来源和预发行设置。 */
    fun availableUpdate(plugin: InstalledPlugin, allowBeta: Boolean = false): PluginUpdateState? {
        val candidate = store.plugin(plugin.manifest.id) ?: return null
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
