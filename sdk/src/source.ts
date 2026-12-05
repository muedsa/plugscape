import type { CatalogConfig, CatalogPage, SearchOptions, SearchResult } from "./discovery.js";
import type { ChannelContent, Episode, MediaDetail, MediaRow } from "./media.js";
import type { PageEvent, PageResult, PageSpec } from "./pages.js";
import type { DanmakuComment, LiveDanmakuComment, PlaybackDescriptor } from "./playback.js";

/** 停止实时来源时释放插件开启的定时器或订阅。 */
export type DanmakuStreamCleanup = () => void | Promise<void>;

/**
 * 插件入口默认导出的能力集合。用 `plugin.json` 的 `capabilities` 告诉宿主需要展示哪些入口。
 * 当前插件清单使用 `apiVersion: "1.0"`。
 * 清单启用单源搜索或聚合搜索时须提供 `search`。仅浏览的插件可将两项都设为 `false`，并省略该方法。
 */
export interface SourceDefinition {
  /**
   * 新会话首次执行业务方法前调用一次。可读取设置、恢复凭据或初始化会话内数据。
   * 宿主会等待它完成。设置变化、插件更新或会话重建时，新的会话将再次执行。
   */
  init?(): void | Promise<void>;
  /** 单插件搜索和聚合搜索公用的方法。用 `options.page` 处理从 1 开始的分页。 */
  search?(query: string, options?: SearchOptions): Promise<SearchResult> | SearchResult;
  /** 根据列表卡片的作品 ID 返回详情与剧集。单视频也可以用一个剧集表示。 */
  getDetail?(id: string): Promise<MediaDetail> | MediaDetail;
  /**
   * 在播放前为剧集取得播放器可用的媒体地址。可用 `episode.extras` 读取上游标识或取流参数。
   * 多线路作品可用 `options.lineId` 区分同 ID 的剧集。
   * 宿主提供播放路由时会通过 `options.routeId` 传入，插件可按需使用。
   */
  resolvePlay?(
    episode: Episode,
    options?: { lineId?: string; routeId?: string },
  ): Promise<PlaybackDescriptor> | PlaybackDescriptor;
  /**
   * 开播前批量加载静态弹幕。自定义来源需要声明 `danmaku.static: true`。
   * 可从 `episode.extras` 读取上游标识，返回按视频毫秒时间轴标记的弹幕。
   */
  getDanmaku?(episode: Episode): DanmakuComment[] | Promise<DanmakuComment[]>;
  /**
   * 进入播放会话后接收实时弹幕。自定义来源需要声明 `danmaku.stream: true`。
   * 用 `emit` 推送批次。启动订阅后尽快返回清理函数，离开播放或关闭弹幕时宿主会调用它。
   */
  getDanmakuStream?(
    episode: Episode,
    emit: (comments: LiveDanmakuComment[]) => void,
  ): DanmakuStreamCleanup | void | Promise<DanmakuStreamCleanup | void>;
  /**
   * 组装指定插件页面。`args` 是导航时传入的字符串参数，`ctx.settings` 是合并默认值后的插件设置。
   * 无法识别的页面 ID 可以抛出 `SourceError("NOT_FOUND", ...)`。
   */
  getPage?(
    pageId: string,
    args: Record<string, string>,
    ctx: { settings: Record<string, string> },
  ): Promise<PageSpec> | PageSpec;
  /** 处理自定义页按钮、轮询和媒体详情动作。详情动作的 `pageId` 固定为 `"detail"`。 */
  onPageEvent?(pageId: string, event: PageEvent): Promise<PageResult> | PageResult;
  /** 返回插件首页的栏目。为每个栏目提供独立的封面比例，便于宿主按平台排版。 */
  home?(): Promise<{ rows: MediaRow[] }>;
  /**
   * 加载 App 首页中的一个订阅渠道。`channelId` 对应 `plugin.json` 的 `channels[].id`。
   * 清单声明渠道时必须实现此方法。渠道暂时没有作品可返回空的 `items`。
   */
  getChannel?(channelId: string): Promise<ChannelContent> | ChannelContent;
  /** 声明目录的筛选组、默认选项和单选或多选模式。 */
  catalogConfig?(): Promise<CatalogConfig> | CatalogConfig;
  /**
   * 根据筛选条件加载目录。`selection` 由筛选组键映射到选项值数组，例如 `{ region: ["cn"] }`。
   * 首次查询时省略 `cursor`，加载下一页时传入上一页返回的 `next`。
   */
  catalog?(
    selection: Record<string, string[]>,
    cursor?: string,
  ): Promise<CatalogPage> | CatalogPage;
}

/**
 * 定义插件入口。已提供的 `search` 和 `init` 必须是函数，安装时宿主根据清单检查搜索能力。
 * 将结果作为清单 `entry` 对应模块的默认导出，保持作品 ID 和剧集 ID 在会话重建后可用。
 * 以下示例的插件清单使用 `apiVersion: "1.0"`。
 *
 * @example
 * ```ts
 * import { defineSource, SourceError } from "@plugscape/sdk";
 *
 * const video = { id: "demo", title: "示例视频" };
 * export default defineSource({
 *   search(query, options) {
 *     const match = (options?.page ?? 1) === 1 && video.title.includes(query);
 *     return { items: match ? [video] : [] };
 *   },
 *   getDetail() {
 *     return {
 *       ...video,
 *       episodes: [{
 *         id: "demo:1",
 *         title: "正片",
 *         extras: { streamUrl: "https://example.com/video.mp4" },
 *       }],
 *     };
 *   },
 *   resolvePlay(episode) {
 *     const url = episode.extras?.streamUrl;
 *     if (!url) throw new SourceError("NOT_FOUND", "缺少播放地址");
 *     return { url, kind: "mp4" };
 *   },
 * });
 * ```
 */
export function defineSource<T extends SourceDefinition>(definition: T): T {
  if (!definition || typeof definition !== "object") {
    throw new TypeError("defineSource expects an object");
  }
  if (definition.search !== undefined && typeof definition.search !== "function") {
    throw new TypeError("defineSource: 'search' must be a function");
  }
  if (definition.init !== undefined && typeof definition.init !== "function") {
    throw new TypeError("defineSource: 'init' must be a function");
  }
  return definition;
}
