# Plugscape

Plugscape 是一款使用 Kotlin Multiplatform 和 Compose Multiplatform 构建的插件化媒体应用，适配 Android 手机、Android TV 和桌面。插件通过 JavaScript 提供媒体目录、搜索、播放地址和交互页面，应用负责界面、播放器和本地记录。

- 在首页订阅插件提供的渠道，调整插件快捷入口的顺序，或继续最近一次播放。
- 进入单个插件浏览首页、收藏和最近观看。搜索、目录和自定义页面由插件按需提供。
- 在详情页选择剧集和播放线路，在播放页切换备用地址、查看视频信息、显示自定义弹幕或匹配弹弹play。
- 通过本地 ZIP、ZIP 下载地址、GitHub 或 Gitee 发布附件、npm 包安装插件。

## 快速开始

1. 打开「插件源 → 安装插件」。可从「发布附件」选择 GitHub 或 Gitee 仓库，从「NPM」安装公开包。「URL」页支持粘贴 HTTPS 下载地址，也可以点击「选择 zip 文件」导入本地包。请先核对来源，同 ID 插件替换后会沿用登录状态和其他数据。 [插件安装与更新](docs/PLUGIN_INSTALL.md)
2. 安装后点击「进入插件」，从该插件的首页、搜索或目录中打开作品。在插件内查看收藏和最近观看。
3. 在 App 首页可排序插件快捷入口，点「管理渠道」订阅插件公开的栏目。在「插件源」卡片的「更多」里启停、更新或删除插件，并调整该插件的聚合搜索开关。

**Android TV** 可在任一支持的输入框旁点击手机输入图标，用同一局域网的手机扫码，关闭二维码窗口后将电视焦点移到要编辑的输入框。手机网页会随 TV 焦点切换输入。仅在可信网络中使用，用完后请停止手机输入服务。Android 17 及以上按提示允许局域网访问。点播时用遥控器左右键调整进度，中心键播放或暂停。看直播时用中心键同步直播。

**播放与弹幕** 在设置里可调整自动跳过片段、弹幕字号、屏占比、透明度及上下留白。弹弹play 来源可在播放控制层手动选择剧集，纠正后会记住匹配。

**Android 换机** 请在新设备上重新安装插件并登录。应用已关闭 Android 系统备份并排除设备间迁移，收藏、记录和设置不会由应用自动同步。同签名覆盖升级会保留本机数据。

## 应用安装与更新

Android 手机和 TV 共用 APK，Windows x64 使用 MSI。首次安装或从早期版本过渡时，请手动安装支持应用更新的正式版。 [Plugscape GitHub Releases](https://github.com/muedsa/plugscape/releases)

打开「设置 → 应用更新」可查看当前版本、检查更新和阅读发行说明。自动检查默认开启，可在同一处关闭。应用启动约一分钟后检查一次，持续运行时每 12 小时再检查。下载与安装由用户确认。

- Android 手机和 TV 下载并校验 APK 后，由系统安装器完成升级。首次安装时若系统要求授权，允许 Plugscape 安装应用后返回弹窗，点击「继续安装」。
- Windows x64 下载并校验 MSI 后，打开 Windows Installer 并退出当前的 Plugscape。安装完成后重新启动即可看到新版本。
- Linux 和 macOS 可检查版本、查看更新说明并打开官方发布页。

### 下载 Linux x64 测试版

登录 GitHub，在[桌面端构建](https://github.com/muedsa/plugscape/actions/workflows/desktop.yml)中选择目标提交，在运行页面的 **Artifacts** 下下载以下一种文件。两种构建都带有 Java 运行时，视频播放需要系统安装 [libmpv](#桌面端播放依赖)，HEIC 封面需要 [libheif 和 HEVC 解码后端](#heic-封面和背景图)。

**解压运行**　下载 `plugscape-desktop-linux-x64.tar.gz`，在下载目录执行以下命令。移动应用时请保留整个 `Plugscape` 目录。

~~~sh
tar -xzf plugscape-desktop-linux-x64.tar.gz
./Plugscape/bin/Plugscape
~~~

**Debian / Ubuntu 安装**　下载 `plugscape_<版本>_amd64.deb`，在只含本次下载的 DEB 包的目录中执行以下命令。更新时可用同一方式安装新版。

~~~sh
sudo apt install ./plugscape_*_amd64.deb
/opt/plugscape/bin/Plugscape
~~~

## 桌面端播放依赖

Plugscape 桌面版使用 libmpv 播放视频，要求客户端 ABI 2（mpv 0.35 或更新版本）。

| 系统 | 播放前的准备 |
| --- | --- |
| Windows x64 | 安装或解压 Plugscape 后即可播放，应用包内含 `libmpv-2.dll` 及其 Vulkan loader。 |
| Debian / Ubuntu | 运行 `sudo apt install libmpv2`。 [Debian 软件包](https://packages.debian.org/bookworm/libmpv2) · [Ubuntu 软件包](https://packages.ubuntu.com/noble/libmpv2) |
| Fedora | 运行 `sudo dnf install mpv-libs`。 [Fedora 软件包](https://packages.fedoraproject.org/pkgs/mpv/mpv-libs/) |
| macOS | 用与 Plugscape 同架构的 Homebrew 运行 `brew install mpv`。 [Homebrew 软件包](https://formulae.brew.sh/formula/mpv) |

其他 Linux 发行版请安装提供 `libmpv.so.2` 的包。安装后重新打开视频即可重试。

### GLSL 着色器设置

桌面端默认使用软件解码，此时「GLSL 着色器」输入框置灰。打开「设置 → 播放 → 优先硬件解码」后即可编辑。输入框下方会显示实际的着色器目录。

| 系统 | 默认着色器目录 |
| --- | --- |
| Windows | `%APPDATA%\Plugscape\shaders` |
| Linux / macOS | `~/.plugscape/shaders/` |

将 `.glsl` 文件放入该目录，在「GLSL 着色器」中按执行顺序填写文件名，用英文分号 `;` 分隔，例如 `1.glsl;2.glsl`。全部文件通过校验后自动保存，下次播放时生效。清空输入框可停用着色器。

#### Anime4K 示例

从 Anime4K 的 v4.0.1 发布页下载 `Anime4K_v4.0.zip`，解压后将示例中的六个 `.glsl` 文件直接放入上表对应的着色器目录。 [Anime4K 项目](https://github.com/bloc97/Anime4K) · [v4.0.1 下载](https://github.com/bloc97/Anime4K/releases/tag/v4.0.1)

开启「优先硬件解码」，将下面一整行粘贴到「GLSL 着色器」。示例使用官方的 Mode A（Fast）组合修复动画线条并放大画面。 [Anime4K 官方配置说明](https://github.com/bloc97/Anime4K/blob/815b122284304e6e1e244a8cf6a160eeaa07040c/GLSL_Instructions.md)

~~~text
Anime4K_Clamp_Highlights.glsl;Anime4K_Restore_CNN_M.glsl;Anime4K_Upscale_CNN_x2_M.glsl;Anime4K_AutoDownscalePre_x2.glsl;Anime4K_AutoDownscalePre_x4.glsl;Anime4K_Upscale_CNN_x2_S.glsl
~~~

## HEIC 封面和背景图

插件可以直接返回图片地址和请求头。桌面端根据文件头识别 HEIC 并显示静态主图，地址无需包含 `.heic` 后缀。为限制解码时的内存占用，桌面端只处理不超过 16 MiB、主图不超过 16,777,216 像素的 HEIC 文件。

| 平台 | 如何启用 HEIC |
| --- | --- |
| Windows x64 | 应用已附带 `heif.dll` 和 `libde265.dll`，无需安装系统图片扩展。 |
| Debian 12 | 运行 `sudo apt install libheif1`。 |
| Ubuntu 24.04 | 运行 `sudo apt install libheif1 libheif-plugin-libde265`。 |
| Fedora | 启用 RPM Fusion Free 后运行 `sudo dnf install libheif libheif-freeworld`。 |
| macOS | 用与 Plugscape 同架构的 Homebrew 运行 `brew install libheif`。 |
| Android 手机和 TV | 使用系统图片解码器。Android 8.0 及以上通常支持 HEIC，具体取决于设备。Android 7.x 不保证支持。 |

其他 Linux 发行版请安装提供 `libheif.so.1` 的包及 HEVC 解码后端，建议使用 libheif 1.15.1 或更新的 1.x 版本。安装后重启 Plugscape。缺少这一依赖只影响 HEIC 图片，其他格式的封面和视频播放可继续使用。需要兼容旧 Android 设备时，插件可优先选择 JPEG 或 WebP 地址。

## 试用 Simple 插件

从仓库里的 TypeScript 示例构建 ZIP，在应用中打开「插件源 → 安装插件 → URL → 选择 zip 文件」导入。安装后可以从「插件源」进入示例首页，也可以在应用首页点击「管理渠道」订阅示例栏目。双线路作品可用来验证续播，播放页的「播放地址」可用来验证主备流切换。 [Simple 打包和安装步骤](docs/PLUGIN_INSTALL.md#打包并安装-simple)

## 日志与问题排查

桌面端可在「设置 → 应用数据 → 打开数据目录」中找到 `logs` 文件夹。Windows 日志位于 `%APPDATA%\Plugscape\logs`，Linux 和 macOS 位于 `~/.plugscape/logs/`。文件名前缀包含每次启动的本地时间，后缀数字用于本次启动内的轮转。

桌面端每次启动后会在后台清理历史日志。按文件最后写入时间保留最近 **3 天**的记录，合计超过 **50 MiB** 时优先删除最旧的文件。正在运行的各个实例保留自己的日志，不计入历史容量。

在「设置 → 应用数据 → 清理历史日志」中确认后，可删除全部历史日志，包括最近 3 天的记录。需要留存的日志请先复制到其他目录。文件被占用或无权删除时，应用会跳过该文件。

Android 可使用 Logcat 搜索 `Plugscape/Plugin`。遇到内容加载慢或失败，可核对日志中的入口、初始化、业务执行和 HTTP 耗时。 [日志与执行时限](docs/PLUGIN_HOST_API.md#错误日志与执行时限)

「设置 → 网络 → HTTP 调试日志」默认关闭。开启后，网络日志可能包含完整地址、Cookie、授权头和正文。仅在排查时开启，结束后关闭，分享日志前请移除凭据和个人信息。

## 从源码运行

| 环境 | 用途 |
| --- | --- |
| JDK 21 | 使用仓库自带的 [Gradle Wrapper](gradle/wrapper/gradle-wrapper.properties) 构建。Gradle Daemon 工具链配置为 Azul 21 |
| Node.js 24、pnpm 12.31.0 | 构建 SDK、测试工具和示例插件。以[根 package.json](package.json) 的 `packageManager` 为准 |
| Android SDK Platform 37.2、Build Tools 36.0.0 | 与 [Android CI](.github/workflows/android.yml) 一致。手机与 TV 共用 APK，最低支持 Android 7.0（API 24） |
| libmpv | 桌面播放依赖。 [各平台安装方法](#桌面端播放依赖) |
| libheif | 桌面端显示 HEIC 图片时使用。 [各平台安装方法](#heic-封面和背景图) |

在 Android Studio 的 SDK Manager 中勾选 **Show Package Details** 并安装 Android SDK Platform 37.2。仅安装 37.0 会导致 Compose 和 Coil 的依赖检查失败。用 `ANDROID_HOME` 指定 SDK 目录，或在仓库根目录的本地 `local.properties` 中设置 `sdk.dir`。

### 构建 SDK 与示例

在仓库根目录执行以下命令。Gradle 将生成的 `sdk/dist/index.js` 嵌入插件运行时，JVM 安装测试使用编译后的 Simple 示例。修改 SDK 或示例后，运行相关测试前先重新构建。

~~~sh
pnpm --version
pnpm install --frozen-lockfile
pnpm run build
~~~

### 配置 GitHub Packages 依赖

Gradle 默认从 GitHub Packages 获取两个项目的依赖。

| 仓库 | 用途 |
| --- | --- |
| [muedsa/vibe-js](https://github.com/muedsa/vibe-js) | 插件运行时使用 `com.muedsa.js` 下的 `vibe-js-core` 和 `vibe-js-host`，版本为 `0.0.0-SNAPSHOT` |
| [muedsa/tdanmaku](https://github.com/muedsa/tdanmaku/tree/min-sdk-24) | 弹幕渲染使用 `dev.nihildigit:tdanmaku:0.2.2`，该分支支持 Android API 24。Gradle 自动选择 Android 或 JVM 制品 |

两个仓库共用一套凭据。在 Gradle 用户目录的 `gradle.properties` 中配置 `gpr.user` 和 `gpr.key`，或设置环境变量 `GPR_USER` 和 `GPR_KEY`。两项 Gradle 属性分别优先于对应的环境变量。遇到 HTTP 401 时，先检查用户目录是否仍配置了过期的 `gpr.key`。用户名对应的账号须能读取这两个仓库的包，GitHub 经典个人访问令牌须包含 `read:packages`。请勿将令牌写入项目文件。 [Gradle 仓库配置](settings.gradle.kts) · [GitHub Packages 认证](https://docs.github.com/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry)

#### 本地构建 vibe-js（可选）

默认构建可跳过此节。需要联调引擎时，可使用已验证兼容 `ModuleTimingCollector` 的 [vibe-js 提交 `87936bb`](https://github.com/muedsa/vibe-js/tree/87936bb2d701043a3239e481a6befef6e0097f90)。该提交额外需要 Android SDK Platform 36。以下命令在 Plugscape 之外执行，将两个模块的 Kotlin Multiplatform 元数据、JVM JAR 和 Android AAR 发布到本机 Maven 仓库。

~~~powershell
git clone https://github.com/muedsa/vibe-js.git
Set-Location vibe-js
git checkout --detach 87936bb2d701043a3239e481a6befef6e0097f90
.\gradlew.bat publishKotlinMultiplatformPublicationToMavenLocal publishJvmPublicationToMavenLocal publishAndroidPublicationToMavenLocal --no-configuration-cache
~~~

在 macOS 或 Linux 上用 `bash ./gradlew` 运行相同任务。回到 Plugscape 仓库后，给应用构建或测试命令加上 `-PuseLocalVibeJs=true`。如需隔离本机其他 SNAPSHOT，在发布和使用时都传入相同的 `"-Dmaven.repo.local=<临时仓库绝对路径>"`。

~~~powershell
.\gradlew.bat -PuseLocalVibeJs=true :plugin-runtime:jvmTest :androidApp:assembleDebug
~~~

省略 `-PuseLocalVibeJs=true` 时仍从 GitHub Packages 获取 `0.0.0-SNAPSHOT`，参考提交不会锁定远端版本。tdanmaku 及其平台模块始终从指定的 GitHub Packages 仓库获取，首次下载仍需读取权限。 [弹幕依赖的来源与构建](docs/DESIGN.md#弹幕依赖的来源与构建)

### 构建时配置弹弹play代理（可选）

Android 手机、TV 和桌面端共用以下两个构建变量。都留空时，App 关闭弹弹play自动查询和手动匹配，插件自带的静态弹幕、实时弹幕和视频播放仍可使用。只提供其中一项时构建会报错。

| 环境变量或 GitHub Actions Secret | 内容 |
| --- | --- |
| `PLUGSCAPE_DANDANPLAY_BASE_URL` | HTTPS 代理基础地址，例如 `https://proxy.example.com/dandanplay`。允许路径前缀，不含账号、查询参数、片段或末尾的 `/api/v2`。 |
| `PLUGSCAPE_DANDANPLAY_HEADERS` | 请求头的 JSON 对象，例如 `{"X-Proxy-Token":"replace-me","X-Client":"Plugscape"}`。值使用可打印的 ASCII 字符，无需请求头时填 `{}`。 |

本地构建可在同一个 PowerShell 会话中设置变量。以下示例通过隐藏输入读取令牌，避免将它写入命令历史。请先替换示例地址，再运行所需的 Gradle 任务。

~~~powershell
$env:PLUGSCAPE_DANDANPLAY_BASE_URL = 'https://proxy.example.com/dandanplay'
$token = Read-Host 'X-Proxy-Token' -AsSecureString
$env:PLUGSCAPE_DANDANPLAY_HEADERS = @{
    'X-Proxy-Token' = [System.Net.NetworkCredential]::new('', $token).Password
    'X-Client' = 'Plugscape'
} | ConvertTo-Json -Compress
.\gradlew.bat --no-build-cache :androidApp:assembleDebug
~~~

GitHub 仓库在 **Settings → Secrets and variables → Actions → New repository secret** 中分别添加两个同名 Secret。请求头直接填 JSON 对象，外层不用加引号。[Android CI](.github/workflows/android.yml) 和[桌面 CI](.github/workflows/desktop.yml) 仅在 `main` 分支的 Gradle 构建步骤注入，包括 Android Debug APK 和桌面安装包。其他分支默认关闭，SDK 发布工作流不读取这两项。

Gradle 在 `plugin-runtime/build/generated/dandanplay/` 生成宿主配置。App 运行时无需环境变量，配置的请求头仅发给代理首跳，下载重定向不会转发。更改变量后须重新构建和分发应用。本地可关闭当前 PowerShell 会话以清除临时变量。

**凭据安全**　生成的源码和安装包中都可以读取配置。请仅使用可撤销、有限额的客户端令牌，将上游私钥留在服务端。曾提交到 Git 的旧令牌应在代理端轮换，删除当前代码中的值无法清除 Git 历史。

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

在 Windows x64 上，按需生成桌面分发目录或 Release MSI。Gradle 自动从仓库内的原生库归档准备视频播放和 HEIC 图片解码所需的 DLL 及许可文件。首次下载 WiX 时用 `--no-configuration-cache` 关闭 Gradle 配置缓存。

~~~powershell
.\gradlew.bat :desktopApp:createDistributable --no-configuration-cache
.\gradlew.bat :desktopApp:packageReleaseMsi --no-configuration-cache
~~~

在 Linux x64 上可以构建与 CI 相同的 Release 应用目录。打包 DEB 还需要 `dpkg` 和 `fakeroot`。产物分别位于 `desktopApp/build/compose/binaries/main-release/` 下的 `app/Plugscape/` 和 `deb/`。

~~~sh
bash ./gradlew --no-configuration-cache :desktopApp:createReleaseDistributable
bash ./gradlew --no-configuration-cache :desktopApp:packageReleaseDeb
~~~

正式发行版的版本号、签名配置和附件命名见系统设计中的发布流程。 [构建与发布](docs/DESIGN.md#构建与发布)

### 测试

先完成上面的 SDK 与示例构建，再在仓库根目录执行常规检查。Android 宿主测试在本机 JVM 上运行，无需连接手机或 TV。

~~~powershell
pnpm run typecheck
pnpm run test
.\gradlew.bat :core:jvmTest :plugin-runtime:jvmTest :player:jvmTest :ui:jvmTest
.\gradlew.bat :core:testAndroidHostTest :plugin-runtime:testAndroidHostTest :player:testAndroidHostTest :ui:testAndroidHostTest
.\gradlew.bat :androidApp:testDebugUnitTest :androidApp:lintDebug :androidApp:assembleDebug
.\gradlew.bat :desktopApp:test :desktopApp:compileKotlin
~~~

在 macOS 或 Linux 上用 `bash ./gradlew` 运行同一组 Gradle 任务。正式发布前还需核对签名、版本和附件，见[候选版本验收](docs/RELEASE_1.0.0_REVIEW.md#100-候选版本验收)。

## 仓库结构

| 路径 | 职责 |
| --- | --- |
| `androidApp/`、`desktopApp/` | 平台入口、文件选择、数据存储和播放器所需的平台环境 |
| `ui/` | 共享 Compose 界面、主题、导航与平台交互 |
| `core/`、`plugin-api/` | 应用数据接口、插件契约与媒体模型 |
| `plugin-runtime/` | 插件安装和更新、JS 会话、宿主桥、SQLDelight 存储 |
| `player/` | Android Media3 和桌面 libmpv 的播放器实现 |
| `sdk/`、`testing/` | TypeScript 插件 SDK 与 Node 测试工具 |
| `examples/simple/` | 带测试的 TypeScript 插件示例，覆盖渠道、双线路、自定义页面和弹幕 |

## 文档

| 任务 | 对应文档 |
| --- | --- |
| 安装、更新、启停或删除插件 | [插件安装与管理](docs/PLUGIN_INSTALL.md) |
| 从零创建能安装、搜索和播放的插件 | [插件开发指南](docs/PLUGIN_DEVELOPMENT.md) |
| 编写首页、订阅渠道、目录、取流、分轨和弹幕 | [内容与播放](docs/PLUGIN_CONTENT.md) |
| 编写设置、表单、详情按钮、扫码或验证码页 | [设置与交互页面](docs/PLUGIN_PAGES.md) |
| 使用 HTTP、Cookie、WebSocket、存储和日志 | [宿主 API](docs/PLUGIN_HOST_API.md) |
| 使用原生 DOM、加解密、压缩和 Protobuf | [原生数据 API](docs/PLUGIN_NATIVE_API.md) |
| 添加插件测试或运行完整示例 | [测试工具](testing/README.md) · [Simple 示例](examples/simple/README.md) |
| 了解宿主模块、安装会话和播放数据流 | [系统设计](docs/DESIGN.md) |

## 许可证

Plugscape 采用 GNU General Public License v3.0（`GPL-3.0-only`）。弹幕渲染库 tdanmaku 使用 GPLv3。Windows 桌面包附带 libmpv 的 LGPL 构建、Vulkan loader、libheif 和 libde265 及其许可文件。 [项目许可证](LICENSE) · [tdanmaku 源码和重建方法](docs/DESIGN.md#弹幕依赖的来源与构建) · [Windows 播放组件来源与许可](desktopApp/packaging/mpv/NOTICE.txt) · [HEIC 解码库来源、许可与重建方法](desktopApp/packaging/heif/NOTICE.txt)
