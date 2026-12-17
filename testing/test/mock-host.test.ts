import { describe, expect, it, vi } from "vitest";
import { SourceError, assets, compression, cookies, defineSource, http, settings, storage, ws } from "@plugscape/sdk";
import { createMockHost, type MockWebSocketEvent } from "../src/index";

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
        headerValues: { location: ["/target"] },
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
    const metadata = { status: 200, headers: {}, headerValues: {}, finalUrl: url };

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

  it("按字节限制 Range、文本和 DOM，允许恰好等于上限的响应", async () => {
    const url = "https://fixture.example/media";
    const host = createMockHost({
      http: () => ({ status: 206, headers: { "Content-Range": "bytes 0-0/99999999" }, body: Uint8Array.of(42) }),
    });
    try {
      const options = { headers: { Range: "bytes=0-0" }, responseType: "bytes", maxResponseBytes: 1 } as const;
      await expect(http.fetch(url, options)).resolves.toMatchObject({ status: 206, bytes: Uint8Array.of(42) });
      expect(host.http.requests[0]).toMatchObject({ headers: options.headers, maxResponseBytes: 1 });

      // 服务端忽略 Range，即使实际正文很短，也要按声明的长度提前拒绝。
      host.http.setHandler(() => ({ headers: { "Content-Length": "99999999" } }));
      await expect(http.fetch(url, options)).rejects.toMatchObject({
        code: "PARSE", message: "response body exceeds 1 bytes",
      });
      await expect(http.fetch(url, { method: "HEAD", maxResponseBytes: 1 })).resolves.toMatchObject({
        text: "", headerValues: { "content-length": ["99999999"] },
      });
      host.http.setHandler(() => ({ status: 304, headers: { "content-length": "99999999" } }));
      await expect(http.fetch(url, options)).resolves.toMatchObject({ status: 304, bytes: new Uint8Array() });

      host.http.setHandler(() => ({ text: "你" }));
      const tooLarge = { code: "PARSE", message: "response body exceeds 2 bytes" };
      await expect(http.fetch(url, { maxResponseBytes: 2 })).rejects.toMatchObject(tooLarge);
      await expect(http.fetch(url, { maxResponseBytes: 2, responseType: "json" })).rejects.toMatchObject(tooLarge);
      await expect(http.fetchDom(url, { request: { maxResponseBytes: 2 } })).rejects.toMatchObject(tooLarge);
      await expect(http.fetch(url, { maxResponseBytes: 3 })).resolves.toMatchObject({ text: "你" });
      await expect(http.fetch(url)).resolves.toMatchObject({ text: "你" });
      expect(host.http.requests.at(-1)?.maxResponseBytes).toBe(8 * 1024 * 1024);
    } finally {
      host.restore();
    }
  });

  it("无效的响应上限在调用 HTTP 处理器之前被拒绝", async () => {
    const host = createMockHost({ http: () => ({}) });
    try {
      for (const value of [0, -1, 1.5, NaN, Infinity, "1", 8 * 1024 * 1024 + 1]) {
        await expect(http.fetch("https://fixture.example/", { maxResponseBytes: value as number }))
          .rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
      }
      expect(host.http.requests).toHaveLength(0);
    } finally {
      host.restore();
    }
  });

  it("保留表单多值和 Set-Cookie，并将最终 HTML 地址交给 DOM fixture", async () => {
    const url = "https://example.com/auth/start";
    const finalUrl = "https://example.com/auth/challenge";
    const queries = { links: { select: "a", fields: { href: { read: "attr", attr: "href" } } } } as const;
    const host = createMockHost({
      http: () => ({
        body: '<a href="target">ok</a>',
        finalUrl,
        headers: { "Set-Cookie": ["session=root; Path=/", "session=auth; Path=/auth"] },
      }),
      native: {
        "dom.extract": ([body, options, parser]) => {
          expect(new TextDecoder().decode(body as Uint8Array)).toContain('href="target"');
          expect(options).toEqual(queries);
          expect(parser).toMatchObject({ baseUrl: finalUrl });
          return { links: [{ href: "target" }] };
        },
      },
    });
    try {
      const result = await http.fetchDom(url, {
        request: { method: "POST", body: { kind: "form", fields: [["tag", "1"], ["tag", "2"]] } },
        queries,
      });
      expect(result.data).toEqual({ links: [{ href: "target" }] });
      expect(result.headerValues["set-cookie"]).toHaveLength(2);
      expect(host.http.requests[0]).toMatchObject({ method: "POST", body: "tag=1&tag=2", responseType: "dom" });
      expect(await cookies.get(finalUrl, "session")).toMatchObject({ value: "auth", path: "/auth" });
      await http.fetch(finalUrl);
      expect(host.http.requests[1].headers.Cookie).toBe("session=auth; session=root");
    } finally {
      host.restore();
    }
  });

  it("返回独立的资源副本，并按解压后的大小拒绝超限输出", async () => {
    const host = createMockHost({ assets: { "sample/bytes.bin": Uint8Array.of(1, 2, 3) } });
    try {
      const data = await assets.readBytes("sample/bytes.bin");
      data[0] = 99;
      expect(await assets.readBytes("sample/bytes.bin")).toEqual(Uint8Array.of(1, 2, 3));
      await expect(assets.readBytes("../sample/bytes.bin")).rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
      const packed = await compression.compress("zlib", data);
      await expect(compression.decompress("zlib", packed, { maxOutputBytes: 2 })).rejects.toMatchObject({ code: "LIMIT_EXCEEDED" });
      expect(await compression.decompress("zlib", packed)).toEqual(data);
    } finally {
      host.restore();
    }
  });

  it("按顺序交付 WebSocket 的首帧、二进制帧和关闭事件", async () => {
    const events: MockWebSocketEvent[] = [
      { type: "message", data: "welcome" },
      { type: "message", data: Uint8Array.of(2, 255) },
      { type: "close", code: 4001, reason: "done" },
    ];
    const sent: Array<string | Uint8Array> = [];
    const host = createMockHost({
      websocket: (url, options) => {
        expect(url).toBe("wss://example.com/live");
        expect(options.protocols).toEqual(["fixture"]);
        return {
          next() {
            const event = events.shift();
            if (!event) throw new SourceError("NETWORK", "stream ended");
            return event;
          },
          send: (data) => { sent.push(data); },
        };
      },
    });
    try {
      const socket = await ws.connect("wss://example.com/live", { protocols: ["fixture"] });
      await socket.send("subscribe");
      const messages: Array<string | Uint8Array> = [];
      const close = new Promise<{ code: number; reason: string }>((resolve, reject) => {
        socket.onMessage((data) => { messages.push(data); });
        socket.onError(reject);
        socket.onClose((code, reason) => resolve({ code, reason }));
      });
      await expect(close).resolves.toEqual({ code: 4001, reason: "done" });
      expect(messages).toEqual(["welcome", Uint8Array.of(2, 255)]);
      expect(sent).toEqual(["subscribe"]);
    } finally {
      host.restore();
    }
  });

  it("拒绝非法 WebSocket 关闭参数且允许在同一连接重试", async () => {
    const close = vi.fn<(code: number, reason: string) => void>();
    const host = createMockHost({
      websocket: () => ({
        next: () => new Promise<MockWebSocketEvent>(() => {}),
        close,
      }),
    });
    try {
      const socket = await ws.connect("wss://example.com/live");
      const onClose = vi.fn();
      const closed = new Promise<void>((resolve) => {
        socket.onClose((code, reason) => {
          onClose(code, reason);
          resolve();
        });
      });

      for (const code of [1000.5, NaN, Infinity, "1000", 999, 5000, 1004, 1005, 1006, 1015, 2999]) {
        await expect(socket.close(code as number)).rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
      }
      await expect(socket.close(1000, 123 as unknown as string)).rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
      for (const reason of [
        "中".repeat(41) + "x",
        "a".repeat(120) + "😀",
        "a".repeat(121) + "\ufffd",
        "a".repeat(123) + "\udc00",
      ]) {
        await expect(socket.close(1000, reason)).rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
      }
      expect(close).not.toHaveBeenCalled();
      expect(onClose).not.toHaveBeenCalled();

      const reason = "中".repeat(41);
      await socket.close(4001, reason);
      await closed;
      expect(close).toHaveBeenCalledExactlyOnceWith(4001, reason);
      expect(onClose).toHaveBeenCalledExactlyOnceWith(4001, reason);
    } finally {
      host.restore();
    }
  });

  it.each([
    { code: undefined, reason: undefined, expectedCode: 1000 },
    { code: 3000, reason: "a".repeat(123), expectedCode: 3000 },
    // 截断表情留下的单个代理项，按宿主编码只占 1 字节。
    { code: 4000, reason: "a".repeat(122) + "\ud83d", expectedCode: 4000 },
    { code: 4999, reason: "", expectedCode: 4999 },
  ])("接受默认参数和合法边界（关闭码 $expectedCode）", async ({ code, reason, expectedCode }) => {
    const close = vi.fn<(code: number, reason: string) => void>();
    const host = createMockHost({
      websocket: () => ({
        next: () => new Promise<MockWebSocketEvent>(() => {}),
        close,
      }),
    });
    try {
      const socket = await ws.connect("wss://example.com/live");
      if (code === undefined) await socket.close();
      else await socket.close(code, reason);
      expect(close).toHaveBeenCalledExactlyOnceWith(expectedCode, reason ?? "");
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
