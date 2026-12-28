import type { CardLayout, MediaSummary } from "./media.js";

/** 宿主可绘制的表单字段，用于输入账号、验证码、搜索词或配置项。 */
export interface PageField {
  /** 本页唯一的字段键，提交时用于读取 `event.values[key]`。 */
  key: string;
  label: string;
  /** 省略时是 `text`，`hidden` 字段保留在表单值中且隐藏控件。 */
  type?: "text" | "textarea" | "password" | "number" | "switch" | "checkbox" | "select" | "multiselect" | "hidden";
  /** 必填复选框需要勾选，必填多选至少选择一项。 */
  required?: boolean;
  placeholder?: string;
  /**
   * 表单初始值使用字符串。布尔值用 `"true"` 或 `"false"`，
   * 多选用 JSON 数组字符串，例如 `JSON.stringify(["hls", "mp4"])`。
   */
  default?: string;
  /** 单选和多选的候选项。宿主显示 `label`，提交时返回 `value`。 */
  options?: Array<{ label: string; value: string }>;
}

/**
 * `plugin.json` 的静态设置。所有字段的 key 非空且唯一，隐藏字段也占用键。
 * 单选和多选必须声明选项，选项值在同一字段内唯一。单选默认值须匹配某个选项，
 * 多选默认值须是已声明选项值组成的 JSON 数组字符串，不能重复。数字默认值须为有限十进制数的字符串。
 * 省略默认值时，switch 和 checkbox 返回 "false"，多选返回 "[]"，其他类型返回空字符串。
 * 可用 `@plugscape/testing` 的 `validateManifestSettings(manifest)` 在打包前校验。
 */
export interface SettingField extends PageField {
  /** 清单设置项必须声明控件类型。 */
  type: NonNullable<PageField["type"]>;
}

/** 用户可按下的页面操作，由 `onPageEvent` 接收。 */
export interface PageAction {
  /** 通过 `PageEvent.actionId` 返回的操作标识。 */
  id: string;
  label: string;
  /** 常用动作可用 `primary`，删除、注销等操作可用 `danger`。 */
  style?: "primary" | "secondary" | "danger";
  /** 默认先校验字段。返回或取消操作可设为 `false`。 */
  validate?: boolean;
}

/**
 * 由宿主渲染的插件页面。表单、扫码、验证码和媒体卡片可通过同一页面协议组合。
 * 在 `plugin.json` 的 `pages` 中声明入口，通过 `getPage` 返回页面，通过 `onPageEvent` 处理动作。
 * 业务方法需要登录或验证时，可通过 `AUTH_REQUIRED` 指定 `pageId` 和 `args`，宿主再调用 `getPage`。
 *
 * @example
 * ```ts
 * return {
 *   id: "login",
 *   type: "form",
 *   title: "账号登录",
 *   fields: [{ key: "token", label: "访问令牌", type: "password", required: true }],
 *   actions: [{ id: "submit", label: "登录", style: "primary" }],
 * } satisfies PageSpec;
 * ```
 */
export interface PageSpec {
  /** 会回传给插件的页面 ID，通常与清单入口或导航的目标 ID 一致。 */
  id: string;
  /** `webview` 是浏览器页面描述，当前 App 在此类型下显示浏览器支持提示。 */
  type: "form" | "qr" | "captcha" | "message" | "webview" | "screen";
  title?: string;
  /** 用户操作说明，例如扫码后需要在手机上确认。 */
  description?: string;
  fields?: PageField[];
  actions?: PageAction[];
  /** `data` 是二维码内容。没有 `imageUrl` 时，宿主由 `data` 在本地生成二维码。 */
  qr?: { data: string; imageUrl?: string };
  /** 页面图片 URL，例如验证码图片。 */
  imageUrl?: string;
  /** `webview` 页面声明的目标地址。 */
  url?: string;
  /** 页面处于活动状态时按毫秒间隔触发 `action`。App 的最小轮询间隔为 1000 毫秒。 */
  poll?: { intervalMs: number; action: string };
  /** 当前操作状态，例如「已扫码，等待确认」。 */
  status?: string;
  /** 自定义页面内容区块，按给定顺序显示。 */
  blocks?: PageBlock[];
  /** 宿主通过 `PageEvent.state` 原样回传的流程数据，例如本次扫码的挑战 ID。 */
  state?: Record<string, string>;
}

/** 支持纯文字、图片和可打开作品详情的媒体列表。 */
export type PageBlock =
  | { type: "text"; text: string }
  | { type: "image"; url: string; description?: string }
  | {
      type: "media";
      title?: string;
      /** 卡片 ID 对应当前插件 `getDetail` 使用的作品 ID。 */
      items: MediaSummary[];
      layout?: CardLayout;
      /** TV 端是否使用横向栏目。手机和桌面使用各自的垂直网格。 */
      horizontal?: boolean;
      /** 本区块统一使用的封面宽高比。 */
      aspect?: number;
    };

/** `plugin.json` 的 `pages` 声明中的一条自定义页面入口。 */
export interface PluginPageEntry {
  /** 宿主打开时将此 ID 交给 `getPage`。 */
  id: string;
  /** 导航入口中显示的标题。 */
  title: string;
}

/** 用户动作或前台轮询产生的页面事件。 */
export interface PageEvent {
  /** 按钮的 `id` 或页面的 `poll.action`。 */
  actionId: string;
  /** 表单值均为字符串。数字需要转换，多选需要 `JSON.parse`。轮询和媒体详情动作使用空对象。 */
  values: Record<string, string>;
  /** 页面声明的流程数据。媒体详情动作由宿主提供 `mediaId` 和可选的 `lineId`。 */
  state: Record<string, string>;
}

/** `onPageEvent` 返回的界面操作。 */
export type PageResult =
  /** 用新的页面定义更新当前插件自定义页，例如显示验证码或更新扫码状态。 */
  | { type: "update"; page: PageSpec }
  /** 打开同一插件的另一页，`args` 会传给目标页的 `getPage`。 */
  | { type: "openPage"; pageId: string; args?: Record<string, string> }
  /** 打开当前插件的作品详情。 */
  | { type: "openMedia"; mediaId: string }
  /** 关闭当前页面，可向打开方回传字符串结果。 */
  | { type: "close"; result?: Record<string, string> }
  /** 短暂展示一条消息，用户可以继续在当前页面操作。 */
  | { type: "toast"; message: string }
  /** 操作完成后由宿主保持当前界面。 */
  | { type: "none" };
