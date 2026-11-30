package com.muedsa.plugscape.plugin.runtime.install

import kotlinx.serialization.Serializable

@Serializable
enum class VersionStatus {
    ACTIVE,
    PREVIOUS,
    FAILED,
}

/**
 * 一个已落盘的插件版本。installId 由声明版本号和 bundle 哈希前缀组成，用于定位实际安装目录。
 * sourceUrl 和 sourceRef 保留安装来源供后续检查更新，installedAt 记录安装时间戳（毫秒）。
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
)
