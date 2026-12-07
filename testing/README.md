# Plugscape 插件测试工具

`@plugscape/testing` 在 Node.js 中模拟 Plugscape 宿主。用它调用插件入口、提供固定响应，再断言媒体列表、页面结果、请求参数和存储变化。示例使用 Node.js 24 和 Vitest。

## 在插件项目中安装

在插件项目根目录创建 `.npmrc`。本地安装时，通过 `NODE_AUTH_TOKEN` 提供具备 `read:packages` 权限且可以读取这两个包的 GitHub 经典个人访问令牌。 [GitHub Packages 认证](https://docs.github.com/packages/working-with-a-github-packages-registry/working-with-the-npm-registry#authenticating-to-github-packages)

~~~ini
@muedsa:registry=https://npm.pkg.github.com
//npm.pkg.github.com/:_authToken=${NODE_AUTH_TOKEN}
~~~

用 npm 别名安装同一版本的 SDK 和测试工具。插件从 `@plugscape/sdk` 导入，测试从 `@plugscape/testing` 导入。

~~~sh
pnpm add '@plugscape/sdk@npm:@muedsa/plugscape-sdk@3.3.0'
pnpm add -D '@plugscape/testing@npm:@muedsa/plugscape-testing@3.3.0' vitest
~~~

把 `package.json` 中的 `scripts.test` 设为 `vitest run`。保存下面的示例后，在插件目录运行 `pnpm test`。

## 测试插件方法

把这段代码保存到 `test/source.test.ts`。接入实际项目时，直接导入插件入口默认导出的 `source`。

~~~ts
import { defineSource, http, settings, SourceError, storage, type SearchResult } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

const source = defineSource({
  async search(query: string) {
    const base = (await settings.get("apiBase")) ?? "https://example.test";
    const response = await http.fetch(`${base}/search?q=${encodeURIComponent(query)}`, { responseType: "json" });
    if (response.status === 401) {
      throw new SourceError("AUTH_REQUIRED", "请先登录", { pageId: "login" });
    }
    const data = response.json as { items: Array<{ id: number; title: string }> };
    await storage.set("lastQuery", query);
    return { items: data.items.map((item) => ({ id: String(item.id), title: item.title })) };
  },
});

it("读取设置、构造搜索请求并记录关键词", async () => {
  const host = createMockHost({
    settings: { apiBase: "https://fixture.example" },
    http: () => ({ json: { items: [{ id: 42, title: "示例作品" }] } }),
  });
  try {
    const result = await host.call<SearchResult>(source, "search", ["Blender"]);
    expect(result.items).toEqual([{ id: "42", title: "示例作品" }]);
    expect(host.http.requests).toMatchObject([
      { method: "GET", url: "https://fixture.example/search?q=Blender", responseType: "json" },
    ]);
    expect(host.storage.snapshot()).toEqual({ lastQuery: "Blender" });
  } finally {
    host.restore();
  }
});

it("把站点的 401 响应转换成登录请求", async () => {
  const host = createMockHost({ http: () => ({ status: 401, json: {} }) });
  try {
    await expect(host.call(source, "search", ["Blender"])).rejects.toMatchObject({
      code: "AUTH_REQUIRED",
      message: "请先登录",
      pageId: "login",
    });
  } finally {
    host.restore();
  }
});
~~~

- `createMockHost(options)` 安装当前 Node 环境的宿主桥接。每个用例创建自己的宿主，在 `finally` 或 `afterEach` 中调用 `restore()`。同一全局环境中的用例顺序运行。
- `host.call<T>(source, method, args)` 原样传参，保留 `this` 并等待异步结果。它会在该宿主首次执行插件业务方法前等待 `init()`，然后对业务结果做一次 JSON 序列化和反序列化，以模拟插件结果的传输边界。
- `settings`、`storage` 和 `secrets` 可指定独立初值。`settings` 中的值使用字符串，需要的默认值在用例中显式提供。

## 测试详情页按钮和自定义页面

在 `test/detail-actions.test.ts` 中验证详情声明的按钮、事件参数和返回结果。实际宿主使用固定的 `pageId = "detail"`，表单值为空对象，作品 ID 和可选的线路 ID 通过 `state` 回传。

~~~ts
import { defineSource, storage, type MediaDetail, type PageEvent, type PageResult } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

const source = defineSource({
  getDetail(id: string) {
    return {
      id,
      title: "示例作品",
      actions: [{ id: "remember", label: "记住作品" }, { id: "silent", label: "静默操作" }],
    };
  },
  async onPageEvent(pageId: string, event: PageEvent): Promise<PageResult> {
    if (pageId === "detail" && event.actionId === "remember") {
      await storage.set("rememberedMedia", event.state.mediaId);
      return { type: "toast", message: "已记录" };
    }
    return { type: "none" };
  },
});

it("按详情按钮提交作品上下文并处理两种结果", async () => {
  const host = createMockHost();
  try {
    const detail = await host.call<MediaDetail>(source, "getDetail", ["video-1"]);
    expect(detail.actions?.map((action) => action.id)).toEqual(["remember", "silent"]);

    const event: PageEvent = { actionId: "remember", values: {}, state: { mediaId: detail.id } };
    await expect(host.call<PageResult>(source, "onPageEvent", ["detail", event])).resolves.toEqual({
      type: "toast",
      message: "已记录",
    });
    await expect(host.call<PageResult>(source, "onPageEvent", [
      "detail", { ...event, actionId: "silent" },
    ])).resolves.toEqual({ type: "none" });
    expect(host.storage.snapshot()).toEqual({ rememberedMedia: "video-1" });
  } finally {
    host.restore();
  }
});
~~~

测试自定义页时，先用 `host.call<PageSpec>(source, "getPage", [pageId, args, { settings: {} }])` 取得页面，需要设置值时在第三个参数中提供字符串字典。然后将页面的 `id`、控件的 `actionId`、输入的 `values` 和 `page.state ?? {}` 交给 `onPageEvent`。测试验证码时可以依次断言请求验证、错误验证码返回 `update`、正确验证码返回 `close`，最后重新调用原业务方法。 [Simple 页面与登录用例](../examples/simple/test/pages.test.ts)

## 模拟输入和检查结果

| 能力 | 测试方法 |
| --- | --- |
| HTTP | `http(request)` 返回 `status`、`headers`、`json`、`text` 或 `body`。通过 `host.http.requests` 检查实际提交的 URL、方法、请求头和正文。用 `host.http.setHandler()` 切换同一会话的响应。 |
| Cookie | 在响应头设置 `Set-Cookie`，多个值可用字符串数组。用同一个宿主发起下一次请求，检查匹配的 Cookie 是否随请求发送。 |
| 设置、存储和凭据 | 用 `settings`、`storage`、`secrets` 提供初值。用 `host.storage.snapshot()` 检查写入，用 SDK 的 `secrets.get()` 读取测试凭据。 |
| 插件资源 | 用 `assets: { "目录/文件": Uint8Array }` 提供字节，插件调用 `assets.readBytes()`。也可以测试资源缺失。 |
| 加密、解压和文本编码 | 测试工具提供基于 Node.js 的实现，可断言散列、密文或解码后的结果。用 `native` 中的同名处理器替换实现以模拟特定故障。 |
| DOM 和 Protobuf | 在 `native` 中按方法名提供固定处理器，例如 `"dom.extract"`。处理器接收调用参数数组，适合断言 HTML、选择器和解析参数。 |
| WebSocket | `websocket(url, options)` 返回模拟连接。用 `next()` 依次交付消息和关闭事件，用 `send()` 检查插件发出的数据。 |
| 日志 | 插件通过 SDK 的 `log.info()` 等方法记录内容，测试读取 `host.log.entries`。 |

HTTP 处理器可以同步或异步返回响应，省略状态码时使用 200。用 `responseType: "json"` 读取 JSON，用 `"bytes"` 读取二进制。默认的 `"text"` 会把 JSON 响应作为文本交给插件。测试手动重定向时返回 30x 和 `Location`，测试跟随重定向时直接提供最终响应和 `finalUrl`。未提供 HTTP 处理器时会收到 `NETWORK`。 [宿主模拟用例](test/mock-host.test.ts)

建议分别覆盖正常数据、空结果、错误响应和插件状态变更。按你的插件功能补充清单校验、分页游标、播放线路、登录重试或实时连接。Node.js 测试用于确认插件契约与业务逻辑，真机测试用于确认宿主权限、页面交互和播放器行为。 [插件开发指南](../docs/PLUGIN_DEVELOPMENT.md)

## 运行仓库里的测试

在 Plugscape 仓库根目录执行。

~~~sh
pnpm install --frozen-lockfile
pnpm run build
pnpm --filter @plugscape/testing test
pnpm --filter @plugscape/example-simple test
~~~
