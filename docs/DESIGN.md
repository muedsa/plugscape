# Plugscape 系统设计

Plugscape 用 Kotlin Multiplatform 和 Compose Multiplatform 向 Android 手机、Android TV 和桌面提供统一的插件契约。JS 插件负责内容、交互声明和取流，应用负责导航、焦点、播放器及用户数据。 [插件开发指南](PLUGIN_DEVELOPMENT.md)

## 模块与依赖

| 模块 | 职责 |
| --- | --- |
| `:plugin-api` | 清单、媒体、播放、弹幕与页面模型，以及共享访问接口 |
| `:core` | 应用设置、源管理、收藏和观看记录的数据契约 |
| `:plugin-runtime` | 安装与更新、vibe-js 会话、SDK 宿主桥、内容服务和 SQLDelight 存储 |
| `:player` | 播放器公共状态和控制接口。Android 使用 Media3，桌面使用 libmpv |
| `:ui` | Compose 主题、导航、媒体排版、声明式页面、播放器控制层 |
| `:androidApp`、`:desktopApp` | 平台启动、文件导入、网络客户端、插件和播放服务装配 |
| `sdk/`、`testing/` | TypeScript 插件契约与 Node 模拟宿主 |

~~~mermaid
flowchart LR
    App["Android 与桌面入口"] --> UI["共享 Compose 界面"]
    App --> Runtime["插件运行时与本地数据"]
    UI --> Gateway["内容与页面接口"]
    Gateway --> Runtime
    UI --> Player["Media3 / libmpv"]
    Runtime --> JS["vibe-js 会话"]
    JS --> SDK["内嵌 @plugscape/sdk"]
    SDK --> Native["网络、存储与原生实现"]
~~~

[共享应用入口](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/App.kt) · [内容接口](../plugin-api/src/commonMain/kotlin/com/muedsa/plugscape/plugin/api/SourceGateway.kt) · [播放器接口](../player/src/commonMain/kotlin/com/muedsa/plugscape/player/PlayerController.kt)

## 导航、渠道与卡片

应用首页展示最近一次可续播的作品、可排序的插件快捷入口、用户订阅的渠道。每个渠道按清单 ID 单独请求 `getChannel`。进插件后提供首页、收藏和最近观看，声明 `capabilities.home` 的插件通过 `home()` 加载栏目。搜索和目录按能力显示，自定义页和设置由清单提供。

聚合搜索按插件分组。宿主根据全局偏好、清单能力和每插件开关筛选参与的插件，再带独立超时并发请求。收藏与最近观看按插件显示。 [插件浏览](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/sources/PluginBrowseScreen.kt) · [搜索调度](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/content/SearchCoordinator.kt)

| 平台 | 列表与导航 |
| --- | --- |
| Android 手机 | 媒体卡片双列纵向浏览，系统返回手势或按键 |
| Android TV | 栏目用横向惰性列表，换行优先恢复行内上次的焦点。目录根据焦点和滚动继续分页，可用返回回到筛选区 |
| 桌面 | 按窗口宽度布局自适应网格，有桌面返回入口 |

卡片共用宽高比和尺寸策略。一组栏目优先采用组的正数比例，其次用组内首张有效封面的比例，最后回退到海报比例。卡片标题单行滚动，插件可用 `layout: "text"` 显示纯文字卡片。详情背景优先使用 `backdrop`，横向构图使用渐变遮罩给内容留空间。 [尺寸策略](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/components/MediaCardSizing.kt) · [比例解析](../core/src/commonMain/kotlin/com/muedsa/plugscape/core/CoverAspect.kt)

## 插件安装与会话

1. 用户从 ZIP、HTTPS、发布附件或 npm 发起安装。Android 外部 ZIP 进入同一流程之前会让用户确认来源。
2. 下载发布附件时，优先直连官方接口取得大小和摘要。下载结束后校验归档，再在暂存区解包并检查清单、路径和静态设置。同 ID 插件更换来源或无法核实发布者时，先提示新插件将沿用旧数据，由用户决定是否继续安装。取消后保留原插件，不执行候选入口。
3. 安装新包时，安装器创建临时会话，执行入口顶层代码，检查 ESM 默认导出、可选的 `init` 和[按清单必需的方法](PLUGIN_DEVELOPMENT.md#安装时检查哪些方法)。安装期间不调用业务 `init()`，也不预跑首页和搜索。校验通过后在事务中激活新版本，保留上一可用版本。已校验过的相同包仅重新绑定来源时不重复执行入口。
4. `PluginContentService` 为业务调用创建会话，通过虚拟启动模块先加载 App 内嵌的 `@plugscape/sdk`，再加载入口。插件即使只导入类型也能调用，显式导入时复用同一份 SDK。实现 `init` 的插件会先初始化再执行业务方法，普通会话可复用。省略它时每次普通调用使用独立会话。实时弹幕独立创建会话。
5. 设置变化、插件升级、停用和超时等场景会回收相应的旧会话。关闭会话释放 HTTP 客户端、WebSocket 和后台任务。

发行版适配器统一查询仓库、发行版和用户上传的附件。GitHub 支持查询和下载代理。直连确认发行版和附件时若遇暂时网络故障，可通过代理重查。只有代理提供摘要或平台缺少摘要时，下载前单独提示风险。附件信息冲突或摘要校验失败时无法跳过检查。Gitee 直连 `attach_files` 读取实际文件。更新候选绑定插件当前安装来源，安装前校验插件 ID、目标版本和来源的一致性。 [核对发布附件的来源](PLUGIN_INSTALL.md#核对发布附件的来源) · [版本安装器](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/PluginInstaller.kt) · [更新候选](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/update/ReleaseUpdateChecker.kt)

应用方法的参数和结果跨 JSON 边界。宿主原生 API 还支持 `Uint8Array` 和文档、描述集、连接句柄。应用可分别限制每阶段执行时限和 JS 步数，慢调用日志按排队、入口加载、初始化、执行、结果解码和 HTTP 记录耗时。 [插件会话](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginSession.kt) · [原生桥](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginNativeBridge.kt)

## 应用更新

宿主查询 `muedsa/plugscape` 的官方 GitHub Release API。正式发行版使用 `app-vX.Y.Z` 标签，按 SemVer 查找比本机版本更新的发行版。Android 和 Windows x64 优先选择包含对应安装包的版本。下载后仍可重新检查。已下载的附件有效时保留安装入口，发现兼容新版后由用户选择是否切换。 [应用更新服务](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/update/AppUpdateService.kt)

应用安装包复用插件下载器的流式写入和进度回调。附件可使用设置中的 GitHub 加速，代理下载失败时尝试直连。文件按官方 API 给出的大小和 SHA-256 校验后进入更新缓存，交给系统安装器前再次校验。Android 还检查 APK 的应用标识、版本、版本编号及签名兼容性。Windows x64 通过 `msiexec` 打开安装器。缺少可校验的对应附件时，界面提供官方发布页。 [流式下载](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/PackageFileTransfer.kt) · [Android 安装交接](../androidApp/src/main/kotlin/com/muedsa/plugscape/AndroidAppUpdate.kt) · [桌面安装交接](../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopAppUpdate.kt)

## 网络、设置与交互页面

SDK 的 HTTP 客户端使用 Ktor，插件 Cookie 按 ID、域和路径隔离并加密持久化。默认跟随重定向，可读取手动重定向首跳。宿主桥负责检查 `network`、`storage` 和 `secrets`。通过桥访问原生 DOM、加解密、压缩和 Protobuf，可减少大包解析和 JS 解释执行开销。普通 WebSocket 默认由 OkHttp 处理，实时弹幕优先使用支持挂起读写的 CIO 客户端。图片与播放器使用各自的请求配置，插件需为每个地址显式提供必要的请求头。 [WebSocket 缓冲与消息上限](PLUGIN_HOST_API.md#websocket-实时消息) · [宿主 API](PLUGIN_HOST_API.md) · [原生数据 API](PLUGIN_NATIVE_API.md)

`SourceGateway` 提供内容访问，`PluginPageGateway` 处理页面加载、表单事件和设置写入。清单设置的合法修改按字段自动保存。自定义页用 `PageSpec` 描述内容，`PageResult` 可更新、导航、关闭或给出消息。普通子页在关闭前完成业务操作，`{ type: "close" }` 只关闭当前页。`AUTH_REQUIRED` 打开的验证页在保存凭据后返回 `close`，宿主重试原调用。用户按返回键取消时不重试。播放中的弹幕验证由用户主动发起，仅重试弹幕。TV 的手机输入由宿主全局跟踪当前聚焦的输入框，插件按表单字段协议接收提交值。 [页面和认证](PLUGIN_PAGES.md)

## 播放、进度与弹幕

~~~mermaid
flowchart LR
    Card["作品卡片"] --> Detail["getDetail"]
    Detail --> Episode["选择线路与剧集"]
    Episode --> Resolve["resolvePlay"]
    Resolve --> Play["预缓冲视频和可选音轨"]
    Resolve --> Static["并行获取静态弹幕"]
    Static --> Start["视频就绪后最多等弹幕 3 秒"]
    Play --> Start
    Start --> Progress["点播进度和续播"]
    Start --> Danmaku["按点播或直播时钟绘制弹幕"]
~~~

- 剧集 ID 在线路范围内唯一。相同 `canonicalEpisodeId` 的剧集可在当前插件与作品内共用进度。时长和绝对播放位置以播放器为准，插件可以省略参考时长。
- `alternatives` 可切换同一剧集的备用流，候选使用自己的请求头、音轨和可选 ClearKey 配置。主视频与独立音轨分别校验。Android 按协议选择 HTTP(S)、RTSP 或 UDP 数据源。清单格式支持 HLS、DASH 和 Smooth Streaming，具体能力见[播放格式与协议](PLUGIN_CONTENT.md#播放格式与协议)。
- `skipSegments` 在用户启用并满足跳转条件时自动生效。外部 `subtitles` 当前保留为契约字段。
- 点播结束后回到详情，可恢复错误重试时尽量保留位置。直播隐藏进度条，主操作用于同步直播，不写点播进度。正在播放的 Android 直播和已加载的桌面 HTTP 直播正常断流时，从直播最新位置恢复。与可恢复网络错误共用每轮两次自动重试，每次间隔 1 秒，连续稳定播放 10 秒后重置。
- Android 手机在播放页切入横屏。TV 观看时左右键控制点播进度，中心键播放、暂停或同步直播。返回键先收起控制层，短时间内再次按返回可以离开。
- 剧集的弹幕声明优先于作品声明。静态弹幕与视频预缓冲同时开始，视频就绪后最多等 3 秒。超时后继续请求，结果按当前播放进度加入。实时弹幕由独立会话推送。弹弹play 支持指定编号、按 anime 或 TMDB 搜索、别名回退及手动纠正。
- 点播使用播放器时间轴，直播使用独立时钟，避免播放窗口滑动影响弹幕。tdanmaku 按用户设置应用字号缩放、透明度和上下留白，在留白后的区域计算屏占比。 [插件播放和弹幕契约](PLUGIN_CONTENT.md)

### 桌面播放器

桌面通过 JNA 加载 libmpv 客户端 ABI 2。渲染由 libmpv 提供，播放器线程处理原生事件，Compose 绘制视频并叠加控制层和弹幕。视频的软硬解码偏好与桌面画面渲染是不同配置。着色器随播放会话解析为本地绝对路径，在启用优先硬件解码时传给 libmpv。

有附加请求头或启用调试日志的 HTTP(S) 媒体通过本机回环服务转发。转发保留 Range 并改写 HLS、DASH 和 Smooth Streaming 清单中的资源地址，`Cookie` 与 `Authorization` 只发送给原始媒体同源地址。每次等待读取上游正文以 20 秒为限，播放器暂停消费的时间不计入。超时时，尚未发送响应头则返回 HTTP 504，否则结束本次转发。直接交给 libmpv 的请求使用其自身网络策略。Windows 构建捆绑原生库，Linux 和 macOS 依赖系统安装。 [媒体转发](../player/src/jvmMain/kotlin/com/muedsa/plugscape/player/PlaybackHttpRelay.kt) · [桌面依赖与着色器](../README.md#桌面端播放依赖)

## 本地数据

| 数据 | 保存位置或形式 |
| --- | --- |
| 安装记录、更新候选、收藏及观看进度 | SQLDelight 生成的 SQLite 数据库 `plugscape.db` |
| 应用设置 | Android SharedPreferences，桌面 `settings.properties` |
| 已下载的应用更新 | Android 应用缓存内的 `app-updates/`，Windows 系统临时目录下的 `Plugscape/app-updates/`（通常为 `%TEMP%\Plugscape\app-updates\`）。系统可回收缓存，检查更新时也会清理已安装版本及更早版本的安装包 |
| 已安装包 | `plugins/<id>/versions/<version>-<hash>/` |
| 插件普通数据 | `plugin-data/storage/` 的 JSON 快照 |
| 插件设置、凭据和 Cookie | `plugin-data/settings/`、`plugin-data/secrets/` 和 `plugin-data/cookies/` 的加密快照 |
| 弹弹play 手动匹配 | `host-data/dandanplay/bindings`，按插件和作品剧集保存 |
| 桌面日志 | `logs/plugscape-<启动时间>.<轮转序号>.log` |

Windows 数据目录为 `%APPDATA%\Plugscape`，凭据使用当前用户的 DPAPI。Linux 和 macOS 使用 `~/.plugscape` 和本地密钥。Android 插件数据保存在应用私有且不参与备份的目录，凭据由 Keystore 保护。删除插件会移除其包、插件数据、收藏、观看记录、匹配记录和首页订阅。 [桌面数据保护](../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopPluginData.kt) · [Android 数据保护](../androidApp/src/main/kotlin/com/muedsa/plugscape/AndroidPluginData.kt)

- Android 手机与 TV 关闭系统备份，并通过[数据提取规则](../androidApp/src/main/res/xml/data_extraction_rules.xml)排除云端备份和设备间迁移。新设备按全新安装处理，厂商的换机实现可能有差异。同签名覆盖升级保留原数据。
- 桌面设置格式损坏时，先备份文件，再用默认设置启动。读取或备份失败时保留原文件，本次会话的设置变更不写回。
- [桌面日志](../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopLogging.kt) 按启动时间分组，每次启动最多轮转 3 个约 5 MiB 的文件。从「设置 → 应用数据 → 打开数据目录」进入 `logs` 查看。
- [历史日志清理](../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopLogFiles.kt) 在启动后由 IO 调度器执行，先删除最后写入已超过 72 小时的文件，再从最旧的文件开始删除，直到历史日志总量降至 50 MiB 以内。「清理历史日志」经确认后删除所有可清理的历史日志。两种操作共用同一套文件筛选和锁检查。
- 只处理 `logs` 目录下命名与本应用相符的普通文件，不递归，兼容旧版 `plugscape.0.log` 至 `plugscape.2.log`。当前实例和其他仍持有 `FileHandler` 组锁的实例均不计入历史容量。删除前重新核对文件身份、大小和写入时间。文件占用或权限不足时跳过，可能暂时超出上限，下次启动时重试。

开发期间数据库结构集中在 SQLDelight 的 v1 初始定义。结构更改时对新库进行验证。测试环境中的旧结构可在备份所需内容后清理并重建。 [数据库定义](../plugin-runtime/src/commonMain/sqldelight/com/muedsa/plugscape/plugin/runtime/db/Schema.sq)

## 构建与发布

Gradle 将 `sdk/dist/index.js` 嵌入 App。[Android CI](../.github/workflows/android.yml) 运行共享模块的 JVM 和 Android 宿主测试、应用单元测试及 Lint，通过后上传 Debug APK。[桌面 CI](../.github/workflows/desktop.yml) 分别在 Linux 和 Windows 上编译并测试桌面应用。Windows 上传应用目录和 Release MSI。

Linux x64 先检查启动器和内置 Java 运行时，再将 Release 应用目录打成 `plugscape-desktop-linux-x64.tar.gz`，保留执行权限和符号链接。上传后再构建 Release DEB，解包检查 `/opt/plugscape/bin/Plugscape` 可执行后上传。两个文件直接保存为 Actions 构建产物，播放与 HEIC 解码依赖系统库。见[下载 Linux x64 测试版](../README.md#下载-linux-x64-测试版)。

应用由维护者在 GitHub 手动发布。Linux 构建供下载测试，应用内安装仍支持 Android APK 和 Windows x64 MSI。[SDK 工作流](../.github/workflows/sdk.yml) 独立运行，由 `sdk-vX.Y.Z` 标签触发 SDK 与同版测试工具发布到 GitHub Packages。

日常构建继续使用 GitHub Packages 中的 vibe-js `0.0.0-SNAPSHOT`。本地联调用的[参考提交](../README.md#本地构建-vibe-js可选)只在显式启用本地 Maven 仓库后参与解析。候选版本请记录两端实际解析的快照标识和制品摘要，确认测试与正式打包使用同一批依赖。 [发布前核验](RELEASE_1.0.0_REVIEW.md#item-04)

### 应用正式发版

1. **确定候选提交。** 在 [gradle.properties](../gradle.properties) 中按 SemVer 设置 `plugscape.appVersion=X.Y.Z`，`plugscape.androidVersionCode` 使用 1 到 2100000000 之间的整数。后续正式版本的两个值都要递增。记录提交 SHA，核对该提交的测试、Lint 和构建结果。路径过滤未触发的检查可在同一提交上手动运行或本地补跑。
2. **准备正式 APK。** 在候选提交上先构建内嵌 SDK，再按 [Android 构建说明](../README.md#启动或构建应用) 配置本地 `keystore.properties`，执行 `.\gradlew.bat :androidApp:assembleRelease`。也可沿用 [Gradle 支持的签名环境变量](../androidApp/build.gradle.kts)。用 `apksigner verify --verbose --print-certs` 核对正式证书 SHA-256 指纹，用 `aapt2 dump badging` 核对应用 ID、版本和版本编号。CI 的 Debug APK 仅供测试。
3. **准备 Windows x64 MSI。** 下载同一提交的 `plugscape-desktop-windows-msi` 构建产物并解压，或在 Windows 执行 `.\gradlew.bat --no-configuration-cache :desktopApp:packageReleaseMsi`。核对安装包版本，按下表重命名两份文件，并用 `Get-FileHash -Algorithm SHA256` 记录最终文件的摘要。

| 平台 | 本地构建文件 | 上传到 GitHub Release 的附件名 |
| --- | --- | --- |
| Android 手机及 TV | `androidApp/build/outputs/apk/release/plugscape-X.Y.Z-release.apk` | `plugscape-android-X.Y.Z.apk` |
| Windows x64 | `desktopApp/build/compose/binaries/main-release/msi/Plugscape-X.Y.Z.msi` | `plugscape-windows-x64-X.Y.Z.msi` |

4. **手动发布。** 在 [GitHub Releases](https://github.com/muedsa/plugscape/releases) 选择「Draft a new release」，为候选提交创建或选择 `app-vX.Y.Z` 标签，确认标签指向已验证的 SHA。填写更新说明，直接上传 APK 和 MSI。确认未勾选预发行版后手动发布。无需提前推送标签。
5. **核对更新识别。** 检查 [GitHub Releases API](https://api.github.com/repos/muedsa/plugscape/releases) 的附件名、上传状态、大小及 `digest`，逐一比对本地 SHA-256。[应用更新服务](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/update/AppUpdateService.kt) 跳过草稿和预发行版，按 `app-vX.Y.Z` 和附件名匹配平台。只有符合要求的附件才能在应用内下载。

## 弹幕依赖的来源与构建

`:ui` 在 `commonMain` 中声明 `implementation(libs.tdanmaku)`。Gradle 读取 `dev.nihildigit:tdanmaku:0.2.2` 的 Kotlin Multiplatform 元数据，为 Android 手机和 TV 选择 `tdanmaku-android`，为桌面端选择 `tdanmaku-jvm`。 [版本目录](../gradle/libs.versions.toml) · [依赖声明](../ui/build.gradle.kts)

[muedsa/tdanmaku 的 min-sdk-24 分支](https://github.com/muedsa/tdanmaku/tree/e88a6e765a447e9fa39e2e0ad49ae8a94b24b3e0) 基于 [上游 0.2.2](https://github.com/NihilDigit/tdanmaku/tree/1041e9c7579b56568568463e4d427d032169e5b9)，将 Android 的 `minSdk` 从 29 调整到 24。两者的 Maven 坐标相同。为避免混用制品，[仓库配置](../settings.gradle.kts) 通过 `exclusiveContent` 指定主模块和平台模块都只能从 `https://maven.pkg.github.com/muedsa/tdanmaku` 解析。即使启用了本地 Maven 仓库，这条规则仍然生效。 [凭据配置](../README.md#配置-github-packages-依赖) · [GPLv3 许可证](../ui/libs/tdanmaku-LICENSE)

正常构建 Plugscape 时，Gradle 自动下载依赖。若需从对应源码重建制品，准备 Android SDK 37，在 Plugscape 仓库之外执行以下命令。

~~~powershell
git clone --branch min-sdk-24 https://github.com/muedsa/tdanmaku.git
Set-Location tdanmaku
git checkout e88a6e765a447e9fa39e2e0ad49ae8a94b24b3e0
.\gradlew.bat bundleAndroidMainAar jvmJar
~~~

在 macOS 或 Linux 上使用 `bash ./gradlew bundleAndroidMainAar jvmJar`。产物位于 tdanmaku 仓库的 `build/outputs/aar/tdanmaku.aar` 和 `build/libs/tdanmaku-jvm-0.2.2.jar`，无需复制到 Plugscape 的 `ui/libs/`。
