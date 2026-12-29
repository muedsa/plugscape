import { afterEach, beforeEach, describe, expect, expectTypeOf, it } from "vitest";
import type { MediaDetail, PageEvent, PageResult, PageSpec, SearchResult } from "@plugscape/sdk";
import { createMockHost, type MockHost } from "@plugscape/testing";
import source from "../src/index.js";

describe("示例自定义页面", () => {
  let host: MockHost;
  beforeEach(() => {
    host = createMockHost({ settings: { spotlightLayout: "wide" } });
  });
  afterEach(() => host.restore());

  function page(id: string, args: Record<string, string> = {}): Promise<PageSpec> {
    return host.call(source, "getPage", [id, args, { settings: {} }]);
  }

  function event(id: string, actionId: string, values: PageEvent["values"] = {}, state: PageEvent["state"] = {}): Promise<PageResult> {
    return host.call(source, "onPageEvent", [id, { actionId, values, state }]);
  }

  it("读取专题布局设置，支持打开格式页并刷新筛选结果", async () => {
    const spotlight = await page("spotlight");
    expect(spotlight.blocks?.[0]).toMatchObject({ type: "media", layout: "wide", aspect: 16 / 9 });

    const target = await event("spotlight", "formats");
    expect(target).toEqual({ type: "openPage", pageId: "formats", args: { kind: "hls" } });
    if (target.type !== "openPage") throw new Error("专题操作没有返回页面导航指令");
    const formats = await page(target.pageId, target.args);
    expect(formats.fields?.[0]).toMatchObject({ key: "kind", type: "select", default: "hls" });
    const hls = formats.blocks?.[0];
    if (hls?.type !== "media") throw new Error("播放格式页缺少媒体区块");
    expect(hls.items.map((item) => item.id)).toEqual(["big-buck-bunny", "dual-line-demo", "wing-it"]);

    const update = await event("formats", "filter", { kind: "mp4" });
    expect(update).toMatchObject({ type: "update", page: { fields: [{ default: "mp4" }] } });
    if (update.type !== "update") throw new Error("筛选操作没有返回页面更新指令");
    const mp4 = update.page.blocks?.[0];
    if (mp4?.type !== "media") throw new Error("更新后的页面缺少媒体区块");
    expect(mp4.items.some((item) => item.id === "wing-it")).toBe(false);
    await expect(event("about", "show-film")).resolves.toEqual({ type: "openMedia", mediaId: "big-buck-bunny" });
  });

  it("以横排和网格展示无封面作品，允许条目只提供标题", async () => {
    await expect(event("spotlight", "text-cards")).resolves.toEqual({ type: "openPage", pageId: "text-cards" });
    const textCards = await page("text-cards");
    const blocks = textCards.blocks?.filter((block) => block.type === "media") ?? [];

    expect(blocks.map((block) => block.horizontal)).toEqual([true, undefined]);
    expect(blocks[1].layout).toBe("text");
    for (const block of blocks) {
      expect(block.items).toHaveLength(8);
      expect(block.items.every((item) => item.title && item.cover === undefined)).toBe(true);
      expect(block.items[1].subtitle).toBeUndefined();
    }
  });

  it("让搜索触发验证码，登录后恢复搜索，退出后再次要求验证", async () => {
    const captcha = await page("login");
    expect(captcha.type).toBe("captcha");
    expect(captcha.imageUrl).toMatch(/^data:image\/png;base64,/);
    await expect(host.call(source, "search", ["登录测试"])).rejects.toMatchObject({
      code: "AUTH_REQUIRED",
      message: "请先通过示例登录验证",
      pageId: "login",
    });

    const wrong = { type: "update", page: { id: "login", status: "验证码不匹配，请重试" } };
    await expect(event("login", "verify", { code: "0000" }, captcha.state)).resolves.toMatchObject(wrong);
    await expect(event("login", "verify", { code: "2468" })).resolves.toMatchObject(wrong);
    expectTypeOf<Extract<PageResult, { type: "close" }>>().toEqualTypeOf<{ type: "close" }>();
    await expect(event("login", "verify", { code: " 2468 " }, captcha.state)).resolves.toStrictEqual({ type: "close" });

    const result = await host.call<SearchResult>(source, "search", ["登录测试"]);
    expect(result.items).toHaveLength(1);
    expect(result.items[0]).toMatchObject({ id: "big-buck-bunny", cover: { aspect: 16 / 9 } });
    expect(result.hasMore).toBe(false);
    await expect(page("login")).resolves.toMatchObject({ type: "message", status: "已通过示例登录验证" });

    await expect(event("login", "sign-out")).resolves.toMatchObject({ type: "update", page: { type: "captcha" } });
    await expect(host.call(source, "search", ["登录测试"])).rejects.toMatchObject({ code: "AUTH_REQUIRED" });
  });

  it("提供可从搜索和自定义页进入的重复键手测数据", async () => {
    const fixture = await page("duplicate-keys");
    expect(fixture.fields?.map((field) => field.key)).toEqual(["sample"]);
    const rails = fixture.blocks?.filter((block) => block.type === "media") ?? [];
    expect(rails.map((rail) => rail.horizontal)).toEqual([true, true]);
    expect(rails[0].items).toEqual(rails[1].items);
    const ids = rails[0].items.map((item) => item.id);
    expect(ids).toHaveLength(3);
    expect(ids[0]).toBe(ids[1]);
    expect(ids[2]).not.toBe(ids[0]);
    const result = await host.call<SearchResult>(source, "search", ["重复键测试"]);
    expect(result.items.map((item) => item.id)).toEqual(ids);

    const detail = await host.call<MediaDetail>(source, "getDetail", [ids[0]]);
    expect(detail.id).toBe(ids[0]);
    expect(detail.rows?.map((row) => row.id)).toEqual(["duplicate-related", "duplicate-related", undefined, undefined]);
    expect(detail.rows?.[2].title).toBe(detail.rows?.[3].title);
    const update = await event("duplicate-keys", "return-duplicate-field", { sample: "typed" });
    if (update.type !== "update") throw new Error("手测动作没有返回页面更新");
    expect(update.page.fields?.map(({ key, type }) => ({ key, type }))).toEqual([
      { key: "sample", type: "text" },
      { key: "sample", type: "hidden" },
    ]);
  });

  it("按宿主错误约定拒绝未知页面和操作", async () => {
    await expect(page("missing")).rejects.toMatchObject({ code: "NOT_FOUND" });
    await expect(event("spotlight", "missing")).rejects.toMatchObject({ code: "NOT_FOUND" });
  });

  it("打开性能测试页后对比两种库和宿主原生方法，并更新耗时结果", async () => {
    const performance = await page("performance");
    expect(performance).toMatchObject({
      title: "性能测试",
      actions: [{ id: "run-benchmark", label: "测试加解密" }, { id: "run-dom-benchmark", label: "测试 DOM" }],
    });
    expect(performance.blocks).toBeUndefined();

    const result = await event("performance", "run-benchmark");
    if (result.type !== "update") throw new Error("性能测试没有返回页面更新指令");
    expect(result.page.status).toMatch(/^计算总耗时 (?:<1|\d+) ms$/);
    expect(result.page.actions?.[0].label).toBe("重新测试加解密");
    expect(result.page.blocks).toEqual([
      { type: "text", text: expect.stringMatching(/^SHA-256 · @noble\/hashes\n累计 (?:<1|\d+) ms/) },
      { type: "text", text: expect.stringMatching(/^AES-128-GCM 加密 · @noble\/ciphers\n累计 (?:<1|\d+) ms/) },
      { type: "text", text: expect.stringMatching(/^AES-128-GCM 解密 · @noble\/ciphers\n累计 (?:<1|\d+) ms/) },
      { type: "text", text: expect.stringMatching(/^SHA-256 · 宿主原生\n累计 (?:<1|\d+) ms/) },
      { type: "text", text: expect.stringMatching(/^AES-128-GCM 加密 · 宿主原生\n累计 (?:<1|\d+) ms/) },
      { type: "text", text: expect.stringMatching(/^AES-128-GCM 解密 · 宿主原生\n累计 (?:<1|\d+) ms/) },
    ]);
  });

  it("独立测试媒体列表的 HTML 解析、CSS 查询和字段提取", async () => {
    const result = await event("performance", "run-dom-benchmark");
    if (result.type !== "update") throw new Error("DOM 性能测试没有返回页面更新指令");

    expect(result.page.description).toContain("24 张媒体卡片");
    expect(result.page.status).toMatch(/^计算总耗时 (?:<1|\d+) ms$/);
    expect(result.page.actions?.[1].label).toBe("重新测试 DOM");
    expect(result.page.blocks).toEqual([
      { type: "text", text: expect.stringMatching(/^HTML 解析 · node-html-parser\n累计 (?:<1|\d+) ms/) },
      { type: "text", text: expect.stringMatching(/^CSS 查询 · node-html-parser\n累计 (?:<1|\d+) ms/) },
      { type: "text", text: expect.stringMatching(/^文字和属性提取 · node-html-parser\n累计 (?:<1|\d+) ms/) },
    ]);
  });
});
