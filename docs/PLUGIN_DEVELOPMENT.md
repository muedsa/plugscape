# 插件开发指南

本指南使用 TypeScript 从零编写一个可安装的 Plugscape 插件。示例在本仓库的 pnpm 工作区内开发，使用 `@plugscape/sdk` 的类型和运行时 API，并用 `@plugscape/testing` 在 Node.js 中测试。准备 Node.js 和 pnpm 后，在仓库根目录操作。 [开发环境](../README.md#从源码运行)

## 创建最小插件

在 `examples/my-source/` 下创建以下文件。根目录的 pnpm 配置会识别此包，该目录用于本地开发。

~~~text
examples/my-source/
├── package.json
├── plugin.json
├── tsconfig.json
├── src/
│   └── index.ts
└── test/
    └── source.test.ts
~~~

### package.json

构建时把第三方依赖和自己的模块编译到一个 ESM 文件中。`@plugscape/sdk` 由宿主提供，通过 `--external:@plugscape/sdk` 保留它的导入。

~~~json
{
  "name": "@plugscape/example-my-source",
  "private": true,
  "version": "0.1.0",
  "type": "module",
  "scripts": {
    "build": "esbuild src/index.ts --bundle --platform=browser --format=esm --target=es2020 --external:@plugscape/sdk --outfile=dist/main.js",
    "typecheck": "tsc -p tsconfig.json",
    "test": "vitest run"
  },
  "dependencies": {
    "@plugscape/sdk": "workspace:*"
  },
  "devDependencies": {
    "@plugscape/testing": "workspace:*",
    "@types/node": "^24.0.0",
    "esbuild": "0.28.2",
    "typescript": "^5.7.0",
    "vitest": "4.1.11"
  }
}
~~~

### tsconfig.json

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

### plugin.json

示例提供插件首页、聚合和单插件搜索，并发布一个可订阅的首页渠道。插件通过播放器打开一个公开的 MP4 测试流。

在支持 JSON Schema 的编辑器里打开清单，可通过 `$schema` 获得字段补全、中文说明和类型校验。 [清单 Schema](../sdk/schema/plugin.schema.json)

~~~json
{
  "$schema": "../../sdk/schema/plugin.schema.json",
  "id": "com.example.my-source",
  "name": "我的示例源",
  "version": "0.1.0",
  "apiVersion": "1.0",
  "entry": "main.js",
  "capabilities": {
    "home": true,
    "search": true,
    "globalSearch": true
  },
  "channels": [
    { "id": "demo", "title": "演示视频" }
  ]
}
~~~

### src/index.ts

列表只返回作品摘要。点击卡片后，宿主把作品 ID 交给 `getDetail`。选择剧集后，宿主再把完整的剧集对象交给 `resolvePlay`。

~~~ts
import { defineSource, SourceError } from "@plugscape/sdk";

const streamUrl =
  "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4";

const video = { id: "demo-video", title: "西瓜播放器演示视频" };

export default defineSource({
  async home() {
    return {
      rows: [
        { id: "demo", title: "演示视频", layout: "text", items: [video] },
      ],
    };
  },

  async getChannel(channelId) {
    if (channelId !== "demo") {
      throw new SourceError("NOT_FOUND", "渠道不存在");
    }
    return { layout: "text", items: [video] };
  },

  search(query, options) {
    const match = (options?.page ?? 1) === 1 && video.title.includes(query.trim());
    return { items: match ? [video] : [], hasMore: false };
  },

  getDetail(id) {
    if (id !== video.id) {
      throw new SourceError("NOT_FOUND", "视频不存在");
    }
    return {
      ...video,
      description: "一段用于验证详情页和播放流程的公开测试视频。",
      episodes: [
        { id: "main", title: "正片", extras: { streamUrl } },
      ],
    };
  },

  resolvePlay(episode) {
    const url = episode.extras?.streamUrl;
    if (!url) {
      throw new SourceError("NOT_FOUND", "剧集缺少播放地址");
    }
    return { url, kind: "mp4" };
  },
});
~~~

### test/source.test.ts

测试宿主可以直接调用插件方法。使用 `finally` 恢复 Node 进程的宿主桥，避免影响同进程的其他测试。

~~~ts
import { createMockHost } from "@plugscape/testing";
import type { MediaDetail, PlaybackDescriptor } from "@plugscape/sdk";
import { expect, it } from "vitest";
import source from "../src/index";

it("从渠道进入详情后可以解析正片地址", async () => {
  const host = createMockHost();

  try {
    await expect(host.call(source, "getChannel", ["demo"])).resolves.toMatchObject({
      items: [{ id: "demo-video" }],
    });

    const detail = await host.call<MediaDetail>(source, "getDetail", ["demo-video"]);
    expect(detail.episodes).toHaveLength(1);

    const playback = await host.call<PlaybackDescriptor>(
      source,
      "resolvePlay",
      [detail.episodes?.[0]],
    );
    expect(playback.kind).toBe("mp4");
    expect(playback.url).toMatch(/xgplayer-demo-720p\.mp4$/);
  } finally {
    host.restore();
  }
});
~~~

### 构建并导入

在仓库根目录执行。新增工作区包时，pnpm 需要更新工作区锁文件。

~~~sh
pnpm install --no-frozen-lockfile
pnpm -C sdk build
pnpm -C testing build
pnpm -C examples/my-source typecheck
pnpm -C examples/my-source test
pnpm -C examples/my-source build
~~~

把 `plugin.json` 和 `dist/main.js` 都放在 ZIP 根目录。Windows PowerShell 可以执行以下命令。

~~~powershell
Compress-Archive -LiteralPath 'examples/my-source/plugin.json','examples/my-source/dist/main.js' -DestinationPath 'examples/my-source/dist/my-source.zip' -Force
~~~

macOS 或 Linux 可以用 `zip -j examples/my-source/dist/my-source.zip examples/my-source/plugin.json examples/my-source/dist/main.js`。随后在应用的「插件源 → 安装插件」中导入 ZIP，点击「进入」打开插件首页，选择视频和正片。若要在应用首页看到该列表，在「管理渠道」中订阅「演示视频」。 [文件与 URL 安装步骤](PLUGIN_INSTALL.md)

## 在独立仓库开发插件

独立仓库可以沿用上面的构建配置。Plugscape 使用同一个 `sdk-vX.Y.Z` 标签将 SDK 和测试工具发布到 GitHub Packages。

在插件仓库根目录创建 `.npmrc`。

~~~ini
@muedsa:registry=https://npm.pkg.github.com
//npm.pkg.github.com/:_authToken=${NODE_AUTH_TOKEN}
~~~

通过环境变量 `NODE_AUTH_TOKEN` 提供具有 `read:packages` 权限、且可读取这两个包的 GitHub 经典个人访问令牌。在 GitHub Actions 中，如果插件仓库已有这两个包的访问权限，也可以将具有 `packages: read` 权限的 `GITHUB_TOKEN` 传给该环境变量。 [GitHub Packages 的 npm 认证说明](https://docs.github.com/packages/working-with-a-github-packages-registry/working-with-the-npm-registry#authenticating-to-github-packages)

如果从上面的示例复制了 `package.json`，先移除两条 `workspace:*` 依赖。SDK 与测试工具使用同一版本。以下命令安装 `sdk-v3.0.0` 发布的两个包。

~~~sh
pnpm add '@plugscape/sdk@npm:@muedsa/plugscape-sdk@3.0.0'
pnpm add -D '@plugscape/testing@npm:@muedsa/plugscape-testing@3.0.0'
~~~

通过 npm 别名，插件代码继续从 `@plugscape/sdk` 导入，Node.js 测试从 `@plugscape/testing` 导入。保留构建配置中的 `--external:@plugscape/sdk`，由应用在运行时提供 SDK。

本地验证尚未发布的 SDK 时，也可以构建后在 Plugscape 的 `sdk/` 目录执行 `pnpm pack`，然后在自己的插件工程中通过 `pnpm add /path/to/plugscape-sdk-3.0.0.tgz` 安装。

独立仓库可将 `plugin.json` 顶层的 `$schema` 设为主分支的 Schema 地址。

~~~text
https://raw.githubusercontent.com/muedsa/plugscape/refs/heads/main/sdk/schema/plugin.schema.json
~~~

需要固定校验规则时，把 URL 中的 `refs/heads/main` 换成包含该文件的 SDK 发布标签，例如 `refs/tags/sdk-vX.Y.Z`。使用 npm 别名安装包含 Schema 的 SDK 后，也可以将 `$schema` 写成 `./node_modules/@plugscape/sdk/schema/plugin.schema.json`，在本地离线校验。

## 清单与会话

| 字段 | 写法 |
| --- | --- |
| `id` | 使用 3–64 个小写字母、数字、点、下划线或连字符，例如 `com.example.my-source`。发布后保持稳定 |
| `name`、`description`、`author`、`homepage`、`license` | 用于展示插件信息。至少填写 `name` |
| `version` | 插件发行版本。使用 SemVer，发布新包时提高版本号 |
| `apiVersion` | 宿主契约版本，当前填写 `"1.0"` |
| `entry` | 必填。相对于插件包根目录的入口脚本路径，例如 `main.js`。对应模块须默认导出插件对象 |
| `capabilities` | 声明 `home`、`search`、`globalSearch`、`catalog` 等能力。两个搜索开关默认开启，只做浏览的插件把两项都设为 `false` |
| `channels` | 声明 App 首页可订阅的渠道，每项包含唯一的 `id` 和 `title`，需要实现 `getChannel` |
| `pages`、`settings` | 声明自定义页面入口和宿主可生成的配置表单 |
| `permissions` | 按使用的宿主能力声明权限，例如 `network`、`storage`、`secrets` |

`init()` 可用于读取设置、恢复登录状态或准备会话内缓存。安装时应用加载入口并校验导出。新会话首次执行业务方法前等待 `init()`，插件重载、更新、设置变化或开启独立的实时弹幕会话时都可能再次初始化。需要跨会话保留的值应交给宿主存储。 [清单模型](../plugin-api/src/commonMain/kotlin/com/muedsa/plugscape/plugin/api/Manifest.kt) · [会话和方法签名](../sdk/src/source.ts)

## 首页、渠道、搜索和目录

| 想提供的功能 | 实现方式 |
| --- | --- |
| 插件首页 | 声明 `capabilities.home`，实现 `home()` 返回 `{ rows: MediaRow[] }` |
| 应用首页内容 | 声明 `channels`，实现 `getChannel(id)` 返回 `{ items, layout?, aspect? }`。用户订阅后，应用才请求该渠道 |
| 搜索 | 实现 `search(query, options)`。将 `options.page` 视作从 1 开始的页码，有下一页时返回 `hasMore: true` |
| 带筛选的目录 | 声明 `capabilities.catalog`，用 `catalogConfig()` 提供筛选组，用 `catalog(selection, cursor?)` 返回 `{ items, next? }` |

同一作品在渠道、搜索和目录中使用同一个 `MediaSummary.id`。卡片可带封面 `cover: { url, aspect }`、简短说明 `subtitle` 和角标 `badge`。比例是图片宽度除以高度的正数，可以返回任意有效宽高比。栏目内使用相同尺寸时，可直接提供 `MediaRow.aspect`，不同栏目可分别设置。缺少图片的栏目可以使用 `layout: "text"` 并省略 `cover`。

目录的 `selection` 以筛选组的 `key` 为键，组内选项值以字符串数组表示，例如 `{ region: ["cn"], genre: ["action", "comedy"] }`。首屏查询不传游标。有下一页时返回 `next`，宿主会把它原样传回。 [搜索与目录类型](../sdk/src/discovery.ts) · [媒体类型](../sdk/src/media.ts)

## 详情、线路和播放地址

- `getDetail(mediaId)` 返回标题、简介、封面或横向背景图、剧集和可选的推荐栏目。单部电影也可以用一条 `Episode` 表达。
- 单线路作品填写 `episodes`。多线路作品填写 `playSources: [{ id, name, episodes }]`。剧集 ID 在所属线路内保持唯一，不同线路可复用同一 ID。
- 当不同线路确实对应同一集时，给它们相同的 `canonicalEpisodeId`。同一插件同一作品下的这些剧集共享一条进度记录。为上游请求保留各自的 `episode.extras`，例如视频 ID 或渠道码。
- `resolvePlay(episode, options)` 返回 `{ url, kind?, headers?, live?, durationMs?, startPositionMs?, alternatives? }`。多线路可以按 `options.lineId` 取对应的流。上游缺少时长时可省略该字段，应用采用播放器读到的时长。
- `alternatives` 的每一项包含 `id`、`label`、`url`、`kind` 以及可选的 `headers`。所有候选应对应同一播放时间轴。给每个地址提供自己需要的完整请求头，省略时该地址采用空请求头。
- 播放描述的 `skipSegments` 在下一版接入，`subtitles` 暂未安排。开发首版插件时按当前可用字段实现。 [播放描述类型](../sdk/src/playback.ts) · [双线路与备用地址示例](../examples/simple/src/media.ts)

## 网络、存储与登录

通过 `http.fetch` 请求上游，清单声明 `network`。选择 `responseType: "text"`、`"json"` 或 `"bytes"` 后，返回值包含相应的正文属性和 `status`、`headers`、`finalUrl`。默认模式是 `text`。先读状态码，再按站点契约校验正文结构。上游可能返回空的重定向或错误响应，这类接口宜先用文本模式读取。

~~~ts
import { http, SourceError } from "@plugscape/sdk";

async function requestPage(url: string) {
  const response = await http.fetch(url, { redirect: "manual" });
  if (response.status >= 300 && response.status < 400) {
    const location = Object.entries(response.headers)
      .find(([name]) => name.toLowerCase() === "location")?.[1];

    if (location) {
      return { redirectTo: new URL(location, response.finalUrl).href };
    }
  }

  if (response.status !== 200) {
    throw new SourceError("NETWORK", "来源服务暂时不可用");
  }
  return { body: response.text ?? "" };
}
~~~

`manual` 模式保留首跳的状态和 `Location`。宿主仍处理该跳的 `Set-Cookie`，后续 `http.fetch` 自动携带匹配 URL 的 Cookie。插件 Cookie 按插件隔离并加密保存，业务代码优先使用自动 Cookie 匹配。播放器和图片加载走各自的请求路径。取流时按需提供播放器所需的请求头，封面和背景图应提供宿主可直接访问的 URL。 [HTTP 类型与示例](../sdk/src/http.ts)

| 用途 | 宿主能力 |
| --- | --- |
| 普通配置或小型 JSON 缓存 | `storage.get/set/delete/keys`，清单声明 `storage` |
| 读取用户保存的插件设置 | `settings.get(key)`，对应清单中的字段键，返回字符串或 `null` |
| 保存登录令牌等秘密 | `secrets.get/set/delete`，清单声明 `secrets` |
| 诊断日志 | `log.info/warn/error`。记录事件和状态，省略账号凭据、Cookie 和验证码 |

宿主提供定时器、Base64、UTF-8 编解码和 `URL` 等基础 API。SDK 3.0.0 提供 `dom`、`crypto`、`codec`、`compression`、`assets` 和 `protobuf` 原生接口。网络调用可使用 `http.fetchDom`、`cookies` 和 `ws.connect`，需要在清单中声明 `network`。调用这些接口时，请使用包含对应原生能力的 Plugscape 宿主。 [SDK 导出](../sdk/src/index.ts) · [HTTP 接口](../sdk/src/http.ts) · [WebSocket 接口](../sdk/src/websocket.ts)

## 设置页和自定义交互

1. **声明式设置。** 在清单的 `settings` 中填写字段 `key`、`type`、`label`，按需提供 `default`、`options` 和 `required`。宿主生成设置界面，用 `settings.get(key)` 读取保存后的值。
2. **自定义页面。** 在清单的 `pages` 中声明入口。用 `getPage(pageId, args, { settings })` 返回 `PageSpec`，用 `onPageEvent(pageId, event)` 处理表单、按钮和定时轮询。页面可组合文字、图片、媒体列表和表单，也可展示二维码或验证码。
3. **后续操作。** 在 `onPageEvent` 中返回 `update`、`openPage`、`openMedia` 或 `close`，由宿主处理导航。用 `event.state` 读回本轮的挑战 ID 等流程数据。
4. **在业务中请求登录或验证。** 在目录、搜索、详情、取流或插件页面等操作发现需要交互时，抛出 `SourceError("AUTH_REQUIRED", message, { pageId, args })`。有 `pageId` 时宿主自动打开验证页，并将 `args` 传给 `getPage`。`pageId` 为空时只显示错误。省略 `message` 时显示「需要登录或验证」。

表单支持 `text`、`textarea`、`password`、`number`、`switch`、`checkbox`、`select`、`multiselect` 和 `hidden`。提交值都是字符串。多选值用 JSON 数组字符串，轮询间隔最小为 1000 毫秒。`webview` 目前显示支持提示。

目录接口收到验证码挑战后，调用 `requireVerification`。插件在 `getPage` 中通过 `args.challengeId` 找到本次挑战的图片，再用 `captchaPage` 生成页面。

~~~ts
import { SourceError, type PageSpec } from "@plugscape/sdk";

function requireVerification(challengeId: string): never {
  throw new SourceError("AUTH_REQUIRED", "目录需要验证码", {
    pageId: "catalog-captcha",
    args: { challengeId },
  });
}

function captchaPage(imageUrl: string, challengeId: string): PageSpec {
  return {
    id: "catalog-captcha",
    type: "captcha",
    title: "输入验证码",
    imageUrl,
    fields: [{ key: "code", label: "验证码", required: true }],
    actions: [{ id: "submit", label: "验证", style: "primary" }],
    state: { challengeId },
  };
}
~~~

提交时在 `onPageEvent` 中用 `event.state.challengeId` 和 `event.values.code` 调用站点校验。成功后保存会话并返回 `{ type: "close" }`，宿主会按原筛选条件与游标重试。验证失败时可用 `{ type: "update", page }` 展示校验结果或更新验证码。

[页面类型和字段说明](../sdk/src/pages.ts) · [验证码交互及登录重试测试](../plugin-runtime/src/jvmTest/kotlin/com/muedsa/plugscape/plugin/runtime/content/ExampleBundleTest.kt)

## 追加弹幕

在剧集的 `danmaku` 中返回 `{ type: "custom", static: true, stream: true }`。只实现一种弹幕时只打开对应的标志。作品级描述也可作为未指定弹幕的剧集的默认值。需要对单集关闭时返回 `{ type: "none" }`。

- `getDanmaku(episode)` 在开播前返回静态弹幕数组。每项至少提供 `timeMs` 和 `text`。可选的 `size` 是正整数基础字号，应用会按用户设置缩放。
- `getDanmakuStream(episode, emit)` 在播放会话中调用。`emit` 推送不带 `timeMs` 的批次，应用以接收时的播放位置为准。启动定时器或订阅后尽快返回清理函数，页面离开或关闭弹幕时释放资源。
- 首版由插件自己取得并解析上游弹幕。直接返回 SDK 定义的评论数组。宿主的 `dandanplay` 匹配与拉取仍待接入。 [弹幕类型](../sdk/src/playback.ts) · [静态与实时弹幕示例](../examples/simple/src/danmaku.ts)

## 调试与发布

- 用 `createMockHost({ http, settings, storage })` 测试正常返回、空结果、请求失败、登录重试和参数传递。Mock 的 `http.requests` 可以检查发出的请求。
- 在应用安装自己的 ZIP，再验证插件首页、应用渠道、绑定的页面和播放。准备更新前用相同插件 ID 安装新版，验证现有收藏和观看进度能继续匹配。
- 发布 ZIP 或 npm 包时，让清单与编译后的入口一起分发。使用相同插件 ID 和递增的 `version` 维护更新路径。通过 GitHub 或 Gitee 分发时，把 ZIP 上传为发行版附件。清单版本为 `1.2.3` 时，可用 `v1.2.3` 标签和 `my-plugin-1.2.3.zip` 文件名。 [安装和更新规则](PLUGIN_INSTALL.md)

Simple 示例提供完整的 TypeScript 入口、清单和测试，可对照它实现双线路、声明式设置、验证码和弹幕。 [Simple 示例](../examples/simple/README.md)
