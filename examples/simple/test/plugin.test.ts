import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { CatalogConfig, CatalogPage, ChannelContent, MediaRow, SearchResult } from "@plugscape/sdk";
import { createMockHost, type MockHost } from "@plugscape/testing";
import manifest from "../plugin.json";
import source from "../src/index.js";

describe("示例片库", () => {
  let host: MockHost;
  beforeEach(() => {
    host = createMockHost();
  });
  afterEach(() => host.restore());

  it("为首页和订阅渠道提供相同的作品及卡片比例", async () => {
    const { rows } = await host.call<{ rows: MediaRow[] }>(source, "home");

    expect(rows.map(({ id, title }) => ({ id, title }))).toEqual(manifest.channels);
    expect(rows.map((row) => row.layout)).toEqual(["poster", "wide", "compact"]);
    expect(rows.map((row) => row.aspect)).toEqual([0.707, 16 / 9, 1.5]);
    expect(rows[0].items).toHaveLength(18);
    expect(new Set(rows[0].items.map((item) => item.id)).size).toBe(18);
    expect(rows[0].items[0]).toMatchObject({
      id: "big-buck-bunny",
      subtitle: "2008 · 9:56 · 3D 动画",
      cover: { aspect: 0.707 },
    });
    expect(rows[1].items[0].cover?.aspect).toBe(16 / 9);
    expect(rows[1].items.map((item) => item.id)).toContain("frieren-dandanplay-aliases");

    for (const { id, items, layout, aspect } of rows) {
      const channel = await host.call<ChannelContent>(source, "getChannel", [id]);
      expect(channel).toEqual({ items, layout, aspect });
    }
    await expect(host.call(source, "getChannel", ["missing"])).rejects.toMatchObject({ code: "NOT_FOUND" });
  });

  it("以字符串游标追加目录页，直到完整返回 19 部作品", async () => {
    const { rows } = await host.call<{ rows: MediaRow[] }>(source, "home");
    const first = await host.call<CatalogPage>(source, "catalog", [{}]);
    const second = await host.call<CatalogPage>(source, "catalog", [{}, first.next]);
    const last = await host.call<CatalogPage>(source, "catalog", [{}, second.next]);

    expect([first.next, second.next, last.next]).toEqual(["8", "16", null]);
    expect([first.items.length, second.items.length, last.items.length]).toEqual([8, 8, 3]);
    expect([...first.items, ...second.items, ...last.items.slice(0, -1)]).toEqual(rows[0].items);
    expect(last.items.at(-1)?.id).toBe("frieren-dandanplay-aliases");
    await expect(host.call(source, "catalog", [{}, "invalid"])).resolves.toEqual(first);
  });

  it("组合目录筛选，同一题材组内支持多选", async () => {
    const config = await host.call<CatalogConfig>(source, "catalogConfig");
    expect(config.groups.map((group) => group.key)).toEqual(["type", "kind", "tag"]);
    expect(config.groups[2].multiple).toBe(true);

    const hls = await host.call<CatalogPage>(source, "catalog", [{ kind: ["hls"] }]);
    expect(hls.items.map((item) => item.id)).toEqual(["big-buck-bunny", "dual-line-demo", "wing-it"]);
    const filtered = await host.call<CatalogPage>(source, "catalog", [{ type: ["2d"], tag: ["科幻", "冒险"] }]);
    expect(filtered.items.map((item) => item.id)).toEqual(["hero", "frieren-dandanplay-aliases"]);
    expect(filtered.next).toBeNull();
  });

  it("使用多个关键词搜索作品，也能返回空结果", async () => {
    const sintel = await host.call<SearchResult>(source, "search", [" SINTEL 2010 "]);
    expect(sintel.items.map((item) => item.id)).toEqual(["sintel"]);
    const collection = await host.call<SearchResult>(source, "search", ["羊驼"]);
    expect(collection.items.map((item) => item.id)).toEqual(["caminandes"]);
    await expect(host.call(source, "search", ["不存在的片名"])).resolves.toEqual({
      items: [],
      hasMore: false,
    });
  });

  it("搜索结果从第 1 页开始，每页最多 12 部作品", async () => {
    const first = await host.call<SearchResult>(source, "search", ["Blender"]);
    const second = await host.call<SearchResult>(source, "search", ["Blender", { page: 2 }]);
    const ids = [...first.items, ...second.items].map((item) => item.id);

    expect([first.items.length, second.items.length]).toEqual([12, 6]);
    expect([first.hasMore, second.hasMore]).toEqual([true, false]);
    expect(new Set(ids).size).toBe(18);
    await expect(host.call(source, "search", ["Blender", { page: 3 }])).resolves.toEqual({
      items: [],
      hasMore: false,
    });
  });
});
