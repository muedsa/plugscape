import { describe, expect, it } from "vitest";
import { defineSource, http, settings, storage } from "@plugscape/sdk";
import { createMockHost } from "../src/index";

const source = defineSource({
  async search(query: string) {
    const response = await http.fetch(
      `https://example.com/api/search?q=${encodeURIComponent(query)}`,
      { responseType: "json" },
    );
    const payload = response.json as { list: Array<{ id: number; title: string }> };
    const count = (await storage.get<number>("count")) ?? 0;
    await storage.set("count", count + 1);
    return {
      items: payload.list.map((item) => ({ id: String(item.id), title: item.title })),
    };
  },
});

describe("mock host", () => {
  it("runs a plugin against mocked http and storage", async () => {
    const host = createMockHost({
      storage: { count: 1 },
      http: () => ({ json: { list: [{ id: 1, title: "A" }] } }),
    });

    try {
      const result = await host.call<{ items: Array<{ id: string; title: string }> }>(
        source,
        "search",
        ["test"],
      );

      expect(result.items).toEqual([{ id: "1", title: "A" }]);
      expect(host.http.requests).toHaveLength(1);
      expect(host.http.requests[0].url).toContain("q=test");
      expect(host.storage.snapshot()).toEqual({ count: 2 });
    } finally {
      host.restore();
    }
  });

  it("returns a NETWORK error when no http handler is configured", async () => {
    const host = createMockHost();
    try {
      await expect(host.call(source, "search", ["test"])).rejects.toMatchObject({
        code: "NETWORK",
      });
    } finally {
      host.restore();
    }
  });

  it("passes the manual redirect mode to the handler and returns its redirect response", async () => {
    const url = "https://example.com/start";
    const host = createMockHost({
      http: (request) => {
        expect(request.redirect).toBe("manual");
        return { status: 302, headers: { Location: "/target" } };
      },
    });
    try {
      await expect(http.fetch(url, { redirect: "manual" })).resolves.toEqual({
        status: 302,
        headers: { Location: "/target" },
        finalUrl: url,
        text: "",
      });
      expect(host.http.requests).toHaveLength(1);
    } finally {
      host.restore();
    }
  });

  it("returns only the requested body type and rejects invalid JSON", async () => {
    const url = "https://example.com/api";
    const data = { title: "示例视频" };
    const bytes = Uint8Array.of(0, 255, 127);
    const host = createMockHost({ http: () => ({ json: data }) });
    const metadata = { status: 200, headers: {}, finalUrl: url };

    try {
      await expect(http.fetch(url)).resolves.toEqual({ ...metadata, text: JSON.stringify(data) });
      await expect(http.fetch(url, { responseType: "json" })).resolves.toEqual({ ...metadata, json: data });

      host.http.setHandler(() => ({ body: bytes }));
      await expect(http.fetch(url, { method: "POST", body: bytes, responseType: "bytes" })).resolves.toEqual({
        ...metadata,
        bytes,
      });
      expect(host.http.requests.at(-1)).toMatchObject({
        method: "POST", body: bytes, responseType: "bytes", redirect: "follow",
      });

      host.http.setHandler(() => ({ json: null }));
      await expect(http.fetch(url, { responseType: "json" })).resolves.toEqual({ ...metadata, json: null });

      host.http.setHandler(() => ({}));
      await expect(http.fetch(url, { responseType: "bytes" })).resolves.toEqual({
        ...metadata,
        bytes: new Uint8Array(),
      });
      await expect(http.fetch(url, { responseType: "json" })).rejects.toMatchObject({ code: "PARSE" });

      host.http.setHandler(() => ({ body: '{"title":undefined}' }));
      await expect(http.fetch(url, { responseType: "json" })).rejects.toMatchObject({ code: "PARSE" });
    } finally {
      host.restore();
    }
  });

  it("waits for one init before concurrent calls and retries after initialization fails", async () => {
    const host = createMockHost({ settings: { layout: "wide" } });
    let starts = 0;
    let layout: string | null = null;
    const initializedSource = defineSource({
      async init() {
        if (++starts === 1) throw new Error("测试初始化失败");
        layout = await settings.get("layout");
      },
      search() {
        return { items: [{ id: "1", title: layout ?? "尚未初始化" }] };
      },
    });

    try {
      await expect(host.call(initializedSource, "search")).rejects.toThrow("测试初始化失败");
      const results = await Promise.all([
        host.call(initializedSource, "search"),
        host.call(initializedSource, "search"),
      ]);
      expect(results).toEqual(Array(2).fill({ items: [{ id: "1", title: "wide" }] }));
      expect(starts).toBe(2);
    } finally {
      host.restore();
    }
  });
});
