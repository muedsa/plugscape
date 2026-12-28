package com.muedsa.plugscape.plugin.api

import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 封面、剧照或剧集图片的引用，页面按自己的卡片尺寸显示。
 *
 * @property aspect 图片宽度除以高度。列表没有声明整行比例时可用于决定该行的封面比例。
 * @property headers 图片请求所需的附加请求头。
 * @property color 加载封面前可使用的十六进制占位色。
 */
@Serializable
data class ImageRef(
    val url: String,
    val aspect: Double? = null,
    val headers: Map<String, String> = emptyMap(),
    val color: String? = null,
)

/** 首页、目录和搜索列表共用的作品摘要，[id] 用于在同一插件中打开详情。 */
@Serializable
data class MediaSummary(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val cover: ImageRef? = null,
    val badge: String? = null,
)

/**
 * 可以请求播放地址的单集。
 *
 * @property id 线路内稳定的剧集标识。
 * @property index 可选的剧集序号。
 * @property durationMs 可选的参考时长，单位为毫秒。未知时可省略，实际时长由播放器获取。
 * @property danmaku 单集的弹幕来源描述。
 * @property extras 插件自定义的字符串数据，随完整剧集传给取流和弹幕回调。
 */
@Serializable
data class Episode(
    val id: String,
    val title: String,
    val index: Int? = null,
    val durationMs: Long? = null,
    val danmaku: DanmakuDescriptor? = null,
    val extras: Map<String, String> = emptyMap(),
    /** 同一作品下可共用播放位置的剧集使用相同值。缺省时按线路和剧集 ID 保存。 */
    val canonicalEpisodeId: String? = null,
)

/** 同一作品的一条播放线路及其剧集列表，线路 ID 可随剧集交给播放解析接口。 */
@Serializable
data class PlaySource(
    val id: String,
    val name: String,
    val episodes: List<Episode>,
)

/**
 * 按插件给出的顺序展示的一组作品卡片。
 *
 * @property layout 排版建议，实际卡片宽度、列数由宿主按平台决定。
 * @property aspect 整行统一的封面宽高比（宽度除以高度），可填写任意有效正数。
 */
@Serializable
data class MediaRow(
    val id: String? = null,
    val title: String,
    val layout: CardLayout? = null,
    val items: List<MediaSummary>,
    val aspect: Double? = null,
)

/** 插件首页响应，由若干有标题的作品行组成。 */
@Serializable
data class HomeResult(
    val rows: List<MediaRow> = emptyList(),
)

/** 插件目录的筛选项配置，在用户请求目录内容前读取。 */
@Serializable
data class CatalogConfig(
    val groups: List<CatalogGroup> = emptyList(),
)

/** 一组目录筛选选项。宿主以 [key] 为键提交所选值列表，多选项可以同时提交多个值。 */
@Serializable
data class CatalogGroup(
    val key: String,
    val title: String,
    val multiple: Boolean = false,
    val required: Boolean = false,
    val options: List<CatalogOption> = emptyList(),
)

/** 目录筛选的单个选项，[selected] 表示首次打开目录时是否默认选中。 */
@Serializable
data class CatalogOption(
    val label: String,
    val value: String,
    val selected: Boolean = false,
)

/** 一页目录数据。[next] 为插件生成的下一页游标，为空时表示已经到底。 */
@Serializable
data class CatalogPage(
    val items: List<MediaSummary> = emptyList(),
    val next: String? = null,
)

/** 插件建议的卡片样式。实际尺寸、列数和留白由各平台页面决定。 */
@Serializable
enum class CardLayout {
    @SerialName("poster")
    POSTER,

    @SerialName("wide")
    WIDE,

    @SerialName("compact")
    COMPACT,

    @SerialName("text")
    TEXT,

    @SerialName("auto")
    AUTO,
}

/**
 * 打开作品后加载的详情数据，包含介绍、相关作品和可播剧集。
 *
 * @property episodes 未提供播放线路时使用的剧集列表。
 * @property playSources 可选的分线路剧集列表。
 * @property rows 详情下方可展示的相关作品。
 */
@Serializable
data class MediaDetail(
    val id: String,
    val title: String,
    val cover: ImageRef? = null,
    val backdrop: ImageRef? = null,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    val status: String? = null,
    val episodes: List<Episode> = emptyList(),
    val playSources: List<PlaySource> = emptyList(),
    val rows: List<MediaRow> = emptyList(),
    val danmaku: DanmakuDescriptor? = null,
    val disableProgress: Boolean = false,
    val extras: Map<String, String> = emptyMap(),
    /** 详情页按钮，提交事件时使用固定的页面 ID `detail`。 */
    val actions: List<PageAction> = emptyList(),
)

/** 单源搜索响应。[hasMore] 表示还能按页码继续请求。 */
@Serializable
data class SearchResult(
    val items: List<MediaSummary> = emptyList(),
    val hasMore: Boolean = false,
    val title: String? = null,
    val layout: CardLayout? = null,
)

/** 随播放地址返回的建议跳过区间，起止位置均用毫秒表示。 */
@Serializable
data class SkipSegment(
    val startMs: Long,
    val endMs: Long,
    val label: String? = null,
)

/** 插件提供的外部字幕地址、语言标记与请求头。 */
@Serializable
data class SubtitleTrack(
    val url: String,
    val lang: String,
    val label: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

/** CENC 的标识和内容密钥均为 16 字节。只允许 ASCII 十六进制，避免原生选项混入分隔符。 */
private fun String.isClearKeyHex(): Boolean =
    length == 32 && all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

@Serializable
data class ClearKey(
    val key: String,
    val kid: String? = null,
) {
    init {
        require(key.isClearKeyHex()) { "ClearKey 的 key 必须为 32 个十六进制字符" }
        require(kid == null || kid.isClearKeyHex()) { "ClearKey 的 kid 必须为 32 个十六进制字符" }
    }

    // 播放描述、备用地址等外层数据类的自动 toString 也不能展开密钥。
    override fun toString(): String = "ClearKey(已隐藏)"
}

/** 每个媒体源独立声明。Kotlin 调用方可以使用默认类型，插件 JSON 必须显式声明协议。 */
@Serializable
data class ClearKeyDrm(
    val keys: List<ClearKey>,
    @Required val type: String = "clearkey",
) {
    init {
        require(type == "clearkey") { "仅支持 clearkey 类型的播放密钥" }
        require(keys.isNotEmpty()) { "ClearKey 至少需要一把密钥" }
        if (keys.size > 1) {
            val ids = mutableSetOf<String>()
            for (entry in keys) {
                val kid = requireNotNull(entry.kid) { "ClearKey 有多把密钥时必须逐项提供 kid" }
                require(ids.add(kid.lowercase())) { "ClearKey 的 kid 不能重复" }
            }
        }
    }

    override fun toString(): String = "ClearKeyDrm(密钥数量=${keys.size})"
}

/** 独立音轨与其对应的视频使用同一时间轴，分别声明请求头和密钥。 */
@Serializable
data class ExternalAudio(
    val url: String,
    val kind: StreamKind = StreamKind.OTHER,
    val headers: Map<String, String> = emptyMap(),
    val drm: ClearKeyDrm? = null,
)

/** 同一剧集的备用播放组合，可为这个地址指定对应的音轨。 */
@Serializable
data class PlaybackAlternative(
    val id: String,
    val label: String,
    val url: String,
    val kind: StreamKind,
    val headers: Map<String, String> = emptyMap(),
    val audio: ExternalAudio? = null,
    val drm: ClearKeyDrm? = null,
)

/** 插件声明的流格式，用于向宿主提供播放来源提示。 */
@Serializable
enum class StreamKind {
    @SerialName("hls")
    HLS,

    @SerialName("dash")
    DASH,

    /** IIS Smooth Streaming 清单。签名地址缺少 .ism/Manifest 等特征时可以显式指定。 */
    @SerialName("smoothstreaming")
    SMOOTH_STREAMING,

    @SerialName("mp4")
    MP4,

    @SerialName("flv")
    FLV,

    @SerialName("other")
    OTHER,
}

/**
 * 解析剧集后得到的播放器输入，包含地址、请求头和起播位置。
 *
 * @property durationMs 可选的参考时长，单位为毫秒。进度和跳转使用播放器实际读到的时长。
 * @property startPositionMs 建议起播位置，单位为毫秒，默认从头播放。
 * @property skipSegments 插件建议的跳过区间，具体支持由播放器和界面决定。
 * @property alternatives 播放页内可选择的备用地址，切换后仍按原剧集记录观看进度。
 * @property audio 主地址对应的独立音轨，随视频一起载入和释放。
 * @property drm 只用于当前主地址的本地解密，不随进度保存。
 */
@Serializable
data class PlaybackDescriptor(
    val url: String,
    val kind: StreamKind = StreamKind.OTHER,
    val headers: Map<String, String> = emptyMap(),
    val live: Boolean = false,
    val durationMs: Long? = null,
    val startPositionMs: Long = 0,
    val skipSegments: List<SkipSegment> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val alternatives: List<PlaybackAlternative> = emptyList(),
    val audio: ExternalAudio? = null,
    val drm: ClearKeyDrm? = null,
)
