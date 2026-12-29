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
pnpm add '@plugscape/sdk@npm:@muedsa/plugscape-sdk@3.6.0'
pnpm add -D '@plugscape/testing@npm:@muedsa/plugscape-testing@3.6.0' vitest
~~~

把 `package.json` 中的 `scripts.test` 设为 `vitest run`。保存下面的示例后，在插件目录运行 `pnpm test`。

本文的静态设置校验、`manifest` 选项和 `maxResponseBytes` 示例需要 `sdk-v3.6.0` 之后的变更。可按[本地联调步骤](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md#使用工作区里的-sdk)使用同一提交构建的两个包。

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
- `host.call<T>(source, method, args)` 原样传参，保留 `this` 并等待异步结果。它会在同一模拟宿主首次调用该插件对象的业务方法前等待 `init()`，然后对业务结果做一次 JSON 序列化和反序列化，以模拟插件结果的传输边界。
- `settings`、`storage` 和 `secrets` 可指定独立初值。`settings` 的值使用字符串。省略 `manifest` 时，模拟宿主直接读取用例传入的 `settings`，没有提供的键返回 `null`。

## 校验清单设置

本节的 `validateManifestSettings` 和 `createMockHost({ manifest })` 需要使用当前仓库的构建产物或包含这两个接口的后续版本。已发布的 3.6.0 不包含这两个接口。

把解析后的 `plugin.json` 对象传给 `validateManifestSettings(manifest)`。它只检查静态 `settings`，返回按键索引的默认值字典。清单省略 `settings` 时返回 `{}`。出错时抛出带字段路径的 `TypeError`。建议和 [JSON Schema](https://github.com/muedsa/plugscape/blob/main/sdk/schema/plugin.schema.json) 一起使用，后者还会检查入口、版本等清单结构。

下面的示例可保存为 `test/settings.test.ts`。它演示了显式空字符串覆盖默认值，以及如何发现标签不同的重复键。

~~~ts
import { settings } from "@plugscape/sdk";
import { createMockHost, validateManifestSettings } from "@plugscape/testing";
import { expect, it } from "vitest";

const quality = {
  key: "quality", type: "select", label: "清晰度", default: "hd",
  options: [{ label: "自动", value: "" }, { label: "高清", value: "hd" }],
};
const manifest = {
  settings: [quality, { key: "preview", type: "switch", label: "展示预告" }],
};

it("已保存的空字符串仍表示用户选择了自动", async () => {
  expect(validateManifestSettings(manifest)).toEqual({ quality: "hd", preview: "false" });
  const host = createMockHost({ manifest, settings: { quality: "", removed: "old" } });
  try {
    expect(await settings.get("quality")).toBe("");
    expect(await settings.get("preview")).toBe("false");
    expect(await settings.get("removed")).toBeNull();
  } finally {
    host.restore();
  }
});

it("隐藏字段与可见字段不能共用一个键", () => {
  const duplicate = { key: "quality", type: "hidden", label: "旧清晰度" };
  expect(() => validateManifestSettings({ settings: [quality, duplicate] })).toThrow("settings[1].key");
});
~~~

传入 `manifest` 后，`createMockHost` 会在安装桥接前自动校验。只有已声明的键可以通过 `settings.get` 读取。用户保存的字符串优先，其次是清单的 `default`。省略 `default` 或填写 `null` 时，开关和复选框返回 `"false"`，多选返回 `"[]"`，其余类型返回 `""`。单选和多选的显式默认值都必须来自已声明的选项，多选值还要编码为不含重复项的 JSON 数组字符串。

`host.call` 按原样传递参数。测试 `getPage` 时，仍需在第三个参数中提供 `ctx.settings`。可用 `{ settings: { ...validateManifestSettings(manifest), quality: "" } }` 模拟已保存的清晰度。参见[完整清单与默认值规则](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_PAGES.md#静态设置的校验与默认值)。

## 页面、登录与详情动作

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

测试自定义页时，先用 `host.call<PageSpec>(source, "getPage", [pageId, args, { settings: {} }])` 取得页面，需要设置值时在第三个参数中提供字符串字典。然后将页面的 `id`、控件的 `actionId`、输入的 `values` 和 `page.state ?? {}` 交给 `onPageEvent`。

登录用例先断言原业务抛出 `AUTH_REQUIRED`、错误验证码返回 `update`，再用 `.resolves.toStrictEqual({ type: "close" })` 检查成功响应。最后显式重试原业务，确认插件已经保存凭据。模拟宿主不会自动执行 App 导航。普通 `openPage` 的子页关闭时，App 也不会给父页发送事件。 [Simple 页面与登录用例](https://github.com/muedsa/plugscape/blob/main/examples/simple/test/pages.test.ts)

## 模拟输入和检查结果

| 能力 | 测试方法 |
| --- | --- |
| HTTP | `http(request)` 返回 `status`、`headers`、`json`、`text` 或 `body`。通过 `host.http.requests` 检查实际提交的 URL、方法、请求头和正文。用 `host.http.setHandler()` 切换同一会话的响应。 |
| Cookie | 在响应头设置 `Set-Cookie`，多个值可用字符串数组。用同一个宿主发起下一次请求，检查匹配的 Cookie 是否随请求发送。 |
| 插件设置 | 用 `validateManifestSettings(manifest)` 检查清单设置。用 `createMockHost({ manifest, settings })` 验证 `settings.get()` 的默认值和用户覆盖值。 |
| 存储和凭据 | 用 `storage`、`secrets` 提供初值。用 `host.storage.snapshot()` 检查写入，用 SDK 的 `secrets.get()` 读取测试凭据。 |
| 插件资源 | 用 `assets: { "目录/文件": Uint8Array }` 提供字节，插件调用 `assets.readBytes()`。也可以测试资源缺失。 |
| 加密、解压和文本编码 | 测试工具提供基于 Node.js 的实现，可断言散列、密文或解码后的结果。用 `native` 中的同名处理器替换实现以模拟特定故障。 |
| 原始字节和 Protobuf 字段 | 内置 `bytes`、`Base64`、`binary.transform`、`protobuf.encodeRaw`、`decodeRaw`、`decodeRawBatch` 和 `extract`，可直接断言报文和提取结果。 |
| 播放清单、直播分包和校验 | 内置 `hls.parse`、`bytes.splitFrames`、`checksum.calculate`、`crypto.pbkdf2`。使用固定清单、分段报文和标准测试向量验证结果。 |
| DOM 和带描述集的 Protobuf | `dom.cleanTextBatch` 可直接调用。其他 DOM 查询和 `protobuf.load` 在 `native` 中提供固定处理器，例如 `"dom.extract"`。处理器接收调用参数数组，适合断言 HTML、选择器和解析参数。 |
| WebSocket | `websocket(url, options)` 返回模拟连接。用 `next()` 依次交付消息和关闭事件，用 `send()` 检查插件发出的数据。 |
| 日志 | 插件通过 SDK 的 `log.info()` 等方法记录内容，测试读取 `host.log.entries`。 |

HTTP 处理器可以同步或异步返回响应，省略状态码时使用 200。用 `responseType: "json"` 读取 JSON，用 `"bytes"` 读取二进制。默认的 `"text"` 会把 JSON 响应作为文本交给插件。测试手动重定向时返回 30x 和 `Location`，测试跟随重定向时直接提供最终响应和 `finalUrl`。未提供 HTTP 处理器时会收到 `NETWORK`。 [宿主模拟用例](https://github.com/muedsa/plugscape/blob/main/testing/test/mock-host.test.ts)

建议分别覆盖正常数据、空结果、错误响应和插件状态变更。按你的插件功能补充清单校验、分页游标、播放线路、登录重试或实时连接。Node.js 测试用于确认插件契约与业务逻辑，真机测试用于确认宿主权限、页面交互和播放器行为。 [插件开发指南](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md)

### 测试 Range 与响应上限

以下示例需要支持 `maxResponseBytes` 的 SDK 与测试包，`sdk-v3.6.0` 尚未提供。模拟宿主会在 `request.maxResponseBytes` 中提供本次请求的有效上限，默认 8 MiB。可以用同一个地址分别模拟返回一个字节和忽略 Range 的情况。模拟响应无需生成完整视频，只要声明超限的 `Content-Length` 即可。HEAD 和 304 响应只读取元数据。

~~~ts
import { http } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

it("只读取视频的第一个字节，拒绝超限的完整响应", async () => {
  const host = createMockHost({
    http: (request) => {
      expect(request.headers.Range).toBe("bytes=0-0");
      expect(request.maxResponseBytes).toBe(1024);
      return { status: 206, headers: { "Content-Range": "bytes 0-0/98765432" }, body: Uint8Array.of(42) };
    },
  });
  try {
    const probe = () => http.fetch("https://fixture.example/video", {
      headers: { Range: "bytes=0-0" }, responseType: "bytes", maxResponseBytes: 1024,
    });
    expect((await probe()).bytes).toEqual(Uint8Array.of(42));
    host.http.setHandler(() => ({ status: 200, headers: { "Content-Length": "98765432" } }));
    await expect(probe()).rejects.toMatchObject({ code: "PARSE" });
  } finally {
    host.restore();
  }
});
~~~

### 手动跳转、重复响应头和 Cookie

第一次响应模拟一次登录跳转，返回多个 `Set-Cookie`。第二次请求检查路径匹配的会话 Cookie，通过 `setHandler` 模拟同一会话里的响应变化。

~~~ts
import { cookies, http } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

it("保留首跳元数据，并把匹配的 Cookie 用于后续请求", async () => {
  const host = createMockHost({
    http: () => ({
      status: 302,
      headers: {
        Location: "/account",
        "Set-Cookie": ["session=test; Path=/; Secure", "prefs=hd; Path=/player; Secure"],
      },
    }),
  });
  try {
    const url = "https://fixture.example/login";
    const start = await http.fetch(url, {
      method: "POST",
      redirect: "manual",
      body: { kind: "form", fields: [["user", "test-user"]] },
    });
    expect(start.status).toBe(302);
    expect(start.finalUrl).toBe(url);
    expect(start.headerValues.location).toEqual(["/account"]);
    expect(start.headerValues["set-cookie"]).toHaveLength(2);
    expect(host.http.requests[0].body).toBe("user=test-user");
    expect(await cookies.get("https://fixture.example/account", "session")).toMatchObject({ value: "test" });

    host.http.setHandler((request) => {
      expect(request.headers.Cookie).toBe("session=test");
      return { json: { signedIn: true } };
    });
    await expect(http.fetch("https://fixture.example/account", { responseType: "json" })).resolves.toMatchObject({
      status: 200, json: { signedIn: true },
    });
  } finally {
    host.restore();
  }
});
~~~

### 原生字节运算与资源

模拟宿主可从资源 fixture 取得字节，使用 Node 的加密、压缩和文本实现检查结果。

~~~ts
import { assets, codec, compression, crypto } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

it("读取包内资源，并使用 gzip 和 SHA-256", async () => {
  const original = new TextEncoder().encode("abc");
  const host = createMockHost({ assets: { "assets/demo.txt": original } });
  try {
    const raw = await assets.readBytes("assets/demo.txt");
    const gz = await compression.compress("gzip", raw);
    const recovered = await compression.decompress("gzip", gz, { maxOutputBytes: 16 });
    expect(await codec.decodeText(recovered)).toBe("abc");
    expect(Buffer.from(await crypto.digest("SHA-256", recovered)).toString("hex")).toBe(
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
    );
    await expect(assets.readBytes("missing.txt")).rejects.toMatchObject({ code: "NOT_FOUND" });
  } finally {
    host.restore();
  }
});
~~~

### 批处理与大整数

测试超出 JS 安全范围的作品 ID 时，用 `text` 或 `body` 提供原始响应，防止构造 JS 对象时精度已丢失。建议使用 Node.js 24，以便解析器能读取原始数字的文本。

~~~ts
import { binary, dom, http } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

it("解析大整数 ID 并清洗标题", async () => {
  const text = '{"id":9007199254740993,"title":"<em>海贼</em>王"}';
  const host = createMockHost({ http: () => ({ text }) });
  try {
    const response = await http.fetch("https://example.test/detail", {
      responseType: "json", largeInteger: "string",
    });
    const item = response.json as { id: string; title: string };
    expect(item.id).toBe("9007199254740993");
    expect(await dom.cleanTextBatch([item.title])).toEqual(["海贼王"]);
    expect(await binary.transform(text, [
      { op: "encodeText" }, { op: "parseJson", largeInteger: "string" },
    ])).toEqual(item);
  } finally {
    host.restore();
  }
});
~~~

测试包使用 `node-html-parser` 与 `entities` 清洗 HTML，宿主使用 Jsoup，畸形 HTML 的容错可能有差异。批量对称加解密和连续处理复用测试包内置算法，包括旧协议 RC4。要模拟整批失败，请替换顶层方法，例如 `"binary.transform"`，单步 fixture 不会覆盖其内部操作。 [批量加解密、嵌套 Protobuf 与边界用例](https://github.com/muedsa/plugscape/blob/main/testing/test/processing.test.ts)

### HLS、分包、校验和口令派生

这些方法可直接通过 `createMockHost()` 调用，无需配置 `native`。测试清单时用 `finalUrl` 模拟重定向，测试二进制协议时刻意把一条报文拆成两段，再让下一段包含另一个完整包。以下例子可以保存为 `test/streaming.test.ts`。

~~~ts
import { bytes, checksum, codec, crypto, hls, http } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

it("重定向后的清单和跨消息的二进制包", async () => {
  const host = createMockHost({
    http: () => ({
      finalUrl: "https://cdn.example/room/master.m3u8",
      text: '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS="avc1,mp4a"\nlow/index.m3u8',
    }),
  });
  try {
    const response = await http.fetch("https://api.example/play");
    const list = await hls.parse(response.text, { baseUrl: response.finalUrl });
    if (list.type !== "master") throw new Error("应返回主清单");
    expect(list.variants[0].url).toBe("https://cdn.example/room/low/index.m3u8");
    expect(list.variants[0].codecs).toEqual(["avc1", "mp4a"]);
    expect(host.http.requests).toHaveLength(1);

    const options = { lengthType: "uint16", headerSize: 2 } as const;
    const first = await bytes.splitFrames(Uint8Array.of(0, 4, 65), options);
    expect(first.frames).toHaveLength(0);
    const input = await bytes.concat([first.remaining, Uint8Array.of(66, 0, 3, 67)]);
    const second = await bytes.splitFrames(input, options);
    expect(second.frames.map(frame => Array.from(frame.body))).toEqual([[65, 66], [67]]);
    expect(second.remaining).toHaveLength(0);
    await expect(bytes.splitFrames(Uint8Array.of(0, 1), options)).rejects.toMatchObject({ code: "PARSE" });
  } finally {
    host.restore();
  }
});

it("用已知向量校验原始字节和 PBKDF2", async () => {
  const host = createMockHost();
  try {
    const data = await codec.encodeText("123456789");
    expect(await checksum.calculate("CRC32", data)).toBe(0xcbf43926);
    expect(await checksum.calculate("Adler32", data)).toBe(0x091e01de);
    // 固定口令、盐和低迭代次数仅用于验证测试向量。
    const key = await crypto.pbkdf2("SHA-256", await codec.encodeText("password"), {
      salt: await codec.encodeText("salt"), iterations: 2, length: 32,
    });
    expect(Buffer.from(key).toString("hex")).toBe("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43");
  } finally {
    host.restore();
  }
});
~~~

建议再覆盖不同截断位置、长度异常、直播窗口更新和缺少音轨 URI。测试包通过 Node 的 URL 解析器补全地址，App 使用 OkHttp。遇到非标准地址或签名针对特定转义形式的站点，应在目标 App 上核验最终 URL。[更多边界用例](https://github.com/muedsa/plugscape/blob/main/testing/test/streaming.test.ts)

### 密钥协商与二进制协议

`createMockHost()` 内置 P-256 ECDH、HKDF-SHA256 和 ChaCha20-Poly1305。下面用本地的两对临时密钥验证双方能解开同一个包，再检查传输中修改一个字节时能否拒绝解密。

~~~ts
import { bytes, crypto, protobuf } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

it("协商临时密钥、传输大整数 ID 并校验密文", async () => {
  const host = createMockHost();
  try {
    const a = await crypto.generateEcdhKeyPair("P-256");
    const b = await crypto.generateEcdhKeyPair("P-256");
    const kdf = { length: 32, info: Uint8Array.of(1) };
    const keyA = await crypto.hkdf("SHA-256", await crypto.ecdh("P-256", a.privateKey, b.publicKey), kdf);
    const keyB = await crypto.hkdf("SHA-256", await crypto.ecdh("P-256", b.privateKey, a.publicKey), kdf);
    const fields = [{ field: 1, type: "varint", value: "9007199254740993" }] as const;
    const payload = await protobuf.encodeRaw(fields);
    const nonce = await crypto.randomBytes(12);
    const options = { name: "ChaCha20-Poly1305", nonce } as const;
    const frame = await bytes.concat([nonce, await crypto.encrypt(options, keyA, payload)]);
    const read = () => crypto.decrypt({ ...options, nonce: frame.subarray(0, 12) }, keyB, frame.subarray(12));
    expect(await protobuf.decodeRaw(await read())).toEqual(fields);
    frame[12] ^= 1;
    await expect(read()).rejects.toMatchObject({ code: "CRYPTO_FAILED" });
  } finally {
    host.restore();
  }
});
~~~

协议迁移时建议用已知报文核对编码结果。可参考 [标准测试向量、原始字段和字节操作](https://github.com/muedsa/plugscape/blob/main/testing/test/protocol.test.ts)。

### RSA 签名与验签

`createMockHost()` 默认使用 Node 的 `crypto`，支持 HMAC-MD5、AES-CBC / ECB 的五种填充、RSA-OAEP、PKCS#1 v1.5 公钥加密，以及 PSS 和 PKCS#1 v1.5 签名验签。无需手写桩函数。建议在测试中临时生成密钥，用独立的验签调用核对摘要和盐长度。

旧协议的 `crypto.rsaDecryptPkcs1v15(privateKey, ciphertext)` 使用 Node 的单块私钥解密。若当前 Node 或 OpenSSL 禁用了这种解密方式，测试宿主返回 `CAPABILITY_MISSING`，可用 `native` 注入固定的 `"crypto.rsaDecryptPkcs1v15"` 处理器。部分实现对非法填充会返回替代字节，建议单独测试业务完整性校验。 [密钥格式与旧协议风险](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#rsa-旧协议加解密)

~~~ts
import { constants, generateKeyPairSync, verify } from "node:crypto";
import { crypto } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";

it("使用 PKCS#1 密钥签名，验证 PSS 默认盐长与篡改处理", async () => {
  const { publicKey, privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const privatePem = privateKey.export({ format: "pem", type: "pkcs1" }).toString();
  const publicDer = publicKey.export({ format: "der", type: "pkcs1" });
  const body = new TextEncoder().encode("episode=3");
  const options = { padding: "pss", hash: "SHA-256" } as const;
  const host = createMockHost();
  try {
    const signature = await crypto.rsaSign(options, privatePem, body);
    expect(verify("sha256", body, {
      key: publicKey, padding: constants.RSA_PKCS1_PSS_PADDING, saltLength: 32,
    }, signature)).toBe(true);
    expect(await crypto.rsaVerify(options, publicDer, body, signature)).toBe(true);
    body[0] ^= 1;
    expect(await crypto.rsaVerify(options, publicDer, body, signature)).toBe(false);
  } finally {
    host.restore();
  }
});
~~~

RSA-OAEP 的 `mgf1Hash` 与 `hash` 不同时，App 支持分别指定，Node 的内置接口只接受一种摘要。此时测试宿主返回 `CAPABILITY_MISSING`，可以通过 `native` 提供对应的测试数据。更多边界用例见 [加密测试](https://github.com/muedsa/plugscape/blob/main/testing/test/crypto.test.ts)。

### DOM 和 Protobuf fixture

`native` 的键是 SDK 发送给宿主的方法名，值接收参数数组。模拟 DOM 结果可以检查 HTML 与查询。模拟 Protobuf 句柄可以检查描述集、消息名、字节和 `close()` 调用。

~~~ts
import { assets, dom, protobuf, type DomQueries } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it, vi } from "vitest";

it("用固定结果验证 DOM 查询与 Protobuf 描述集调用", async () => {
  const descriptor = new Uint8Array([1, 2]);
  const packet = new Uint8Array([3, 4]);
  const type = "plugscape.demo.MediaPacket";
  const close = vi.fn();
  const queries = { works: { select: ".work", fields: { title: { read: "text" } } } } satisfies DomQueries;
  const host = createMockHost({
    assets: { "assets/media.protoset": descriptor },
    native: {
      "dom.extract": ([html, query, options]) => {
        expect(html).toContain("class=\"work\"");
        expect(query).toEqual(queries);
        expect(options).toMatchObject({ mode: "html" });
        return { works: [{ title: "示例" }] };
      },
      "protobuf.load": ([bytes]) => {
        expect(bytes).toEqual(descriptor);
        return 1;
      },
      "protobuf.encode": ([id, messageType, value]) => {
        expect([id, messageType, value]).toEqual([1, type, { media_id: "9007199254740993" }]);
        return packet;
      },
      "protobuf.decode": ([id, messageType, bytes]) => {
        expect([id, messageType, bytes]).toEqual([1, type, packet]);
        return { media_id: "9007199254740993" };
      },
      "protobuf.close": ([id]) => close(id),
    },
  });
  try {
    const result = await dom.extract('<b class="work">示例</b>', queries, { mode: "html" });
    expect(result.works).toEqual([{ title: "示例" }]);

    const schema = await protobuf.load(await assets.readBytes("assets/media.protoset"));
    try {
      const data = await schema.encode(type, { media_id: "9007199254740993" });
      expect(await schema.decode(type, data)).toEqual({ media_id: "9007199254740993" });
    } finally {
      await schema.close();
    }
    expect(close).toHaveBeenCalledWith(1);
  } finally {
    host.restore();
  }
});
~~~

示例字节由 fixture 解释。实际 DOM 查询或带描述集的 Protobuf 解析结果可以在 App 或 Kotlin 宿主测试中验证。原始字段接口无需注入处理器。Node 默认编解码器的平台差异可用 `native` 覆盖，再在目标宿主验证。 [原生实现测试](https://github.com/muedsa/plugscape/blob/main/plugin-runtime/src/jvmTest/kotlin/com/muedsa/plugscape/plugin/runtime/PluginNativeBridgeTest.kt)

### WebSocket

`websocket` 接收连接地址和选项，返回 `next`、可选的 `send` 和 `close`。每次拉取交付一个事件。让客户端读完关闭事件再还原模拟宿主。模拟连接按需返回事件，无法复现 OkHttp 接收队列溢出或 CIO 的挂起等待。验证突发消息与慢处理器时，请使用[宿主回环测试](https://github.com/muedsa/plugscape/blob/main/plugin-runtime/src/jvmTest/kotlin/com/muedsa/plugscape/plugin/runtime/content/PluginContentServiceTest.kt)。 [实际队列和消息限制](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_HOST_API.md#websocket-实时消息)

~~~ts
import { ws } from "@plugscape/sdk";
import { createMockHost, type MockWebSocketEvent } from "@plugscape/testing";
import { expect, it } from "vitest";

it("测试订阅、二进制帧和服务端关闭", async () => {
  const events: MockWebSocketEvent[] = [
    { type: "message", data: "ready" },
    { type: "message", data: new Uint8Array([1, 2]) },
    { type: "close", code: 1000, reason: "finished" },
  ];
  const sent: Array<string | Uint8Array> = [];
  const host = createMockHost({
    websocket(url, options) {
      expect(url).toBe("wss://fixture.example/events");
      expect(options.protocols).toEqual(["media-v1"]);
      return {
        next: () => events.shift() ?? { type: "close", code: 1000, reason: "end of fixture" },
        send: (value) => { sent.push(value); },
      };
    },
  });
  try {
    const socket = await ws.connect("wss://fixture.example/events", { protocols: ["media-v1"] });
    await socket.send("subscribe");
    const received: Array<string | Uint8Array> = [];
    const close = await new Promise<{ code: number; reason: string }>((resolve, reject) => {
      socket.onMessage((data) => { received.push(data); });
      socket.onError((message) => reject(new Error(message)));
      socket.onClose((code, reason) => resolve({ code, reason }));
    });
    expect(sent).toEqual(["subscribe"]);
    expect(received).toEqual(["ready", new Uint8Array([1, 2])]);
    expect(close).toEqual({ code: 1000, reason: "finished" });
  } finally {
    host.restore();
  }
});
~~~

实时弹幕回调还可以直接测试。如果订阅依赖初始化状态，先在独立的模拟宿主中调用 `await source.init?.()`，再手动调用 `getDanmakuStream(episode, emit)`，把 `emit` 换成 `vi.fn()` 验证批次，最后调用清理函数。若使用定时器，可用 `vi.useFakeTimers()` 推进时间。普通 `host.call` 会对结果进行 JSON 往返，实时清理函数应直接取得。 [Simple 弹幕测试](https://github.com/muedsa/plugscape/blob/main/examples/simple/test/plugin.test.ts)

### 测试边界

`createMockHost` 验证 JS 契约和调用顺序，无需启动 App。它不会执行清单权限校验、播放器、页面导航、宿主脚本预算或真实重定向网络请求。认证导航用一系列调用测试，TV 焦点、凭据持久化和实播需要在 App 中验证。 [安装到 App](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_INSTALL.md)

## 运行仓库里的测试

在 Plugscape 仓库根目录执行。

~~~sh
pnpm install --frozen-lockfile
pnpm run build
pnpm --filter @plugscape/testing test
pnpm --filter @plugscape/example-simple test
~~~
