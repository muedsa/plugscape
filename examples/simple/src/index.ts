import { defineSource, settings } from "@plugscape/sdk";
import { getDanmaku, getDanmakuStream } from "./danmaku.js";
import { catalog, catalogConfig, getChannel, home, searchLibrary } from "./discovery.js";
import { getDetail, resolvePlay, type SpotlightLayout } from "./media.js";
import { handlePageEvent, renderPage } from "./pages.js";

let spotlightLayout: SpotlightLayout = "poster";

/** 示例入口负责衔接宿主生命周期，片库、页面和播放逻辑分别由对应模块提供。 */
export default defineSource({
  async init() {
    // 宿主在会话首次调用前等待 init。保存设置后的新会话会重新读取卡片样式。
    spotlightLayout = (await settings.get("spotlightLayout")) === "wide" ? "wide" : "poster";
  },
  home,
  getChannel,
  catalogConfig,
  catalog,
  search(query, options) {
    return searchLibrary(query, options, spotlightLayout);
  },
  getDetail,
  resolvePlay,
  getDanmaku,
  getDanmakuStream,
  getPage(id, args) {
    return renderPage(id, args, spotlightLayout);
  },
  onPageEvent: handlePageEvent,
});
