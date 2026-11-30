package com.muedsa.plugscape.plugin.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 插件包根目录下的 `plugin.json` 对应的模型，安装器据此识别插件、入口和包版本。
 *
 * @property entry 相对于插件包根目录的入口脚本路径。
 * @property apiVersion 插件声明的宿主契约版本，例如 `1.0`。插件自身的发行版本由 [version] 表示。
 * @property capabilities 浏览和搜索等能力声明，用于宿主决定展示哪些入口。
 * @property channels 用户可以订阅到 App 首页的渠道，提供时须实现 `getChannel`。
 */
@Serializable
data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val apiVersion: String,
    val entry: String = "main.js",
    val description: String? = null,
    val author: String? = null,
    val homepage: String? = null,
    val license: String? = null,
    val icon: String? = null,
    val permissions: Set<PluginPermission> = emptySet(),
    val capabilities: PluginCapabilities = PluginCapabilities(),
    val settings: List<SettingField> = emptyList(),
    val pages: List<PluginPageEntry> = emptyList(),
    val channels: List<PluginChannel> = emptyList(),
)

/** 清单中声明的权限类别。宿主桥在执行网络、普通存储和凭据操作前验证对应声明。 */
@Serializable
enum class PluginPermission {
    @SerialName("network")
    NETWORK,

    @SerialName("storage")
    STORAGE,

    @SerialName("secrets")
    SECRETS,

    @SerialName("pages")
    PAGES,

    @SerialName("webview")
    WEBVIEW,
}

/** 可供宿主发现的插件能力。单源搜索 [search] 与参与聚合搜索 [globalSearch] 分别声明。 */
@Serializable
data class PluginCapabilities(
    val search: Boolean = true,
    val globalSearch: Boolean = true,
    val home: Boolean = false,
    val catalog: Boolean = false,
    val live: Boolean = false,
    val danmaku: List<String> = emptyList(),
)

/** 插件设置表单中的字段描述，[key] 用于识别提交值。 */
@Serializable
data class SettingField(
    val key: String,
    val type: String,
    val label: String,
    val default: String? = null,
    val options: List<SettingOption> = emptyList(),
    val required: Boolean = false,
    val placeholder: String? = null,
)

/** 表单选项的显示文字和实际提交值。 */
@Serializable
data class SettingOption(
    val label: String,
    val value: String,
)
