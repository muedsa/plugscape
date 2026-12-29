# Plugscape 插件 SDK

`@plugscape/sdk` 提供插件入口、媒体与页面类型，以及 Plugscape 的宿主 API。开发时从 GitHub Packages 安装，App 运行插件时提供内嵌的同名模块。插件清单的 `apiVersion` 当前填写 `"1.0"`，有别于 npm 包的版本号。 [插件开发指南](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md)

## 安装

在插件项目根目录创建 `.npmrc`，在环境中提供有包读取权限的 `NODE_AUTH_TOKEN`。 [GitHub Packages 的 npm 认证](https://docs.github.com/packages/working-with-a-github-packages-registry/working-with-the-npm-registry)

~~~ini
@muedsa:registry=https://npm.pkg.github.com
//npm.pkg.github.com/:_authToken=${NODE_AUTH_TOKEN}
~~~

~~~sh
pnpm add -D '@plugscape/sdk@npm:@muedsa/plugscape-sdk@4.0.0'
pnpm add -D '@plugscape/testing@npm:@muedsa/plugscape-testing@4.0.0'
pnpm add -D esbuild
~~~

以上命令安装 `sdk-v4.0.0` 对应的包。SDK 4.0.0 新增 `maxResponseBytes` 和 `smoothstreaming` 类型，配套测试工具支持静态设置校验。实际运行时需要 App 支持相应功能，也可以用[同一提交的本地构建](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md#使用工作区里的-sdk)联调。如遇 pnpm 12 的 esbuild 安装脚本提示，见[安装开发依赖](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md#1-安装开发依赖)。

**从 3.x 升级到 4.0.0**　将自定义页的关闭指令改为 `{ type: "close" }`，移除旧的 `result` 字段。插件应在关闭前完成自己的业务操作。验证页先保存凭据再关闭，宿主会重试触发 `AUTH_REQUIRED` 的操作。 [页面导航和认证示例](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_PAGES.md#页面类型内容和导航)

## 最小示例

清单指定入口，开启插件内搜索即可用关键字打开示例短片。保存为 `plugin.json`。

~~~json
{
  "$schema": "https://raw.githubusercontent.com/muedsa/plugscape/main/sdk/schema/plugin.schema.json",
  "id": "com.example.shortfilm",
  "name": "短片示例",
  "version": "1.0.0",
  "apiVersion": "1.0",
  "entry": "main.js",
  "capabilities": { "search": true, "globalSearch": false }
}
~~~

下面是 `src/index.ts`。

~~~ts
import { defineSource, SourceError, type Episode } from "@plugscape/sdk";

const clip = { id: "shortfilm", title: "示例短片" };
const episode: Episode = { id: "main", title: "正片" };
const mp4 = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4";

export default defineSource({
  search(query, options) {
    return { items: (options?.page ?? 1) === 1 && clip.title.includes(query.trim()) ? [clip] : [] };
  },
  getDetail(id) {
    if (id !== clip.id) throw new SourceError("NOT_FOUND", "作品不存在");
    return { ...clip, episodes: [episode] };
  },
  resolvePlay(episode) {
    if (episode.id !== "main") throw new SourceError("NOT_FOUND", "剧集不存在");
    return { url: mp4, kind: "mp4" };
  },
});
~~~

将入口 bundle 为 ESM，保留 `@plugscape/sdk` 导入。将生成的 `main.js` 和 `plugin.json` 放入 ZIP 根目录。若同时发布资源，将文件打包在代码所引用的相对路径。 [构建、测试和安装的完整步骤](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md#从零创建插件)

~~~sh
pnpm exec esbuild src/index.ts --bundle --platform=browser --format=esm --target=es2020 --external:@plugscape/sdk --outfile=dist/main.js
~~~

选择「插件源 → 安装插件 → URL → 选择 zip 文件」，安装后在插件内搜索「示例」。两个搜索开关默认开启，任意一个开启时必须实现 `search`。本例只开启插件内搜索。纯浏览插件应显式关闭这两项。

启用 `home` 时实现 `home()`，启用 `catalog` 时同时实现 `catalogConfig()` 和 `catalog()`。声明非空 `channels` 或 `pages` 时分别实现 `getChannel()` 或 `getPage()`。安装器检查这些方法是否可调用，实际详情、取流和交互应在测试中另外验证。 [安装时检查哪些方法](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md#安装时检查哪些方法)

## 解析 HLS 与直播数据

以下接口需要 App 内嵌的 SDK 和开发时安装的 SDK 都提供对应方法。本地解析不需要网络权限。下面的函数接收已经取得的播放清单，传入重定向后的 URL，提取可供展示的清晰度或当前窗口的播放信息。

~~~ts
import { hls } from "@plugscape/sdk";

export async function playlistInfo(text: string, finalUrl: string) {
  const list = await hls.parse(text, { baseUrl: finalUrl, includeSegments: false });
  if (list.type === "master") {
    return list.variants.map(({ url, height, bandwidth }) => ({ url, height, bandwidth }));
  }
  return { live: list.live, windowMs: list.durationMs, count: list.segmentCount };
}
~~~

需要处理二进制弹幕时，用 `bytes.splitFrames` 拆出完整包，把 `remaining` 留给同一连接的下一条消息。`checksum.calculate` 提供 CRC32 和 Adler32 校验。按口令派生密钥时可使用 `crypto.pbkdf2`。测试包已内置这些方法，可以提供固定输入直接断言结果。

## 能力文档

| 开发内容 | 参考 |
| --- | --- |
| `init`、清单、入口、打包 | [插件开发指南](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_DEVELOPMENT.md) |
| `home`、`getChannel`、`search`、`catalog`、详情与取流、弹幕 | [内容与播放](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_CONTENT.md) |
| `resolvePlay` 返回 `drm`、单密钥与多密钥、备用地址和独立音轨 | [CENC 与 ClearKey](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_CONTENT.md#cenc-与-clearkey) |
| `getPage`、`onPageEvent`、自动设置、认证与详情动作 | [设置与交互页面](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_PAGES.md) |
| `http`、`cookies`、`ws`、`settings`、`storage`、`secrets`、`log` 和 `SourceError` | [宿主 API](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_HOST_API.md) |
| `dom` 批量文本清洗、`json` 大整数、`codec`、`Base64` 自定义字符表、`bytes`、`compression`、`assets` | [原生数据 API](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md) |
| `binary.transform` 一次完成解码、解密、解压和结构化解析 | [连续处理](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#连续处理) |
| `hls.parse` 解析主清单、音轨、分片和直播窗口 | [HLS 播放清单](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#hls-播放清单) |
| `bytes.splitFrames` 解析长度字段并保留半包，`checksum.calculate` 校验原始字节 | [直播二进制分包](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#直播二进制分包) · [校验和](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#校验和) |
| `crypto.pbkdf2` 以口令、盐和迭代次数派生密钥 | [PBKDF2 口令派生](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#pbkdf2-口令派生) |
| `protobuf` 原始字段编解码、批量解码、嵌套字段提取和描述集 | [Protobuf](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#protobuf) |
| `crypto.encryptBatch`、`crypto.decryptBatch` | [批量对称加解密](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#批量对称加解密) |
| `crypto` 摘要、HMAC、P-256 ECDH、HKDF、AES、ChaCha20-Poly1305、RSA 加解密与签名验签 | [摘要、签名与加解密](https://github.com/muedsa/plugscape/blob/main/docs/PLUGIN_NATIVE_API.md#摘要签名与加解密) |
| `createMockHost`、请求 fixture、页面测试 | [测试工具](https://github.com/muedsa/plugscape/tree/main/testing) |
| 完整的 TypeScript 示例 | [Simple 示例](https://github.com/muedsa/plugscape/tree/main/examples/simple) |
