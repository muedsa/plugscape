# Plugscape TypeScript 示例（Simple）

示例收录 Blender 开放电影、双线路测试作品和纯文字卡片。作品资料随插件打包，海报和剧照通过 HTTPS 加载，播放使用 MP4 和 HLS 演示流。插件 ID 为 `com.plugscape.demo`，版本为 `1.0.0`。

## 构建和测试

按[源码构建环境](../../README.md#从源码运行)准备 Node.js 和 pnpm，在仓库根目录执行。

~~~sh
pnpm install --frozen-lockfile
pnpm run build
pnpm --filter @plugscape/example-simple typecheck
pnpm --filter @plugscape/example-simple test
~~~

构建脚本生成 `examples/simple/dist/main.js` 和可直接安装的 `examples/simple/dist/simple.zip`。ZIP 包含清单、入口脚本和许可证，应用在运行时提供 `@plugscape/sdk`。 [打包和安装步骤](../../docs/PLUGIN_INSTALL.md#打包并安装-simple)

## 源码结构

| 文件 | 用途 |
| --- | --- |
| `src/index.ts` | 注册插件方法，初始化会话设置 |
| `src/library.ts` | 定义作品、线路和剧集的类型与数据 |
| `src/discovery.ts` | 提供首页、订阅渠道、目录筛选和搜索 |
| `src/media.ts` | 生成媒体卡片与详情，解析线路和备用地址 |
| `src/pages.ts`、`src/login.ts` | 定义自定义页面、导航和离线验证码 |
| `src/danmaku.ts` | 提供静态弹幕和可取消的实时订阅 |
| `src/performance.ts` | 用固定数据比较 `@noble/hashes`、`@noble/ciphers`、`node-html-parser` 与宿主原生实现 |
| `build.mjs` | 将 TypeScript 打包为 ESM，收集依赖许可，创建可安装的 ZIP |
| `test/` | 用模拟宿主验证搜索分页、页面操作和播放契约 |

## 在 App 中验证示例

| 操作 | 能观察到什么 |
| --- | --- |
| 在插件首页浏览，再到 App 首页订阅示例渠道 | 同一片库通过插件 `home` 与订阅 `getChannel` 显示，三端各自布局 |
| 进入目录并选择作品类型、播放格式和多个题材 | 默认筛选与自动追加下一批作品 |
| 搜索「双线路」，选择不同线路的第 1 集和第 2 集 | 第 1 集共享进度，第 2 集按线路保存，控制层可切换 MP4 和 HLS |
| 分别开启和关闭「自动跳过片段」，播放双线路作品 | 对比片头和片尾测试区间，检查自动跳过与提示 |
| 播放带自定义弹幕的示例作品 | 不同字号、滚动、固定位置以及实时订阅 |
| 搜索「葬送的芙莉莲」并播放第 1 话，打开弹幕匹配 | 主标题故意附加测试后缀，未匹配时按日文、中文、英文别名回退。也可手动选标题。弹幕查询需要联网，播放画面仍为演示流，时间轴与正片不同 |
| 搜索或打开「重复键测试」 | 检查同一栏的重复作品、不同栏的相同 ID 和详情中的重复栏目。点击「返回重复字段」可测试字段冲突时的错误处理 |
| 搜索「登录测试」，输入错误验证码后再输入 `2468` | 显示错误、验证通过并重试原搜索 |
| 在插件设置里更改「专题卡片样式」，打开「作品专题」 | 自动保存后，新业务会话读取布局偏好 |
| 从「作品专题」打开格式筛选和无封面卡片 | 由插件声明的导航、表单和纯文字展示 |
| 打开「性能测试」，分别运行加解密及 DOM | 固定输入下的 JS 库和原生 API 耗时，包含宿主桥传输 |

编写自己的插件时，可以先完成最小入口，再参考 Simple 添加需要的模块。 [插件开发指南](../../docs/PLUGIN_DEVELOPMENT.md) · [宿主 API](../../docs/PLUGIN_HOST_API.md) · [原生数据 API](../../docs/PLUGIN_NATIVE_API.md)

## 素材来源

开放电影的海报和剧照引用 Blender Studio 的官方素材，作品制作名单和授权信息见官方项目页。[芙莉莲测试条目](https://bgm.tv/subject/400602)使用 Bangumi 封面和 AniList 横幅。所有作品播放时均使用西瓜播放器的演示流。 [Blender Studio 电影库](https://studio.blender.org/films/) · [MP4 演示流](https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4) · [HLS 演示流](https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/hls/xgplayer-demo.m3u8)
