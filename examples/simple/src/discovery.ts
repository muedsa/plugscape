import { SourceError, type CatalogConfig, type CatalogPage, type ChannelContent, type MediaRow, type SearchOptions, type SearchResult } from "@plugscape/sdk";
import { BLENDER_WORKS, WORK_TYPES, WORKS } from "./library.js";
import { isDemoSignedIn } from "./login.js";
import { duplicateKeyCards, mediaRow, summarizeWork, type SpotlightLayout } from "./media.js";

const CATALOG_PAGE_SIZE = 8;
const SEARCH_PAGE_SIZE = 12;
const FILTER_TAGS = ["奇幻", "科幻", "喜剧", "动物", "冒险"];
const LOGIN_QUERY = "登录测试";

// 插件首页和 App 订阅渠道使用同一批栏目，保证订阅前后看到的内容和比例一致。
const HOME_ROWS = [
  mediaRow("open-movies", "Blender 开放电影", "poster", BLENDER_WORKS),
  mediaRow("fantasy-sci-fi", "科幻与奇幻", "wide", WORKS.filter(
    (work) => work.tags.includes("科幻") || work.tags.includes("奇幻"),
  )),
  mediaRow("quick-watch", "5 分钟内", "compact", WORKS.filter(
    (work) => work.type !== "collection" && work.videos[0].seconds < 5 * 60,
  )),
];

export async function home(): Promise<{ rows: MediaRow[] }> {
  return { rows: HOME_ROWS };
}

export function getChannel(channelId: string): ChannelContent {
  const row = HOME_ROWS.find((entry) => entry.id === channelId);
  if (!row) throw new SourceError("NOT_FOUND", `找不到渠道 ${channelId}`);
  const { items, layout, aspect } = row;
  return { items, layout, aspect };
}

export function catalogConfig(): CatalogConfig {
  const all = { label: "全部", value: "all", selected: true };
  return {
    groups: [
      {
        key: "type",
        title: "作品类型",
        options: [all, ...Object.entries(WORK_TYPES).map(([value, label]) => ({ label, value }))],
      },
      {
        key: "kind",
        title: "播放格式",
        options: [all, { label: "HLS", value: "hls" }, { label: "MP4", value: "mp4" }],
      },
      {
        key: "tag",
        title: "题材（多选）",
        multiple: true,
        options: FILTER_TAGS.map((tag) => ({ label: tag, value: tag })),
      },
    ],
  };
}

/** 不同筛选组同时生效。同一题材组多选时，命中任一选项即可。 */
export function catalog(selection: Record<string, string[]>, cursor?: string): CatalogPage {
  const type = selection?.type?.[0] ?? "all";
  const format = selection?.kind?.[0] ?? "all";
  const tags = (selection?.tag ?? []).filter((tag) => FILTER_TAGS.includes(tag));
  const filtered = WORKS.filter((work) =>
    (type === "all" || work.type === type) &&
    (format === "all" || work.videos.some((video) => video.kind === format)) &&
    (tags.length === 0 || tags.some((tag) => work.tags.includes(tag))),
  );
  // 目录协议使用不透明字符串游标。固定片库可以直接把切片偏移量编码成字符串。
  const start = Number(cursor ?? 0);
  const offset = Number.isInteger(start) && start >= 0 ? start : 0;
  const end = offset + CATALOG_PAGE_SIZE;
  return {
    items: filtered.slice(offset, end).map((work) => summarizeWork(work)),
    next: end < filtered.length ? String(end) : null,
  };
}

export async function searchLibrary(
  query: string,
  options: SearchOptions | undefined,
  spotlightLayout: SpotlightLayout,
): Promise<SearchResult> {
  const keyword = query.trim();
  // 独立测试词才返回重复作品，不干扰日常搜索和分页示例。
  if (keyword === "重复键测试") {
    return { items: (options?.page ?? 1) === 1 ? duplicateKeyCards(spotlightLayout) : [], hasMore: false };
  }
  if (keyword === LOGIN_QUERY) {
    if (!(await isDemoSignedIn())) {
      throw new SourceError("AUTH_REQUIRED", "请先通过示例登录验证", { pageId: "login" });
    }
    return { items: [summarizeWork(WORKS[0], spotlightLayout)], hasMore: false };
  }

  // 每个关键词都需要命中，允许把片名、年份和题材一起搜索。每页从 1 开始编号。
  const terms = keyword.toLowerCase().split(/\s+/);
  const filtered = WORKS.filter((work) => {
    const searchable = [
      work.title, work.year, WORK_TYPES[work.type], ...work.tags,
      BLENDER_WORKS.includes(work) ? "Blender 开放电影 示例" : "示例",
    ].join(" ").toLowerCase();
    return terms.every((term) => searchable.includes(term));
  });
  const page = options?.page ?? 1;
  const offset = Number.isInteger(page) && page > 1 ? (page - 1) * SEARCH_PAGE_SIZE : 0;
  const end = offset + SEARCH_PAGE_SIZE;
  return {
    items: filtered.slice(offset, end).map((work) => summarizeWork(work)),
    hasMore: end < filtered.length,
  };
}
