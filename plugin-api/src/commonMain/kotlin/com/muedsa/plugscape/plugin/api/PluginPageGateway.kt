package com.muedsa.plugscape.plugin.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 插件清单中显示在插件浏览页的入口。子页可由插件动作按 ID 打开。 */
@Serializable
data class PluginPageEntry(
    val id: String,
    val title: String,
)

/** 页面始终绑定到发起导航的插件，参数只在该插件内部解释。 */
data class PluginPageRef(
    val pluginId: String,
    val pageId: String,
    val args: Map<String, String> = emptyMap(),
)

/** 提交按钮或轮询事件。详情动作的 [state] 由宿主设置为作品和线路上下文。 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PageEvent(
    val actionId: String,
    // SDK 将两组数据声明为必填对象。无表单或流程数据时也需要序列化空对象。
    @EncodeDefault val values: Map<String, String> = emptyMap(),
    @EncodeDefault val state: Map<String, String> = emptyMap(),
)

/** 页面事件产生的结果。导航目标由宿主在当前插件的范围内解析。 */
@Serializable
sealed interface PageResult {
    @Serializable
    @SerialName("update")
    data class Update(val page: PageSpec) : PageResult

    @Serializable
    @SerialName("openPage")
    data class OpenPage(val pageId: String, val args: Map<String, String> = emptyMap()) : PageResult

    @Serializable
    @SerialName("openMedia")
    data class OpenMedia(val mediaId: String) : PageResult

    @Serializable
    @SerialName("close")
    data class Close(val result: Map<String, String> = emptyMap()) : PageResult

    @Serializable
    @SerialName("toast")
    data class Toast(val message: String) : PageResult

    @Serializable
    @SerialName("none")
    data object None : PageResult
}

interface PluginPageGateway {
    suspend fun getPage(page: PluginPageRef): PageSpec

    suspend fun onPageEvent(page: PluginPageRef, event: PageEvent): PageResult

    /** 保存清单设置页的单个字段，由宿主更新存储并通知插件运行时。 */
    suspend fun updateSetting(page: PluginPageRef, key: String, value: String)
}
