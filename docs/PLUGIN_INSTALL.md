# 插件安装、更新与管理

在应用中打开「插件源 → 安装插件」。请选择可信的发布者或下载地址。插件可访问你交给它的账号、验证码和凭据，并可按权限发起网络请求。

## 选择安装来源

| 来源 | 操作 | 适用场景 |
| --- | --- | --- |
| 本地 ZIP | 在「URL」页点击「选择 zip 文件」 | 导入已下载的插件或测试本地构建 |
| Android 文件管理器 | 对 ZIP 使用「打开方式」，选择 Plugscape 并确认安装 | 从文件管理器直接导入 |
| HTTPS ZIP | 在「URL」页粘贴直接下载地址，点击「从 URL 安装」 | 没有文件选择器的 Android TV 或远程分发 |
| 发布附件 | 选择 GitHub 或 Gitee，输入公开仓库并选择发布的 ZIP | 让宿主按发行版检查更新 |
| npm | 输入公开包名和可选的具体版本 | 从 npm registry 安装和更新 |

Android App 内的文件选择依赖系统的 `ACTION_OPEN_DOCUMENT`。没有可用选择器时，可以使用 HTTPS、发布附件或 npm。文件管理器打开 ZIP 后，Plugscape 会先显示来源确认。 [Android 文件入口](../androidApp/src/main/AndroidManifest.xml)

提交安装后，弹窗显示查询安装包、读取或下载、解包校验及激活等实际步骤。收到可用的下载总长度时会显示百分比。成功后可查看插件名和版本，点击「进入插件」或「完成」。失败时可以重试或返回修改当前表单。检查更新的提示独立显示。

## 打包并安装 Simple

在仓库根目录构建示例 ZIP。

~~~sh
pnpm install --frozen-lockfile
pnpm --filter @plugscape/example-simple build
~~~

生成 `examples/simple/dist/simple.zip`。它包含 `plugin.json`、入口脚本 `main.js` 和许可证。

1. **桌面**在「安装插件」中选取 ZIP。
2. **Android 手机**可将 ZIP 下载到手机或通过 `adb push examples/simple/dist/simple.zip /sdcard/Download/` 传入，然后从系统文件选择器导入。也可在文件管理器用 Plugscape 打开。
3. **Android TV**可以把 ZIP 放到 TV 可访问的 HTTPS 地址，从「URL」页安装。带文件选择器的设备也可直接选文件。

安装后进入「Plugscape 示例源」，打开「双线路续播测试」或搜索「登录测试」。App 首页的「管理渠道」可以订阅示例栏目。 [示例操作](../examples/simple/README.md)

## ZIP 结构与 HTTPS 分发

清单和编译入口可位于 ZIP 根目录，也可一起放在一个顶层目录。下面是带资源的包结构。

~~~text
my-plugin-1.2.3.zip
├── plugin.json
├── main.js
├── assets
│   └── media.protoset
└── LICENSE
~~~

`entry` 为必填字段，填写相对于清单目录的 ESM 脚本，例如 `"main.js"`。入口默认导出插件对象，将相对导入和第三方依赖预先打包，保留 `@plugscape/sdk` 导入。资源路径应与插件调用 `assets.readBytes` 时一致。 [完整构建示例](PLUGIN_DEVELOPMENT.md#从零创建插件)

从 URL 安装时使用直接下载 ZIP 的 HTTPS 链接。使用相同的插件 ID 安装新版可以延续收藏、进度、设置和凭据。直接 ZIP 与 URL 安装可以通过同一入口重新安装最新包。

## 从 GitHub 或 Gitee 的发布附件安装

1. 切换到「发布附件」，选平台，输入公开仓库根地址或 `owner/repo`，点击「查询发行版」。
2. 选择发行版及 ZIP。界面会优先找到最近一个带 ZIP 附件的正式版。只有一份 ZIP 时可直接使用预选项，也可手动选旧发行版或预发行版。
3. 核对附件并安装。这里使用发布者实际上传的 ZIP，包含编译入口和清单。

「设置 → 网络 → GitHub 查询与下载加速」为 GitHub 发行版查询、附件列表和 ZIP 下载配置代理前缀，代理失败时尝试直连。平台提供附件的 SHA-256 时，应用会校验原始下载。 [额外发布来源适配](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/ReleaseProvider.kt)

旧 Git 安装包可继续使用。来源属于 GitHub 或 Gitee 时，可在插件卡片的「更多」中选择「绑定发布来源」，再选择同一插件的发行版附件。绑定同一内容时直接更新来源记录。来自其他平台的旧包可从新来源安装相同插件 ID 的 ZIP。

## 从 npm 安装

在「NPM」页填普通包名如 `example-source`，或作用域包名如 `@example/source`。留空版本时取 `latest`，也可填写已发布的具体版本，例如 `1.2.3`。当前 registry 显示在安装表单，可在应用网络设置调整。

应用下载 registry 返回的 tarball。在内容里应有 `package/plugin.json` 以及 `entry` 指向的编译脚本。registry 提供 SHA-512 完整性值时会校验。建议 npm 包和插件清单使用相同的版本。发布之前使用 `npm pack --dry-run` 检查编译产物、清单和许可证。 [npm 安装实现](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/NpmServices.kt)

## 检查更新、启停和删除

- 在「插件源」点击「检查更新」，然后从带「可更新」标识的插件打开「更多」并选择更新。绑定发布附件或 npm 来源的插件可参与更新检查。
- 发行版更新比较正式 SemVer 标签。推荐 `v1.2.3` 对应清单版本 `1.2.3`。如初次选择 `my-plugin-1.2.3.zip`，应用可匹配名称中唯一版本段变化后的文件。稳定文件名按原名匹配。附件改名或候选不唯一时，可在对应发行版重新选择。
- 「启动后自动检查更新」默认开启，应用启动约 60 秒后检查，运行期间约每 12 小时再检查。更新安装由用户触发。「接收 NPM 测试版（beta）」可比较 registry 的 `latest` 与 `beta`。
- 插件卡片可进入启用的插件。「更多」可以启停、调整「参与聚合搜索」、更新、绑定来源或删除。聚合搜索开关适用于声明该能力的插件。
- 删除后会清理相应版本、设置、Cookie、凭据、普通存储、收藏、观看记录和首页订阅。只想暂时停止使用时，可选择禁用。

只有入口加载校验通过后，安装器才激活新版本并回收更早的包。会保留上一可用版本，安装失败时可继续使用旧版本。`init()` 在新业务会话首次访问时执行。 [安装与会话设计](DESIGN.md#插件安装与会话)

## 常见问题

| 现象 | 排查方式 |
| --- | --- |
| 找不到「选择 zip 文件」 | 在 Android 使用可处理 `ACTION_OPEN_DOCUMENT` 的系统选择器，或改用 HTTPS、发布附件、npm |
| 查不到发行版或 ZIP 附件 | 确认仓库公开且发行版附有编译后的插件 ZIP，可核对网络或代理设置 |
| 缺少清单或入口 | 检查 `plugin.json`、`entry` 的实际路径和大小写，确认编译输出已打入压缩包 |
| 入口校验失败 | 检查 `apiVersion: "1.0"`、默认导出、声明的 `search` 与 `getChannel`、以及 ESM 中的外部模块 |
| 更新目标不匹配 | 检查当前插件 ID、清单版本与发行版标签或 npm 版本 |
| 包体积超限 | 远程归档上限 32 MiB，解包最多 2048 个条目、单文件 8 MiB、总展开 64 MiB。媒体通过 URL 提供 |
| 安装成功但内容加载失败 | 查看插件日志，检查权限、网络、登录状态以及插件执行时限。 [日志与超时](PLUGIN_HOST_API.md#错误日志与执行时限) |
| 能加载详情但无法播放 | 核对媒体 URL 和请求头，桌面端同时确认 libmpv。 [桌面播放依赖](../README.md#桌面端播放依赖) |
