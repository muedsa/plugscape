package com.muedsa.plugscape.plugin.runtime.update

import com.muedsa.plugscape.core.NpmOrigin
import kotlinx.serialization.Serializable

/** 按插件 ID 保存更新候选。npm 候选绑定到查询时的仓库和包名，并记录该版本的 tarball。 */
@Serializable
data class PluginUpdateState(
    val pluginId: String,
    val latestVersion: String? = null,
    val latestUrl: String? = null,
    val latestIntegrity: String? = null,
    val sourceKind: String? = null,
    val sourceUrl: String? = null,
    val sourceRef: String? = null,
    val lastCheckedAt: Long? = null,
    val releaseUpdate: ReleaseUpdateCandidate? = null,
    val npmOrigin: NpmOrigin? = null,
) {
    /** 附件匹配不唯一时，安装界面需要让用户在这个发行版内选择。 */
    val releaseToSelect get() = releaseUpdate?.takeIf { it.asset == null }?.release
}

interface PluginUpdateStore {
    fun plugin(pluginId: String): PluginUpdateState?

    fun putPlugin(state: PluginUpdateState)
}
