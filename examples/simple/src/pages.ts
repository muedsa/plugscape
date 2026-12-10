import { SourceError, type PageEvent, type PageResult, type PageSpec } from "@plugscape/sdk";
import { BLENDER_WORKS, WORKS } from "./library.js";
import { handleLoginEvent, isDemoSignedIn, loginPage } from "./login.js";
import { duplicateKeyCards, libraryImage, POSTER_ASPECT, STILL_ASPECT, summarizeWork, type SpotlightLayout } from "./media.js";
import { performancePage, runDomPerformanceTest, runPerformanceTest } from "./performance.js";

function spotlightPage(layout: SpotlightLayout): PageSpec {
  return {
    id: "spotlight",
    type: "screen",
    title: "作品专题",
    blocks: [{
      type: "media",
      title: "Blender 开放电影",
      layout,
      aspect: layout === "wide" ? STILL_ASPECT : POSTER_ASPECT,
      items: BLENDER_WORKS.slice(0, 8).map((work) => summarizeWork(work, layout)),
    }],
    actions: [
      { id: "formats", label: "按播放格式浏览", style: "primary" },
      { id: "text-cards", label: "文字卡片", style: "secondary" },
    ],
  };
}

function textCardsPage(): PageSpec {
  // 同一批条目用于观察无封面时的横排和网格，并覆盖只有标题的情况。
  const items = WORKS.slice(0, 8).map((work, index) => {
    const { id, title, subtitle, badge } = summarizeWork(work);
    return { id, title, subtitle: index === 1 ? undefined : subtitle, badge };
  });
  return {
    id: "text-cards",
    type: "screen",
    title: "文字卡片",
    blocks: [
      { type: "media", title: "无封面横排", horizontal: true, items },
      { type: "media", title: "文字网格", layout: "text", items },
    ],
  };
}

/** 手测页先展示可编辑的有效表单，再由按钮返回重复字段，验证原输入不被覆盖。 */
function duplicateKeysPage(layout: SpotlightLayout, invalid = false): PageSpec {
  return {
    id: "duplicate-keys",
    type: "form",
    title: "重复键测试",
    description: "TV 上每个横栏应只保留一张同 ID 卡片，但两个横栏都要保留。打开测试详情，四个栏目都应显示。",
    fields: [
      { key: "sample", label: "输入任意文字，再点「返回重复字段」", type: "text" },
      ...(invalid ? [{ key: "sample", label: "重复的隐藏字段", type: "hidden" as const, default: "不应覆盖输入" }] : []),
    ],
    blocks: [
      { type: "media", title: "重复作品 · 横栏一", horizontal: true, items: duplicateKeyCards(layout) },
      { type: "media", title: "重复作品 · 横栏二", horizontal: true, items: duplicateKeyCards(layout) },
    ],
    actions: [{ id: "return-duplicate-field", label: "返回重复字段", style: "primary" }],
  };
}

function formatsPage(kind: string | undefined): PageSpec {
  const format = kind === "hls" ? "hls" : "mp4";
  const works = WORKS.filter((work) => work.videos.some((video) => video.kind === format));
  return {
    id: "formats",
    type: "screen",
    title: "播放格式",
    fields: [{
      key: "kind",
      label: "格式",
      type: "select",
      default: format,
      options: [{ label: "HLS", value: "hls" }, { label: "MP4", value: "mp4" }],
    }],
    blocks: [{
      type: "media",
      title: format.toUpperCase(),
      layout: "wide",
      horizontal: true,
      aspect: STILL_ASPECT,
      items: works.map((work) => summarizeWork(work, "wide")),
    }],
    actions: [{ id: "filter", label: "应用筛选", style: "primary" }],
  };
}

/** 清单声明顶层入口，formats 和 text-cards 由页面操作按需打开。 */
export async function renderPage(
  id: string,
  args: Record<string, string>,
  spotlightLayout: SpotlightLayout,
): Promise<PageSpec> {
  switch (id) {
    case "spotlight":
      return spotlightPage(spotlightLayout);
    case "text-cards":
      return textCardsPage();
    case "formats":
      return formatsPage(args.kind);
    case "about":
      return {
        id,
        type: "screen",
        title: "关于示例",
        blocks: [
          { type: "text", text: "示例片库展示 Blender Studio 的作品资料和剧照，播放使用 MP4 和 HLS 测试视频。" },
          { type: "image", url: libraryImage(WORKS[0].still, STILL_ASPECT).url, description: WORKS[0].title },
        ],
        actions: [{ id: "show-film", label: "查看示例影片", style: "primary" }],
      };
    case "login":
      return loginPage(await isDemoSignedIn());
    case "performance":
      return performancePage();
    case "duplicate-keys":
      return duplicateKeysPage(spotlightLayout);
    default:
      throw new SourceError("NOT_FOUND", `找不到页面 ${id}`);
  }
}

/** 返回页面或媒体的导航指令，由宿主执行跳转和刷新。 */
export function handlePageEvent(id: string, event: PageEvent): PageResult | Promise<PageResult> {
  if (id === "duplicate-keys" && event.actionId === "return-duplicate-field") {
    // 即使按下动作，坏快照也不应该替换宿主上正在编辑的页面。
    return { type: "update", page: duplicateKeysPage("poster", true) };
  }
  if (id === "spotlight" && event.actionId === "formats") {
    return { type: "openPage", pageId: "formats", args: { kind: "hls" } };
  }
  if (id === "spotlight" && event.actionId === "text-cards") {
    return { type: "openPage", pageId: "text-cards" };
  }
  if (id === "formats" && event.actionId === "filter") {
    return { type: "update", page: formatsPage(event.values.kind) };
  }
  if (id === "about" && event.actionId === "show-film") {
    return { type: "openMedia", mediaId: WORKS[0].id };
  }
  if (id === "login") {
    return handleLoginEvent(event);
  }
  if (id === "performance" && event.actionId === "run-benchmark") {
    return runPerformanceTest().then((page) => ({ type: "update", page }));
  }
  if (id === "performance" && event.actionId === "run-dom-benchmark") {
    return runDomPerformanceTest().then((page) => ({ type: "update", page }));
  }
  throw new SourceError("NOT_FOUND", `找不到页面操作 ${event.actionId}`);
}
