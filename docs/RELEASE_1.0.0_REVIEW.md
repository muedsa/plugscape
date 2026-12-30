# Plugscape 1.0.0 发布前审查与优化计划

审查基线为 2026-12-27 的 `898d175`。2026-12-29 记录 04 的常规 CI 提交、09 的页面关闭契约、13 的桌面日志清理、14 的源码构建验证、15 的 WebSocket 回环验证、16 的桌面应用层测试和文档审查结果。全文沿用 01–17 编号。

**建议下一步按 04 核验候选版本。** 确定候选提交后，核对依赖、签名与附件，再由维护者在 GitHub 手动创建应用 Release。原审查未发现阻止构建的 P0 问题。03 的手机与 TV 真机回归按本轮决定跳过。

## 进度总览

13 项已完成，2 项部分完成，2 项待处理。成本为相对估计，03 将故障修复与可选的协议扩展分开估计。

| 编号 | 优先级 | 工作项 | 进度 | 成本 |
| --- | --- | --- | --- | --- |
| 01 | P1 | [同 ID 插件更换来源时提示风险](#item-01) | 已提交 `619ae65`，用户确认后保留数据 | 中 |
| 02 | P1 | [插件没有运行时 SDK 导入时仍可调用](#item-02) | 已提交 `ef7a955` | 低至中 |
| 03 | P1 | [播放器加载异常与协议支持](#item-03) | 已提交 `c0ba387`，本轮跳过真机回归 | 低，协议扩展另计 |
| 04 | P2 | [常规 CI 与手动发布前核验](#item-04) | 常规 CI 已提交 `3b58f2a`，待核验候选包 | 低 |
| 05 | P2 | [Android 直播正常结束后的重连](#item-05) | 已提交 `f9b956a` | 低 |
| 06 | P2 | [桌面 HTTP 转发的正文读取超时](#item-06) | 已提交 `8bce5f9` | 中 |
| 07 | P2 | [桌面设置损坏时仍能启动](#item-07) | 已提交 `aded5af` | 低 |
| 08 | P2 | [静态设置清单校验与默认值](#item-08) | 已提交 `ec9b7fe` | 低至中 |
| 09 | P2 | [简化自定义页面关闭指令](#item-09) | 已提交 `5be8202`，验证成功后重试 | 低 |
| 10 | P2 | [Android 备份和换机恢复范围](#item-10) | 已提交 `4f4b71d`，待真机验证换机行为 | 低 |
| 11 | P2 | [插件附件与校验摘要的可信来源](#item-11) | 已提交 `a545f63` | 中 |
| 12 | P3 | [插件列表初始化和刷新移出主线程](#item-12) | 待测量 | 中 |
| 13 | P3 | [桌面历史日志保留上限](#item-13) | 已提交 `ddcf699`，保留 3 天、最多 50 MiB，支持手动清理 | 低 |
| 14 | P3 | [校正 README 的构建依赖说明](#item-14) | 已完成，干净检出验证 JVM、Android 及示例 | 低 |
| 15 | P3 | [区分两类 WebSocket 缓冲策略](#item-15) | 已完成，普通、专用及回退连接已验证 | 低 |
| 16 | P3 | [桌面应用层测试覆盖](#item-16) | 已完成，覆盖更新交接、目录打开和设置写入失败 | 中 |
| 17 | P3 | [Windows MSI 代码签名](#item-17) | 待具备签名条件 | 中 |

## 建议执行顺序

1. **稳定性与插件安全**　原顺序为 02 → 03 → 07 → 08 → 01。01 采用风险提示和用户确认。03 的真机验证未执行，Android RTMP 可独立排期。
2. **播放与数据可靠性**　05、06、10、11 已完成。候选版本仍需在目标设备上核对换机行为和代理下载交互。
3. **发布准备**　04 的常规 CI 测试已补齐，09、13、14、15、16 已验证并更新文档。确定最终候选提交后，按 04 核验签名与附件，最后由维护者手动发布。
4. **后续版本**　12、17 可安排到 1.0.1 或后续版本。

## 第一阶段 · 稳定性与插件安全

<a id="item-03"></a>
### 03　播放器加载异常与协议支持

**原问题。** 插件返回 `kind: "other"` 时，Media3 可能识别出未安装播放模块的格式。创建媒体源可在 `onPlayerError()` 之前同步抛错。原审查已确认代码路径，尚未在 Android 真机复现闪退。

**已提交 `c0ba387`。** Android 在创建媒体源时处理同步异常，保留协程取消，主视频和独立音轨共用校验。局域网播放和电视手机输入共用权限申请逻辑。SDK 新增 `smoothstreaming` 格式声明，桌面端支持转发对应清单，实际解码能力取决于 libmpv。

| 格式或协议 | Android | Windows 随包 libmpv |
| --- | --- | --- |
| HLS、DASH、MP4、HTTP-FLV | 保留已有路径 | 保留已有路径 |
| RTSP、UDP | 已接入相应数据源，待真机播放 | 本地回环样例通过 |
| Smooth Streaming | Media3 已解析样例清单，待真机播放 | 同一样例返回 `-17`，应用提示切换播放地址 |
| RTMP | 尚未接入，兼容依赖待定 | 本地回环样例通过 |

**验收**

- [ ] 手机和 TV 分别测试不支持的协议、错误地址、无效独立音轨和缺失播放组件。播放器显示可操作的错误，能重试、切换备用地址和退出。
- [ ] 验证普通点播、直播、分离音轨及局域网授权同意和拒绝两条路径。退出播放页时取消加载，不显示误报。
- [x] 已核对 `c0ba387` 包含协议改动、权限处理、依赖、SDK 类型和测试。
- [ ] 若引入 Android RTMP 原生依赖，重新检查 ABI 与 16 KB 内存页兼容性。
- [x] 按实际平台支持范围更新[插件播放文档](PLUGIN_CONTENT.md#播放格式与协议)，注明 Windows Smooth Streaming 样例限制与 Android RTMP 支持现状。SRT 和 WebRTC 暂缓。

代码入口见 [Android 播放器][android-player]、[桌面播放器][desktop-player]、[播放器依赖][player-build]和 [SDK 播放契约][sdk-playback]。

<a id="item-01"></a>
### 01　同 ID 插件更换来源时提示风险

**原问题。** 普通安装可以覆盖相同 `pluginId` 的插件。更换来源时，新代码可能继承旧插件的 Cookie、凭据、设置和本地存储。普通安装及同包重新绑定来源缺少针对这一风险的确认。

**已提交 `619ae65`。** 在执行候选入口或更改绑定前，比较宿主记录的安装来源。换源或无法核实发布者时展示新旧版本、来源和新增权限，由用户决定是否继续。确认后沿用原有设置、凭据、Cookie、本地存储、收藏和观看记录。用户仍需判断新来源是否可信，应用不强制隔离或清理数据。详见[替换时的风险提示](PLUGIN_INSTALL.md#替换已有插件时的风险提示)。

**自动化验收**

- [x] 覆盖同来源升级、同 ID 跨仓库或跨平台替换、手动 ZIP 覆盖、URL 安装和同包重新绑定来源。
- [x] 取消后不执行候选入口，原版本和数据保持不变。等待期间版本或包内容改变时，旧确认失效。候选包校验或激活失败后保留原插件。
- [x] 使用测试数据分别验证取消和继续安装后，重新打开持久化存储仍能读取原有设置、凭据、Cookie 和普通存储。

代码入口见 [安装器][installer]、[插件数据存储][data-store]和 [应用导航及安装界面][app]。

<a id="item-02"></a>
### 02　插件没有运行时 SDK 导入时仍可调用

**已提交 `ef7a955`。** 曾复现仅保留类型导入的插件升级成功，调用 `home()` 时却报 `undefined is not a function`。现在业务会话先通过虚拟启动模块加载 SDK，再加载插件默认导出。显式导入 SDK 的插件复用同一个模块实例。

安装阶段按清单检查必需的可调用导出，不调用业务 `init()`，也不预跑首页或搜索。回归覆盖无运行时导入的升级、首页调用和实时弹幕订阅。参见 [PluginSession][session] 和 [DefaultPluginManager][manager]。

<a id="item-07"></a>
### 07　桌面设置损坏时仍能启动

**已提交 `aded5af`。** 原先 `settings.properties` 中损坏的 Unicode 转义能让应用在创建窗口前退出。现在格式损坏时备份原文件并以默认配置启动。若读取或备份失败，保留原文件，设置修改仅在本次会话生效，并显示恢复提示。

[设置恢复测试][settings-test] 已覆盖正常读取、损坏文件保留、读取失败、备份失败及单个字段异常。实现见 [DesktopSettingsStore][settings-store]。

<a id="item-08"></a>
### 08　静态设置清单校验与默认值

**已提交 `ec9b7fe`。** 原复现中两个标签不同的同名字段可以安装，打开设置页时无法生成表单。现在安装和重读清单时检查键、控件类型、选项与默认值。原复现已在入口校验前返回 `INVALID_PACKAGE`，错误指向 `settings[1].key`。无效升级保留有效版本。

清单按标准 JSON 解析。显式默认值使用字符串，省略或填 `null` 时开关与复选框取 `"false"`，多选取 `"[]"`，其余取空串。空字符串仍可作为已声明的“自动”选项。旧版已安装的不合规插件保留管理入口和用户数据。

[Schema][schema] 检查结构，宿主和 `validateManifestSettings(manifest)` 补充跨字段检查。`createMockHost({ manifest })` 支持读取默认值。开发示例见[插件表单文档](PLUGIN_PAGES.md)和[测试工具文档](../testing/README.md)。本次未升级或发布 SDK 与测试包。

## 第二阶段 · 播放与数据可靠性

<a id="item-05"></a>
### 05　Android 直播正常结束后的重连

**原问题。** 上游正常关闭直播连接时，Media3 可能只报告 `STATE_ENDED`，没有错误回调，画面停在末帧。[桌面播放器][desktop-player] 已将开始播放后的 HTTP 直播 EOF 交给 `LIVE_EDGE` 恢复。

**已提交 `f9b956a`。** [Android 播放器][android-player] 对已经起播且仍有播放意图的直播，将正常断流交给[播放页][player-screen]的 `LIVE_EDGE` 恢复逻辑。等待 1 秒后，从当前地址的直播默认位置重新加载，保留所选地址的请求头和音轨。正常断流和网络错误每轮共用两次自动重试机会。连续稳定播放 10 秒后重置计数。次数用尽后显示错误，用户可以手动重试，有备用地址时还可切换地址。

**自动化验收**

- [x] 模拟正常断流、重复结束事件、网络连接失败和超时。未起播或已暂停的直播收到结束事件时不自动重连，点播保留播完后自动返回的逻辑。
- [x] 用虚拟时钟验证 1 秒重试间隔、连续断流最多重试两次，以及短暂恢复后再中断时不会提前重置次数。
- [x] 模拟等待中取消、原请求失效和播放意图撤销。退出、切换地址和退到后台时，播放页在重试计时结束及加载前核对当前请求和页面状态。

<a id="item-06"></a>
### 06　桌面 HTTP 转发的正文读取超时

**原问题。** [PlaybackHttpRelay][relay] 使用 `BodyHandlers.ofInputStream()`，JDK 21 收到响应头后即可返回。原回环测试中，HLS 清单在发送首字节后停顿 23 秒，20 秒请求超时未能中止正文读取，恢复发送后才返回 HTTP 200。

**已提交 `8bce5f9`。** 每个上游响应独立计时。单次读取正文等待 20 秒仍无数据就关闭该响应流，下次读取重新计时。播放器暂停消费、向播放器写入和改写清单的时间均不计入。若尚未向播放器发送响应头，超时返回 HTTP 504。分片已开始传输时直接结束本次转发。退出或切源时，[桌面播放器][desktop-player] 先关闭视频和独立音轨的转发服务，再销毁 libmpv 句柄。直接交给 libmpv 访问的地址沿用其自身网络策略。

**自动化验收**

- [x] 覆盖媒体首字节、普通清单和 gzip 清单中途停顿，确认超时返回 HTTP 504。
- [x] 已发送部分数据的分片超时后，播放器只收到原有媒体字节，仍可重新请求清单。
- [x] 持续发送数据的直播跨越多个空闲超时间隔后仍完整传输。关闭转发器时，TCP 上游在测试设定的 3 秒内观察到断开。

<a id="item-10"></a>
### 10　Android 备份和换机恢复范围

**原问题。** 系统可能恢复插件包、数据库和[应用偏好][android-settings]，但[插件数据][android-data]存放在 `noBackupFilesDir`，Android Keystore 密钥也不会随普通备份迁移。换机后可能出现插件和历史仍在、登录状态丢失的情况，详细 HTTP 调试日志开关也可能随偏好恢复。

**已提交 `4f4b71d`。** 手机与 TV 共用的 [AndroidManifest.xml][android-manifest] 将 `allowBackup` 和 `fullBackupContent` 设为 `false`。部分 Android 12 及以上设备的换机流程独立于 `allowBackup`，因此通过 [dataExtractionRules][backup-rules] 分别排除云备份和设备间迁移的全部数据域。实际迁移行为仍取决于设备厂商。

新设备按全新安装使用，用户需重新安装插件并登录，收藏、观看记录和设置不自动迁移。普通覆盖升级继续使用本机数据，应用不清理既有数据或历史云端备份。手动导出与导入留待后续版本。

**验收**

- [x] 核对 Debug 与 Release 的合并清单和 APK。两项备份开关均为 `false`，清单引用的规则对云备份、设备间迁移各排除 9 个数据域，路径均为 `.`。
- [ ] 真机验证全新安装与同签名覆盖升级。全新安装默认关闭详细日志，覆盖升级保留插件、登录状态、收藏、观看记录和设置。
- [ ] 分别验证系统云备份恢复与设备间迁移。记录系统版本和厂商，检查新设备是否保持初始状态，尤其是插件包、数据库和调试开关。

<a id="item-11"></a>
### 11　插件附件与校验摘要的可信来源

**原问题。** GitHub 代理可以同时返回插件 ZIP 和校验摘要。即使两者匹配，仍无法独立确认文件与发布者上传的内容一致。

**已提交 `a545f63`。** 参考[应用更新][app-update]，[发布平台适配器][provider]保留列表加速，安装前直连 GitHub 读取所选发行版详情，核对仓库、发行版 ID、标签、附件 ID、名称和下载地址。Gitee 继续直连独立附件接口。[附件安装服务][release-service]在首次安装、绑定来源和更新时沿用同样的规则，代理下载和直连重试按同一份大小与摘要校验。

若直连 GitHub 时遇到网络故障、限流或服务暂不可用，可经配置的代理重新查询。只有代理提供摘要或平台缺少摘要时，下载前展示[来源确认](PLUGIN_INSTALL.md#核对发布附件的来源)。确认只对本次下载生效。平台明确拒绝、附件信息冲突或摘要格式错误时停止安装。

**自动化验收**

- [x] 模拟代理同时替换 ZIP 和摘要，按直连取得的官方摘要识别异常并回退直连。两条下载路径均未通过校验时保留旧插件并清理临时文件。
- [x] 覆盖发行版和附件变更、错误仓库、跨站重定向、请求取消、预发行版限制及文件名编码。
- [x] 覆盖官方接口不可达、限流、缺少摘要、用户取消和无交互回调。确认下载后仍需校验已有摘要，下载确认不能代替同 ID 插件换源确认。

## 第三阶段 · 发布准备

<a id="item-04"></a>
### 04　常规 CI 与手动发布前核验

**常规 CI 已提交 `3b58f2a`。** Actions 负责日常测试、构建和保存产物。维护者核对候选包后，在 GitHub 手动创建应用 Release。应用更新仍按 `app-vX.Y.Z` 识别正式版，创建 Release 时即可为目标提交创建标签。具体操作见[应用正式发版](DESIGN.md#应用正式发版)。

**常规 CI**

- [x] 移除按应用标签自动创建 GitHub Release 的工作流。保留 Android Debug APK、Windows 分发目录和 Release MSI 的构建与上传。[SDK 工作流][sdk-ci]继续按 `sdk-vX.Y.Z` 发布 SDK 与 testing 包。
- [x] [Android CI][android-ci] 已增加 `:core:testAndroidHostTest`、`:player:testAndroidHostTest`、`:plugin-runtime:testAndroidHostTest` 和 `:ui:testAndroidHostTest`。保留 JVM 测试、应用单元测试、Debug Lint 和 APK 构建。
- [x] [桌面 CI][desktop-ci] 在 Linux 和 Windows 上都运行 `:desktopApp:test`。各平台独立执行，测试失败时跳过该平台的后续上传。Windows 保留应用目录和 Release MSI。
- [x] Linux x64 先上传保留执行权限的 Release 应用归档，再构建、解包检查并上传 DEB。两者均为 Actions 测试产物，正式发布附件范围保持不变。
- [ ] 在包含新工作流的提交上下载[两个 Linux 产物](../README.md#下载-linux-x64-测试版)，验证归档解压后可直接启动，DEB 安装后可从 `/opt/plugscape/bin/Plugscape` 启动。在已安装 libmpv、libheif 和 HEVC 解码后端的系统上检查视频播放和 HEIC 封面。

**候选提交与安装包核验**

- [ ] 记录候选提交 SHA。在同一提交核对 Android、桌面 CI 以及 SDK、testing、Simple 的构建、类型检查和测试。因路径过滤缺少结果时，手动运行对应 CI 或在干净检出中补跑。验证失败时暂停发布。
- [ ] 继续使用 `vibe-js:0.0.0-SNAPSHOT`。记录 Android 与桌面打包实际解析的快照标识及制品摘要，核对测试和正式打包使用的版本。
- [ ] 核对 `plugscape.appVersion=1.0.0`、`plugscape.androidVersionCode=1` 和 APK 内的实际值。后续发版时两个值都须高于上次正式版。用正式密钥构建 Release APK，运行 `apksigner verify --verbose --print-certs`，与预期证书 SHA-256 指纹比对。CI 的 Debug APK 仅供测试。
- [ ] 取得同一提交的 Windows x64 Release MSI，核对安装包版本。将正式附件命名为 `plugscape-android-1.0.0.apk` 和 `plugscape-windows-x64-1.0.0.msi`，记录大小与 SHA-256。用错误的证书指纹或附件名演练一次，确认核验能发现问题。演练无需创建标签或 Release。

**手动发布与复核**　由维护者在 GitHub 选择已验证的目标提交，使用 `app-v1.0.0` 标签，填写更新说明并上传上述两份附件。正式发布后核对官方 API 的附件状态、大小和摘要，用较低版本的客户端或测试数据验证[应用更新][app-update]识别结果。

<a id="item-14"></a>
### 14　校正 README 的构建依赖说明

**原问题。** [README](../README.md#从源码运行) 记录的 pnpm 版本与[根 package.json](../package.json) 不一致。之前推荐的 vibe-js 提交 `6a94e08` 缺少当前 [PluginSession][session] 使用的 `ModuleTimingCollector`。

**当前构建环境。** 使用 JDK 21、Node.js 24 和[根 package.json](../package.json) 指定的 pnpm `12.31.0`。Plugscape 与 [Android CI](../.github/workflows/android.yml) 均使用 Android SDK Platform 37.2 和 Build Tools 36.0.0。Compose 1.13 和 Coil 3.7 要求编译平台至少为 37.1，升级后仍保持 `minSdk = 24` 和 `targetSdk = 37`。

应用默认使用 GitHub Packages 的 `0.0.0-SNAPSHOT`。需要本地联调时，可使用 [vibe-js `87936bb`](https://github.com/muedsa/vibe-js/tree/87936bb2d701043a3239e481a6befef6e0097f90) 和 Android SDK Platform 36。

- [x] 分别干净检出两个项目，将引擎的 Kotlin Multiplatform 元数据、JVM JAR 和 Android AAR 发布到隔离的临时 Maven 仓库。未写入用户的本地 Maven 仓库。
- [x] 在 Plugscape `3b58f2a` 启用 `-PuseLocalVibeJs=true`。核对 Gradle 实际解析的 `core`、`host` 两个平台共四份制品，来源均为 `MavenLocal`，SHA-256 与临时仓库对应文件一致。tdanmaku 仍按项目配置限定来源。
- [x] 更新[测试命令](../README.md#测试)与[独立插件本地联调步骤](PLUGIN_DEVELOPMENT.md#使用工作区里的-sdk)，区分 `sdk-v3.6.0` 和仓库后续变更。

<a id="item-15"></a>
### 15　区分两类 WebSocket 缓冲策略

**已验证。** [宿主 API 文档](PLUGIN_HOST_API.md#websocket-实时消息) 已按 [PluginHttpClient][http-client] 区分队列容量、单条消息的 8 MiB 上限和播放界面的显示队列。未修改运行时配置。

| 连接 | 接收容量 | 发送容量 | 接收队列满时 |
| --- | ---: | ---: | --- |
| 普通业务连接 | 16 | 4 | `CLOSE`，结束连接并报告错误 |
| 实时弹幕专用连接 | 256 | 16 | `SUSPEND`，等待接收队列腾出空间 |
| 实时会话缺少专用客户端工厂 | 16 | 4 | 回退到普通客户端，接收溢出时关闭 |

**回环验收。** 在 JVM 本机回环服务器上突发发送 1,024 条文本消息，接收端先暂停 500 毫秒。普通与回退连接各交付 16 条后报告 `ChannelOverflowException`，专用连接按顺序收完 1,024 条。[实时弹幕会话测试](../plugin-runtime/src/jvmTest/kotlin/com/muedsa/plugscape/plugin/runtime/content/PluginContentServiceTest.kt) 也覆盖了首条异步回调暂停、恢复后顺序交付和会话关闭。网络接收成功不保证每条弹幕都有显示轨道。

<a id="item-09"></a>
### 09　简化自定义页面关闭指令

**已完成。** [SDK 页面契约][sdk-pages] 和宿主统一使用 `{ type: "close" }`，移除了没有接收方的结果字典。普通子页在关闭前自行完成操作。[应用导航][app] 保留父页状态，不自动刷新或发送父页事件。多步表单可用 `update` 和 `state` 在同一页继续。见[页面导航与认证示例](PLUGIN_PAGES.md#页面类型内容和导航)。

**认证流程。** 由 `AUTH_REQUIRED` 打开的验证页先保存凭据再返回 `close`，宿主通过无参回调重试原操作。用户按返回键取消时只关闭页面。[桌面导航测试](../ui/src/jvmTest/kotlin/com/muedsa/plugscape/ui/PluginPageNavigationTest.kt) 覆盖关闭普通子页、取消验证、手动重新进入、成功后仅重试原搜索来源一次。[Simple 示例](../examples/simple/src/login.ts) 和测试已同步，本次未升级或发布 SDK。

<a id="item-13"></a>
### 13　桌面历史日志保留上限

**已提交 `ddcf699`。** [桌面日志][desktop-log] 仍按启动时间命名，每次启动最多轮转 3 个约 5 MiB 的文件。启动后在后台按最后写入时间清理超过 3 天的历史日志，总量仍超过 50 MiB 时从最旧的文件开始删除。正在运行的实例整组保留，不计入历史容量。用户也可在「设置 → 应用数据 → 清理历史日志」确认后删除所有历史日志。

**验收。** [文件测试](../desktopApp/src/test/kotlin/com/muedsa/plugscape/DesktopLogFilesTest.kt) 覆盖时间与容量边界、同毫秒启动与轮转、文件占用、异常退出、目录不可用和无关文件保护。[设置交互测试](../ui/src/jvmTest/kotlin/com/muedsa/plugscape/ui/screens/settings/DataDirectoryControlTest.kt) 覆盖取消、确认、清理中禁用按钮、部分失败及重试。

<a id="item-16"></a>
### 16　桌面应用层测试覆盖

**已完成。** 在 [07 的设置恢复](#item-07) 和 [13 的日志轮转与清理](#item-13) 基础上，补齐桌面更新、数据目录和设置保存的自动化测试。

- [更新交接][desktop-update]的[桌面测试](../desktopApp/src/test/kotlin/com/muedsa/plugscape/DesktopAppUpdateTest.kt) 检查构建版本资源、Windows x64 平台选择和系统临时目录。含空格、中文或特殊字符的 MSI 路径按单个参数传给系统安装器。系统目录无效、安装器缺失、启动失败或取消时保持窗口打开，进程启动成功后才通知应用退出。
- [更新服务测试](../plugin-runtime/src/jvmTest/kotlin/com/muedsa/plugscape/plugin/runtime/update/AppUpdateServiceTest.kt) 区分两种恢复方式。安装器启动失败时可以直接重试，安装包在校验后被系统回收时立即恢复下载入口，无需重新检查版本。
- [数据目录](../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopDataDirectory.kt)的[平台测试](../desktopApp/src/test/kotlin/com/muedsa/plugscape/DesktopDataDirectoryTest.kt) 覆盖 Windows 漫游目录及回退路径、Linux 和 macOS 用户主目录、目录不可用和访问被拒绝。优先使用 AWT，仅 Linux 在 AWT 不支持打开目录时回退到 `xdg-open`，检查启动失败和立即退出的错误码，不等待用户关闭文件管理器。
- [设置保存测试][settings-test] 用非空目录占用目标路径，验证替换失败时保留原内容、清理临时文件，解除占用后可重新保存。

## 后续版本

<a id="item-12"></a>
### 12　插件列表初始化和刷新移出主线程

[Android 入口][android-main]与[桌面入口][desktop-main]在 Compose 初始化和刷新时同步读取 `manager.inventory()` 和更新状态。已确认调用路径，尚未量化对低性能 TV 的影响。

**验收。** 先记录不同插件数量下的冷启动与刷新耗时，再将文件和数据库读取移到 IO 调度器。在主线程提交一致的列表与更新状态，验证快速安装、禁用、删除和连续刷新时旧结果不会覆盖新结果。

<a id="item-17"></a>
### 17　Windows MSI 代码签名

桌面 CI 可以构建 MSI 并保存为 Actions 产物，尚未配置 Windows 代码签名。具备证书或签名服务后，安排在打包完成、计算最终摘要和手动上传之前签名并添加可信时间戳。

**验收。** 在干净的 Windows 环境检查签名状态、发布者、时间戳和最终文件摘要。签名失败时停止发布，并实际验证全新安装、升级和卸载。

## 验证记录与发布检查

### 已有证据

| 验证范围 | 结果 | 适用边界 |
| --- | --- | --- |
| 原审查 `898d175` | Kotlin 464 项、TypeScript 88 项通过。Android Debug、Release、UI AAR 和 Windows MSI 构建成功 | Android Release 使用临时测试签名，APK 签名和 16 KB 对齐检查通过。Debug 和 Release Lint 各 5 条警告，无错误。MSI 使用 WiX 3.14 和独立临时目录构建 |
| 03 和 08 合并验证，代码对应 `c0ba387` | Kotlin 487 项、TypeScript 112 项通过，Android Debug 构建成功 | 使用本地工作区和 Gradle 增量构建结果，最终发布包及真机播放仍需单独验证 |
| 08 清单兼容性 | 10 个相邻插件和 Simple 的 11 份清单通过宿主、Schema 和测试包校验。另有 3 个文档用例通过 | 只验证清单与示例，不代表外部插件的登录、网络和播放已实测 |
| 01 跨来源替换确认 | Kotlin 493 项通过，Android Debug 构建和桌面端编译成功 | 本地自动化测试使用临时目录和模拟网络，覆盖安装逻辑与弹窗状态。未在真机或模拟器上验证界面与焦点 |
| 05 Android 直播重连 | Kotlin 500 项通过，Android Debug 构建和桌面端编译成功 | 使用 Android 宿主测试和共享播放页协程测试，未在真机或模拟器上进行实际直播断流回归 |
| 06 桌面正文读取超时 | Kotlin 504 项通过，Android Debug 构建和桌面端编译成功。使用默认超时复测，停顿的清单约 20.1 秒返回 HTTP 504，并发直播持续约 23.1 秒，完整收到 24 个字节 | JDK 21 本机 HTTP 回环验证，未使用公网直播源 |
| 06 Windows 退出播放 | 用当前编译的播放控制器和本地分发包内的 libmpv 加载停顿的 HLS 清单。调用释放后，约 12 ms 观察到 TCP 断开，约 30 ms 后播放、转发和计时线程均已退出 | 单次本地测量，未覆盖 Linux 和 macOS |
| 10 Android 备份与换机 | Debug、Release 构建成功，`:androidApp:testDebugUnitTest` 7 项通过。两个变体的 Lint 各 0 个错误、5 条既有警告。通过 AAPT2 核对两份 APK 的清单、资源引用和排除规则 | 已验证打包配置，未在真机执行覆盖安装、云端恢复或换机迁移 |
| 11 发布附件来源与摘要 | Kotlin 514 项通过，Android Debug 构建和桌面端编译成功 | 使用 Ktor 模拟 GitHub、Gitee 和代理响应，验证本地安装、更新及弹窗确认状态。未使用公网代理或真机验证 |
| 04 手动发布准备 | 核对了保留的工作流、标签格式和两端附件命名，`AppUpdateServiceTest` 8 项通过 | 使用模拟发行版数据，尚未核验最终签名包或创建正式 Release |
| 04 常规 CI 测试 | `actionlint` 检查通过。本地重跑 JVM 343 项、Android 宿主 159 项、Android 应用 7 项和桌面应用 5 项，合计 514 项通过。Debug Lint 无错误、5 条既有警告，Debug APK 和 Windows 分发目录构建成功 | 在 Windows 本地执行，尚未在 GitHub Actions 验证 Linux 和 Windows 任务。本轮未重新打包 MSI |
| 14 干净检出与本地引擎 | Kotlin 514 项、TypeScript 112 项通过。桌面编译、Debug APK 构建成功，Debug Lint 0 个错误、5 条既有警告 | Windows、Azul JDK 21、Node.js 24、pnpm 12.29.0。使用已有开发工具与依赖缓存，验证本地引擎路径，未锁定或替换远端快照 |
| 15 WebSocket | 3 个额外回环用例通过，覆盖普通、专用及回退客户端 | 临时 JVM 用例，未使用外部直播站点或真机 |
| 开发文档示例 | 63 段 TypeScript 按示例文件组织后通过类型检查，17 个示例测试通过。4 个插件 ZIP 通过清单校验、安装及宿主调用。另用 `protoc` 生成描述集，在宿主中完成 Protobuf 编解码 | 使用仓库 SDK、测试工具和 JVM 插件宿主，覆盖搜索、目录、取流、弹幕与模拟登录。未请求真实视频或执行界面回归 |
| 09 自定义页面关闭 | Kotlin 516 项、TypeScript 112 项通过，Android Debug 构建和桌面端编译成功。63 段 TypeScript 示例通过类型检查，17 个文档用例和 3 个额外的认证用例通过 | 使用本地 Simple 插件包和桌面 Compose 导航测试。验证码、扫码和账号密码登录均用模拟数据，未在 Android 真机验证返回键 |
| 13 桌面历史日志 | Kotlin 524 项通过，包含 7 个日志文件用例和 1 个新增的设置页交互用例。Android Debug APK 和 Windows Release 分发目录构建成功 | 使用分发目录中的 JAR 和两个独立 JVM 验证并行写入、轮转和退出后清理。另验证 Windows 目录联接点、只读文件及恢复权限后的重试。全部使用临时目录，未在 Linux 或 macOS 实测 |
| 16 桌面应用层 | Kotlin 543 项全部通过，新增 17 个桌面应用用例和 2 个共享更新服务用例。Android Debug APK 和 Windows Release 分发目录构建成功。使用分发包中的 JAR 核对版本为 `1.0.0`，验证 Windows 只读设置文件替换失败后原字节不变、无临时文件残留，解除只读后保存成功 | Windows 本地执行，使用临时目录、模拟系统环境及进程。未启动真实安装器或文件管理器，未在 Linux 或 macOS 上实测。实际 MSI 安装与升级仍列入候选版本验收 |
| 14 构建环境升级 | Gradle 9.9.4、AGP 9.5.3、Kotlin 2.5.0、Compose 和 Material 3 1.13.0。550 项 Kotlin 测试全部通过，Debug Lint 0 个错误、4 条警告。Debug APK 及其原生库通过 16 KB 对齐检查。Windows 分发目录和 Release MSI 构建成功 | Windows 本地使用 Android SDK Platform 37.2、WiX 3.14 和独立临时目录。离屏渲染确认三类控件保留双层焦点环。未安装 MSI，未验证 Android 真机、Linux 或 macOS |

本地复现记录位于 `build/review-tests/` 下的 `v1-898d175/`、`installation-01/`、`plugin-runtime-02/`、`player-03/`、`manual-release-04/`、`live-reconnect-05/`、`relay-06/`、`desktop-settings-07/`、`manifest-08/`、`page-close-09/`、`backup-10/`、`release-11/`、`desktop-logs-13/`、`docs-14/` 和 `desktop-application-16/`。这些文件未纳入 Git，清理构建目录后可能不再保留。

### 已核对的历史问题

- `tdanmaku` 已通过 GitHub Packages 引入，[Gradle 仓库配置](../settings.gradle.kts) 限定根模块和平台模块的来源。原本的本地 AAR 打包问题已解决。原审查更新凭据后，依赖刷新成功。
- 按既定方案保留 [vibe-js 快照版本](../gradle/libs.versions.toml)。04 负责记录发布时实际使用的制品。
- 弹幕已有预加载等待上限、延迟接入、独立认证和重试逻辑。保留播放回归检查，不再单列修复项。

### 1.0.0 候选版本验收

- [ ] 记录候选提交 SHA，确认 01、03 的实际交付范围。在该提交的干净检出中执行 04 的测试、Lint 和打包，记录依赖及产物摘要。
- [ ] **Android 手机和 TV**　用正式证书签名并核对证书指纹、版本和 16 KB 对齐。验证全新安装、覆盖安装、启动、遥控器焦点、系统返回及手机横竖屏切换。
- [ ] **插件与账号**　验证本地 ZIP、URL、npm、GitHub 和 Gitee 安装、同源更新、跨来源替换、失败回退、重装及删除。检查设置、Cookie、登录凭据、验证码、收藏和观看进度。
- [ ] **播放与弹幕**　验证点播结束退出、直播正常结束和异常断流、备用地址、独立音轨、弹幕超时后加入和认证重试。分别记录设备、系统、流格式和结果。
- [ ] **Windows**　实际安装 MSI，验证启动、播放、设置恢复、更新交接、覆盖升级和卸载。检查应用附带的 libmpv、HEIC 解码库与 JVM 能在目标环境加载。
- [ ] **手动发布**　按 [04](#item-04) 核对目标提交、版本、签名和附件，记录已知限制。由维护者决定发布时机，在 GitHub 创建正式 Release，发布后复核更新识别结果。

[android-player]: ../player/src/androidMain/kotlin/com/muedsa/plugscape/player/PlayerSurface.android.kt
[desktop-player]: ../player/src/jvmMain/kotlin/com/muedsa/plugscape/player/MpvPlayerController.kt
[player-build]: ../player/build.gradle.kts
[sdk-playback]: ../sdk/src/playback.ts
[installer]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/PluginInstaller.kt
[data-store]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/storage/PluginDataStore.kt
[app]: ../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/App.kt
[session]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginSession.kt
[manager]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/DefaultPluginManager.kt
[settings-test]: ../desktopApp/src/test/kotlin/com/muedsa/plugscape/DesktopSettingsStoreTest.kt
[settings-store]: ../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopSettingsStore.kt
[schema]: ../sdk/schema/plugin.schema.json
[player-screen]: ../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/media/PlayerScreen.kt
[relay]: ../player/src/jvmMain/kotlin/com/muedsa/plugscape/player/PlaybackHttpRelay.kt
[android-manifest]: ../androidApp/src/main/AndroidManifest.xml
[backup-rules]: ../androidApp/src/main/res/xml/data_extraction_rules.xml
[android-data]: ../androidApp/src/main/kotlin/com/muedsa/plugscape/AndroidPluginData.kt
[android-settings]: ../androidApp/src/main/kotlin/com/muedsa/plugscape/AndroidSettingsStore.kt
[provider]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/ReleaseProvider.kt
[release-service]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/install/ReleasePluginService.kt
[app-update]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/update/AppUpdateService.kt
[sdk-ci]: ../.github/workflows/sdk.yml
[android-ci]: ../.github/workflows/android.yml
[desktop-ci]: ../.github/workflows/desktop.yml
[http-client]: ../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginHttpClient.kt
[sdk-pages]: ../sdk/src/pages.ts
[android-main]: ../androidApp/src/main/kotlin/com/muedsa/plugscape/MainActivity.kt
[desktop-main]: ../desktopApp/src/main/kotlin/com/muedsa/plugscape/main.kt
[desktop-log]: ../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopLogFiles.kt
[desktop-update]: ../desktopApp/src/main/kotlin/com/muedsa/plugscape/DesktopAppUpdate.kt
