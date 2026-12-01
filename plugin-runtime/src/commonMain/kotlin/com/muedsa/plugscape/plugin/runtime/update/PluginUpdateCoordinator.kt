package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.InstalledPlugin
import com.muedsa.plugscape.core.PluginManager
import com.muedsa.plugscape.core.httpOriginForLog
import com.muedsa.plugscape.core.logFailure
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.plugin.runtime.install.GitUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.NpmUpdateChecker
import com.muedsa.plugscape.plugin.runtime.install.nowMillis
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 按已安装插件的来源检查 Git 或 npm，并保存可用于安装的候选。
 * 手动检查和 [UpdateScheduler] 的定时检查共用同一把锁。
 */
class PluginUpdateCoordinator(
    private val manager: PluginManager,
    private val store: PluginUpdateStore,
    private val clock: () -> Long = { nowMillis() },
    private val gitChecker: GitUpdateChecker? = null,
    private val npmChecker: NpmUpdateChecker? = null,
) {

    private val checkLock = Mutex()

    suspend fun check(allowBeta: Boolean = false) = checkLock.withLock {
        val now = clock()
        for (plugin in manager.installed()) {
            val sourceUrl = plugin.sourceUrl ?: continue
            val state = when (detectSourceKind(sourceUrl)) {
                PluginSourceKind.GIT -> {
                    val checker = gitChecker ?: continue
                    val update = runCatchingCancellable {
                        checker.check(sourceUrl, plugin.version)
                    }.onFailure { failure ->
                        logFailure("PluginUpdate/${plugin.manifest.id}", failure) {
                            "检查 Git 更新失败，仓库 ${httpOriginForLog(sourceUrl)}，本地版本 ${plugin.version}"
                        }
                    }.getOrNull() ?: continue
                    PluginUpdateState(
                        pluginId = plugin.manifest.id,
                        latestVersion = update.version,
                        latestUrl = update.downloadUrl,
                        sourceKind = "GIT",
                        sourceUrl = sourceUrl,
                        sourceRef = update.sourceRef,
                        lastCheckedAt = now,
                    )
                }

                PluginSourceKind.NPM -> {
                    val checker = npmChecker ?: continue
                    val ref = npmPackageRef(sourceUrl) ?: continue
                    val update = runCatchingCancellable {
                        checker.check(
                            packageName = ref.packageName,
                            registryUrl = ref.registry,
                            installedVersion = plugin.version,
                            allowBeta = allowBeta,
                        )
                    }.onFailure { failure ->
                        logFailure("PluginUpdate/${plugin.manifest.id}", failure) { "检查 npm 更新失败" }
                    }.getOrNull() ?: continue
                    PluginUpdateState(
                        pluginId = plugin.manifest.id,
                        latestVersion = update.version,
                        latestUrl = update.downloadUrl,
                        latestIntegrity = update.integrity,
                        sourceKind = "NPM",
                        sourceUrl = sourceUrl,
                        sourceRef = update.sourceRef,
                        lastCheckedAt = now,
                    )
                }

                else -> continue
            }

            store.putPlugin(state)
        }
    }

    /** 仅展示仍对应当前安装来源的较新版本。更新按钮使用同一份候选快照。 */
    fun availableUpdates(installed: List<InstalledPlugin>): Map<String, PluginUpdateState> =
        installed.mapNotNull { plugin ->
            val id = plugin.manifest.id
            val candidate = store.plugin(id)?.takeIf {
                (it.sourceKind == "GIT" || it.sourceKind == "NPM") &&
                    it.sourceUrl == plugin.sourceUrl && isNewer(it.latestVersion, plugin.version)
            }
            candidate?.let { id to it }
        }.toMap()

    private fun isNewer(candidate: String?, current: String): Boolean {
        if (candidate == null) return false
        val next = SemVer.parse(candidate) ?: return true
        val previous = SemVer.parse(current) ?: return true
        return next > previous
    }
}
