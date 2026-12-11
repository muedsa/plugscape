package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.NpmOrigin
import com.muedsa.plugscape.core.ReleaseOrigin
import kotlinx.serialization.Serializable

@Serializable
enum class VersionStatus {
    ACTIVE,
    PREVIOUS,
    FAILED,
}

/**
 * 一个已落盘的插件版本。installId 由声明版本号和 bundle 哈希前缀组成，用于定位实际安装目录。
 * sourceUrl 和 sourceRef 保留可读的来源。发行版附件和 npm 另存后续查询更新所需的来源。
 */
@Serializable
data class PluginVersionRecord(
    val pluginId: String,
    val installId: String,
    val version: String,
    val installPath: String,
    val bundleSha256: String,
    val sourceUrl: String? = null,
    val sourceRef: String? = null,
    val channel: String = "stable",
    val status: VersionStatus,
    val installedAt: Long,
    val releaseOrigin: ReleaseOrigin? = null,
    val npmOrigin: NpmOrigin? = null,
)
