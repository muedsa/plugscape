# 插件宿主 API

这些 API 从 `@plugscape/sdk` 导入，由 Plugscape 在插件会话中执行。代码中的 `example.test` 地址是测试用占位地址，接入站点时换成实际服务。插件测试可通过固定响应覆盖请求和数据状态。 [测试工具](../testing/README.md)

| API | 清单声明 | 用途 |
| --- | --- | --- |
| `http.fetch`、`http.fetchDom` | `network` | HTTP 正文、元数据及 DOM 提取 |
| `cookies`、`ws` | `network` | 插件自己的 Cookie 仓库和 WebSocket |
| `storage` | `storage` | JSON 数据和小型缓存 |
| `secrets` | `secrets` | 按插件加密保存的字符串凭据 |
| `settings`、`log` | 无额外权限 | 读取清单设置，写应用日志 |
| `dom`、`json`、`hls`、`codec`、`bytes`、`binary`、`checksum`、`crypto`、`compression`、`assets`、`protobuf` | 无额外权限 | 原生解析、字节处理、加解密和读取随包资源 |

可以在插件清单填写 `"permissions": ["network", "storage", "secrets"]`。缺少权限的调用会抛出 `PERMISSION_DENIED`。页面入口和 `PageResult` 的用法见[交互页面](PLUGIN_PAGES.md)，本地数据处理见[原生数据 API](PLUGIN_NATIVE_API.md)。

## 基础 JavaScript 能力

插件会话提供 `URL`、`URLSearchParams`、UTF-8 的 `TextEncoder` 和 `TextDecoder`、Base64、定时器、`queueMicrotask`、`structuredClone`、`performance` 和 `console`。这些全局对象由 JS 宿主模块提供。`window` 和 `self` 指向 `globalThis`，处理网页内容请用 `dom` 或 `http.fetchDom`。 [会话接线](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginSession.kt)

~~~ts
export function searchUrl(base: string, keyword: string, page: number): string {
  const url = new URL("/search", base);
  url.search = new URLSearchParams({ keyword, page: String(page) }).toString();
  return url.href;
}

export function encodeBase64(text: string): string {
  const bytes = new TextEncoder().encode(text);
  return btoa(Array.from(bytes, (byte) => String.fromCharCode(byte)).join(""));
}

export function decodeBase64(encoded: string): string {
  const bytes = Uint8Array.from(atob(encoded), (char) => char.charCodeAt(0));
  return new TextDecoder().decode(bytes);
}

export function delayNotification(ms: number, notify: () => void): () => void {
  const timer = setTimeout(notify, ms);
  return () => clearTimeout(timer);
}

export function reportAfterCopy(items: string[]) {
  const start = performance.now();
  const values = structuredClone(items);
  queueMicrotask(() => console.info("处理条数", values.length, "耗时毫秒", performance.now() - start));
  return values;
}
~~~

`btoa`、`atob` 转换的是单字节字符串，中文和其它 Unicode 文本先编码成 UTF-8 字节。`setInterval` 和 `clearInterval` 的用法见[实时弹幕](PLUGIN_CONTENT.md#自定义静态与实时弹幕)。其它字符集和批量字节操作见[原生文本编码](PLUGIN_NATIVE_API.md#文本编码与压缩)。

## HTTP 请求

`http.fetch(url, options?)` 返回 Promise。`url` 支持 HTTP 和 HTTPS，`options` 可配置下列行为。

| 选项 | 行为与示例 |
| --- | --- |
| `method` | 默认为 `"GET"`，可用 `"POST"` 等 |
| `headers` | 请求头字典，如 `{ Accept: "application/json" }` |
| `body` | 字符串、`Uint8Array`、`{ kind: "json", value }` 或 `{ kind: "form", fields }`。结构化正文在未显式指定 `Content-Type` 时自动填写 |
| `timeoutMs` | 单次 HTTP 请求的超时，默认 `20000`，单位毫秒 |
| `maxResponseBytes` | 本次响应正文的字节上限，取 `1` 到 `8_388_608` 之间的整数，默认 8 MiB。无效值会在发送请求前抛出 `INVALID_ARGUMENT` |
| `redirect` | `"follow"` 默认跟随，`"manual"` 返回首跳 |
| `responseType` | `"text"`（默认）、`"json"` 或 `"bytes"`，分别只返回对应的正文字段 |
| `largeInteger` | JSON 响应默认使用 `"number"`。指定 `"string"` 后，超过 JS 安全范围的十进制整数保留为字符串，避免视频 ID 被舍入。详见 [JSON 大整数](PLUGIN_NATIVE_API.md#json-大整数) |
| `charset` | 文本和 JSON 默认 `"utf-8"`。可用 `"auto"` 按 BOM 与响应头识别，或指定 `"gb18030"` 等支持值 |
| `ipFamily` | 默认为 `"auto"`，`"ipv4"` 只使用 IPv4 地址 |

每种响应都带 `status`、`finalUrl`、`headers` 和 `headerValues`。`headers` 将同名多值以逗号合并，`headerValues` 使用小写键保留原始的值数组。希望读取多个 `Set-Cookie` 时用 `response.headerValues["set-cookie"]`。宿主会在返回前按选定的 `responseType` 处理正文，例如 JSON 在请求完成时已解析，其他正文字段不会随访问懒加载。异常 HTTP 状态仍提供响应，前提是正文可按所选类型读出。JSON 格式无法解析时会抛出 `PARSE`。

媒体文件应把地址交给播放器。执行单次 SDK 请求的超时与 App 插件执行预算独立，插件业务调用需要在两者可用的时间内完成。 [HTTP 客户端](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginHttpClient.kt)

### HEAD、Range 与响应大小限制

`HEAD` 和 `Range` 通过标准方法和请求头传入。单次请求上限 `maxResponseBytes` 需要 `sdk-v3.6.0` 之后的 SDK 类型、测试工具和支持该选项的 App。仅更新类型声明无法让旧宿主执行上限。 [本地联调](PLUGIN_DEVELOPMENT.md#使用工作区里的-sdk)

只想获取资源大小或最终地址时，可用 `method: "HEAD"`，读取 `response.headerValues["content-length"]?.[0]` 和 `response.finalUrl`。HEAD 和 304 没有响应正文，资源总大小可以超过 `maxResponseBytes`。服务端可能不支持 HEAD，也可能省略 `Accept-Ranges`，需要确认能否分段读取时可以发送一次 GET 探测。

下面只请求第一个字节，并把响应正文限制为 1 KiB，给服务器的短错误提示留出空间。服务端忽略 Range 时，短响应仍可检查状态码，大响应会触发 `SourceError`。

~~~ts
import { http, SourceError } from "@plugscape/sdk";

export async function probeRange(url: string) {
  try {
    const response = await http.fetch(url, {
      headers: { Range: "bytes=0-0", "Accept-Encoding": "identity" },
      responseType: "bytes",
      maxResponseBytes: 1024,
      timeoutMs: 5000,
    });
    const range = response.headerValues["content-range"]?.[0] ?? "";
    if (response.status === 206 && response.bytes.length === 1 && /^bytes 0-0\/(\d+|\*)$/i.test(range)) {
      return "supported";
    }
    if (response.status === 200) return "ignored";
    if (response.status === 416) return "unsatisfiable";
    return "unknown";
  } catch (error) {
    // 此处按 bytes 接收，无需解析 JSON。无法从超限异常推断具体 HTTP 状态。
    if (error instanceof SourceError && error.code === "PARSE") return "too-large";
    throw error;
  }
}
~~~

`Range` 决定向服务器请求哪个区间，`maxResponseBytes` 只限制宿主读取的正文。宿主会先检查 `Content-Length`，再按实际字节数检查未知长度或分块传输的响应。超限时抛出 `PARSE`，不返回截断内容。只要正文没有超限，`416` 等 HTTP 状态仍正常返回。请求 `206` 部分内容时，`Content-Range` 中的资源总大小不计入上限。

上限在文本解码、JSON 和 DOM 解析前生效。例如 `http.fetchDom(url, { request: { maxResponseBytes: 256 * 1024 } })` 将 HTML 正文限制为 256 KiB。原生桥仍对包含响应头等元数据的完整返回值执行独立的[大小限制](PLUGIN_NATIVE_API.md)。

### JSON、文本、字节与表单

下面三个方法演示怎样准备请求、检查响应和读取各正文字段。表单数组可以为相同字段名提供多个值。

~~~ts
import { http, SourceError, type MediaSummary } from "@plugscape/sdk";

export async function searchSite(base: string, keyword: string): Promise<MediaSummary[]> {
  const response = await http.fetch(base + "/search", {
    method: "POST",
    headers: { Accept: "application/json" },
    body: { kind: "json", value: { keyword, page: 1 } },
    responseType: "json",
    largeInteger: "string",
    timeoutMs: 10_000,
  });
  if (response.status < 200 || response.status >= 300) {
    throw new SourceError("NETWORK", "搜索请求失败（HTTP " + response.status + "）");
  }
  const data = response.json as { items?: Array<{ id: string | number; title?: string }> } | null;
  if (!Array.isArray(data?.items)) throw new SourceError("PARSE", "响应缺少作品列表");
  return data.items.flatMap((item) => item?.id != null && typeof item.title === "string"
    ? [{ id: String(item.id), title: item.title }]
    : []);
}

export async function submitFilters(base: string): Promise<string> {
  const response = await http.fetch(base + "/filter", {
    method: "POST",
    body: { kind: "form", fields: [["tag", "科幻"], ["tag", "动画"], ["page", "1"]] },
    charset: "auto",
    ipFamily: "ipv4",
  });
  if (response.status !== 200) throw new SourceError("NETWORK", "无法读取筛选结果");
  return response.text;
}

export async function requestBinaryPacket(base: string, packet: Uint8Array): Promise<Uint8Array> {
  const response = await http.fetch(base + "/packet", {
    method: "POST",
    headers: { "Content-Type": "application/octet-stream" },
    body: packet,
    responseType: "bytes",
  });
  if (response.status !== 200) throw new SourceError("NETWORK", "二进制请求失败");
  return response.bytes;
}
~~~

如果站点可能返回 HTML 验证页，优先使用 `responseType: "text"`，检查响应状态和正文后再选择解析，让插件能先识别认证错误。`fetchDom` 可直接取得原生 DOM 提取结果，也可以打开需手动关闭的文档。 [解析 HTML 与 XML](PLUGIN_NATIVE_API.md#dom-解析)

### 手动重定向

`redirect: "manual"` 适用于先检查跳转位置或处理登录的首跳。宿主照常接受首跳的 Cookie。`finalUrl` 仍为首跳地址。从 `Location` 提取地址后，插件可以按业务需要处理跳转。自动模式返回最终地址。

~~~ts
import { cookies, http, SourceError } from "@plugscape/sdk";

export async function readLoginRedirect(loginUrl: string) {
  const first = await http.fetch(loginUrl, { redirect: "manual", responseType: "text" });
  const location = first.headerValues.location?.[0] ?? null;
  if (first.status < 300 || first.status >= 400 || location === null) {
    throw new SourceError("PARSE", "登录服务没有返回预期的跳转地址");
  }
  const session = await cookies.get(first.finalUrl, "session");
  return { location, status: first.status, hasSessionCookie: session !== null };
}
~~~

`Location` 可以是相对地址。后续请求应以 `finalUrl` 为基准解析，并确认目标属于服务的预期范围。普通 HTTP 调用的 Cookie 仓库会按当前请求地址重新匹配。

### 自定义缓存与条件请求

宿主 HTTP API 没有插件可配置的缓存选项。可用 `storage` 保存小型 API 响应，并用 `If-None-Match` 或服务提供的缓存规则控制刷新。使用 `text` 获取 `304`，该状态通常没有 JSON 正文。下面用 TTL 和 ETag 给一份公共数据加缓存。

~~~ts
import { http, SourceError, storage } from "@plugscape/sdk";

type CacheEntry = { data: string; expiresAt: number; etag: string | null };

export async function getCachedText(url: string, variant: string): Promise<string> {
  const key = "public-text:" + variant + ":" + url;
  const previous = await storage.get<CacheEntry>(key);
  if (previous && previous.expiresAt > Date.now()) return previous.data;

  const headers: Record<string, string> = {};
  if (previous?.etag) headers["If-None-Match"] = previous.etag;
  const response = await http.fetch(url, { headers });
  const expiresAt = Date.now() + 5 * 60 * 1000;

  if (response.status === 304 && previous) {
    await storage.set(key, { ...previous, expiresAt });
    return previous.data;
  }
  if (response.status !== 200) throw new SourceError("NETWORK", "缓存刷新失败");
  await storage.set(key, {
    data: response.text,
    etag: response.headerValues.etag?.[0] ?? null,
    expiresAt,
  });
  return response.text;
}
~~~

这个缓存只用于公开且体积较小的数据。需要凭据的缓存按账户隔离，退出登录时清理相应记录。签名播放地址通常有较短的有效期，应在取流时按需解析。

## Cookie 仓库

`http.fetch` 与 `http.fetchDom` 自动读取并写入当前插件的 Cookie 仓库。宿主按域、路径、Secure 属性和有效期匹配，接受服务端 `Set-Cookie` 时写入加密存储。多个业务会话共用当前插件的 Cookie。相同名称的匹配项更具体的路径优先。请求显式传入的 `Cookie` 中同名项覆盖自动值，其余匹配项仍可随请求携带。显式覆盖只用于与初始地址协议、主机、端口相同的请求，保存 Cookie 使用 `cookies.set`。

| 方法 | 参数与返回 |
| --- | --- |
| `cookies.list(url)` | 所有与目标 URL 匹配的 `PluginCookie[]` |
| `cookies.get(url, name)` | 最具体的同名 Cookie，找不到返回 `null` |
| `cookies.set(url, cookie)` | 写入 `CookieInput` 对象或单条 `Set-Cookie` 字符串，`expiresAt` 是 Unix 毫秒 |
| `cookies.remove(url, { name, domain?, path? })` | 删除与目标、名称和可选条件匹配的条目，返回删除数量 |
| `cookies.clear()` | 清空当前插件的 Cookie，返回删除数量 |
| `cookies.header(url)` | 按目标地址生成 `Cookie` 请求头字符串，无匹配时返回 `null` |

下面的函数给目标域设置演示偏好，查询可见范围，然后删除其中一项。

~~~ts
import { cookies } from "@plugscape/sdk";

export async function setSitePreferences(base: string) {
  const target = base + "/media/list";
  await cookies.set(target, { name: "quality", value: "720p", path: "/media", secure: true });
  await cookies.set(target, "lang=zh; Path=/; Secure");
  const preference = await cookies.get(target, "quality");
  const names = (await cookies.list(target)).map((entry) => entry.name);
  const removed = await cookies.remove(target, { name: "quality", path: "/media" });
  return { preference: preference?.value ?? null, names, removed };
}

export async function clearSiteCookies(): Promise<number> {
  return cookies.clear();
}
~~~

App 的 Cookie 变更按插件持久化在 `plugin-data/cookies/`，文件名用插件 ID 的 SHA-256 表示。目录在产生需要写入的变化时才建立。Windows 使用当前用户的 DPAPI 保护，Android 使用 Keystore，其他桌面系统用本地加密密钥。 [Cookie 仓库](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/storage/PluginCookiesStorage.kt) · [本地数据](DESIGN.md#本地数据)

### 把 Cookie 交给播放器

播放器有独立的网络请求。取流时按已知的可信媒体域分别构造头，Cookie 用真实播放 URL 匹配。独立音轨或备用地址也各自调用此逻辑。播放器只将 `Cookie`、`Authorization` 发往各自入口的同源地址。跳转到其他域或加载跨域分片时，不会转交这两个头。

~~~ts
import { cookies, type PlaybackDescriptor } from "@plugscape/sdk";

export async function authenticatedPlayback(mp4Url: string, detailUrl: string): Promise<PlaybackDescriptor> {
  const cookie = await cookies.header(mp4Url);
  const headers: Record<string, string> = { Referer: detailUrl };
  if (cookie) headers.Cookie = cookie;
  return { url: mp4Url, kind: "mp4", headers };
}
~~~

媒体卡片图像也由宿主单独请求。可通过 `Image.headers` 指定图片请求所需的 `Referer` 等信息。请勿假定图片请求会共享插件 Cookie。 [音视频分轨与备用地址](PLUGIN_CONTENT.md#带请求头的音视频分轨)

## 设置、普通存储与凭据

- `settings.get(key)` 读取 `plugin.json` 已声明的用户设置。结果是 `string | null`，将数字、开关、多选转换为业务需要的类型。自动保存与自定义设置页有各自的提交流程。 [清单设置](PLUGIN_PAGES.md#清单设置与自动保存)
- `storage.get<T>(key)`、`storage.set(key, value)`、`storage.keys()`、`storage.delete(key)` 面向普通 JSON 数据。泛型只提供类型提示。读取缺失值或保存的 `null` 均返回 `null`。
- `secrets.get(key)`、`secrets.set(key, value)`、`secrets.delete(key)` 操作加密的字符串存储。复合凭据可自行做 JSON 编码，读出后验证结构。插件重新加载时凭据可以继续使用。卸载插件会清理其数据。

下面的代码可在业务入口初始化，读取清单里的 `showPreview`、`pageSize` 和 `formats`，并展示普通记录和凭据的完整读写流程。

~~~ts
import { cookies, secrets, settings, storage } from "@plugscape/sdk";

export async function readPreferences() {
  const showPreview = (await settings.get("showPreview")) === "true";
  const size = Number(await settings.get("pageSize"));
  const pageSize = Number.isInteger(size) && size >= 1 && size <= 50 ? size : 20;
  let formats: string[] = [];
  try {
    const decoded: unknown = JSON.parse((await settings.get("formats")) ?? "[]");
    if (Array.isArray(decoded)) formats = decoded.filter((item): item is string => typeof item === "string");
  } catch {
    // 设置无效时使用空集合，由业务按站点默认格式查询。
  }
  return { showPreview, pageSize, formats };
}

export async function addRecentKeyword(keyword: string): Promise<string[]> {
  const previous = await storage.get<string[]>("recentSearches") ?? [];
  const recent = [keyword, ...previous.filter((item) => item !== keyword)].slice(0, 10);
  await storage.set("recentSearches", recent);
  return recent;
}

export async function clearRecentSearches() {
  if ((await storage.keys()).includes("recentSearches")) await storage.delete("recentSearches");
}

export async function saveSession(accessToken: string) {
  await secrets.set("accessToken", accessToken);
}

export async function authorization(): Promise<Record<string, string>> {
  const token = await secrets.get("accessToken");
  return token ? { Authorization: "Bearer " + token } : {};
}

export async function signOut() {
  await secrets.delete("accessToken");
  await cookies.clear();
}
~~~

## WebSocket 实时消息

`ws.connect(url, options?)` 支持 `ws://` 和 `wss://`。`headers` 指定握手时的请求头，`protocols` 是子协议列表，握手超时 `timeoutMs` 默认为 20,000 毫秒，`ipFamily` 可用 `auto` 或 `ipv4`。连接句柄提供 `send(string | Uint8Array)`、`close(code?, reason?)`，以及注册消息、关闭和错误回调的 `onMessage`、`onClose`、`onError`。

三种回调各接收一个处理器，重复注册同种回调会替换原处理器，注册会返回解除函数。`onMessage` 可以异步处理，完成后宿主才交给它下一条。注册任一回调即开始读取，建议先同步注册 `onMessage`，再注册其他回调并发送订阅。关闭码默认为 1000，关闭原因的 UTF-8 编码最多 123 字节。会话结束也会回收连接。

下面的函数可作为 `getDanmakuStream` 注册。剧集的 `extras` 提供 `socketUrl` 和 `roomId`，并声明 `danmaku: { type: "custom", stream: true }`。服务应按示例协议接收订阅消息并发送带 `text` 的 JSON 文本或 UTF-8 二进制帧。

~~~ts
import { codec, log, SourceError, ws, type Episode, type LiveDanmakuComment } from "@plugscape/sdk";

export async function getDanmakuStream(
  episode: Episode,
  emit: (comments: LiveDanmakuComment[]) => void,
): Promise<() => Promise<void>> {
  const url = episode.extras?.socketUrl;
  const room = episode.extras?.roomId;
  if (!url || !room) throw new SourceError("NOT_FOUND", "剧集缺少实时弹幕房间");
  const socket = await ws.connect(url, { timeoutMs: 8_000 });
  const offMessage = socket.onMessage(async (data) => {
    try {
      const message = typeof data === "string" ? data : await codec.decodeText(data, "utf-8");
      const item = JSON.parse(message) as { text?: unknown } | null;
      if (typeof item?.text === "string" && item.text.trim()) emit([{ text: item.text, mode: "scroll" }]);
    } catch {
      log.warn("收到无法解析的弹幕消息");
    }
  });
  const offError = socket.onError(() => log.warn("弹幕连接异常"));
  const offClose = socket.onClose((code) => log.info("弹幕连接关闭", { code }));

  async function cleanup() {
    offMessage();
    offError();
    offClose();
    await socket.close(1000, "playback ended");
  }

  try {
    await socket.send(JSON.stringify({ type: "subscribe", room }));
  } catch (error) {
    await cleanup().catch(() => undefined);
    throw error;
  }
  return cleanup;
}
~~~

每个插件会话最多同时打开 8 条连接。宿主根据创建连接的会话选择客户端，连接队列按帧计数，与单条消息的字节上限分开计算。

| 连接场景 | 接收容量 | 发送容量 | 队列满时的行为 |
| --- | ---: | ---: | --- |
| 普通业务会话，默认使用 OkHttp | 16 | 4 | 接收队列满时 `CLOSE`，连接结束并报告错误。发送时等待可用空间 |
| `getDanmakuStream` 独立会话，提供专用 CIO 客户端时 | 256 | 16 | 收发均为 `SUSPEND`，对应方向等待队列腾出空间 |
| 实时会话未提供专用客户端工厂时 | 16 | 4 | 回退到普通客户端，接收溢出仍会关闭连接 |

单条文本消息按 UTF-8 字节、二进制消息按原始字节计算，上限均为 8 MiB。发送超限会拒绝本次 `send()`。接收超限或消息处理器抛错时，SDK 会结束连接并通知 `onError`。请等待 `send()` 完成，避免在处理器中堆积异步任务。网络层按序交付后，屏幕能否显示所有弹幕还取决于[实时弹幕队列与轨道](PLUGIN_CONTENT.md#自定义静态与实时弹幕)。

[客户端选择与队列](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginHttpClient.kt) · [消息与连接限制](../plugin-runtime/src/jvmAndroidShared/kotlin/com/muedsa/plugscape/plugin/runtime/NativeSockets.kt) · [WebSocket 句柄](../sdk/src/websocket.ts) · [模拟连接](../testing/README.md#websocket)

## 错误、日志与执行时限

在插件中用 `SourceError` 表达可处理的错误。宿主会识别认证、限流、找不到内容、解析、网络、权限和超时等类型。其余异常按插件错误处理。SDK 原生接口抛出的错误可以在插件内用 `error instanceof SourceError` 检查。

| 错误码 | 使用方法 |
| --- | --- |
| `AUTH_REQUIRED` | 提供可读提示，并按需附上 `{ pageId, args }` 打开验证页。弹幕加载只提示，由用户选择是否验证 |
| `RATE_LIMITED` | 站点要求稍后重试时填写 `retryAfterMs`，单位毫秒 |
| `NOT_FOUND`、`PARSE` | 分别表达内容不存在和响应不能解析 |
| `NETWORK`、`TIMEOUT` | 表达连接错误、请求超时或宿主预算超时 |
| `PERMISSION_DENIED` | 检查 `permission` 所指出的清单权限 |
| `INVALID_ARGUMENT`、`LIMIT_EXCEEDED`、`CRYPTO_FAILED` | 原生参数不符、超出大小限制和加解密失败 |
| `CAPABILITY_MISSING`、`UNIMPLEMENTED`、`HOST_UNAVAILABLE`、`UNKNOWN` | 缺少方法、宿主能力未实现、插件在无宿主的环境中运行或其它错误 |

下面的函数在收到 HTTP 响应后按状态抛出错误，并用三种级别记录业务诊断。

~~~ts
import { http, log, SourceError } from "@plugscape/sdk";

export async function getPrivateList(endpoint: string): Promise<string> {
  try {
    const response = await http.fetch(endpoint, { timeoutMs: 12_000 });
    if (response.status === 401) {
      throw new SourceError("AUTH_REQUIRED", "请登录后查看列表", { pageId: "login" });
    }
    if (response.status === 429) {
      const raw = response.headerValues["retry-after"]?.[0];
      const seconds = raw === undefined ? NaN : Number(raw);
      const retryAfterMs = Number.isFinite(seconds) && seconds >= 0 ? seconds * 1000 : undefined;
      log.warn("列表请求被限流");
      throw new SourceError("RATE_LIMITED", "请求频繁，请稍后再试", { retryAfterMs });
    }
    if (response.status !== 200) throw new SourceError("NETWORK", "列表请求失败");
    log.info("列表已读取", { status: response.status, chars: response.text.length });
    return response.text;
  } catch (error) {
    if (!(error instanceof SourceError)) log.error("读取列表时出现未知错误");
    throw error;
  }
}
~~~

- `log.info`、`log.warn`、`log.error` 向 App 写诊断日志。记录事件、错误码或计时，凭据和用户输入请留在其原始数据通道。
- Android 可在 Logcat 按 `Plugscape/Plugin/<插件ID>` 或 `Plugscape/Plugin/Perf` 筛选。桌面日志写到 App 数据目录的 `logs/`，每次启动按启动时间命名并轮转。
- 「设置 → 网络 → HTTP 调试日志」打开后可记录详细的 SDK 网络、图片和播放器请求信息。这些日志可能包含原始请求头和凭据，分析完成后关闭，分享前移除敏感信息。
- 「设置 → 插件执行」默认时限 30 秒，脚本步数上限 1000 万。入口加载、`init` 和业务调用分别执行超时控制。时间可按照 30 秒递增到 300 秒，步数可配置到 5000 万，`0` 解除对应限制。网络请求的 `timeoutMs` 独立计算。实时订阅清理沿用执行时限。执行时限为 `0` 时，清理仍最多等待 30 秒。 [执行设置](../core/src/commonMain/kotlin/com/muedsa/plugscape/core/AppSettings.kt) · [桌面日志](../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopLogging.kt)

普通业务调用总耗时达到 1 秒时，`Plugscape/Plugin/Perf` 会记录排队、入口读取与加载、`init`、业务执行、结果解码和 HTTP 耗时。复用会话时通常没有加载与初始化段。HTTP 时间按已结束请求累计，并行时可能大于业务执行时间，不能再与业务执行时间相加。 [分段计时](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginCallTiming.kt)
