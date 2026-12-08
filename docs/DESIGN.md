# Plugscape 系统设计

Plugscape 由宿主统一提供导航、媒体卡片、播放器和本地记录。插件提供内容、取流逻辑和声明式交互页面。同一个插件包可用于 Android 手机、Android TV 和桌面。初版使用 `apiVersion: "1.0"`，开发时应以当前仓库的 SDK 类型和宿主实现为准。 [插件开发指南](PLUGIN_DEVELOPMENT.md) · [插件安装指南](PLUGIN_INSTALL.md)

## 模块与依赖

| 模块 | 职责 |
| --- | --- |
| `:plugin-api` | 插件清单、媒体、弹幕和页面模型，定义内容与页面访问接口 |
| `:core` | 应用设置、收藏、播放记录和插件管理等数据接口 |
| `:plugin-runtime` | 版本安装与更新、vibe-js 会话、SDK 宿主桥、内容服务、SQLDelight 存储 |
| `:player` | 公共播放状态和控制接口，Android 实现使用 Media3，桌面实现使用 libmpv |
| `:ui` | 共用主题、应用导航与页面，依照设备和窗口尺寸选择布局 |
| `:androidApp`、`:desktopApp` | 组装数据存储、插件服务和界面，并连接平台入口 |
| `sdk/`、`testing/` | 插件作者使用的 TypeScript 契约和 Node 测试宿主 |

应用入口将需要的平台能力和数据服务交给共享 `App`。共享界面通过 `SourceGateway` 和 `PluginPageGateway` 获取内容及页面，通过 `PlayerController` 控制播放。插件 JS 具体如何执行由运行时负责。 [共享应用入口](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/App.kt) · [内容接口](../plugin-api/src/commonMain/kotlin/com/muedsa/plugscape/plugin/api/SourceGateway.kt) · [播放器接口](../player/src/commonMain/kotlin/com/muedsa/plugscape/player/PlayerController.kt)

## 导航、渠道和媒体卡片

应用主导航包含首页、搜索、插件源和设置。首页展示最近一次可继续播放的作品、可排序的插件快捷入口和用户订阅的渠道。渠道由 `plugin.json` 的 `channels` 声明，订阅顺序保存在应用设置中。每个已订阅渠道单独调用 `getChannel(channelId)` 并显示自身的加载或错误状态。 [应用首页](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/home/HomeScreen.kt)

进入插件后，固定提供首页、收藏和最近观看。宿主在插件声明首页能力时调用 `home()`，按能力开关显示搜索和目录，按清单展示自定义页与设置入口。收藏和观看记录按插件 ID 读取，聚合搜索则按插件分别显示结果。搜索调度默认最多并发查询四个插件，每个插件的搜索请求有单独的超时。 [插件浏览](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/sources/PluginBrowseScreen.kt) · [搜索调度](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/content/SearchCoordinator.kt)

| 平台 | 列表与交互 |
| --- | --- |
| Android 手机 | 栏目和结果按双列向下浏览。使用系统返回，长按收藏或观看记录卡片可打开移除确认 |
| Android TV | 栏目使用横向惰性列表。遥控器切回某行时优先恢复该行最近焦点，初次进入选中行内首项 |
| 桌面 | 随窗口宽度计算网格列数。页面内提供返回入口，可右键打开卡片移除确认 |

所有入口复用媒体卡片。图片比例使用插件给出的正数宽高比，整组比例优先，其次使用组内第一张有效封面的比例。没有比例的图片使用默认海报比例。宿主依据横图、竖图和近方形决定卡片尺寸，标题以单行滚动显示。插件可用 `layout: "text"` 提供纯文字栏目。 [卡片布局](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/components/MediaCardSizing.kt) · [比例解析](../core/src/commonMain/kotlin/com/muedsa/plugscape/core/CoverAspect.kt)

## 插件安装、加载和会话

1. 安装器把档案放入暂存区，检查清单、入口路径和包内容。入口通过加载检查后，事务激活对应版本并保留上一版记录。
2. 业务调用进入 `PluginContentService`。该服务为插件创建独立会话，绑定当前版本、设置、权限和持久化数据。
3. 会话用 vibe-js 加载插件的 ESM 默认导出，并注入由 `sdk/dist/index.js` 生成的 `@plugscape/sdk` 虚拟模块。其余依赖预先打入插件入口。
4. 会话在首次业务调用前等待可选的 `init()` 完成，随后复用引擎及会话状态。插件版本、设置变化或重载会使后续调用使用新会话。实时弹幕使用独立会话。
5. 调用参数和返回值通过 JSON 桥接。宿主用 `PluginError` 表示权限错误、网络超时、需要登录等状态，界面根据错误类型提供操作。

发布附件安装通过 `ReleaseProvider` 适配仓库、发行版、附件分页和下载信息。首版注册 GitHub 与 Gitee 的公开接口，三端共用仓库、发行版与附件选择交互。Gitee 从 `attach_files` 读取实际上传的附件。GitHub 的 API 请求和文件下载共用网络设置中的代理前缀。 [发布平台适配器](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/ReleaseProvider.kt) · [安装服务](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/ReleasePluginService.kt)

安装记录保存仓库、发行版和已选附件标识，以及按实际清单版本推断的文件名规则。更新检查按正式 SemVer 标签选择候选，并把候选绑定到当前安装来源。更新时重新解析附件，按平台提供的摘要校验原始 ZIP，再检查插件 ID、版本和当前来源。旧版数据库可继续读取原标签和 npm 版本，新发布来源以带前缀的结构化值写入 `source_ref`。 [发布附件更新检查](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/update/ReleaseUpdateChecker.kt) · [来源存储](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/db/ReleaseSourceRef.kt)

入口加载检查会验证搜索及渠道声明对应的导出。插件的 `init()` 在业务会话执行，适合恢复设置、凭据和初始化该实例的缓存。JS 调用有执行步数和时间预算，关闭会话会同时取消其协程和 HTTP 客户端。 [插件管理器](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/DefaultPluginManager.kt) · [插件会话](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginSession.kt)

## 宿主桥、网络与交互页面

插件的 `http.fetch`、`storage` 和 `secrets` 对应清单中的 `network`、`storage` 和 `secrets` 权限。HTTP 由 Ktor 执行，响应体上限为 8 MiB。SDK 按 `responseType` 返回正文。手动重定向返回首跳状态和响应头，并处理该跳的 Cookie。自动 Cookie 按插件、域和路径匹配。图片与媒体流交给图片加载器和播放器请求。媒体请求所需的头应随播放描述提供。 [宿主桥](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginSdkModule.kt) · [HTTP 客户端](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginHttpClient.kt)

插件通过 `getPage` 提供声明式页面，通过 `onPageEvent` 处理操作或轮询。宿主可以更新页面、打开同插件的其他页面、打开媒体详情或关闭当前页面。清单中的 `settings` 可生成宿主设置页，插件可提供同名页面接管。需要登录或验证码时，业务方法可抛出 `AUTH_REQUIRED`。携带 `pageId` 时，宿主从当前页面自动进入验证，并把 `args` 交给该插件的 `getPage`。验证成功并关闭页面后重试原操作。省略 `pageId` 或留空时只显示错误提示。 [页面类型](../sdk/src/pages.ts) · [页面运行时](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/pages/PluginPageRoute.kt)

## 播放、进度与弹幕

~~~mermaid
flowchart LR
    Detail["作品详情"] --> Line["选择线路与剧集"]
    Line --> Resolve["resolvePlay(episode, options)"]
    Resolve --> Player["播放器与地址选择"]
    Player --> Store["保存实际播放进度"]
    Player --> Danmaku["按播放时钟绘制弹幕"]
~~~

- 线路属于作品，可包含各自的剧集。同一作品的每条线路可重复使用剧集 ID。播放时传入完整 `Episode`，并用 `lineId` 和 `episode.extras` 查找对应资源。
- 进度范围为插件及作品。有 `canonicalEpisodeId` 时，同一作品中声明相同 ID 的剧集共享进度。省略时按线路和剧集 ID 区分。插件可省略参考时长，实际进度以播放器为准。
- `PlaybackDescriptor.alternatives` 是同一播放描述的备用地址。选中备用地址会重新加载对应流和该地址自己的请求头。点播切换时延续当前进度，直播从新地址起播。
- 播放时控件在空闲三秒后自动收起。TV 按返回会先收起控件，在短时间内再次按返回可离开播放页。桌面播放页也提供返回入口。

### 桌面播放器

桌面通过 JNA 使用 libmpv 客户端 ABI 2。播放器线程处理原生事件和软件渲染，通过异步命令控制播放。Compose 按窗口大小绘制视频帧，弹幕和控件可叠加在同一个画布上。软件渲染在 CPU 上完成，高清视频全屏播放时的负载随画面大小增加。 [libmpv 渲染接口](https://github.com/mpv-player/mpv/blob/6a981983120a7008d206bfd754837749ab8ea128/include/mpv/render.h)

每次载入地址创建独立的播放会话。带自定义请求头的 HTTP 媒体经回环地址转发，保留 Range 请求，并改写 HLS 和 DASH 清单中的子资源地址。Cookie 和 Authorization 仅发往原始媒体的同源地址。 [媒体转发](../player/src/jvmMain/kotlin/com/muedsa/plugscape/player/PlaybackHttpRelay.kt)

Gradle 将固定版本的 x64 DLL 解包到 Windows 应用的 `mpv/` 资源目录。Linux 和 macOS 加载系统安装的 libmpv。 [桌面播放依赖](../README.md#桌面端播放依赖) · [Windows 原生库来源与许可](../desktopApp/packaging/mpv/NOTICE.txt)
- 开播前可用 `getDanmaku` 批量加载静态弹幕，播放中可用 `getDanmakuStream` 接收实时弹幕。剧集级声明优先于作品级。静态弹幕使用视频时间轴，实时批次对齐接收时的播放位置。渲染由 tdanmaku 完成，设置支持 10%–500% 字号缩放、0%–100% 屏占比和 0%–100% 透明度。顶部和底部留白以播放器高度的百分比设置，默认均为 0%。滚动和顶部弹幕按留白后画布的屏占比排布，底部固定弹幕贴着留白后画布的底边。

[媒体路由](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/media/MediaRoute.kt) · [播放页](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/media/PlayerScreen.kt) · [弹幕契约](../sdk/src/playback.ts)

## 本地数据

| 数据 | 保存方式 |
| --- | --- |
| 安装版本、更新状态、收藏和观看进度 | SQLDelight 生成的 SQLite 数据库 `plugscape.db` |
| App 设置 | Android 使用 SharedPreferences，桌面使用 `settings.properties` |
| 插件脚本包 | 应用数据目录下的 `plugins/<id>/versions/<version>-<hash>/` |
| 插件普通存储 | `plugin-data/storage/`，按插件保存的 JSON 数据 |
| 插件设置、密钥与 Cookie | `plugin-data/settings/`、`plugin-data/secrets/` 和 `plugin-data/cookies/`，按插件加密保存 |

Windows 默认使用 `%APPDATA%\Plugscape` 作为数据目录，其他桌面环境使用 `~/.plugscape`。Windows 使用当前用户的 DPAPI。Linux 和 macOS 使用仅当前用户可读写的本地密钥。Android 的插件数据位于应用不参与备份的私有目录，凭据使用 Android Keystore 密钥保护。 [桌面数据保护](../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopPluginData.kt) · [Android 数据保护](../androidApp/src/main/kotlin/com/muedsa/plugscape/AndroidPluginData.kt)

初版开发期间，数据库结构集中维护在 SQLDelight 的 v1 初始定义中。调整 schema 时应以新库为基准验证，旧开发数据如与当前 schema 冲突，可以在备份所需数据后清理开发环境的数据并重建。 [初始数据库定义](../plugin-runtime/src/commonMain/sqldelight/com/muedsa/plugscape/plugin/runtime/db/Schema.sq)

## 初版能力边界

当前的弹幕能力以插件自定义的静态和实时数据为主。`dandanplay` 类型保留在契约中，宿主的匹配与拉取服务尚待接入。`ws.connect` 支持文本和二进制消息，连接随插件会话回收。`webview` 页面目前显示支持提示。播放器已接入 `alternatives`，`skipSegments` 计划在下一版接入，`subtitles` 暂未安排。 [SDK 导出](../sdk/src/index.ts) · [播放契约](../sdk/src/playback.ts)

## 弹幕依赖的来源与构建

`ui/libs/` 的 tdanmaku Android AAR 和 JVM JAR 源自 0.2.2 的提交 `1041e9c7579b56568568463e4d427d032169e5b9`。Android 制品面向 API 24。重建时在下方源码提交的 `build.gradle.kts` 中将 Android target 的 `minSdk = 29` 改成 `minSdk = 24`，然后用 Android SDK 37 运行以下任务。 [对应源码](https://github.com/NihilDigit/tdanmaku/tree/1041e9c7579b56568568463e4d427d032169e5b9) · [随库许可证](../ui/libs/tdanmaku-LICENSE)

~~~powershell
.\gradlew.bat bundleAndroidMainAar jvmJar
~~~

产物位于 `build/outputs/aar/tdanmaku.aar` 和 `build/libs/tdanmaku-jvm-0.2.2.jar`。Plugscape 的 `:ui` 分别在 Android 和 JVM 源码集引用它们。 [依赖接线](../ui/build.gradle.kts)
