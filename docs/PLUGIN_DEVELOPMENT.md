# Plugscape 插件开发指南

Plugscape 插件是一个 JavaScript ESM bundle，根目录的 `plugin.json` 说明宿主如何加载它。插件返回作品、剧集、播放地址和页面描述，宿主提供界面、播放器、收藏、观看记录、网络和数据存储。同一个插件包可以安装到 Android 手机、Android TV 和桌面端。

| 你要做什么 | 从这里开始 |
| --- | --- |
| 生成一个能安装、搜索和播放的插件 | [从零创建插件](#从零创建插件) |
| 提供首页、渠道、目录、搜索、详情、多线路、分轨或弹幕 | [内容与播放](PLUGIN_CONTENT.md) |
| 给 DASH、分片 MP4 或独立音轨指定已知的播放密钥 | [CENC 与 ClearKey](PLUGIN_CONTENT.md#cenc-与-clearkey) |
| 实现设置、表单、登录、验证码、扫码和详情按钮 | [设置与交互页面](PLUGIN_PAGES.md) |
| 请求 HTTP、管理 Cookie、存储数据或使用 WebSocket | [宿主 API](PLUGIN_HOST_API.md) |
| 使用原生 DOM、哈希、加解密、压缩或 Protobuf | [原生数据 API](PLUGIN_NATIVE_API.md) |
| 为插件编写不依赖站点的测试 | [测试工具](../testing/README.md) |
| 阅读已接入多种能力的完整项目 | [Simple 示例](../examples/simple/README.md) |

## 插件要实现哪些方法

在清单中用 `entry` 指向 ESM 入口。该模块须默认导出一个插件对象，按清单声明和用户可执行的动作实现方法。用 `defineSource` 为对象获得 TypeScript 类型提示。 [入口类型](../sdk/src/source.ts)

| 功能 | 插件实现 | 宿主如何使用 |
| --- | --- | --- |
| 初始化 | `init()`，可选 | 每个业务会话首次调用之前等待初始化完成 |
| 插件首页 | `home()`，并声明 `capabilities.home: true` | 打开插件的首页时获取栏目 |
| App 首页订阅 | `getChannel(channelId)`，并声明 `channels` | 用户订阅后按渠道 ID 查询，ID 和标题取自清单 |
| 搜索 | `search(query, options)`，由 `capabilities.search` 和 `globalSearch` 控制 | 两种入口共用方法，页码从 1 开始 |
| 目录 | `catalogConfig()`、`catalog(selection, cursor)`，并声明 `capabilities.catalog: true` | 先读筛选配置，再读首屏和后续游标 |
| 作品详情 | `getDetail(mediaId)` | 用户打开作品卡片时根据卡片 ID 加载 |
| 播放 | `resolvePlay(episode, options)` | 用户选中剧集后取得播放器能访问的流地址 |
| 自定义页面 | `getPage(pageId, args, ctx)` 和有动作时的 `onPageEvent(pageId, event)` | 根据清单入口、页面返回结果或认证请求打开页面和派发事件 |
| 详情操作 | 在 `getDetail` 返回 `actions`，实现 `onPageEvent("detail", event)` | 宿主回传媒体 ID 和可选线路 ID |
| 自定义静态弹幕 | `getDanmaku(episode)`，设置 `{ type: "custom", static: true }` | 视频预缓冲时并行获取，迟到的弹幕按当前进度显示 |
| 自定义实时弹幕 | `getDanmakuStream(episode, emit)`，设置 `{ type: "custom", stream: true }` | 播放期间收集批次，结束时调用清理函数 |
| 弹弹play | 只返回 `type: "dandanplay"` 的描述 | 宿主负责匹配、请求和绘制 |
| 收藏、最近观看、播放进度 | 使用稳定的作品、线路与剧集 ID | 宿主保存和展示这些记录 |

### 安装时检查哪些方法

安装器加载入口并检查默认导出。请逐项核对清单，所有已开启的能力都要有对应的方法。

| 清单或入口 | 必须可调用的方法 |
| --- | --- |
| `capabilities.search` 或 `capabilities.globalSearch` 为 `true` | `search`。两项默认开启，纯浏览插件须显式将两项都设为 `false` |
| `capabilities.home: true` | `home` |
| `capabilities.catalog: true` | `catalogConfig` 和 `catalog` |
| `channels` 非空 | `getChannel` |
| `pages` 非空 | `getPage`。只有静态 `settings` 时，宿主自动生成表单 |
| 默认导出提供了 `init` | `init` 必须是函数，安装期间不会调用它 |

安装通过只说明清单、入口和声明的方法通过校验。`getDetail`、`resolvePlay`、`onPageEvent`、弹幕方法以及各方法的返回值仍需用业务测试覆盖。 [清单模型](../plugin-api/src/commonMain/kotlin/com/muedsa/plugscape/plugin/api/Manifest.kt) · [入口检查](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/DefaultPluginManager.kt)

## 从零创建插件

### 1. 安装开发依赖

使用 Node.js 24 和 pnpm。在新目录创建 `package.json`，再按下方命令安装依赖。入门示例使用 `sdk-v3.6.0` 对应的 SDK 和测试工具，插件清单的 `apiVersion` 填 `"1.0"`。App 加载构建时嵌入的 SDK，安装 npm 包不会升级宿主。

**版本差异**　当前仓库的 `maxResponseBytes`、`smoothstreaming` 类型、静态设置校验和 `createMockHost({ manifest })` 晚于 `sdk-v3.6.0`。使用这些示例时，请按[本地构建](#使用工作区里的-sdk)联调同一提交的 SDK、测试工具与 App，或使用包含相应变更的后续版本。

**自定义页迁移**　当前 SDK 的 [页面关闭指令](PLUGIN_PAGES.md#页面类型内容和导航) 只包含 `{ type: "close" }`。从旧版迁移时，删除返回对象里的 `result` 字段，在关闭前完成保存或提交。使用 `AUTH_REQUIRED` 时，请先等待凭据写入成功，再关闭验证页。

~~~json
{
  "name": "plugscape-quickstart",
  "version": "1.0.0",
  "private": true,
  "type": "module",
  "scripts": {
    "typecheck": "tsc -p tsconfig.json --noEmit",
    "test": "vitest run",
    "build": "pnpm run typecheck && esbuild src/index.ts --bundle --platform=browser --format=esm --target=es2020 --charset=utf8 --external:@plugscape/sdk --outfile=dist/main.js && node pack.mjs"
  }
}
~~~

在项目根目录创建 `.npmrc`。本地安装时，在当前终端环境中提供具备 `read:packages`、且可读取相关包的 GitHub 经典个人访问令牌 `NODE_AUTH_TOKEN`。CI 可使用对包有读取权限的工作流凭据。 [GitHub Packages 认证](https://docs.github.com/packages/working-with-a-github-packages-registry/working-with-the-npm-registry)

~~~ini
@muedsa:registry=https://npm.pkg.github.com
//npm.pkg.github.com/:_authToken=${NODE_AUTH_TOKEN}
~~~

~~~sh
pnpm add -D '@plugscape/sdk@npm:@muedsa/plugscape-sdk@3.6.0' '@plugscape/testing@npm:@muedsa/plugscape-testing@3.6.0'
pnpm add -D typescript esbuild fflate vitest @types/node
~~~

若 pnpm 12 提示 `ERR_PNPM_IGNORED_BUILDS` 且只列出 `esbuild`，请先确认已安装当前平台的 `@esbuild/*` 可选依赖。此时可在独立插件项目的 `pnpm-workspace.yaml` 合入以下配置，显式禁用该安装脚本，再运行 `pnpm install` 和 `pnpm exec esbuild --version` 验证。请保留现有的其他工作区配置。

~~~yaml
allowBuilds:
  esbuild: false
~~~

保存以下 `tsconfig.json`，让类型检查覆盖插件和 Node 测试。

~~~json
{
  "compilerOptions": {
    "target": "ES2022",
    "module": "ESNext",
    "moduleResolution": "Bundler",
    "lib": ["ES2022"],
    "types": ["node"],
    "strict": true,
    "skipLibCheck": true,
    "noEmit": true
  },
  "include": ["src", "test"]
}
~~~

### 2. 声明清单

将下方内容保存为 `plugin.json`。编辑器可通过 `$schema` 检查属性和提示字段。仓库中的当前 Schema 要求显式填写 `entry`。 [当前清单 Schema](../sdk/schema/plugin.schema.json)

~~~json
{
  "$schema": "https://raw.githubusercontent.com/muedsa/plugscape/main/sdk/schema/plugin.schema.json",
  "id": "com.example.quickstart",
  "name": "我的第一个插件",
  "version": "1.0.0",
  "apiVersion": "1.0",
  "entry": "main.js",
  "description": "提供一个可搜索的演示视频",
  "capabilities": { "home": true, "search": true, "globalSearch": false }
}
~~~

### 3. 编写入口

将下面的代码保存为 `src/index.ts`。卡片使用稳定的作品 ID，详情使用一集表示单个视频。播放地址由宿主直接请求，因此这个插件本身无需 `network` 权限。

~~~ts
import { defineSource, SourceError, type Episode, type MediaSummary } from "@plugscape/sdk";

const work: MediaSummary = { id: "demo-film", title: "演示短片", badge: "MP4" };
const episode: Episode = { id: "full", title: "正片", index: 1 };
const url = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4";

export default defineSource({
  async home() {
    return { rows: [{ id: "latest", title: "最近更新", layout: "text", items: [work] }] };
  },
  search(query, options) {
    const firstPage = (options?.page ?? 1) === 1;
    return { items: firstPage && work.title.includes(query.trim()) ? [work] : [], hasMore: false };
  },
  getDetail(mediaId) {
    if (mediaId !== work.id) throw new SourceError("NOT_FOUND", "作品不存在");
    return { ...work, description: "通过详情页打开一集 MP4 演示视频。", episodes: [episode] };
  },
  resolvePlay(selected) {
    if (selected.id !== episode.id) throw new SourceError("NOT_FOUND", "剧集不存在");
    return { url, kind: "mp4" };
  },
});
~~~

### 4. 测试、打包并安装

保存为 `test/source.test.ts`。这个用例从搜索结果打开详情，再把宿主收到的完整剧集交还给取流方法。

~~~ts
import type { MediaDetail, MediaRow, PlaybackDescriptor, SearchResult } from "@plugscape/sdk";
import { createMockHost } from "@plugscape/testing";
import { expect, it } from "vitest";
import source from "../src/index.js";

it("从首页和搜索结果打开同一部作品并播放正片", async () => {
  const host = createMockHost();
  try {
    const home = await host.call<{ rows: MediaRow[] }>(source, "home");
    const first = await host.call<SearchResult>(source, "search", ["演示", { page: 1 }]);
    const last = await host.call<SearchResult>(source, "search", ["演示", { page: 2 }]);
    expect(first.items).toEqual(home.rows[0].items);
    expect(last.items).toEqual([]);
    const detail = await host.call<MediaDetail>(source, "getDetail", [first.items[0].id]);
    const play = await host.call<PlaybackDescriptor>(source, "resolvePlay", [detail.episodes?.[0], {}]);
    expect(play).toMatchObject({ kind: "mp4", url: expect.stringMatching(/^https:/) });
  } finally {
    host.restore();
  }
});
~~~

`pack.mjs` 将这次构建的清单和入口写入 ZIP 根目录。随包分发其它资源时在 `files` 中显式增加对应文件，例如 `"assets/media.protoset"`，并保留相对目录结构。

~~~js
import { readFile, writeFile } from "node:fs/promises";
import { zipSync } from "fflate";

const manifestBytes = await readFile(new URL("./plugin.json", import.meta.url));
const manifest = JSON.parse(manifestBytes.toString("utf8"));
if (manifest.entry !== "main.js") throw new Error("清单 entry 必须与 ZIP 中的 main.js 一致");

const files = {
  "plugin.json": manifestBytes,
  "main.js": await readFile(new URL("./dist/main.js", import.meta.url)),
};
await writeFile(new URL("./dist/plugin.zip", import.meta.url), zipSync(files));
~~~

~~~sh
pnpm test
pnpm run build
~~~

选择「插件源 → 安装插件 → URL → 选择 zip 文件」，导入 `dist/plugin.zip`。点击「进入插件」，从首页打开「演示短片」，选中「正片」验证播放。插件内搜索「演示」应返回同一张卡片。没有文件选择器的设备可以用 HTTPS ZIP 或发布附件安装。 [各端安装方式](PLUGIN_INSTALL.md)

### 使用工作区里的 SDK

在 Plugscape 仓库内开发时可参考 Simple 的 `workspace:*` 依赖。要在独立插件项目中同时使用本地 SDK 和测试工具，先在 Plugscape 根目录构建两者。

~~~sh
pnpm install --frozen-lockfile
pnpm -C sdk build
pnpm -C testing build
~~~

假设插件目录和 `plugscape/` 同级，在插件目录中执行下列命令，再安装入门示例中的构建和测试依赖。`link:` 直接使用本地包及各自已经安装的依赖。源码修改后重新构建对应包，并重新构建 App 以更新嵌入的 SDK。

~~~sh
pnpm add -D '@plugscape/sdk@link:../plugscape/sdk' '@plugscape/testing@link:../plugscape/testing'
~~~

只需要 SDK 压缩包时，可在 Plugscape 根目录执行 `pnpm -C sdk pack`，再到插件目录执行 `pnpm add -D /path/to/plugscape-sdk-3.6.0.tgz`，以打包输出的路径为准。分享项目源码前，请把本机路径依赖换回可安装的包。 [Simple 依赖](../examples/simple/package.json)

## 清单字段

| 字段 | 规则和示例 |
| --- | --- |
| `id` | 必填。`com.example.quickstart` 使用 3–64 个小写英文字符、数字、点、下划线或连字符。避免以点结尾或使用 `con`、`nul` 等系统保留名称。发布后保持稳定 |
| `name` | 必填。用户在插件列表看到的名称，如 `"我的片库"` |
| `version` | 必填。使用 SemVer，例如 `"1.2.0"`。更新检测和附件匹配依赖这个值 |
| `apiVersion` | 必填。填写 `"1.0"`，对应宿主插件契约 |
| `entry` | 必填。相对于插件包根目录的 ESM 入口，例如 `"main.js"` 或 `"dist/main.js"` |
| `description`、`author`、`homepage`、`license` | 可选的说明、作者、主页和许可证标识，例如 `"GPL-3.0-only"` |
| `icon` | 可选的图标引用字段。当前插件源卡片使用宿主提供的标识样式 |
| `capabilities` | `home`、`catalog`、`live` 默认 `false`，`search`、`globalSearch` 默认 `true`。`danmaku` 可声明 `["custom", "dandanplay"]`，实际请求以详情或剧集的弹幕描述为准 |
| `channels` | `{ id, title }[]`，例如 `[{ "id": "new", "title": "最近更新" }]`，ID 在同一插件内唯一 |
| `pages` | `{ id, title }[]`，例如 `[{ "id": "login", "title": "登录" }]`，ID 和标题非空，ID 在 `pages` 中唯一，用于插件浏览页的可见入口 |
| `settings` | 字段定义数组，例如 `{ "key": "quality", "type": "select", "label": "清晰度", "default": "720p", "options": [{ "label": "720p", "value": "720p" }] }` |
| `permissions` | 按需填写 `["network", "storage", "secrets", "pages"]`。其中前三项由宿主桥检查，对应网络、普通存储和凭据。`pages` 声明页面用途，`webview` 保留在清单契约中 |

`$schema` 可以指向上面的仓库 URL，也可以用项目根目录下的 `./node_modules/@plugscape/sdk/schema/plugin.schema.json`。包内的 Schema 随 SDK 版本发布，`3.6.0` 的 Schema 要求填写 `entry`。若需要自动校验，可用 Ajv 编译当前 Schema 后验证清单。 [Simple 的清单测试](../examples/simple/test/manifest.test.ts)

## 会话与初始化

插件在安装检查和业务会话创建时都会运行模块顶层代码。顶层适合声明函数、常量和小型数据。把读取设置、恢复登录状态和按需拉取远程数据放进业务方法或 `init()`，避免安装时发出业务请求。安装入口检查会验证默认导出和必须存在的方法，首次业务访问时才执行 `init()`。仅使用 `import type` 的插件也能加载，宿主会先准备业务调用所需的 SDK。

实现 `init` 后，宿主会在该会话首次业务调用之前等待它，并复用正常工作的普通会话。保存插件设置、更新插件、停用插件或会话异常回收后，下次访问重新创建会话。省略 `init` 时，当前宿主为每次普通调用使用独立会话。实时弹幕使用另一个独立会话，同样会调用其 `init`。会话内变量适合作为缓存，跨会话需要的数据存进 `storage` 或 `secrets`。 [会话复用实现](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/content/PluginContentService.kt)

在清单的 `settings` 中添加 `{ "key": "country", "type": "text", "label": "地区", "default": "all" }`。把下面的 `init` 和 `home` 合入你的入口对象。宿主会等待异步初始化，所以 `home` 可以直接使用筛选条件。

~~~ts
import { defineSource, settings, type MediaSummary } from "@plugscape/sdk";

const items: MediaSummary[] = [{ id: "world-film", title: "全球片库" }];
let country = "all";

export default defineSource({
  async init() {
    country = (await settings.get("country")) || "all";
  },
  async home() {
    return { rows: [{ title: country === "all" ? "全球片库" : "地区片库", items }] };
  },
});
~~~

业务方法的参数和结果经过 JSON 边界。返回普通对象、数组和 JSON 原始值，作品标识和 `extras` 中的长数字用字符串。`Uint8Array` 适用于原生宿主 API 的参数与返回值。发布前合并相对导入和第三方 JS 依赖，保留 `@plugscape/sdk` 外部导入。Node.js 的文件系统和模块 API 适用于构建、测试脚本，App 中使用对应的宿主能力。 [模块加载](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginModuleProvider.kt) · [宿主 API](PLUGIN_HOST_API.md)

## 发布前检查

- 运行类型检查和用例，验证每张卡片的 ID 能打开详情、每个可见剧集能取流，并测试空列表、末页和错误响应。 [测试工具](../testing/README.md)
- 检查 ZIP 中 `plugin.json`、入口和 `assets/` 的实际路径，包含资源及第三方许可声明。Simple 的构建脚本还会收集打入 bundle 的依赖许可证。 [Simple 构建脚本](../examples/simple/build.mjs)
- 发布 ZIP 时使用相同插件 ID，提高清单版本，在公开发行版上传已构建的附件，例如 `my-plugin-1.2.0.zip`，对应 `v1.2.0`。 [发布附件规则](PLUGIN_INSTALL.md#从-github-或-gitee-的发布附件安装)
- 发布 npm 插件时将清单和编译产物放进包。例如用 `entry: "dist/main.js"`，将 `plugin.json`、`dist/main.js` 和使用的 `assets/` 加到 `package.json` 的 `files`。保持 npm 版本与清单版本相同，再用 `npm pack --dry-run` 核对内容。 [npm 安装规则](PLUGIN_INSTALL.md#从-npm-安装)
- 在真实 App 检查登录、翻页、手机和桌面的卡片布局、TV 遥控器焦点、播放器与续播。定位错误时查看应用日志，宿主的执行时限和 HTTP 超时是独立设置。 [日志与超时](PLUGIN_HOST_API.md#错误日志与执行时限)
