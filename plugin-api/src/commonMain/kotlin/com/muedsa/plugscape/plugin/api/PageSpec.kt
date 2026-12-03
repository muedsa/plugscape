package com.muedsa.plugscape.plugin.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** 插件声明的页面数据，可描述表单、二维码、链接和轮询动作。 */
@Serializable
data class PageSpec(
    val id: String,
    val type: String,
    val title: String? = null,
    val description: String? = null,
    val fields: List<PageField> = emptyList(),
    val actions: List<PageAction> = emptyList(),
    val qr: QrPayload? = null,
    val imageUrl: String? = null,
    val url: String? = null,
    val poll: PollSpec? = null,
    val status: String? = null,
    val blocks: List<PageBlock> = emptyList(),
    val state: Map<String, String> = emptyMap(),
    /** 由宿主为清单生成的设置页启用逐项保存。插件脚本只能声明普通页面。 */
    @Transient val savesSettingsOnChange: Boolean = false,
)

/** 插件可以按顺序组合内容区块。媒体点击交给宿主，使用当前插件的作品 ID。 */
@Serializable
sealed interface PageBlock {
    @Serializable
    @SerialName("text")
    data class Text(val text: String) : PageBlock

    @Serializable
    @SerialName("image")
    data class Image(val url: String, val description: String? = null) : PageBlock

    /** [aspect] 为媒体区块共享的封面宽高比（宽度除以高度）。 */
    @Serializable
    @SerialName("media")
    data class Media(
        val title: String? = null,
        val items: List<MediaSummary>,
        val layout: CardLayout = CardLayout.POSTER,
        /** TV 端以横向栏目展示媒体。手机和桌面按平台规则渲染垂直网格。 */
        val horizontal: Boolean = false,
        val aspect: Double? = null,
    ) : PageBlock
}

/**
 * 页面表单中的输入字段，[key] 用来关联用户填写的值。
 * 复选框使用布尔字符串，多选的默认值和提交值都是选项值数组序列化后的 JSON 字符串。
 */
@Serializable
data class PageField(
    val key: String,
    val label: String,
    val type: String = "text",
    val required: Boolean = false,
    val placeholder: String? = null,
    val default: String? = null,
    val options: List<SettingOption> = emptyList(),
)

/** 页面中可触发的动作，[id] 随操作回传给插件。 */
@Serializable
data class PageAction(
    val id: String,
    val label: String,
    val style: String? = null,
    val validate: Boolean = true,
)

/** 二维码原始内容与可选的现成图片地址。 */
@Serializable
data class QrPayload(
    val data: String,
    val imageUrl: String? = null,
)

/** 页面轮询配置，按毫秒间隔触发指定动作，例如查询扫码结果。 */
@Serializable
data class PollSpec(
    val intervalMs: Long,
    val action: String,
)
