# 插件安装与更新

在应用中打开「插件源 → 安装插件」。请确认发布者、仓库或下载地址可信。插件会在应用中运行代码，可能访问你在插件页面中提供的账号、验证码等信息，也可能发起网络请求。

## 选择安装来源

| 来源 | 在安装对话框中填写 | 适用场景 |
| --- | --- | --- |
| 本地 ZIP | 在「URL」页点击「选择 zip 文件」 | 从本机导入，或测试刚编写的插件 |
| ZIP 下载地址 | 在「URL」页填写 ZIP 直链，点击「从 URL 安装」 | Android TV、远程分发 |
| 发布附件 | 选 GitHub 或 Gitee，填写仓库，选择发行版和 ZIP 附件 | 从公开仓库安装发布者上传的插件包 |
| NPM | 填包名和可选的具体版本号 | 从公开 npm registry 安装已打包的插件 |

Android 的文件入口依赖系统提供的 `ACTION_OPEN_DOCUMENT` 文件选择器。没有可用选择器时，可以使用 ZIP 下载地址、发布附件或 NPM。桌面文件入口也选择 ZIP。开发者可通过宿主安装器在代码中安装目录。 [Android 文件选择器声明](../androidApp/src/main/AndroidManifest.xml)

## 打包并安装 Simple

在仓库根目录安装依赖并编译 TypeScript 示例。

~~~sh
pnpm install --frozen-lockfile
pnpm --filter @plugscape/example-simple build
~~~

再将清单和编译后的入口放进 ZIP 根目录。

### Windows PowerShell

~~~powershell
$source = 'examples/simple'
Compress-Archive -LiteralPath "$source/plugin.json","$source/dist/main.js" -DestinationPath "$source/dist/simple.zip" -Force
~~~

### macOS 或 Linux

需要系统安装 `zip` 命令。

~~~sh
zip -j examples/simple/dist/simple.zip examples/simple/plugin.json examples/simple/dist/main.js
~~~

生成的文件在 `examples/simple/dist/simple.zip`，插件版本来自包内的 `plugin.json`。

1. **桌面**在安装对话框中选择生成的 ZIP。
2. **Android 手机**可以先用 `adb push examples/simple/dist/simple.zip /sdcard/Download/` 传入设备，再选择该文件。
3. **Android TV**可以把 ZIP 放到 TV 能访问的 HTTPS 地址，再从「URL」页安装。系统已提供文件选择器时也可直接选文件。

安装成功后，启用该插件并点击「进入」。在应用首页的「管理渠道」中可以订阅示例栏目。 [Simple 清单](../examples/simple/plugin.json)

## 安装自建 ZIP 或通过 URL 分发

将清单和编译好的入口放在 ZIP 根目录。包裹着整个插件的单个顶层目录也可以。

~~~text
plugin.zip
├── plugin.json
├── main.js
└── LICENSE
~~~

`plugin.json` 的 `entry` 是相对于清单所在目录的位置，省略时默认为 `main.js`。入口为 ESM，默认导出插件对象。依赖和相对导入应编译进同一入口文件，保留 `@plugscape/sdk` 导入由应用提供。

从 URL 安装时应填写可直接下载 ZIP 的 HTTPS 地址，例如发布附件的下载地址。使用同一个插件 ID 安装新版 ZIP，可以延续源内收藏、观看记录和按插件保存的数据。对于 ZIP 来源，通过该入口重新安装即可更新。 [编写及打包插件](PLUGIN_DEVELOPMENT.md)

## 从 GitHub 或 Gitee 的发布附件安装

1. 在「发布附件」页选择 GitHub 或 Gitee，输入公开仓库的根地址或 `owner/repo`，点击「查询发行版」。
2. 选择发行版和 ZIP。界面默认选中最近一个带 ZIP 附件的正式版。只有一个 ZIP 时会预选它，也可以手动选较早版本或预发行版。
3. 核对附件名称后点击「安装」。选择发布者上传的插件 ZIP，包内需要包含 `plugin.json` 和编译后的入口。

ZIP 附件选择器仅列出实际上传的附件。GitHub 查询与下载可以在「设置 → 网络加速」里开启代理。发行版查询、附件列表和 ZIP 下载使用同一个代理前缀，代理失败后尝试直连。平台提供 SHA-256 摘要时，应用会在解包前校验下载到的 ZIP。 [发布附件适配器](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/ReleaseProvider.kt)

从旧 Git 安装方式导入的插件可以继续使用。旧来源是 GitHub 或 Gitee 时，在插件卡片点击「绑定发布来源」，选择同一插件的发布附件。旧仓库在其他平台时，可通过「发布附件」安装使用相同插件 ID 的新包。相同内容会直接更新绑定，收藏、观看记录和插件设置按插件 ID 延续。

## 从 npm 安装

「NPM」页的包名支持普通包名和作用域包名，例如 `example-source` 或 `@example/source`。版本留空时使用 registry 的 `latest`，也可填已发布的具体版本，如 `1.2.3`。当前使用的 registry 会显示在对话框内，镜像可以在应用的网络设置中配置。

应用读取 registry 元数据、下载 tarball，并校验元数据中提供的 SHA-512 完整性值。归档解开后需要有 `package/plugin.json` 及其 `entry` 指向的编译产物。发布者可用 `npm pack --dry-run` 检查插件清单、入口和需要随包分发的许可证是否齐全。建议保持 npm 版本和插件清单版本一致，以便匹配更新目标。 [npm 安装实现](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/NpmServices.kt)

## 插件更新与版本切换

- 「插件源 → 检查更新」会检查绑定了发布附件或 npm 来源的插件。点击插件卡片上的「可更新」徽标安装候选版本。
- 发布附件更新按正式 SemVer 标签比较。推荐用 `v1.2.3` 对应清单版本 `1.2.3`。固定文件名按原名匹配，`my-plugin-1.2.3.zip` 这类文件名会替换其中唯一的版本段。遇到附件改名或匹配不唯一时，应在提示的发行版内手动选择附件。其他格式的标签可以手动安装。
- 「启动后自动检查更新」默认开启。应用运行时在启动约 60 秒后检查，之后每隔约 12 小时检查。更新安装由用户触发。「接收 NPM 测试版（beta）」开启后，npm 检查会比较 `latest` 与 `beta`。
- 安装器使用独立暂存目录，检查清单、API 主版本、入口和内容哈希。入口通过加载检查后才激活新版本。每个插件保留当前包和最近一个旧包，成功激活后回收更早的旧版本目录。包校验或加载失败时，旧版本仍可用。
- 安装或更新后，插件脚本的 `init()` 在新业务会话首次使用时执行。仅安装成功代表入口加载检查通过，首次业务使用仍需验证对应的网络、页面或取流逻辑。

## 常见问题

| 现象 | 怎么排查 |
| --- | --- |
| 找不到「选择 zip 文件」 | 使用应用可访问的 ZIP 下载地址，或在设备上使用可处理 `ACTION_OPEN_DOCUMENT` 的文件选择器 |
| 发行版没有 ZIP 附件 | 在发布页面确认发布者已上传编译后的插件 ZIP，或选择其他发行版 |
| 找不到清单或入口 | 打开 ZIP 检查 `plugin.json` 的位置、文件名大小写和 `entry` 路径 |
| 入口校验失败 | 检查清单中的 `apiVersion: "1.0"`、默认导出，以及启用的搜索和渠道是否分别实现 `search`、`getChannel` |
| npm 包找不到插件清单 | 检查打包清单中是否包含插件根目录的 `plugin.json`，以及 `entry` 指向的文件 |
| 更新校验版本不匹配 | 比较候选标签或 npm 版本与插件清单的 `version`，确认包仍使用原插件 ID |
| ZIP 或下载体积过大 | 远程安装包上限为 32 MiB。解包最多 2048 个条目，单文件 8 MiB，展开后的累计内容 64 MiB。把大型媒体放在网络地址上即可 |
| 插件能安装但播放失败 | 在播放页查看错误并尝试重试或切换地址。桌面端检查对应系统的播放依赖。 [桌面端播放依赖](../README.md#桌面端播放依赖) |
