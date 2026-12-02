# Plugscape

Plugscape 是一款使用 Kotlin Multiplatform 和 Compose Multiplatform 构建的插件化媒体应用，适配 Android 手机、Android TV 和桌面。插件通过 JavaScript 提供媒体目录、搜索、播放地址和交互页面，应用负责界面、播放器和本地记录。

- 在首页订阅插件提供的渠道，调整插件快捷入口的顺序，或继续最近一次播放。
- 进入单个插件浏览首页、收藏和最近观看。搜索、目录和自定义页面由插件按需提供。
- 在详情页选择剧集和播放线路，在播放页切换同一剧集的备用地址。插件也可提供静态和实时弹幕。
- 通过本地 ZIP、ZIP 下载地址、GitHub 或 Gitee 发布附件、npm 包安装插件。

## 桌面端安装 VLC

Plugscape 桌面版使用系统安装的 libVLC 播放视频。首次播放前，请安装与 Plugscape 同架构的 VLC 3.x。已经安装匹配版本的用户可以直接使用。

- **Windows** 下载与 Plugscape 架构匹配的 VLC 安装程序，按向导安装到默认位置。Windows x64 版 Plugscape 对应 VLC 的 64 位（x64）安装程序。 [VideoLAN Windows 下载](https://www.videolan.org/vlc/download-windows.html)
- **macOS** 下载匹配 Apple 芯片或 Intel 架构的 VLC，打开 `.dmg` 后把 `VLC.app` 拖入「应用程序」。 [VideoLAN macOS 下载](https://www.videolan.org/vlc/download-macosx.html)
- **Linux** 使用发行版的系统软件包管理器安装 VLC，让 Plugscape 能加载系统中的 libVLC。Debian 和 Ubuntu 可以运行以下命令。 [Debian 安装说明](https://www.videolan.org/vlc/download-debian.html) · [Ubuntu 安装说明](https://www.videolan.org/vlc/download-ubuntu.html)

  ~~~sh
  sudo apt update
  sudo apt install vlc
  ~~~

安装后重新启动 Plugscape，再打开一个视频验证播放。如果仍提示 VLC 初始化失败，请检查安装的 VLC 版本和架构。

## 试用 Simple 插件

从仓库里的 TypeScript 示例构建 ZIP，在应用中打开「插件源 → 安装插件」导入。安装后可以从「插件源」进入示例首页，也可以在应用首页点击「管理渠道」订阅示例栏目。双线路作品可用来验证续播，播放页的「播放地址」可用来验证主备流切换。 [Simple 打包和安装步骤](docs/PLUGIN_INSTALL.md#打包并安装-simple)

## 从源码运行

| 环境 | 用途 |
| --- | --- |
| JDK 21 | Gradle Wrapper 和 Kotlin 构建。Gradle Daemon 工具链配置为 Azul 21 |
| Node.js 24、pnpm 12.4.2 | 构建 SDK、测试工具和示例插件 |
| Android SDK API 37 | 构建手机与 TV 共用的 APK。应用的最低 Android API 为 24 |
| VLC 3.x | 桌面播放的系统依赖。 [桌面端安装 VLC](#桌面端安装-vlc) |

可以通过 Android Studio 的 SDK Manager 安装 Android SDK。用 `ANDROID_HOME` 指定 SDK 目录，或在仓库根目录的本地 `local.properties` 中设置 `sdk.dir`。

### 构建 SDK 与示例

在仓库根目录执行以下命令。Gradle 将生成的 `sdk/dist/index.js` 嵌入插件运行时，JVM 安装测试使用编译后的 Simple 示例。修改 SDK 或示例后，运行相关测试前先重新构建。

~~~sh
pnpm install --frozen-lockfile
pnpm run build
~~~

### 配置 vibe-js 依赖

Gradle 默认从 GitHub Packages 获取 `com.muedsa.js` 的 `0.0.0-SNAPSHOT`。请在 Gradle 用户目录的 `gradle.properties` 中配置 `gpr.user` 和 `gpr.key`，或在当前环境中设置 `GPR_USER` 和 `GPR_KEY`。账号须有该包的读取权限，GitHub 经典个人访问令牌须包含 `read:packages`。凭据应保存在用户环境中。 [Gradle 仓库配置](settings.gradle.kts) · [GitHub Packages 认证](https://docs.github.com/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry)

也可以从 vibe-js 源码生成本地 Maven 产物。以下命令从固定提交构建 Plugscape 所需的 Kotlin Multiplatform 元数据、JVM 和 Android 产物。在 Plugscape 之外的目录执行。 [vibe-js 源码](https://github.com/muedsa/vibe-js/tree/6a94e0826519c8d8801390f01c8ef36a468c6587)

~~~powershell
git clone https://github.com/muedsa/vibe-js.git
Set-Location vibe-js
git checkout 6a94e0826519c8d8801390f01c8ef36a468c6587
.\gradlew.bat publishKotlinMultiplatformPublicationToMavenLocal publishJvmPublicationToMavenLocal publishAndroidPublicationToMavenLocal
~~~

在 macOS 或 Linux 可用 `bash ./gradlew` 执行相同的发布任务。回到 Plugscape 仓库，给下面的应用构建或测试命令加上 `-PuseLocalVibeJs=true`。

### 启动或构建应用

#### Windows PowerShell

~~~powershell
.\gradlew.bat :desktopApp:run
.\gradlew.bat :androidApp:assembleDebug
~~~

#### macOS 或 Linux

~~~sh
bash ./gradlew :desktopApp:run
bash ./gradlew :androidApp:assembleDebug
~~~

调试 APK 位于 `androidApp/build/outputs/apk/debug/`，文件名为 `plugscape-<版本号>-debug.apk`。调试密钥由 Android Gradle Plugin 管理。构建 Release 时，在仓库根目录的 `keystore.properties` 中填写 `muedsa.signingConfig.` 前缀下的 `storeFile`、`storePassword`、`keyAlias` 和 `keyPassword`。`storeFile` 的相对路径以 `androidApp/` 为基准。

Windows 可用以下命令生成桌面分发目录。首次下载 WiX 时使用该参数关闭 Gradle 配置缓存。

~~~powershell
.\gradlew.bat :desktopApp:createDistributable --no-configuration-cache
~~~

### 测试

~~~powershell
pnpm run test
pnpm run typecheck
.\gradlew.bat :core:jvmTest :plugin-runtime:jvmTest :player:jvmTest :ui:jvmTest
.\gradlew.bat :androidApp:lintDebug
~~~

在 macOS 或 Linux 上用 `bash ./gradlew` 运行同一组 Gradle 任务。

## 仓库结构

| 路径 | 职责 |
| --- | --- |
| `androidApp/`、`desktopApp/` | 平台入口、文件选择、数据存储和播放器所需的平台环境 |
| `ui/` | 共享 Compose 界面、主题、导航与平台交互 |
| `core/`、`plugin-api/` | 应用数据接口、插件契约与媒体模型 |
| `plugin-runtime/` | 插件安装和更新、JS 会话、宿主桥、SQLDelight 存储 |
| `player/` | Android Media3 和桌面 VLCJ 的播放器实现 |
| `sdk/`、`testing/` | TypeScript 插件 SDK 与 Node 测试工具 |
| `examples/simple/` | 带测试的 TypeScript 插件示例，覆盖渠道、双线路、自定义页面和弹幕 |

## 文档

- 从零创建、测试和打包一个 TypeScript 插件。 [插件开发指南](docs/PLUGIN_DEVELOPMENT.md)
- 安装本地或远程插件，了解更新条件并排查安装错误。 [插件安装指南](docs/PLUGIN_INSTALL.md)
- 查看宿主模块、插件生命周期、三端布局和播放数据流。 [系统设计](docs/DESIGN.md)

## 许可证

Plugscape 采用 GNU General Public License v3.0（`GPL-3.0-only`）。弹幕渲染库 tdanmaku 使用 GPLv3。 [项目许可证](LICENSE) · [tdanmaku 许可证](ui/libs/tdanmaku-LICENSE) · [tdanmaku 源码和重建方法](docs/DESIGN.md#弹幕依赖的来源与构建)
