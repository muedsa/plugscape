package com.muedsa.plugscape.core

import com.muedsa.plugscape.plugin.api.PluginManifest
import kotlinx.serialization.Serializable

/** 宿主展示的源状态，用于区分可用、需登录、限流和禁用等情况。 */
enum class SourceHealth {
    OK,
    NEEDS_AUTH,
    RATE_LIMITED,
    UNAVAILABLE,
    CRASHED,
    DISABLED,
}

/** 查询 npm 包元数据时使用的仓库基址和包名。基址保留镜像的路径前缀。 */
@Serializable
data class NpmOrigin(val registryUrl: String, val packageName: String)

/** 管理页只需要安装身份。清单损坏时也能凭版本仓库中的 ID 定位、重装和删除插件。 */
sealed interface PluginInstallation {
    val pluginId: String
    val name: String
    val version: String
}

/** 不为异常记录伪造清单，防止它被当成内容源、搜索源或更新候选。 */
data class UnavailablePlugin(
    override val pluginId: String,
    override val version: String,
    val reason: Reason,
    override val name: String = pluginId,
) : PluginInstallation {
    enum class Reason { PACKAGE, UNSUPPORTED_API, STATE }
}

/** 一次读取生成管理列表和可加载清单的列表。后者仍包含用户主动禁用的插件。 */
data class PluginInventory(val entries: List<PluginInstallation> = emptyList()) {
    val installed = entries.filterIsInstance<InstalledPlugin>()
}

/**
 * 宿主看到的已安装版本及其运行状态，清单保留插件发布时的声明。
 *
 * @property globalSearch 用户侧是否允许参与聚合搜索，实际搜索还要检查清单的能力声明。
 * @property sourceUrl 安装或更新来源。本地安装可以没有来源地址。
 * @property sourceRef 来源版本标识，例如发行版标签或安装时解析出的 NPM 版本。
 * @property releaseOrigin 从发行版附件安装时记录的来源及后续匹配规则。
 * @property npmOrigin 从 npm 安装时选用的仓库和包名，后续更新沿用。
 */
data class InstalledPlugin(
    val manifest: PluginManifest,
    val enabled: Boolean = true,
    val globalSearch: Boolean = true,
    val health: SourceHealth = SourceHealth.OK,
    override val version: String = manifest.version,
    val installPath: String = "",
    val sourceUrl: String? = null,
    val sourceRef: String? = null,
    val releaseOrigin: ReleaseOrigin? = null,
    val npmOrigin: NpmOrigin? = null,
) : PluginInstallation {
    override val pluginId: String get() = manifest.id
    override val name: String get() = manifest.name
}

/** 插件安装状态、源启停和入口源码的宿主接口。 */
interface PluginManager {
    fun installed(): List<InstalledPlugin>

    /** 读取该 ID 当前激活的安装实例。 */
    fun installed(pluginId: String): InstalledPlugin? = installed().firstOrNull { it.manifest.id == pluginId }

    /** 根据插件 ID 读取当前使用的入口脚本，供运行时创建会话。 */
    fun entrySource(pluginId: String): String = error("entrySource is not supported")

    /** 与调用方已读取的清单来自同一安装实例，避免版本切换时混用入口和设置。 */
    fun entrySource(plugin: InstalledPlugin): String = entrySource(plugin.manifest.id)

    /** 读取该安装实例随包分发的资源，缺少文件时返回 null。 */
    suspend fun readAsset(plugin: InstalledPlugin, relativePath: String): ByteArray? = null

    suspend fun setEnabled(pluginId: String, enabled: Boolean)

    suspend fun setGlobalSearch(pluginId: String, enabled: Boolean)

    suspend fun reload(pluginId: String)
}
