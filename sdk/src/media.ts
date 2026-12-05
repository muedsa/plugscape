import type { PageAction } from "./pages.js";
import type { DanmakuDescriptor } from "./playback.js";

/**
 * 媒体卡片的排版偏好。`poster` 适合海报，`wide` 适合横向封面，`compact` 用于紧凑展示，
 * `text` 用于纯文字卡片，`auto` 由宿主判断。卡片尺寸由宿主按平台和窗口决定。
 */
export type CardLayout = "poster" | "wide" | "compact" | "text" | "auto";

/** 供宿主加载的媒体图片。缺少图片时可以省略整个字段，宿主会展示占位内容。 */
export interface Image {
  /** 封面或背景图片的绝对 URL。 */
  url: string;
  /** 宽度除以高度，允许任意有效的正数，例如 `width / height` 或 `16 / 9`。 */
  aspect?: number;
  /** 图片资源需要的请求头，例如 Referer。当前 App 的卡片和背景图按 URL 加载。 */
  headers?: Record<string, string>;
  /** 加载占位色，例如 `#233044`。 */
  color?: string;
}

/** 首页、目录、搜索和自定义页面中的轻量卡片数据。 */
export interface MediaSummary {
  /** 插件范围内稳定的作品 ID。宿主用它请求详情、匹配收藏和恢复播放记录。 */
  id: string;
  title: string;
  /** 可用于作者、年份或更新状态等简短信息。 */
  subtitle?: string;
  cover?: Image;
  /** 卡片上的短角标，例如「更新至 6 集」。 */
  badge?: string;
}

/** 可播放剧集。多个分 P 或单个正片都可以用此类型描述。 */
export interface Episode {
  /** 在线路内唯一且跨会话稳定，用于标识剧集和恢复进度。 */
  id: string;
  title: string;
  /** 可选的剧集序号，例如第 1 集用 `1`。展示顺序由返回的列表顺序决定。 */
  index?: number;
  /** 可选的参考时长，单位为毫秒。上游无时长时可省略，由播放器读取实际时长。 */
  durationMs?: number;
  /** 该集的弹幕来源。可用 `type: "none"` 显式关闭。 */
  danmaku?: DanmakuDescriptor;
  /** 随完整剧集传给取流和弹幕回调的自定义字符串数据，例如上游视频 ID。 */
  extras?: Record<string, string>;
  /**
   * 同一作品下可共享播放进度的剧集使用相同值，包括不同线路上的同一集。
   * 省略时，宿主按线路 ID 和剧集 ID 分开保存进度。
   */
  canonicalEpisodeId?: string;
}

/** 作品的一条播放线路。各线路的剧集可使用相同的 `Episode.id`。 */
export interface PlaySource {
  /** 作品内稳定的线路 ID，取流时会作为 `options.lineId` 传给插件。 */
  id: string;
  /** 线路选择界面中的显示名称，例如「主线路」。 */
  name: string;
  episodes: Episode[];
}

/** 首页或作品详情中的一组卡片。移动端、TV 和桌面可为同一组数据选择不同布局。 */
export interface MediaRow {
  /** 稳定的栏目 ID，帮助宿主保存列表状态和焦点。 */
  id?: string;
  title: string;
  layout?: CardLayout;
  /** 本组卡片使用的统一封面宽高比。省略时使用组内首张提供有效比例的封面。 */
  aspect?: number;
  items: MediaSummary[];
}

/** 一个订阅渠道的媒体列表。渠道 ID 和标题取自清单，封面比例可随内容返回。 */
export type ChannelContent = Pick<MediaRow, "items" | "layout" | "aspect">;

/** 供详情页展示的作品信息和播放入口。作品 ID 应与列表卡片一致。 */
export interface MediaDetail {
  id: string;
  title: string;
  cover?: Image;
  /** 详情页和最近播放组件可使用的背景图。 */
  backdrop?: Image;
  description?: string;
  tags?: string[];
  /** 简短的状态文字，例如「连载中」或作者名。 */
  status?: string;
  /** 单线路作品可直接返回剧集。单个正片也可表示成一个剧集。 */
  episodes?: Episode[];
  /** 有多条播放线路时，按线路分组返回剧集。 */
  playSources?: PlaySource[];
  /** 详情页下方展示的合集、推荐或相关作品。 */
  rows?: MediaRow[];
  /**
   * 详情页顶部的操作按钮。每个按钮在当前详情内使用唯一 ID。
   * 点击后调用 `onPageEvent("detail", event)`。宿主回传 `event.state.mediaId`，有播放线路时也回传 `event.state.lineId`。
   */
  actions?: PageAction[];
  /** 作品级弹幕来源声明。为单集选择来源时可在该集的 `danmaku` 中声明。 */
  danmaku?: DanmakuDescriptor;
  /** 设为 `true` 时关闭该作品的播放进度记录，例如持续更新的节目流。 */
  disableProgress?: boolean;
  /** 作品级的自定义字符串数据。 */
  extras?: Record<string, string>;
}
