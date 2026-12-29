# 插件设置与交互页面

宿主在三端渲染表单、二维码、验证码图片和媒体列表。插件用 `getPage(pageId, args, ctx)` 描述页面，用 `onPageEvent(pageId, event)` 响应用户操作和轮询。清单中的 `pages` 决定插件页上可见的入口，其他页面可以通过导航结果或认证请求按需打开。 [页面契约](../sdk/src/pages.ts)

## 清单设置与自动保存

在 `plugin.json` 的 `settings` 声明设置项。宿主自动生成「设置」入口，有效修改随输入保存。`settings.get(key)` 优先返回已保存值，再读清单默认值。未声明的键返回 `null`。`getPage` 的 `ctx.settings` 同样提供已合并默认值的字符串字典。保存内容改变后，宿主会重建普通插件会话，以便下次 `init()` 读取新设置。

同一个字段协议也用于自定义页面。清单设置必须填写 `type`。自定义页省略 `type` 时使用 `text`。

| 类型 | 使用案例 | 默认值及提交格式 |
| --- | --- | --- |
| `text` | 站点地区、账号 | 普通字符串，如 `"cn"` |
| `textarea` | 关键词列表或备注 | 多行字符串 |
| `password` | 密码或访问令牌输入 | 遮盖界面显示。清单设置由宿主加密保存，自定义页需在事件处理器中主动调用 `secrets.set` 保存凭据 |
| `number` | 每页条数 | 字符串，如 `"20"`。转换后再检查业务允许的范围 |
| `switch` | 启用某功能 | `"true"` 或 `"false"` |
| `checkbox` | 同意确认 | `"true"` 或 `"false"`。必填复选框必须勾选 |
| `select` | 默认线路 | `options[].value` 单个值 |
| `multiselect` | 接受的播放格式 | JSON 数组字符串，如 `"[\"hls\",\"mp4\"]"`。空选择用 `"[]"` |
| `hidden` | 动作上下文的可回传字段 | 宿主保留字符串值，界面隐藏控件 |

### 静态设置的校验与默认值

宿主在安装、升级和重新读取插件时检查 `plugin.json` 的 `settings`。这些检查只读取清单，不调用插件业务方法。升级包的设置不合法时，已安装的有效版本仍可使用。旧版宿主已经装入的不合规插件会显示为不可用，管理入口和用户数据仍保留，可重新安装修正后的包。

- 每个字段都要写 `key`、`label` 和上表中的一种 `type`。`key` 不能是空串或全空白，在整个 `settings` 中必须唯一，包括 `hidden`。例如 `settings[1].key` 与前一项重复，表示第二个字段要换一个键。
- `select` 和 `multiselect` 至少提供一个选项。选项的 `label` 不能是空串或全空白，同一设置的 `value` 不能重复。比较时保留大小写和空格。可以用 `{ "label": "自动", "value": "" }` 表示自动选择。
- 有明确默认值时，`default` 必须写成字符串。开关和复选框只接受 `"true"`、`"false"`。数字必须是有限的十进制数，可以使用科学计数法，如 `"1.5e2"`。不要直接填写 JSON 布尔值或数字。
- 单选的显式默认值必须对应一个选项，`"default": ""` 也需要有值为 `""` 的选项。多选的默认值是字符串数组经 JSON 编码后的字符串，数组内的值必须来自选项且不能重复。在构建脚本中可用 `JSON.stringify(["hls", "mp4"])` 生成。
- 省略 `default` 或填写 `null` 时，`switch` 和 `checkbox` 返回 `"false"`，`multiselect` 返回 `"[]"`，其余类型返回 `""`。单选不会自动选中第一项。用户已经保存的值优先，包括空字符串。

`placeholder` 用于输入提示。`required` 约束用户填写表单，安装时可以不提供默认值。如果单选为必填项，请用 `"auto"` 等非空值表示“自动”，空字符串会被视为未填写。插件仍需检查站点要求的取值范围。清单随插件一起分发，请勿把真实密码或令牌写入默认值。

### 示例清单

本页示例共用以下清单。将它保存为 `plugin.json`，再按后面的代码创建 `src/index.ts` 和 `src/login.ts`。构建方式见[入门教程](PLUGIN_DEVELOPMENT.md#从零创建插件)。

~~~json
{
  "$schema": "https://raw.githubusercontent.com/muedsa/plugscape/main/sdk/schema/plugin.schema.json",
  "id": "com.example.pages",
  "name": "页面与验证示例",
  "version": "1.0.0",
  "apiVersion": "1.0",
  "entry": "main.js",
  "capabilities": { "home": true, "search": false, "globalSearch": false },
  "permissions": ["pages", "storage", "secrets"],
  "settings": [
    { "key": "pageSize", "type": "number", "label": "每页条数", "default": "20", "required": true },
    { "key": "showPreview", "type": "switch", "label": "展示预告", "default": "true" },
    {
      "key": "quality", "type": "select", "label": "默认清晰度", "default": "720p",
      "options": [{ "label": "标清", "value": "480p" }, { "label": "高清", "value": "720p" }]
    },
    {
      "key": "formats", "type": "multiselect", "label": "可用格式", "default": "[\"hls\",\"mp4\"]",
      "options": [{ "label": "HLS", "value": "hls" }, { "label": "MP4", "value": "mp4" }]
    }
  ],
  "pages": [
    { "id": "preferences", "title": "自定义表单" },
    { "id": "spotlight", "title": "专题页" },
    { "id": "login", "title": "验证码登录" },
    { "id": "qr-login", "title": "扫码登录演示" }
  ]
}
~~~

清单的自动保存页使用 `"settings"` 作为页面 ID。需要自行定义设置界面时，可在 `pages` 显式声明同 ID 的项目，并用 `getPage("settings", args, ctx)` 自行组装。此时按正常自定义页面处理，设置通过 `ctx.settings` 或 `settings.get` 读取。自定义表单通过 `onPageEvent` 显式将自己的配置保存进 `storage`，凭据保存进 `secrets`。SDK 的 `settings` 提供读取方法。

### 在打包前测试清单

[JSON Schema](../sdk/schema/plugin.schema.json) 能检查字段结构、选项数量和部分默认值格式。两个不同标签的设置如果使用了同一个键，Schema 的 `uniqueItems` 无法识别。用 [测试工具](../testing/README.md#校验清单设置) 的 `validateManifestSettings` 补充检查键和选项值是否重复、默认值是否属于候选项。`validateManifestSettings` 和 `createMockHost({ manifest })` 需要[当前仓库的测试工具](PLUGIN_DEVELOPMENT.md#使用工作区里的-sdk)或含该功能的后续版本。以下用例读取上面的清单，可保存为 `test/manifest.test.ts`。

~~~ts
import { readFileSync } from "node:fs";
import { settings } from "@plugscape/sdk";
import { createMockHost, validateManifestSettings } from "@plugscape/testing";
import { expect, it } from "vitest";

const manifest = JSON.parse(readFileSync(new URL("../plugin.json", import.meta.url), "utf8"));

it("读取清单默认值，并优先使用用户保存的清晰度", async () => {
  const defaults = validateManifestSettings(manifest);
  expect(defaults.quality).toBe("720p");
  expect(JSON.parse(defaults.formats)).toEqual(["hls", "mp4"]);

  const host = createMockHost({ manifest, settings: { quality: "480p" } });
  try {
    expect(await settings.get("quality")).toBe("480p");
    expect(await settings.get("showPreview")).toBe("true");
    expect(await settings.get("unknown")).toBeNull();
  } finally {
    host.restore();
  }
});
~~~

## 页面类型、内容和导航

| `PageSpec.type` | 常用组合 |
| --- | --- |
| `form` | `fields` 加 `actions`，用于文本输入和表单提交 |
| `captcha` | `imageUrl`、`fields` 和 `state`，用于挑战图和验证码 |
| `qr` | `qr: { data, imageUrl? }`、`poll` 和 `state`。有图片时直接加载，省略图片时本地生成二维码 |
| `message` | `description` 或 `status`，可搭配关闭、重试和退出登录动作 |
| `screen` | 按顺序组合 `blocks` 中的文字、图片和媒体卡片 |
| `webview` | 预留 `url` 字段。当前宿主显示浏览器支持提示 |

按钮声明为 `{ id, label, style?, validate? }`。`style` 取 `primary`、`secondary` 或 `danger`。默认校验可见表单的字段，返回或取消可设 `validate: false`。页面按钮的 `PageEvent.values` 包括字段字符串，`PageEvent.state` 对应当前 `PageSpec.state`。轮询 `poll: { action, intervalMs }` 仅在页面活动时运行，最短间隔为 1000 毫秒，其 `values` 为空对象。

| 返回 `PageResult` | 宿主处理 |
| --- | --- |
| `{ type: "update", page }` | 更新当前自定义页。相同页面下定义不变的普通字段会保留输入，密码字段清空 |
| `{ type: "openPage", pageId, args? }` | 打开本插件的另一页。`args` 是传给目标 `getPage` 的字符串字典 |
| `{ type: "openMedia", mediaId }` | 打开本插件的作品详情 |
| `{ type: "close", result? }` | 关闭当前页面。普通 `openPage` 没有注册结果接收方，父页不会收到 `result`。认证页关闭会触发原操作重试 |
| `{ type: "toast", message }` | 展示短时消息，保留当前页面 |
| `{ type: "none" }` | 保持当前界面，可用于轮询等待或静默写入完成 |

SDK 的页面跳转由宿主接收 `PageResult` 或 `AUTH_REQUIRED` 处理。普通自定义页的 `id`、按钮的 `id` 和 `poll.action` 需要保持稳定。`state` 可保存挑战 ID 或轮询游标，凭据和密码留在服务端或插件的加密仓库里。

普通子页需要保存选择时，在关闭前声明 `storage` 权限并显式写入 `storage`，父页在下一次加载或用户主动刷新时读取。不要依赖 `close.result` 触发父页更新。认证页只在成功时返回 `close`。系统返回属于取消，不会触发认证成功回调。

### 表单、专题页与详情按钮示例

下面的入口读取自动保存的设置，提供自定义表单、专题页和可播放的作品。表单提交后通过 `toast` 反馈，专题页展示文字、图像和媒体卡片。详情动作走固定的 `"detail"` 页面 ID，其 `values` 为空对象，`state.mediaId` 和可选的 `state.lineId` 由宿主填写。详情动作适合使用 `toast`、`none`、`openPage` 和 `openMedia`。更新表单使用自定义页的 `update`。

~~~ts
import {
  defineSource, settings, SourceError, storage,
  type MediaDetail, type PageEvent, type PageResult, type PageSpec,
} from "@plugscape/sdk";
import { loginEvent, loginPage, qrEvent, qrPage, signedIn } from "./login.js";

const film = { id: "demo", title: "表单示例视频" };
const image = "https://studio.blender.org/files/public/thumbnail/bd/04/bd0431f8cc0400345741fa9e05036d7e_s.webp";
const streamUrl = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4";
let catalogPageSize = 20;

async function preferences(): Promise<PageSpec> {
  const memo = await storage.get<{ alias?: string; notes?: string }>("profile");
  return {
    id: "preferences",
    type: "form",
    title: "自定义表单",
    fields: [
      { key: "alias", label: "显示名称", type: "text", default: memo?.alias ?? "", required: true },
      { key: "notes", label: "备注", type: "textarea", default: memo?.notes ?? "" },
      { key: "confirm", label: "确认保存", type: "checkbox", required: true, default: "false" },
      { key: "origin", label: "表单版本", type: "hidden", default: "v1" },
    ],
    actions: [
      { id: "save", label: "保存", style: "primary" },
      { id: "preview", label: "预览专题", validate: false },
      { id: "cancel", label: "返回", validate: false },
    ],
  };
}

function spotlight(title: string, quality: string): PageSpec {
  return {
    id: "spotlight",
    type: "screen",
    title,
    blocks: [
      { type: "text", text: "清晰度偏好 " + quality },
      { type: "image", url: image, description: "开放电影海报" },
      { type: "media", title: "可播放示例", items: [film], layout: "text", horizontal: true },
    ],
    actions: [
      { id: "open", label: "打开作品", style: "primary" },
      { id: "more", label: "关于本页" },
      { id: "webview-demo", label: "查看浏览器支持说明" },
    ],
  };
}

async function eventFor(pageId: string, event: PageEvent): Promise<PageResult> {
  if (pageId === "login") return loginEvent(event);
  if (pageId === "qr-login") return qrEvent(event);
  if (pageId === "detail") {
    if (event.actionId === "remember") {
      await storage.set("lastAction", { id: event.state.mediaId, line: event.state.lineId ?? null });
      return { type: "toast", message: "已记录作品" };
    }
    if (event.actionId === "quiet") {
      await storage.set("lastViewed", event.state.mediaId);
      return { type: "none" };
    }
  }
  if (pageId === "preferences") {
    if (event.actionId === "save") {
      const alias = event.values.alias?.trim();
      if (!alias || event.values.confirm !== "true") {
        return { type: "update", page: { ...await preferences(), status: "请输入名称并确认保存" } };
      }
      await storage.set("profile", { alias, notes: event.values.notes ?? "" });
      return { type: "toast", message: "已保存" };
    }
    if (event.actionId === "preview") {
      return { type: "openPage", pageId: "spotlight", args: { title: "表单预览" } };
    }
  }
  if (pageId === "spotlight") {
    if (event.actionId === "open") return { type: "openMedia", mediaId: film.id };
    if (event.actionId === "more") {
      return { type: "openPage", pageId: "message", args: { text: "专题由宿主统一绘制。" } };
    }
    if (event.actionId === "webview-demo") return { type: "openPage", pageId: "browser" };
  }
  if (event.actionId === "cancel") return { type: "close" };
  return { type: "none" };
}

export default defineSource({
  async init() {
    const value = Number(await settings.get("pageSize"));
    catalogPageSize = Number.isInteger(value) && value >= 1 && value <= 50 ? value : 20;
  },
  async home() {
    if (!(await signedIn())) {
      throw new SourceError("AUTH_REQUIRED", "请先完成验证码验证", {
        pageId: "login",
        args: { challenge: "offline-demo" },
      });
    }
    return { rows: [{ title: "示例片库", layout: "text", items: [film].slice(0, catalogPageSize) }] };
  },
  getDetail(id): MediaDetail {
    if (id !== film.id) throw new SourceError("NOT_FOUND", "作品不存在");
    return {
      ...film,
      episodes: [{ id: "full", title: "正片" }],
      actions: [
        { id: "remember", label: "记录作品", style: "primary" },
        { id: "quiet", label: "静默记录" },
      ],
    };
  },
  resolvePlay() {
    return { url: streamUrl, kind: "mp4" };
  },
  async getPage(id, args, ctx): Promise<PageSpec> {
    switch (id) {
      case "preferences": return preferences();
      case "spotlight": return spotlight(args.title ?? "专题页", ctx.settings.quality ?? "720p");
      case "login": return loginPage(args.challenge ?? "offline-demo");
      case "qr-login": return qrPage();
      case "message": return {
        id, type: "message", title: "关于本页", description: args.text,
        actions: [{ id: "cancel", label: "关闭", validate: false }],
      };
      case "browser": return {
        id, type: "webview", title: "浏览器支持说明", url: "https://example.test/help",
        actions: [{ id: "cancel", label: "关闭", validate: false }],
      };
      default: throw new SourceError("NOT_FOUND", "找不到页面 " + id);
    }
  },
  onPageEvent: eventFor,
});
~~~

自定义 `media` 区块的作品 ID 同样用于 `getDetail`。`horizontal: true` 用于 TV 的横向栏目，手机和桌面依照各自布局显示。`PageField` 的其他控件使用与清单设置相同的结构。密码输入可写成 `{ key: "token", label: "访问令牌", type: "password", required: true }`，在按钮事件中读取 `event.values.token` 并验证后加密保存。 [Simple 页面示例](../examples/simple/src/pages.ts)

## 验证码、认证恢复与扫码

业务方法识别到上游要求验证时抛出 `SourceError("AUTH_REQUIRED", "提示信息", { pageId, args })`。宿主显示插件给出的认证提示，文案留空时使用「需要登录或验证」。当前可交互的内容或页面收到带 `pageId` 的错误时，会尝试进入本插件的验证页。`pageId` 留空时仅显示提示。验证完成后先保存会话凭据，再返回 `close`，宿主才能用新凭据重试原调用。用户按返回取消时可回到原页面查看错误。 [认证调度](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/navigation/PluginAuthentication.kt)

播放中的弹幕验证单独处理。`getDanmaku` 或 `getDanmakuStream` 报 `AUTH_REQUIRED` 时，宿主在控制层显示「弹幕 需登录」，保留视频播放。用户主动选择验证后才打开指定页面，成功后只重试受影响的弹幕请求。

以下 `src/login.ts` 使用固定挑战和二维码轮询演示宿主行为，可离线走通。验证码为 `2468`。扫码页里的二维码只是演示内容，轮询按「等待扫码、等待确认、成功」推进。对接真实服务时由 `getPage` 建立挑战或扫码票据，轮询按票据查询服务器状态，成功才保存返回的凭据。 [Simple 验证码实现](../examples/simple/src/login.ts)

~~~ts
import { secrets, SourceError, type PageEvent, type PageResult, type PageSpec } from "@plugscape/sdk";

const sessionKey = "session";
const demoChallenge = "offline-demo";
const captchaImage =
  "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAHQAAAAoAgMAAABSUHY4AAAADFBMVEXo7/kcLEmXpbwAAAD5WoNbAAAAuElEQVR4" +
  "2u2SwQ2DMAxFHVRvUJbIFOHQeyolCHWDdoos0R2Ip+x3qCJCy7W9YMmR4ZmfbwuiI34YfcDBDonCRNfSGLXFLQVH" +
  "30ATlGhq0Q+q1M2VelWFoPEndFGgTubV15XqDTQ2rFBzQV4hyvdpaxovtQOuJG89U3zT8JTPiQwEz6D5hoOHdiJI" +
  "PHt+SDGvnttryyIC7VCysk9HScvMAeaXXdWwOapN/rZnK8lUqvbWE9l0/MD/jhf6synM1iEB4AAAAABJRU5ErkJg" +
  "gg==";

export async function signedIn(): Promise<boolean> {
  return (await secrets.get(sessionKey)) !== null;
}

export function loginPage(challenge: string, status?: string): PageSpec {
  return {
    id: "login",
    type: "captcha",
    title: "验证后继续",
    description: "请输入演示验证码 2468。",
    imageUrl: captchaImage,
    status,
    fields: [{ key: "code", label: "验证码", type: "text", required: true }],
    actions: [{ id: "verify", label: "验证", style: "primary" }],
    state: { challenge },
  };
}

export async function loginEvent(event: PageEvent): Promise<PageResult> {
  if (event.actionId !== "verify") return { type: "none" };
  const challenge = event.state.challenge;
  if (challenge !== demoChallenge) throw new SourceError("NOT_FOUND", "挑战已失效，请重新打开");
  if (event.values.code?.trim() !== "2468") {
    return { type: "update", page: loginPage(challenge, "验证码不匹配，请重试") };
  }
  await secrets.set(sessionKey, "demo-verified");
  return { type: "close", result: { verified: "true" } };
}

export function qrPage(step = 0): PageSpec {
  return {
    id: "qr-login",
    type: "qr",
    title: "扫码登录演示",
    status: step === 0 ? "等待扫码" : "已扫码，等待确认",
    qr: { data: "https://example.test/confirm?ticket=demo" },
    poll: { intervalMs: 2000, action: "check" },
    state: { step: String(step), ticket: "demo" },
    actions: [{ id: "cancel", label: "取消", validate: false }],
  };
}

export async function qrEvent(event: PageEvent): Promise<PageResult> {
  if (event.actionId === "cancel") return { type: "close" };
  if (event.actionId !== "check" || event.state.ticket !== "demo") return { type: "none" };
  if (event.state.step === "0") return { type: "update", page: qrPage(1) };
  // 演示账号只记录本地状态。真实插件在这里处理站点确认后的凭据。
  await secrets.set(sessionKey, "demo-verified");
  return { type: "close", result: { verified: "true" } };
}
~~~

首次打开示例首页会进入验证码页，输错时看 `update`，输入 `2468` 后回到原首页。也可主动打开「扫码登录演示」看 `poll` 更新和关闭。主入口的 `home` 依赖 `secrets` 检查，因此成功退出验证页之后，新会话也能继续。多步认证可用 `update` 在同一栈层更换表单，最后用 `close` 返回持有重试回调的业务页面。

### 账号密码表单

将下面返回的 `getPage` 和 `onPageEvent` 接到同名回调，并在清单声明 `network`、`secrets` 与 `password-login` 页面入口。示例提交用户名和密码到由你传入的 HTTPS 登录服务，服务成功时返回 `{ "token": "..." }`。用 `AUTH_REQUIRED` 的 `pageId: "password-login"` 也能打开此页。

~~~ts
import { http, secrets, SourceError, type PageEvent, type PageResult, type PageSpec } from "@plugscape/sdk";

export function passwordLogin(endpoint: string) {
  const pageId = "password-login";
  function page(status?: string): PageSpec {
    return {
      id: pageId,
      type: "form",
      title: "登录",
      status,
      fields: [
        { key: "username", label: "用户名", required: true },
        { key: "password", label: "密码", type: "password", required: true },
      ],
      actions: [{ id: "sign-in", label: "登录", style: "primary" }],
    };
  }
  return {
    getPage(id: string): PageSpec {
      if (id !== pageId) throw new SourceError("NOT_FOUND", "页面不存在");
      return page();
    },
    async onPageEvent(id: string, event: PageEvent): Promise<PageResult> {
      if (id !== pageId || event.actionId !== "sign-in") return { type: "none" };
      const response = await http.fetch(endpoint, {
        method: "POST",
        body: { kind: "json", value: { username: event.values.username, password: event.values.password } },
        responseType: "text",
      });
      if (response.status === 401) return { type: "update", page: page("用户名或密码错误") };
      if (response.status !== 200) throw new SourceError("NETWORK", "登录服务暂不可用");
      const result = JSON.parse(response.text) as { token?: unknown } | null;
      if (typeof result?.token !== "string" || !result.token) throw new SourceError("PARSE", "登录响应缺少令牌");
      await secrets.set("accessToken", result.token);
      return { type: "close", result: { verified: "true" } };
    },
  };
}
~~~

## 验证交互

用模拟宿主依次调用业务方法、`getPage` 和 `onPageEvent`，检查未登录错误、错误输入、凭据写入和成功后重试。TV 测试可验证每个表单控件的遥控器焦点和手机输入。 [页面测试示例](../testing/README.md#页面登录与详情动作)

**TV 手机输入**　用手机扫描输入框旁的二维码并关闭电视上的二维码窗口。网页会跟随当前聚焦的文本框，无需先在电视上输入字符。已有密码不会发回网页。手机输入通过局域网 HTTP 传输，请仅在可信网络使用，并在用完后停止服务。
