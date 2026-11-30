# 插件安装与更新

在应用中打开「插件源 → 安装插件」。请确认发布者、仓库或下载地址可信。插件会在应用中运行代码，可能访问你在插件页面中提供的账号、验证码等信息，也可能发起网络请求。

## 选择安装来源

| 来源 | 在安装对话框中填写 | 适用场景 |
| --- | --- | --- |
| 本地 ZIP | 在「URL」页点击「选择 zip 文件」 | 从本机导入，或测试刚编写的插件 |
| ZIP 下载地址 | 在「URL」页填写 ZIP 直链，点击「从 URL 安装」 | Android TV、远程分发 |
| Git | 填仓库地址、ref 和可选子目录 | 从公开仓库的标签、提交或分支安装 |
| NPM | 填包名和可选的具体版本号 | 从公开 npm registry 安装已打包的插件 |

Android 的文件入口依赖系统提供的 `ACTION_OPEN_DOCUMENT` 文件选择器。没有可用选择器时，安装对话框会隐藏文件按钮，仍可使用 ZIP 下载地址、Git 或 NPM。桌面文件入口也选择 ZIP。开发者可通过宿主安装器在代码中安装目录。 [Android 文件选择器声明](../androidApp/src/main/AndroidManifest.xml)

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

## 从 Git 安装

填写公开仓库的根地址，例如 `https://github.com/<owner>/<repo>`，然后在 ref 中填标签、提交 SHA 或分支，默认值为 `main`。宿主下载相应引用的归档，支持 GitHub、GitLab 与兼容的 Gitea 归档地址。

如果 `plugin.json` 位于归档中的 `plugins/demo/`，子目录填 `plugins/demo`。所选引用里必须已经包含编译好的入口。发布 Git 标签时，建议用 `v1.2.3` 配合清单里的 `"version": "1.2.3"`。

点击「检查更新」时，宿主先找较新的 SemVer 标签。没有候选标签时会按 `main`、`master` 的顺序读取分支根目录的 `plugin.json`。应用内更新安装也查找仓库根包。通过子目录安装的插件可在 Git 页填写新的 ref 和同一子目录来升级。 [Git 安装与检查实现](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/GitServices.kt)

## 从 npm 安装

「NPM」页的包名支持普通包名和作用域包名，例如 `example-source` 或 `@example/source`。版本留空时使用 registry 的 `latest`，也可填已发布的具体版本，如 `1.2.3`。当前使用的 registry 会显示在对话框内，镜像可以在应用的网络设置中配置。

应用读取 registry 元数据、下载 tarball，并校验元数据中提供的 SHA-512 完整性值。归档解开后需要有 `package/plugin.json` 及其 `entry` 指向的编译产物。发布者可用 `npm pack --dry-run` 检查插件清单、入口和需要随包分发的许可证是否齐全。建议保持 npm 版本和插件清单版本一致，以便匹配更新目标。 [npm 安装实现](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/NpmServices.kt)

## 插件更新与版本切换

- 「插件源 → 检查更新」会检查有可识别 Git 或 npm 来源的已安装插件。点击插件卡片上的「可更新」徽标安装候选版本。
- 「启动后自动检查更新」默认开启。应用运行时在启动约 60 秒后检查，之后每隔约 12 小时检查。更新安装由用户触发。「接收 NPM 测试版（beta）」开启后，npm 检查会比较 `latest` 与 `beta`。
- 安装器使用独立暂存目录，检查清单、API 主版本、入口和内容哈希。入口通过加载检查后才激活新版本，版本库保留上一版记录。包校验或加载失败时，旧版本仍可用。
- 安装或更新后，插件脚本的 `init()` 在新业务会话首次使用时执行。仅安装成功代表入口加载检查通过，首次业务使用仍需验证对应的网络、页面或取流逻辑。

## 常见问题

| 现象 | 怎么排查 |
| --- | --- |
| 找不到「选择 zip 文件」 | 使用应用可访问的 ZIP 下载地址，或在设备上使用可处理 `ACTION_OPEN_DOCUMENT` 的文件选择器 |
| 找不到清单或入口 | 打开 ZIP 检查 `plugin.json` 的位置、文件名大小写和 `entry` 路径。Git 来源还要检查 ref 和子目录 |
| 入口校验失败 | 检查清单中的 `apiVersion: "1.0"`、默认导出，以及启用的搜索和渠道是否分别实现 `search`、`getChannel` |
| npm 包找不到插件清单 | 检查打包清单中是否包含插件根目录的 `plugin.json`，以及 `entry` 指向的文件 |
| 更新校验版本不匹配 | 比较候选标签或 npm 版本与插件清单的 `version`，确认包仍使用原插件 ID |
| ZIP 或下载体积过大 | 远程安装包上限为 32 MiB。解包最多 2048 个条目，单文件 8 MiB，展开后的累计内容 64 MiB。把大型媒体放在网络地址上即可 |
| 插件能安装但播放失败 | 在播放页查看错误并尝试重试或切换地址。桌面端检查本机 VLC 是否可用 |
