# Plugscape 插件 SDK

`@plugscape/sdk` 提供 TypeScript 插件的类型和宿主接口。插件用 `defineSource()` 声明浏览、搜索、详情和播放能力，Plugscape 调用这些方法并在手机、TV 和桌面端渲染界面。

## 安装

准备 Node.js 24 和 pnpm。在插件项目根目录创建 `.npmrc`。本地安装使用可读取包的 GitHub 经典个人访问令牌，并通过 `NODE_AUTH_TOKEN` 提供，令牌需要 `read:packages` 权限。 [GitHub Packages 认证](https://docs.github.com/packages/working-with-a-github-packages-registry/working-with-the-npm-registry#authenticating-to-github-packages)

~~~ini
@muedsa:registry=https://npm.pkg.github.com
//npm.pkg.github.com/:_authToken=${NODE_AUTH_TOKEN}
~~~

在新的插件目录运行以下命令。npm 别名让开发和运行时都使用 `@plugscape/sdk` 作为导入名称。

~~~sh
pnpm init
pnpm add '@plugscape/sdk@npm:@muedsa/plugscape-sdk@3.3.0'
pnpm add -D esbuild
~~~

## 编写一个可播放的插件

### plugin.json

在项目根目录创建插件清单。示例使用 SDK 3.3.0 和宿主 API `1.0`，提供一个插件首页。清单中的 `id` 用于在安装、更新和存储中识别插件，给自己的插件分配固定且唯一的 ID。`entry` 为必填项，填写相对于插件包根目录的入口脚本路径。 [清单 Schema](schema/plugin.schema.json)

~~~json
{
  "$schema": "https://raw.githubusercontent.com/muedsa/plugscape/refs/tags/sdk-v3.3.0/sdk/schema/plugin.schema.json",
  "id": "com.example.playable-demo",
  "name": "播放示例",
  "version": "1.0.0",
  "apiVersion": "1.0",
  "entry": "main.js",
  "capabilities": {
    "home": true,
    "search": false,
    "globalSearch": false
  }
}
~~~

### src/index.ts

宿主先调用 `home()` 取得卡片。打开作品时，把卡片的 ID 传给 `getDetail()`。选中剧集后，宿主将完整的 `Episode` 交给 `resolvePlay()`，插件可以从 `episode.extras` 读取取流所需的数据。

~~~ts
import { defineSource, SourceError, type PageResult } from "@plugscape/sdk";

const video = { id: "demo-video", title: "演示视频" };
const streamUrl =
  "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4";

export default defineSource({
  async home() {
    return { rows: [{ title: "演示视频", layout: "text", items: [video] }] };
  },

  getDetail(id) {
    if (id !== video.id) throw new SourceError("NOT_FOUND", "作品不存在");
    return {
      ...video,
      episodes: [{ id: "main", title: "正片", extras: { streamUrl } }],
      actions: [{ id: "show-info", label: "作品信息" }],
    };
  },

  resolvePlay(episode) {
    const url = episode.extras?.streamUrl;
    if (!url) throw new SourceError("NOT_FOUND", "剧集缺少播放地址");
    return { url, kind: "mp4" };
  },

  onPageEvent(pageId, event): PageResult {
    if (pageId === "detail" && event.actionId === "show-info") {
      return { type: "toast", message: `作品 ID ${event.state.mediaId}` };
    }
    return { type: "none" };
  },
});
~~~

### 构建和安装

把插件和第三方依赖打包成 ESM 入口。保留 `@plugscape/sdk` 的导入，由 Plugscape 在运行时提供。

~~~sh
pnpm exec esbuild src/index.ts --bundle --platform=browser --format=esm --target=es2020 --charset=utf8 --external:@plugscape/sdk --outfile=dist/main.js
~~~

把 `plugin.json` 和 `main.js` 都放在 ZIP 根目录。在 Windows PowerShell 中执行以下命令。

~~~powershell
Compress-Archive -LiteralPath 'plugin.json','dist/main.js' -DestinationPath 'dist/playable-demo.zip' -Force
~~~

macOS 或 Linux 可以使用 `zip -j dist/playable-demo.zip plugin.json dist/main.js`。在 Plugscape 的「插件源 → 安装插件」导入 ZIP，再进入「播放示例」打开演示视频。 [插件安装指南](../docs/PLUGIN_INSTALL.md)

## 扩展插件能力

| 功能 | 接入方式 |
| --- | --- |
| App 首页订阅 | 在清单中声明 `channels` 并实现 `getChannel(channelId)`。用户订阅后，App 按渠道 ID 加载媒体。 |
| 搜索 | 用 `capabilities.search` 和 `globalSearch` 分别控制插件内与聚合搜索，实现 `search(query, options)` 并按 `options.page` 分页。 |
| 目录筛选 | 开启 `capabilities.catalog`，用 `catalogConfig()` 声明筛选项，用 `catalog(selection, cursor)` 返回结果和下一页游标。 |
| 多线路播放 | 在 `getDetail()` 中按 `playSources` 返回各线路的剧集，在 `resolvePlay()` 中用 `options.lineId` 选择取流方式。可为跨线路的同一集声明 `canonicalEpisodeId` 来共享进度。 |
| 插件页面 | 在清单的 `pages` 中声明入口，用 `getPage()` 返回页面，用 `onPageEvent()` 处理按钮、表单和轮询。详情按钮也走同一事件入口，作品 ID 由 `event.state.mediaId` 提供。 |
| 登录和验证码 | 需要验证时抛出带 `pageId` 的 `SourceError("AUTH_REQUIRED", message, { pageId, args })`。宿主打开该插件的验证页，验证成功并返回后重试原操作。 |

使用 `http.fetch()` 时在清单的 `permissions` 中声明 `network`。普通插件数据可用 `storage`，登录凭据用 `secrets`。需要在会话启动时读设置或恢复状态，可以实现 `init()`，宿主会在首次调用业务方法前等待它完成。 [入口方法](src/source.ts) · [页面协议](src/pages.ts) · [播放描述](src/playback.ts)

## 测试与参考

用 `@plugscape/testing` 在 Node.js 中调用插件入口，模拟 HTTP、设置和存储。测试可断言列表数据、播放地址、认证错误及页面事件结果，再在 App 中验证实际交互。 [测试工具 README](../testing/README.md)

更完整的 TypeScript 工程配置、清单字段和弹幕示例可参考仓库中的开发指南与 Simple 插件。 [插件开发指南](../docs/PLUGIN_DEVELOPMENT.md) · [Simple 示例](../examples/simple/README.md)
