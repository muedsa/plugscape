import type { CardLayout, MediaSummary } from "./media.js";

/** 搜索分页参数。 */
export interface SearchOptions {
  /** 从 `1` 开始的页码，省略时按第一页处理。 */
  page?: number;
}

/** 插件搜索返回的一页卡片。关键词无结果时可返回 `{ items: [] }`。 */
export interface SearchResult {
  items: MediaSummary[];
  /** 有下一页时返回 `true`。末页或空结果时使用 `false` 或省略。 */
  hasMore?: boolean;
  /** 可选的搜索结果组标题。 */
  title?: string;
  /** 本组结果的卡片排版偏好。封面比例可以随卡片一同返回。 */
  layout?: CardLayout;
}

/** 目录筛选项。宿主显示 `label`，并在查询参数中回传 `value`。 */
export interface CatalogOption {
  label: string;
  value: string;
  /** 初次加载筛选组时是否预选此项。 */
  selected?: boolean;
}

/** 目录中的一个筛选组，例如「地区」或「排序」。 */
export interface CatalogGroup {
  /** 筛选组标识，对应 `catalog` 调用时 `selection` 对象中的键。 */
  key: string;
  title: string;
  /** 为真时允许同时选择多个值。单选组也以数组的形式回传。 */
  multiple?: boolean;
  /** 是否要求用户至少选择一项。 */
  required?: boolean;
  options: CatalogOption[];
}

/** `catalogConfig` 返回的筛选配置，宿主按组的顺序展示。 */
export interface CatalogConfig {
  groups: CatalogGroup[];
}

/** `catalog` 返回的一页目录结果。 */
export interface CatalogPage {
  items: MediaSummary[];
  /**
   * 下一页的游标，由插件生成。它可以是页码字符串或上游的分页令牌，宿主会原样传回。
   * 最后一页请省略或返回 `null`。
   */
  next?: string | null;
}
