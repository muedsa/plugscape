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
        val sourceUrl = plugin.sourceUrl ?: return null
        val ref = npmPackageRef(sourceUrl) ?: return null
        val update = runCatchingCancellable {
            checker.check(
                packageName = ref.packageName,
                registryUrl = ref.registry,
                installedVersion = plugin.version,
                allowBeta = allowBeta,
            )
        }.onFailure { failure ->
            logFailure("PluginUpdate/${plugin.manifest.id}", failure) { "检查 npm 更新失败" }
        }.getOrNull() ?: return null
        return PluginUpdateState(
            pluginId = plugin.manifest.id,
            latestVersion = update.version,
            latestUrl = update.tarballUrl,
            latestIntegrity = update.integrity,
            sourceKind = "NPM",
            sourceUrl = sourceUrl,
            sourceRef = update.version,
            lastCheckedAt = now,
        )
    }

    /** 仅展示仍对应当前安装来源的较新版本，旧源码归档或索引候选不会参与更新。 */
    fun availableUpdates(installed: List<InstalledPlugin>): Map<String, PluginUpdateState> =
        installed.mapNotNull { plugin ->
            val id = plugin.manifest.id
            val candidate = store.plugin(id) ?: return@mapNotNull null
            val sameSource = when (candidate.sourceKind) {
                "RELEASE" -> plugin.releaseOrigin != null && candidate.releaseUpdate?.origin == plugin.releaseOrigin
                "NPM" -> plugin.releaseOrigin == null
                else -> false
            }
            if (sameSource && candidate.sourceUrl == plugin.sourceUrl && isNewer(candidate.latestVersion, plugin.version)) {
                id to candidate
            } else null
        }.toMap()

    private fun isNewer(candidate: String?, current: String): Boolean {
        if (candidate == null) return false
        val next = SemVer.parse(candidate) ?: return true
        val previous = SemVer.parse(current) ?: return true
        return next > previous
    }
}
