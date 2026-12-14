# 插件原生数据 API

在 Android 手机、Android TV 和桌面端，SDK 可以把 HTML、XML 和字节数据交给宿主处理。下面的方法都返回 Promise。已有网页请求时可用 `http.fetchDom` 一次完成请求和提取。已有文本或字节时调用 `dom`、`codec`、`compression`、`crypto` 或 `protobuf`。这些计算和包内资源读取无需额外权限，发起网络请求仍需 `network`。

原生桥接受 `Uint8Array` 以及可表示为普通数值、字符串、数组与对象的数据。单次参数或结果的字节预算为 8 MiB，结构还有嵌套和项目数限制。以分页、有限选择器结果和小批次处理数据。 [SDK 导出](../sdk/src/index.ts) · [宿主桥](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginNativeBridge.kt)

## DOM 解析

### 一次提取列表和嵌套数据

`dom.extract(source, queries, options?)` 接收 HTML 或 XML 字符串或 `Uint8Array`。`queries` 的每个键对应一个结果数组。`select` 是 CSS 选择器，`limit` 限制匹配数量。`fields` 定义每行的属性，`lists` 定义行内的子查询。字段的 `select` 缺省时读当前节点，选不到或属性为空返回 `null`。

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

`DomDocument` 有 `baseUrl`，文档和节点可调用 `select`、`selectFirst`、`children`、`move`、`read` 和 `extract`。节点仅在所属文档和会话中有效。用完在 `finally` 调用 `close()`。同一会话最多同时持有 8 个文档，单次提取最多 4096 行。批量提取适合一次获取许多卡片字段。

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

## 摘要、签名与加解密

| 方法 | 参数规则 |
| --- | --- |
| `crypto.digest(algorithm, data)` | 支持 `MD5`、`SHA-1`、`SHA-256`、`SHA-384`、`SHA-512`，返回摘要字节 |
| `crypto.digestBatch(algorithm, inputs)` | 输入字节数组列表，按顺序返回摘要列表，单批最多 4096 项 |
| `crypto.hmac(algorithm, key, data)` | 与 `digest` 使用相同的算法名。密钥为非空字节，返回 HMAC 字节 |
| `crypto.randomBytes(length)` | 生成 0–65536 个随机字节 |
| `crypto.encrypt(options, key, data)`、`crypto.decrypt(options, key, data)` | 对称加解密，选项见下表 |
| `crypto.rsaEncrypt(options, publicKey, data)` | 公钥加密短消息，可选 OAEP 或 PKCS#1 v1.5 |
| `crypto.rsaDecrypt(options, privateKey, data)` | 私钥解密，仅支持 OAEP |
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
| `RC4` | 无额外选项，密钥 1–256 字节 |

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

四个 RSA 方法都接受 PEM 文本或 DER 格式的 `Uint8Array`。密钥容器与运算填充独立，例如 `RSA PRIVATE KEY` 可以用于 OAEP 解密或 PSS 签名。私钥必须未加密，请勿把生产私钥写入插件包、日志或测试代码。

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

### RSA 旧协议公钥加密

如果服务端要求 JSEncrypt 的 PKCS#1 v1.5 加密格式，显式传入 `{ padding: "pkcs1-v1_5" }`，不要传入 `hash`、`mgf1Hash` 或 `label`。SDK 返回二进制密文，按服务端协议决定是否编码为 Base64。宿主不提供 v1.5 私钥解密，也不会在 OAEP 失败后尝试其他填充。

~~~ts
import { codec, crypto } from "@plugscape/sdk";

export async function encryptForLegacyServer(publicPem: string, value: string) {
  const data = await codec.encodeText(value, "utf-8");
  return crypto.rsaEncrypt({ padding: "pkcs1-v1_5" }, publicPem, data);
}
~~~

对 2048 位密钥，OAEP 配合 SHA-256 最多加密 190 字节，PKCS#1 v1.5 最多加密 245 字节。长度按编码后的字节计算。新协议优先使用 OAEP 封装短密钥，再用 AES-GCM 加密正文。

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
