package com.muedsa.plugscape.plugin.runtime

/**
 * 内置冒烟插件。通过 `@plugscape/sdk` 验证 ESM 入口、存储与日志宿主桥和内容方法的 JSON 往返。
 */
internal const val SAMPLE_PLUGIN: String = """
import { defineSource, log, storage } from "@plugscape/sdk";

export default defineSource({
  async search(query) {
    const count = (await storage.get("searchCount")) ?? 0;
    await storage.set("searchCount", count + 1);
    log.info("search", query, "count", count);
    return {
      items: [{ id: "m1", title: "示例搜索结果：" + query }],
    };
  },
  async getDetail(id) {
    return {
      id: id,
      title: "示例作品",
      playSources: [{
        id: "line1",
        name: "线路 1",
        episodes: [{ id: "e1", title: "第 1 话" }],
      }],
    };
  },
  async resolvePlay(episode) {
    return {
      url: "https://example.com/" + episode.id + ".m3u8",
      kind: "hls",
      headers: { Referer: "https://example.com/" },
    };
  },
});
"""
