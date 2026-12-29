# 插件原生数据 API

在 Android 手机、Android TV 和桌面端，SDK 可以把 HTML、XML、播放清单和字节数据交给宿主处理。调用宿主的异步方法时使用 `await` 读取结果。已有网页请求时可用 `http.fetchDom` 一次完成请求和提取。已有文本或字节时调用 `dom`、`json`、`hls`、`codec`、`bytes`、`checksum`、`compression`、`crypto` 或 `protobuf`。需要连续转换时可用 `binary.transform`。这些计算和包内资源读取无需额外权限，发起网络请求仍需 `network`。

原生桥接受 `Uint8Array`、普通数值、字符串、布尔值、`null`、数组和对象。一次调用的参数和结果分别计算上限。每个方向最多 100,000 个值，根值深度为 0，最大深度为 32。`Uint8Array` 按视图的字节数计，字符串按 UTF-16 代码单元计，合计上限为 8,388,608。HTTP 正文、解压结果等还受各自的字节限制。大列表请分页处理，减少跨桥返回的字段。 [SDK 导出](../sdk/src/index.ts) · [宿主桥](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginNativeBridge.kt)

## DOM 解析

### 批量清洗标题和简介

`dom.cleanTextBatch(inputs, options?)` 按输入顺序返回字符串数组，空字符串仍占一个位置，单次最多 4096 项。用于把接口中的 HTML 片段转换成纯文本。请勿把结果直接作为可信 HTML 渲染。

~~~ts
import { dom } from "@plugscape/sdk";

export async function cleanTitles() {
  const titles = await dom.cleanTextBatch([" <em>海贼</em>王 ", "Tom &amp; Jerry", "第一季&nbsp;完结"]);
  // titles 为 ["海贼王", "Tom & Jerry", "第一季 完结"]
  const [description] = await dom.cleanTextBatch(["第一行<br>第二行"], { normalizeWhitespace: false });
  return { titles, description };
}
~~~

以下四个开关均默认开启。

| 选项 | 效果 |
| --- | --- |
| `stripTags` | 读取 HTML 片段中的文本，排除 script 和 style 内容，`<br>` 产生换行 |
| `decodeEntities` | 解码一层 HTML 实体，`&lt;b&gt;` 得到字面文字 `<b>` |
| `normalizeWhitespace` | 将连续空白、换行和不换行空格折叠成一个空格 |
| `trim` | 移除首尾空白 |

### 一次提取列表和嵌套数据

`dom.extract(source, queries, options?)` 接收 HTML 或 XML 字符串或 `Uint8Array`。`queries` 的每个键对应一个结果数组。`select` 是 CSS 选择器，长度为 1–2048 个字符，`limit` 可取 0–4096，设为 0 时返回空数组。`fields` 定义每行的属性，`lists` 定义行内的子查询。字段的 `select` 缺省时读当前节点，找不到节点时返回 `null`。`attr` 和 `absUrl` 找不到可用的属性值时返回 `null`，空节点的文本可能是 `""`。

| `read` 值 | 示例 |
| --- | --- |
| `text`、`ownText` | `{ select: ".title", read: "text" }` 读整个标题。`{ read: "ownText" }` 只读节点直接文本 |
| `innerHtml`、`outerHtml` | `{ read: "innerHtml" }` 读内部标记。`{ read: "outerHtml" }` 包含该元素本身 |
| `data` | `{ select: "script", read: "data" }` 读取脚本标签里的原始数据 |
| `attr` | `{ read: "attr", attr: "data-id" }` 读原始属性值 |
| `absUrl` | `{ select: "img", read: "absUrl", attr: ["data-src", "src"] }` 按顺序查找属性并解析绝对地址 |

下面的 `parseLibrary` 同时读作品和剧集列表。传入 `baseUrl` 后，`absUrl` 可以解析相对链接。结构已经由上游提供为字节时，可直接传给该方法。

~~~ts
import { dom, type DomQueries } from "@plugscape/sdk";

export const libraryQueries = {
  works: {
    select: "article.work",
    limit: 20,
    fields: {
      id: { read: "attr", attr: "data-id" },
      title: { select: "h2", read: "text" },
      cover: { select: "img", read: "absUrl", attr: ["data-src", "src"] },
      descriptionHtml: { select: ".intro", read: "innerHtml" },
    },
    lists: {
      episodes: {
        select: "a.episode",
        fields: {
          title: { read: "ownText" },
          url: { read: "absUrl", attr: "href" },
        },
      },
    },
  },
} satisfies DomQueries;

export async function parseLibrary(html: string | Uint8Array, baseUrl: string) {
  return dom.extract(html, libraryQueries, { mode: "html", baseUrl, charset: "auto" });
}

export function sampleLibrary() {
  return parseLibrary(
    [
      '<article class="work" data-id="movie-7">',
      '<h2>示例电影</h2><img data-src="/cover/7.webp">',
      '<p class="intro">第 <em>一</em> 部</p>',
      '<a class="episode" href="/play/71">正片</a>',
      '</article>',
    ].join(""),
    "https://media.example.test/library/",
  );
}
~~~

`sampleLibrary()` 的 `works[0]` 包含 `id: "movie-7"`、`title: "示例电影"`、绝对封面链接和 `episodes` 数组。字段值的类型是 `string | null | DomRow[]`。转换成 `MediaSummary` 时验证 `id` 和 `title` 是字符串。

### 请求后直接提取，或手动遍历

`http.fetchDom(url, { request?, parser?, parseOn?, queries? })` 默认在有正文的 2xx 响应上解析。需要读取验证页或错误文档可以指定 `parseOn: "any"`。`request` 复用 HTTP 选项，`parser` 可填 `mode`、`baseUrl` 和 `charset`。解析相对地址时默认用最终 URL。提供 `queries` 时返回 `data`，省略时返回 `document`。未解析时对应字段是 `null`，仍可读取 `status` 和响应头。

~~~ts
import { dom, http, SourceError, type DomQueries } from "@plugscape/sdk";

const queries = {
  cards: {
    select: ".card",
    limit: 10,
    fields: { title: { select: "h2", read: "text" } },
  },
} satisfies DomQueries;

export async function fetchTitles(url: string) {
  const response = await http.fetchDom(url, {
    request: { timeoutMs: 10_000, redirect: "follow" },
    parser: { mode: "html", charset: "auto" },
    queries,
  });
  if (response.data === null) throw new SourceError("NETWORK", "列表页无法读取");
  return response.data.cards;
}

export async function firstServerMessage(url: string): Promise<string | null> {
  const response = await http.fetchDom(url, { parseOn: "any" });
  const document = response.document;
  if (!document) return null;
  try {
    const message = await document.selectFirst(".message");
    return message ? (await message.read({ text: { read: "text" } })).text : null;
  } finally {
    await document.close();
  }
}

export async function inspectDocument(html: string) {
  const document = await dom.parse(html, { baseUrl: "https://example.test/" });
  try {
    const rows = await document.select("li", { limit: 4 });
    const first = rows[0];
    if (!first) return null;
    const parent = await first.move("parent");
    const next = await first.move("nextElementSibling");
    const back = next ? await next.move("previousElementSibling") : null;
    const children = await parent?.children("li");
    const labels = await document.extract(queries);
    const firstNode = await first.read({
      direct: { read: "ownText" },
      outer: { read: "outerHtml" },
      path: { select: "a", read: "attr", attr: "href" },
    });
    const script = await document.selectFirst("script[type=application/json]");
    const scriptData = script ? (await script.read({ raw: { read: "data" } })).raw : null;
    return { firstNode, firstHasNext: next !== null, canMoveBack: back !== null, count: children?.length, labels, scriptData };
  } finally {
    await document.close();
  }
}
~~~

`DomDocument` 有 `baseUrl`，文档和节点可调用 `select`、`selectFirst`、`children`、`move`、`read` 和 `extract`。节点仅在所属文档和会话中有效。用完在 `finally` 调用 `close()`。同一会话最多同时持有 8 个文档，每个文档最多持有 4096 个节点，单次提取的所有查询和嵌套列表合计最多 4096 行。批量提取适合一次获取许多卡片字段。

在 Node 测试中，`dom.cleanTextBatch` 可直接使用，选择器和文档句柄需提供[模拟处理器](../testing/README.md#dom-和-protobuf-fixture)。

### 读取 XML 数据

下面将 XML 中的秒数和文本转成宿主的毫秒弹幕。`mode: "xml"` 可保留 XML 结构，输入也可以来自 `http.fetch(..., { responseType: "bytes" })`。

~~~ts
import { dom, type DanmakuComment } from "@plugscape/sdk";

export async function parseCommentXml(xml: string | Uint8Array): Promise<DanmakuComment[]> {
  const { comments } = await dom.extract(xml, {
    comments: {
      select: "comments > comment",
      fields: { seconds: { read: "attr", attr: "at" }, text: { read: "text" } },
    },
  }, { mode: "xml" });
  return comments.flatMap(({ seconds, text }) => {
    if (typeof seconds !== "string" || typeof text !== "string") return [];
    const timeMs = Math.round(Number(seconds) * 1000);
    return Number.isFinite(timeMs) && timeMs >= 0 ? [{ timeMs, text }] : [];
  });
}

export function sampleComments() {
  return parseCommentXml('<comments><comment at="1.25">你好</comment></comments>');
}
~~~

[DOM 类型](../sdk/src/dom.ts) · [宿主选择器实现](../plugin-runtime/src/jvmAndroidShared/kotlin/com/muedsa/plugscape/plugin/runtime/NativeDom.kt)

## JSON 大整数

`json.parse(input, options?)` 接受原始 JSON 文本或 UTF-8 字节，返回 `Promise<unknown>`。默认与 JS 数字行为一致。设置 `largeInteger: "string"` 时，超出 ±9007199254740991 的十进制整数字面量会按原文返回字符串。负数、嵌套数组和超过 64 位的整数都适用。带小数点或指数的数值继续按 `number` 返回。

~~~ts
import { http, json } from "@plugscape/sdk";

export async function readMediaIds(url: string) {
  const local = await json.parse('{"id":9007199254740993,"page":1}', { largeInteger: "string" });
  // local 为 { id: "9007199254740993", page: 1 }
  const response = await http.fetch(url, { responseType: "json", largeInteger: "string" });
  return { local, remote: response.json };
}
~~~

要保留 ID 精度，必须在第一次解析时开启。经过 `JSON.parse` 或其他浮点转换后丢失的数字无法恢复。非法 JSON 或传给 `json.parse` 的无效 UTF-8 字节会抛出 `PARSE`。示例中的网络请求需要 `network` 权限。

## HLS 播放清单

`hls.parse(text, options?)` 解析已有的 M3U8 文本。它不会请求子清单、分片、密钥或外部音轨。请求播放清单需要 `network` 权限。若只需自动选流，可以直接把主清单 URL 交给播放器。需要展示清晰度、合并同档 CDN 或获取当前窗口时长时，再读取清单。

~~~ts
import { hls, http, SourceError } from "@plugscape/sdk";

export async function inspectHls(url: string) {
  const response = await http.fetch(url);
  if (response.status < 200 || response.status >= 300) {
    throw new SourceError("NETWORK", "读取播放清单失败，HTTP " + response.status);
  }
  const list = await hls.parse(response.text, {
    baseUrl: response.finalUrl,
    includeSegments: false,
  });
  if (list.type === "media") {
    return { live: list.live, windowMs: list.durationMs, segmentCount: list.segmentCount };
  }
  return list.variants.map(v => ({
    url: v.url,
    label: v.attributes["BILI-DISPLAY"] ?? (v.height ? v.height + "p" : "默认"),
    group: v.attributes["BILI-QN"],
    bandwidth: v.bandwidth,
    audio: list.audioTracks.filter(track => track.groupId === v.audioGroupId),
  }));
}
~~~

`baseUrl` 要求 HTTP 或 HTTPS 地址。用重定向后的 `finalUrl` 可以正确处理相对路径、`//cdn.example/v.m3u8` 和仅带查询参数的 `?token=...`。省略时返回清单中的原始 URI。相对路径不会自动继承主清单的查询参数。地址可能指向其他域名，请按源站约定决定是否携带认证请求头。

| `type` | 返回内容 |
| --- | --- |
| `master` | `variants` 按 `EXT-X-STREAM-INF` 出现顺序排列，包含 `url`、`attributes` 以及可用的 `width`、`height`、`bandwidth`（bit/s）、`frameRate`、`codecs` 和 `audioGroupId`。`audioTracks` 来自 `EXT-X-MEDIA:TYPE=AUDIO`，包括 `groupId`、`name`、`isDefault`、`autoSelect`、`attributes` 和可选的 `language`、`url`。内置音频可以没有独立 URL。 |
| `media` | `live` 表示未出现 `EXT-X-ENDLIST`。`durationMs` 是当前清单中 `segmentCount` 个完整 `EXTINF` 分片的累计时长。直播时它只代表当前窗口。默认返回 `segments`，每项有 `url`、`durationMs`，可选 `title`、`discontinuity`。设置 `includeSegments: false` 后省略整个数组。 |

`attributes` 保留去掉外层引号的字符串，支持引号中的逗号和站点扩展字段。音轨的 `attributes.URI` 保留原始值，`url` 使用解析后的地址。多个变体共用同一档清晰度时由插件决定如何归组。分片按微秒累计后取整到毫秒，逐项取整再求和可能略有差异。解析范围限于表中信息，忽略 `EXT-X-PART`、密钥和字节范围等其他标签，不能用分片数组重建完整的播放清单。

清单应以 `#EXTM3U` 开头，允许 UTF-8 BOM。主清单与媒体标签混用、缺少对应 URI、属性引号未闭合或分片时长无效会抛出 `PARSE`。一行和基准地址各限 65536 个字符，变体与音轨合计最多 4096 项。属性和编码列表各自限单行 128 项、整份 16384 项。返回明细时最多 16384 个分片，只取摘要时最多 100000 个。展开后的 URL 和其他返回字段仍共用桥接预算。[类型定义](../sdk/src/hls.ts)

## 文本编码与压缩

`codec.encodeText(text, encoding?, { fatal? })` 返回 `Uint8Array`，`codec.decodeText(bytes, encoding?, { fatal? })` 返回字符串。编码默认 `utf-8`，也支持 `utf-16le`、`utf-16be`、`us-ascii`、`iso-8859-1`、`gbk`、`gb18030` 和 `big5`。`fatal: true` 使转换遇到不合法的数据时报错。选择 `http.fetch` 的 `charset: "auto"` 可根据 BOM 和响应头识别文本。

`compression.compress(format, bytes, { level? })` 压缩 `gzip`、`zlib`、`deflate-raw`，`level` 范围 0–9。`compression.decompress(format, bytes, { maxOutputBytes? })` 还可以解 Brotli，默认输出上限 8 MiB。优先在协议有明确预期时指定较小的输出上限。

~~~ts
import { codec, compression, http, SourceError } from "@plugscape/sdk";

export async function encodeCache(value: { title: string; version: number }): Promise<Uint8Array> {
  const content = await codec.encodeText(JSON.stringify(value), "utf-8");
  return compression.compress("gzip", content, { level: 6 });
}

export async function decodeCache(packed: Uint8Array): Promise<unknown> {
  const bytes = await compression.decompress("gzip", packed, { maxOutputBytes: 64 * 1024 });
  return JSON.parse(await codec.decodeText(bytes, "utf-8", { fatal: true }));
}

export async function readBrotliFile(url: string): Promise<string> {
  const response = await http.fetch(url, { responseType: "bytes" });
  if (response.status !== 200) throw new SourceError("NETWORK", "压缩资源下载失败");
  const unpacked = await compression.decompress("brotli", response.bytes, { maxOutputBytes: 256 * 1024 });
  return codec.decodeText(unpacked, "gb18030", { fatal: true });
}
~~~

`readBrotliFile` 适用于正文自身就是 Brotli 文件的协议。若 HTTP 客户端已经处理了传输层 `Content-Encoding`，直接按响应正文格式读取。

## Base64 与自定义字符表

一次性转换可以调用 `codec.encodeBase64(data, alphabet?, options?)` 和 `codec.decodeBase64(text, alphabet?, options?)`。同一协议多处使用同一张表时，在模块顶层创建 `new Base64(alphabet?, options?)` 复用配置。实例无需关闭。每次编码或解码只调用一次宿主，插件无需逐字节查表、拼接字符串或构造中间的十六进制文本。

| 参数 | 规则 |
| --- | --- |
| `alphabet` | 按索引 0–63 排列的 64 个不同 Unicode 码点。省略时使用 `Base64.STANDARD_ALPHABET`，URL 安全表为 `Base64.URL_SAFE_ALPHABET` |
| `padding` 省略 | 编码时按需补 `=`，解码时接受正确填充或完全省略填充 |
| `padding: true` | 编码和解码都要求按四个符号一组补齐 |
| `padding: false` | 不写入也不接受填充。此时可以把 `=` 放在表内作为普通数据字符 |
| `ignoreWhitespace: true` | 解码前忽略 ASCII 空格、制表符、回车、换行和换页符。默认关闭，开启时字符表不能包含这些字符 |

~~~ts
import { Base64, codec } from "@plugscape/sdk";

// 演示一张反向排列的表。替换成协议提供的 64 个字符，不要在末尾追加第 65 个填充符。
const alphabet = "/+9876543210zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA";
const custom = new Base64(alphabet, { ignoreWhitespace: true });
const urlSafe = new Base64(Base64.URL_SAFE_ALPHABET, { padding: false });

export async function encodeExamples() {
  const bytes = Uint8Array.of(251, 255);
  const standard = await codec.encodeBase64(bytes);           // "+/8="
  const reversed = await custom.encode(bytes);                // "BAD="
  const short = await urlSafe.encode(bytes);                  // "-_8"
  const original = await codec.decodeBase64("BAD=", alphabet); // Uint8Array [251, 255]
  return { standard, reversed, short, original };
}

export async function textRoundTrip() {
  const utf8 = await codec.encodeText("第一集");
  const encoded = await custom.encode(utf8);
  const decoded = await custom.decode(encoded);
  return codec.decodeText(decoded, "utf-8", { fatal: true }); // "第一集"
}
~~~

如果原文是图片、密文或压缩包，直接把 `decode` 返回的 `Uint8Array` 交给后续 API。对于二进制 HTTP 接口，可以直接发送字节，读取时指定 `responseType: "bytes"`，只在协议要求时做 Base64 转换。

字符表长度错误、重复字符或选项冲突会在调用时抛出 `INVALID_ARGUMENT`。表外字符、不完整填充和非零尾部填充位会抛出 `PARSE`。宿主不会猜测或混用其他字符表。单次输入和输出各自受原生桥 8 MiB 预算限制，使用 ASCII 表时最多可将 6 MiB 原始数据编码为 8 MiB 文本。 [SDK 定义](../sdk/src/binary.ts) · [测试用例](../testing/test/base64.test.ts)

## 字节拼接、异或与块内置换

`bytes` 的三个方法都返回新的 `Uint8Array`，只读取传入视图的有效范围。需要组合多段数据时，一次把所有片段传给 `concat`，可以减少 JS 与宿主之间的往返。

~~~ts
import { bytes } from "@plugscape/sdk";

export async function readPacket() {
  const packet = Uint8Array.of(9, 1, 2, 3, 4, 5, 6, 9);
  const body = packet.subarray(1, 7);
  const mixed = await bytes.permuteBlocks(body, [2, 0, 1]); // [3, 1, 2, 6, 4, 5]
  const restored = await bytes.permuteBlocks(mixed, [1, 2, 0]); // [1, 2, 3, 4, 5, 6]
  const mask = Uint8Array.of(255, 1);
  const masked = await bytes.xor(restored, mask); // [254, 3, 252, 5, 250, 7]
  return bytes.concat([packet.subarray(0, 1), await bytes.xor(masked, mask), packet.subarray(7)]);
}
~~~

- `bytes.concat(parts)` 按顺序拼接，`[]` 返回空数组。单次输入受 8 MiB 总预算限制。
- `bytes.xor(data, key)` 按 `key[i % key.length]` 循环异或，密钥不能为空。重复异或只适合兼容数据格式，不提供保密性。
- `bytes.permuteBlocks(data, order)` 以 `order.length` 为块长。每块的第 `i` 个输出字节取自该块的第 `order[i]` 个输入字节，下标从 0 开始。块长限 1–256，必须列出全部下标且不能重复。输入末尾有残块时抛出 `INVALID_ARGUMENT`，调用方应按协议先分离尾部。

## 直播二进制分包

一条 WebSocket 消息可能包含多个协议包，也可能只有半个包。`bytes.splitFrames(data, options)` 按顺序返回 `{ frames, remaining }`，每个完整包包含独立的 `header` 和 `body` 字节。宿主不保存连接状态。为每条连接单独保留 `remaining`，收到下一段后先拼接，重连时新建接收器。

~~~ts
import { bytes, type FrameOptions } from "@plugscape/sdk";

// B 站格式的长度字段包含包头。偏移 4 处的两个字节给出实际包头长度。
export const bili: FrameOptions = {
  headerSize: 16, lengthOffset: 0, lengthType: "uint32", endian: "big",
  headerLength: { offset: 4, type: "uint16" },
  lengthIncludesHeader: true, maxFrameSize: 1024 * 1024,
};

// 斗鱼格式的长度字段不计自身的 4 字节，正文末尾的 0x00 留给插件处理。
export const douyu: FrameOptions = {
  headerSize: 12, lengthType: "uint32", endian: "little", lengthAdjustment: 4,
};

export function createPacketReader(options: FrameOptions) {
  let remaining: Uint8Array = new Uint8Array();
  return async (chunk: Uint8Array) => {
    const input = remaining.length ? await bytes.concat([remaining, chunk]) : chunk;
    const result = await bytes.splitFrames(input, options);
    remaining = result.remaining;
    return result.frames;
  };
}
~~~

在 `socket.onMessage(async data => { ... })` 中检查 `data instanceof Uint8Array`，再调用同一个接收器。SDK 会等待异步回调结束。插件可用 `DataView` 读取包头中的版本与命令字。若正文是压缩包，先按协议用 `compression.decompress` 解压，再独立分包，限制解压大小与递归深度。不要将内部包的剩余字节拼到外层连接。

| 选项 | 规则 |
| --- | --- |
| `headerSize` | 必填，固定包头字节数，至少 1。指定 `headerLength` 时作为最小包头长度 |
| `lengthType`、`lengthOffset` | 必填的无符号类型为 `uint8`、`uint16`、`uint24` 或 `uint32`。偏移从每个包开头计，默认 0 |
| `headerLength` | 可选的 `{ offset, type }`，读出的值包含整个包头。所有长度字段须位于固定包头内 |
| `endian` | 默认 `big`，可选 `little`，同时作用于两个长度字段 |
| `lengthIncludesHeader`、`lengthAdjustment` | 默认 `true` 和 `0`。总包长等于字段原值加调整量。设为 `false` 时还会加上实际包头长度。调整量为正负 8 MiB 以内的整数 |
| `maxFrameSize` | 单包总长度上限，默认 1 MiB，最大 8 MiB。输入缓冲和选项仍共用桥接预算 |

单次最多 4096 个完整包。参数错误抛出 `INVALID_ARGUMENT`。不完整的尾包原样返回，包长小于包头等错误抛出 `PARSE`，超限抛出 `LIMIT_EXCEEDED`。失败时整批拒绝，丢弃当前接收器并按协议重新同步。分包过程不验证站点命令字、重复长度字段或终止符。

## 校验和

`checksum.calculate(algorithm, data)` 支持标准 `CRC32` 和 `Adler32`，返回 0 到 4294967295 的无符号数。空输入分别得到 0 和 1。校验和可以检查传输错误，需要认证来源时请使用协议规定的 HMAC 或签名。

~~~ts
import { checksum, codec } from "@plugscape/sdk";

export async function packetChecksums() {
  const data = await codec.encodeText("123456789");
  const crc = await checksum.calculate("CRC32", data);
  const adler = await checksum.calculate("Adler32", data);
  return [crc, adler].map(value => value.toString(16).padStart(8, "0"));
  // ["cbf43926", "091e01de"]
}
~~~

## 连续处理

`binary.transform(input, steps)` 在一次宿主调用内处理一个字符串或 `Uint8Array`。下面模拟站点返回的 Base64 文本，解密解压后只将最终 JSON 传回插件。

~~~ts
import { binary, crypto } from "@plugscape/sdk";

export async function readEncryptedPacket() {
  const key = await crypto.randomBytes(32);
  const cipher = { name: "AES-GCM", iv: await crypto.randomBytes(12) } as const;
  // 本地构造一份测试响应，实际使用时从协议获得密文、密钥和 IV。
  const packet = await binary.transform('{"id":9007199254740993}', [
    { op: "encodeText" },
    { op: "compress", format: "zlib" },
    { op: "encrypt", cipher, key },
    { op: "base64Encode", padding: false },
  ]);
  return binary.transform(packet, [
    { op: "base64Decode" },
    { op: "decrypt", cipher, key },
    { op: "decompress", format: "zlib", maxOutputBytes: 1024 * 1024 },
    { op: "parseJson", largeInteger: "string" },
  ]);
}
~~~

| `op` | 参数和结果 |
| --- | --- |
| `encodeText` / `decodeText` | 可选 `encoding`、`fatal`。字符串与字节互转 |
| `base64Encode` / `base64Decode` | 可选 `alphabet`、`padding`、`ignoreWhitespace`。字节与 Base64 文本互转 |
| `encrypt` / `decrypt` | `cipher` 使用 `CipherOptions`，`key` 为密钥字节。返回字节 |
| `compress` / `decompress` | 指定 `format`，压缩可选 `level`，解压可选 `maxOutputBytes`。返回字节 |
| `xor` / `permuteBlocks` | 分别传 `key` 或 `order`，返回字节 |
| `parseJson` | 接收文本或 UTF-8 字节，可选 `largeInteger` |
| `decodeRaw` / `extract` | 接收 Protobuf 字节，`extract` 还需传入 `fields` 提取规则 |

每次允许 1–16 步。`parseJson`、`decodeRaw`、`extract` 仅可作为最后一步。每步输入应与上一步输出匹配，遇错立即停止。中间结果也受 8 MiB 限制。只允许表中的操作，无法调用网络、存储或自定义 JS 回调。选项或顺序错误抛出 `INVALID_ARGUMENT`，超出限制抛出 `LIMIT_EXCEEDED`。其他错误码与各单步 API 一致。

## 摘要、签名与加解密

| 方法 | 参数规则 |
| --- | --- |
| `crypto.digest(algorithm, data)` | 支持 `MD5`、`SHA-1`、`SHA-256`、`SHA-384`、`SHA-512`，返回摘要字节 |
| `crypto.digestBatch(algorithm, inputs)` | 输入字节数组列表，按顺序返回摘要列表，单批最多 4096 项 |
| `crypto.hmac(algorithm, key, data)` | 与 `digest` 使用相同的算法名。密钥为非空字节，返回 HMAC 字节 |
| `crypto.randomBytes(length)` | 生成 0–65536 个随机字节 |
| `crypto.generateEcdhKeyPair("P-256")` | 生成一对临时密钥，返回 `{ privateKey, publicKey }` |
| `crypto.ecdh("P-256", privateKey, peerPublicKey)` | 输入本方私钥和对端公钥，返回 32 字节共享秘密 |
| `crypto.hkdf("SHA-256", ikm, options)` | 用 RFC 5869 的 Extract 和 Expand 派生指定长度的字节 |
| `crypto.pbkdf2(hash, password, options)` | 按 RFC 8018 使用原始口令字节、盐、迭代次数和输出长度派生密钥 |
| `crypto.encrypt(options, key, data)`、`crypto.decrypt(options, key, data)` | 对称加解密，选项见下表 |
| `crypto.encryptBatch(key, items)`、`crypto.decryptBatch(key, items)` | 使用同一把密钥处理多条独立消息，每项传入 `{ cipher, data }` |
| `crypto.rsaEncrypt(options, publicKey, data)` | 公钥加密短消息，可选 OAEP 或 PKCS#1 v1.5 |
| `crypto.rsaDecrypt(options, privateKey, data)` | 私钥解密，仅支持 OAEP |
| `crypto.rsaDecryptPkcs1v15(privateKey, data)` | 旧协议专用，解密一个 RSAES-PKCS1-v1_5 密文块 |
| `crypto.rsaSign(options, privateKey, data)` | 对原始消息签名，可选 PSS 或 PKCS#1 v1.5，返回签名字节 |
| `crypto.rsaVerify(options, publicKey, data, signature)` | 用公钥验签，签名不匹配时返回 `false` |

摘要以 `Uint8Array` 返回，站点协议需要字符串时显式转换十六进制等格式。已有协议要求 MD5、SHA-1、ECB 或 RC4 时使用对应算法。新加密数据可使用 AES-GCM，密钥、nonce、认证数据和标签应按双方协议传递。

~~~ts
import { codec, crypto } from "@plugscape/sdk";

function hex(bytes: Uint8Array): string {
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export async function buildSignedPayload(payload: string, secretKey: Uint8Array) {
  const [data, label] = await Promise.all([codec.encodeText(payload), codec.encodeText("media")]);
  const sha256 = hex(await crypto.digest("SHA-256", data));
  const [bodyHash, labelHash] = (await crypto.digestBatch("SHA-256", [data, label])).map(hex);
  const signature = hex(await crypto.hmac("SHA-256", secretKey, data));
  return { sha256, bodyHash, labelHash, signature };
}

// 仅在已有协议要求 HMAC-MD5 时使用，密钥和消息都按协议约定的编码传入。
export async function legacyMac(key: Uint8Array, message: string) {
  return hex(await crypto.hmac("MD5", key, await codec.encodeText(message)));
}

export async function encryptAndRead(note: string, key: Uint8Array) {
  const iv = await crypto.randomBytes(12);
  const additionalData = await codec.encodeText("plugscape-note-v1");
  const options = { name: "AES-GCM", iv, additionalData, tagBits: 128 } as const;
  const encrypted = await crypto.encrypt(options, key, await codec.encodeText(note));
  const decoded = await crypto.decrypt(options, key, encrypted);
  return { iv, encrypted, note: await codec.decodeText(decoded) };
}
~~~

AES 密钥使用 16、24 或 32 字节。`encryptAndRead(note, await crypto.randomBytes(32))` 可用临时密钥验证往返。实际使用时为每次同密钥的 GCM 加密生成新的 nonce，解密时传入相同的 nonce、AAD 与标签配置。结果字节末尾已经附上认证标签。

| `CipherOptions.name` | 配置 |
| --- | --- |
| `AES-GCM` | `iv` 为 12 字节。可选 `additionalData` 和 `tagBits`，标签位数为 96、104、112、120 或 128，默认 128 |
| `AES-CBC` | `iv` 为 16 字节，可选 `padding`，默认 PKCS#7 |
| `AES-ECB` | 不使用 IV，可选 `padding`，默认 PKCS#7 |
| `AES-CTR` | `counter` 为 16 字节 |
| `ChaCha20-Poly1305` | 32 字节密钥、12 字节 `nonce`，可选 `additionalData`，末尾固定附加 16 字节标签 |
| `RC4` | 无额外选项，密钥 1–256 字节 |

### 批量对称加解密

一次最多 4096 条消息，输入、输出分别按整批累计 8 MiB 预算。每条消息有独立的 `cipher`，不会延续上一项的 IV、计数器或认证状态。同一密钥下的 GCM 和 ChaCha20-Poly1305 加密必须保证 nonce 唯一，包括不同批次。结果与输入一一对应，空批次返回 `[]`。任一条失败会拒绝整个批次，不返回部分明文。

~~~ts
import { codec, crypto } from "@plugscape/sdk";

export async function readBatch() {
  const key = await crypto.randomBytes(32);
  // 这里用一次性密钥和两个不同的计数值构造一组测试消息。
  const items = await Promise.all(["第一集", "第二集"].map(async (title, index) => {
    const iv = new Uint8Array(12);
    iv[11] = index;
    return { cipher: { name: "AES-GCM", iv } as const, data: await codec.encodeText(title) };
  }));
  const encrypted = await crypto.encryptBatch(key, items);
  const decrypted = await crypto.decryptBatch(key, encrypted.map((data, i) => ({ cipher: items[i].cipher, data })));
  return Promise.all(decrypted.map(data => codec.decodeText(data)));
}
~~~

### P-256 密钥协商和 HKDF

私钥是固定 32 字节的大端标量。公钥是 65 字节的 SEC1 未压缩点，按 `0x04 || X || Y` 排列，坐标各为 32 字节。若协议使用 Base64，先解出公钥字节。压缩点、PEM、SPKI 和曲线外的点不能直接作为 `peerPublicKey`。握手时只发送本方公钥，按协议验证对端身份，避免在密钥协商时接受被替换的公钥。

~~~ts
import { codec, crypto } from "@plugscape/sdk";

// 用两个本地临时密钥演示握手。实际对端会在自己的设备上持有它的私钥。
export async function agree() {
  const client = await crypto.generateEcdhKeyPair("P-256");
  const server = await crypto.generateEcdhKeyPair("P-256");
  const shared = await crypto.ecdh("P-256", client.privateKey, server.publicKey);
  const peerShared = await crypto.ecdh("P-256", server.privateKey, client.publicKey);
  const options = {
    length: 32,
    salt: await crypto.randomBytes(32),
    info: await codec.encodeText("media-v1/client-to-server"),
  };
  // 真实协议需要两端约定同一份 salt 和 info。这里只返回是否相同，避免泄露密钥。
  const key = await crypto.hkdf("SHA-256", shared, options);
  const peerKey = await crypto.hkdf("SHA-256", peerShared, options);
  return key.every((value, index) => value === peerKey[index]);
}
~~~

`crypto.hkdf` 的 `ikm` 是原始密钥材料。`length` 按字节计，允许 0–8160。`salt` 缺省或为空时等效于 32 字节全零，`info` 缺省为空，最多 1024 字节。与已有协议对接时按其约定选择参数。设计新协议时为不同方向和用途分配不同的 `info`。不要记录私钥、共享秘密或派生的密钥。

### PBKDF2 口令派生

`crypto.pbkdf2(hash, password, { salt, iterations, length })` 返回 `Uint8Array`。`password` 和 `salt` 都是原始字节，可以包含零字节。文本口令先按协议编码，宿主不会自动做字符转换或 Unicode 规范化。对接现有协议时应复用对方指定的盐和参数。自己生成盐时请使用随机字节，并保存盐与参数供下次派生使用。不要记录口令或派生密钥。

~~~ts
import { codec, crypto } from "@plugscape/sdk";

export async function deriveMediaKey(password: string, salt: Uint8Array) {
  const input = await codec.encodeText(password, "utf-8");
  try {
    return await crypto.pbkdf2("SHA-256", input, { salt, iterations: 600_000, length: 32 });
  } finally {
    input.fill(0);
  }
}
~~~

`SHA-1`、`SHA-256`、`SHA-384`、`SHA-512` 的摘要长度分别是 20、32、48、64 字节。SHA-1 用于兼容旧协议。盐最多 65536 字节，`length` 取 1–1024 字节，`iterations` 必须为正整数。每次调用的 `iterations × ceil(length / 摘要长度)` 最多 2000000，超过预算会抛出 `LIMIT_EXCEEDED`。例如用 SHA-256 派生 33 字节要计算两块。高迭代次数会占用设备 CPU，避免对列表中的每一项重复派生同一把密钥。

### ChaCha20-Poly1305

使用 RFC 8439 的 12 字节 nonce。同一密钥下每次加密必须使用不同的 nonce。下面仅加密一次，双方约定帧布局为 `nonce || 密文 || 标签`，附加认证数据 `additionalData` 由双方预先约定。

~~~ts
import { bytes, codec, crypto } from "@plugscape/sdk";

export async function packetRoundTrip(text: string) {
  const key = await crypto.randomBytes(32);
  const nonce = await crypto.randomBytes(12);
  const additionalData = await codec.encodeText("media-v1");
  const options = { name: "ChaCha20-Poly1305", nonce, additionalData } as const;
  const sealed = await crypto.encrypt(options, key, await codec.encodeText(text));
  const frame = await bytes.concat([nonce, sealed]);
  const opened = await crypto.decrypt(
    { ...options, nonce: frame.subarray(0, 12) }, key, frame.subarray(12),
  );
  return codec.decodeText(opened, "utf-8", { fatal: true });
}
~~~

如果接口分开传递密文和标签，解密前用 `bytes.concat([ciphertext, tag])` 合并。认证失败抛出 `CRYPTO_FAILED`，不会返回部分明文。密钥和 nonce 长度错误、指定 `tagBits` 或 `padding` 会抛出 `INVALID_ARGUMENT`。桌面端使用 JDK 实现，Android 优先使用系统实现，缺少该算法时按需加载应用内的 Conscrypt。

### AES 块填充

只有 CBC 和 ECB 接受 `padding`。加密和解密两端必须约定同一种规则，宿主不会猜测填充方式。对接 CryptoJS 时可以按下表选择。

| `padding` | CryptoJS 对应名称 | 明文已对齐时 | 末块规则 |
| --- | --- | --- | --- |
| `"pkcs7"` | `Pkcs7` | 追加一块 | 补 N 个值为 N 的字节，N 为 1–16 |
| `"none"` | `NoPadding` | 保持原长 | 输入必须是 16 字节的整数倍 |
| `"zero"` | `ZeroPadding` | 保持原长 | 不足一块补零，解密移除所有末尾零字节 |
| `"ansi-x923"` | `AnsiX923` | 追加一块 | 先补 N−1 个零，最后一个字节记录 N |
| `"iso97971"` | `Iso97971` | 追加一块 | ISO 9797-1 方法 2，先补 `0x80`，再补零至块边界 |

**ZeroPadding 会丢失明文末尾的零字节。** 例如原文 `[65, 0]` 会解成 `[65]`。需要保留这些字节时，按协议选择带长度或结束标记的填充。CBC 和 ECB 的填充检查不能验证消息完整性。

~~~ts
import { crypto, type CipherOptions, type Padding } from "@plugscape/sdk";

export async function decodeExistingCipher(
  mode: "cbc" | "ecb" | "ctr" | "rc4",
  bytes: Uint8Array,
  key: Uint8Array,
  ivOrCounter: Uint8Array,
  padding: Padding = "pkcs7",
) {
  const options: Record<typeof mode, CipherOptions> = {
    cbc: { name: "AES-CBC", iv: ivOrCounter, padding },
    ecb: { name: "AES-ECB", padding },
    ctr: { name: "AES-CTR", counter: ivOrCounter },
    rc4: { name: "RC4" },
  };
  return crypto.decrypt(options[mode], key, bytes);
}

// 旧协议使用 AES-CBC 和 ZeroPadding，iv 由服务端随密文提供。
export function readLegacyPayload(bytes: Uint8Array, key: Uint8Array, iv: Uint8Array) {
  return decodeExistingCipher("cbc", bytes, key, iv, "zero");
}
~~~

### RSA 密钥格式

RSA 方法都接受 PEM 文本或 DER 格式的 `Uint8Array`。密钥容器与运算填充独立，例如 `RSA PRIVATE KEY` 可以用于 OAEP 解密或 PSS 签名。私钥必须未加密，请勿把生产私钥写入插件包、日志或测试代码。

| 传入密钥 | 容器 | PEM 头 |
| --- | --- | --- |
| 公钥 | SPKI | `-----BEGIN PUBLIC KEY-----` |
| 公钥 | PKCS#1 | `-----BEGIN RSA PUBLIC KEY-----` |
| 私钥 | PKCS#8 | `-----BEGIN PRIVATE KEY-----` |
| 私钥 | PKCS#1 | `-----BEGIN RSA PRIVATE KEY-----` |

### RSA-OAEP

省略 `padding` 与指定 `padding: "oaep"` 等效。`hash` 必填，可用 `SHA-1`、`SHA-256`、`SHA-384`、`SHA-512`。`mgf1Hash` 缺省与 `hash` 相同，`label` 缺省为空，双方必须一致。下面的函数用一对临时测试密钥校验参数。

~~~ts
import { codec, crypto, type RsaOaep } from "@plugscape/sdk";

export async function rsaRoundTrip(publicPem: string, privatePem: string): Promise<string> {
  const options: RsaOaep = {
    hash: "SHA-256",
    mgf1Hash: "SHA-256",
    label: await codec.encodeText("plugscape-demo"),
  };
  const input = await codec.encodeText("demo");
  const ciphertext = await crypto.rsaEncrypt(options, publicPem, input);
  const plaintext = await crypto.rsaDecrypt(options, privatePem, ciphertext);
  return codec.decodeText(plaintext, "utf-8", { fatal: true });
}
~~~

### RSA 旧协议加解密

如果服务端要求 JSEncrypt 的 PKCS#1 v1.5 加密格式，显式传入 `{ padding: "pkcs1-v1_5" }`，不要传入 `hash`、`mgf1Hash` 或 `label`。SDK 返回二进制密文，按服务端协议决定是否编码为 Base64。私钥解密使用独立的 `rsaDecryptPkcs1v15`。`rsaDecrypt` 始终只接受 OAEP，失败后不会切换填充。

~~~ts
import { codec, crypto } from "@plugscape/sdk";

export async function encryptForLegacyServer(publicPem: string, value: string) {
  const data = await codec.encodeText(value, "utf-8");
  return crypto.rsaEncrypt({ padding: "pkcs1-v1_5" }, publicPem, data);
}

// 示例假设使用 2048 位 RSA，响应为单块密文的 Base64 文本。
export async function decryptLegacyResponse(privatePem: string, response: string) {
  const block = await codec.decodeBase64(response);
  // 保留原始字节，后续按协议校验完整性再使用。
  return crypto.rsaDecryptPkcs1v15(privatePem, block);
}
~~~

对 2048 位密钥，OAEP 配合 SHA-256 最多加密 190 字节，PKCS#1 v1.5 最多加密 245 字节。长度按编码后的字节计算。新协议优先使用 OAEP 封装短密钥，再用 AES-GCM 加密正文。

`rsaDecryptPkcs1v15` 每次只接收一个与 RSA 模长等长的密文块，2048 位对应 256 字节。长度不符或平台报告解密失败时统一抛出 `CRYPTO_FAILED`。部分提供者可能对错误填充返回替代字节，调用成功也需要验证消息完整性。

**仅用于兼容旧协议。** 如果远端可以控制密文，并通过响应内容、重试或耗时判断填充是否有效，就可能形成填充预言攻击。统一错误码无法消除时序差异。旧协议应使用独立密钥，避免向远端暴露解密与校验的差别。

### RSA 签名与验签

传入双方约定的**原始消息字节**，宿主计算摘要。签名要求显式选择填充和摘要，摘要范围与 OAEP 相同。PSS 的 MGF1 与签名使用相同摘要，`saltLength` 默认等于摘要的字节数，SHA-256 对应 32。双方需要约定相同盐长，既有协议可以显式指定 0。PKCS#1 v1.5 签名不接受盐长度。

~~~ts
import { crypto, type RsaSignatureOptions } from "@plugscape/sdk";

export async function signAndCheck(privatePem: string, publicPem: string, message: Uint8Array) {
  const options: RsaSignatureOptions = { padding: "pss", hash: "SHA-256", saltLength: 32 };
  const signature = await crypto.rsaSign(options, privatePem, message);
  return crypto.rsaVerify(options, publicPem, message, signature);
}

// 服务端使用 SHA256withRSA 签名时，插件只需要公钥和收到的原始正文、签名字节。
export function verifyResponse(publicPem: string, body: Uint8Array, signature: Uint8Array) {
  return crypto.rsaVerify({ padding: "pkcs1-v1_5", hash: "SHA-256" }, publicPem, body, signature);
}
~~~

签名不匹配、长度错误或消息被修改时，`rsaVerify` 返回 `false`。选项冲突、盐长度越界或 PEM 标签方向错误时抛出 `INVALID_ARGUMENT`。密钥解析、密文解密或填充校验失败通常抛出 `CRYPTO_FAILED`。插件应按错误码处理，避免记录密钥和原始数据。 [加解密类型](../sdk/src/crypto.ts) · [测试示例](../testing/README.md#rsa-签名与验签)

## 随包资源

`assets.readBytes(relativePath)` 从插件包根目录读取资源，返回 `Uint8Array`。可以读取模板、静态数据或者 Protobuf 描述集。资源缺失时抛出 `NOT_FOUND`。使用相对路径并保留 ZIP 或 npm 包中的目录结构，单资源上限 8 MiB。

把 UTF-8 文件保存到插件目录的 `assets/template.json`，包含 `{ "title": "本地模板", "version": 1 }`，按打包指南将它加入 ZIP，再调用下面的方法。

~~~ts
import { assets, codec } from "@plugscape/sdk";

export async function readTemplate(): Promise<unknown> {
  const bytes = await assets.readBytes("assets/template.json");
  return JSON.parse(await codec.decodeText(bytes, "utf-8", { fatal: true }));
}
~~~

## Protobuf

如果已经有 `.proto` 文件，优先使用下面的描述集方案，可以按字段名读写。只有字段号和线上格式时，用 `encodeRaw` 和 `decodeRaw` 直接处理原始字段。

### 无描述集的原始字段

`protobuf.encodeRaw(fields)` 按数组顺序编码，`protobuf.decodeRaw(data)` 按线上顺序返回 `ProtoRawField[]`，保留重复字段。两个方法都不分配描述集句柄，无需 `close()`。单次最多 16384 个字段，字段号为 1–536870911。

| `type` | wire type | `value` |
| --- | --- | --- |
| `"varint"` | 0 | 无符号变长整数，最大 2⁶⁴−1 |
| `"fixed64"` | 1 | 8 字节小端无符号整数，最大 2⁶⁴−1 |
| `"bytes"` | 2 | `Uint8Array`，不含长度前缀。可以是文本、嵌套消息或 packed 数组 |
| `"fixed32"` | 5 | 4 字节小端无符号整数，传入 0–4294967295 的 `number` |

`varint` 和 `fixed64` 编码时接受非负安全整数或十进制数字字符串。数值超过 `Number.MAX_SAFE_INTEGER` 时必须传字符串，解码也会返回字符串。字段号相同的项可能出现多次，使用 `filter` 或遍历读取。下面约定字段 1 是作品 ID，字段 2 是可重复的剧集子消息，子消息的字段 1 是 UTF-8 标题。

~~~ts
import { codec, protobuf, type ProtoRawField } from "@plugscape/sdk";

export async function episodeList() {
  const fields: ProtoRawField[] = [{ field: 1, type: "varint", value: "9007199254740993" }];
  for (const title of ["第一集", "第二集"]) {
    const child = await protobuf.encodeRaw([
      { field: 1, type: "bytes", value: await codec.encodeText(title) },
    ]);
    fields.push({ field: 2, type: "bytes", value: child });
  }

  const packet = await protobuf.encodeRaw(fields);
  const titles: string[] = [];
  let id: string | undefined;
  for (const item of await protobuf.decodeRaw(packet)) {
    if (item.field === 1 && item.type === "varint") id = String(item.value);
    if (item.field !== 2 || item.type !== "bytes") continue;
    for (const child of await protobuf.decodeRaw(item.value)) {
      if (child.field === 1 && child.type === "bytes") {
        titles.push(await codec.decodeText(child.value, "utf-8", { fatal: true }));
      }
    }
  }
  return { id, titles }; // { id: "9007199254740993", titles: ["第一集", "第二集"] }
}
~~~

原始接口只解析一层，不推断符号、ZigZag、浮点数或文本。不要对未知的 `bytes` 递归解码。解码遇到截断、溢出、非法标记或 group 时抛出 `PARSE`，编码输入不合法时抛出 `INVALID_ARGUMENT`。字段数量、参数或结果超限时抛出 `LIMIT_EXCEEDED`。重新编码会使用标准变长整数表示，若协议需要对原始报文验签，应保留原始字节。 [完整测试](../testing/test/protocol.test.ts)

### 批量解码与按字段提取

已经拿到多条独立消息时，`protobuf.decodeRawBatch(inputs)` 会按顺序返回 `ProtoRawField[][]`，每项的规则与 `decodeRaw` 一致。单次最多 4096 条消息，合计不超过 16384 个字段。一条损坏时整个批次以 `PARSE` 失败。

拿到包含嵌套列表的整包响应时，`protobuf.extract(data, fields)` 可以直接跳过未声明的字段，只返回指定的内容。下例构造两条视频消息，分别演示这两种读取方式。

~~~ts
import { binary, codec, protobuf, type ProtoFields } from "@plugscape/sdk";

export async function readVideos() {
  const messages = await Promise.all(["第一集", "第二集"].map(async (title, index) =>
    protobuf.encodeRaw([
      { field: 1, type: "varint", value: index + 1 },
      { field: 2, type: "bytes", value: await codec.encodeText(title) },
    ]),
  ));
  const raw = await protobuf.decodeRawBatch(messages);
  const packet = await protobuf.encodeRaw(messages.map(value => ({ field: 1, type: "bytes", value })));
  const fields = {
    videos: { field: 1, type: "message", repeated: true, fields: {
      id: { field: 1, type: "uint64" },
      title: { field: 2, type: "string" },
    } },
  } as const satisfies ProtoFields;
  const page = await protobuf.extract(packet, fields);
  // page.videos[0] 为 { id: "1", title: "第一集" }
  const packed = await binary.transform(packet, [{ op: "compress", format: "gzip" }]);
  const samePage = await binary.transform(packed, [
    { op: "decompress", format: "gzip" }, { op: "extract", fields },
  ]);
  return { raw, page, samePage };
}
~~~

| 规则中的 `type` | 返回值 |
| --- | --- |
| `string`、`bytes`、`bool` | 严格 UTF-8 字符串、`Uint8Array`、布尔值 |
| `int32`、`uint32`、`sint32`、`fixed32`、`sfixed32`、`float`、`double` | `number`。`sint32` 使用 ZigZag |
| `int64`、`uint64`、`sint64`、`fixed64`、`sfixed64` | 始终为十进制字符串，即使原值很小。`sint64` 使用 ZigZag |
| `message` | 按 `fields` 递归提取的对象 |

字段号范围与 `decodeRaw` 相同，同层不能重复声明同一个字段号。未出现的单值字段省略，出现多次取最后一次。`repeated: true` 总是返回数组，按报文顺序追加，数值和布尔值兼容 packed 与普通形式。声明与实际 wire type 不匹配、子消息截断或文本非法时抛出 `PARSE`。

提取规则最多 256 个字段，最多嵌套 12 层子消息。整包共用 16384 项读取预算，包括跳过的字段、packed 段的标签和其中的每个值。规则较长时使用 `as const satisfies ProtoFields` 可以保留返回类型推断。 [测试示例](../testing/test/processing.test.ts)

### 使用描述集

`protobuf.load(bytes)` 读取 `protoc` 生成的 `FileDescriptorSet`，包含所用的传递依赖。将描述集随插件打包，然后用 `schema.decode(messageType, data)`、`schema.encode(messageType, object)` 转换。消息名使用包名加消息名，字段使用 `.proto` 中的原始名称。读完调用 `schema.close()`。

### 生成描述集

在插件项目新建 `proto/` 和 `assets/`，将两个文件分别保存为 `proto/common.proto` 和 `proto/media.proto`。

~~~proto
syntax = "proto3";
package plugscape.demo;

message SourceInfo {
  string name = 1;
}
~~~

~~~proto
syntax = "proto3";
package plugscape.demo;

import "common.proto";

enum MediaKind {
  MEDIA_KIND_UNSPECIFIED = 0;
  MEDIA_KIND_VIDEO = 1;
}

message MediaPacket {
  uint64 media_id = 1;
  string title = 2;
  repeated string labels = 3;
  bytes preview = 4;
  map<string, string> metadata = 5;
  SourceInfo source_info = 6;
  MediaKind kind = 7;
}
~~~

安装 `protoc` 后，在插件根目录执行以下命令。

~~~sh
protoc -I proto --include_imports --descriptor_set_out=assets/media.protoset proto/media.proto
~~~

在入门项目 `pack.mjs` 的 `files` 对象中加入 `"assets/media.protoset": await readFile(new URL("./assets/media.protoset", import.meta.url))`，使描述集位于 ZIP 中的同一相对路径。 [入门构建脚本](PLUGIN_DEVELOPMENT.md#4-测试打包并安装)

### 编码、解码与网络请求

~~~ts
import { assets, http, protobuf, SourceError, type ProtoObject } from "@plugscape/sdk";

const messageType = "plugscape.demo.MediaPacket";

export async function protobufRoundTrip(): Promise<ProtoObject> {
  const schema = await protobuf.load(await assets.readBytes("assets/media.protoset"));
  try {
    const value: ProtoObject = {
      media_id: "9007199254740993",
      title: "示例作品",
      labels: ["动画", "短片"],
      preview: new Uint8Array([1, 2, 3]),
      metadata: { language: "zh" },
      source_info: { name: "示例来源" },
      kind: 1,
    };
    const bytes = await schema.encode(messageType, value);
    return await schema.decode(messageType, bytes);
  } finally {
    await schema.close();
  }
}

export async function fetchMediaPacket(url: string): Promise<ProtoObject> {
  const response = await http.fetch(url, {
    headers: { Accept: "application/x-protobuf" },
    responseType: "bytes",
  });
  if (response.status !== 200) throw new SourceError("NETWORK", "无法读取媒体数据");
  const schema = await protobuf.load(await assets.readBytes("assets/media.protoset"));
  try {
    return await schema.decode(messageType, response.bytes);
  } finally {
    await schema.close();
  }
}
~~~

| Proto 字段 | JavaScript 表示 |
| --- | --- |
| `int64`、`uint64` 等 64 位整数 | 十进制字符串，如 `"9007199254740993"`，保持整数精度 |
| 32 位整数、浮点、布尔、字符串 | 对应的 `number`、`boolean`、`string` |
| `bytes` | `Uint8Array` |
| `enum` | 枚举值的数字编号 |
| 嵌套消息、`repeated`、`map` | 普通对象、数组、以字符串属性名表示键的对象 |

解码仅返回消息中存在的字段，缺失字段按协议默认值处理。网络接口还可能有长度前缀、压缩或外层消息，先按该接口协议取出实际 Protobuf 字节。每个会话最多同时打开 8 个描述集，描述集上限 1 MiB。测试工具可注入 Protobuf fixture，实际编码语义由宿主完成。 [Protobuf 与字节类型](../sdk/src/binary.ts) · [宿主 Protobuf 测试](../plugin-runtime/src/jvmTest/kotlin/com/muedsa/plugscape/plugin/runtime/PluginNativeBridgeTest.kt)
