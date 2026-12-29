package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.PluginPermission

/** 安装流程的实际阶段。下载百分比只在响应提供可信的正文长度时更新。 */
sealed interface PluginInstallProgress {
    data object ReadingZip : PluginInstallProgress
    data object CancellingZipRead : PluginInstallProgress
    data object ResolvingPackage : PluginInstallProgress
    data class Downloading(val percent: Int? = null) : PluginInstallProgress
    data object PreparingPackage : PluginInstallProgress
    data object ActivatingPlugin : PluginInstallProgress
}

/** 一次安装可能先确认附件可信度，再确认同 ID 的来源变化。两次确认相互独立。 */
sealed interface PluginInstallWarning

/** 无法用官方提供的 SHA-256 核对时，说明用户此次需要信任哪一方。 */
enum class ReleaseTrustReason {
    OFFICIAL_DIGEST_MISSING,
    PROXY_DIGEST,
    PROXY_DIGEST_MISSING,
}

data class ReleaseTrustWarning(
    val asset: ReleaseAssetRef,
    val reason: ReleaseTrustReason,
    /** 代理前缀可能包含访问令牌，只展示协议、主机和端口。直连下载时为空。 */
    val proxyOrigin: String?,
) : PluginInstallWarning

/** 同 ID 插件的安装确认信息。只传展示所需字段，避免把下载签名、清单默认值和用户数据交给弹窗。 */
data class PluginReplacement(
    val pluginId: String,
    val currentName: String?,
    val incomingName: String,
    val currentVersion: String,
    val incomingVersion: String,
    val currentSource: String,
    val incomingSource: String,
    /** 旧清单损坏时无法比较权限，应展示新包声明的全部权限。 */
    val currentPermissions: Set<PluginPermission>?,
    val incomingPermissions: Set<PluginPermission>,
    /** 内容相同也可能更换今后检查更新的仓库。 */
    val samePackage: Boolean,
) : PluginInstallWarning

/** 回调随安装任务逐层传递，进度与用户确认均可从 I/O 协程发起。 */
fun interface PluginInstallProgressListener {
    operator fun invoke(progress: PluginInstallProgress)

    /** 交互安装由本次弹窗提供确认回调。底层直接调用安装器的非交互任务可继续仅观察进度。 */
    val confirmReplacement: (suspend (PluginReplacement) -> Boolean)? get() = null

    /** 仅在没有独立的官方摘要时询问。缺少交互回调时，安装服务拒绝继续下载。 */
    val confirmReleaseTrust: (suspend (ReleaseTrustWarning) -> Boolean)? get() = null
}
