# Plugscape TypeScript 示例（Simple）

示例收录 Blender 开放电影和一部双线路测试作品，共 18 个条目。作品资料随插件打包，海报和剧照通过 HTTPS 加载，播放使用 MP4 和 HLS 演示流。插件 ID 为 `com.plugscape.demo`，版本为 `1.0.0`。

## 构建和测试

在仓库根目录执行。

~~~sh
pnpm install --frozen-lockfile
pnpm run build
pnpm --filter @plugscape/example-simple typecheck
pnpm --filter @plugscape/example-simple test
~~~

构建产物为 `dist/main.js`，应用在运行时提供 `@plugscape/sdk`。安装时，把 `plugin.json` 和编译后的 `main.js` 放在 ZIP 根目录。 [打包和安装步骤](../../docs/PLUGIN_INSTALL.md#打包并安装-simple)

## 源码结构

| 文件 | 用途 |
| --- | --- |
| `src/index.ts` | 注册插件方法，初始化会话设置 |
| `src/library.ts` | 定义作品、线路和剧集的类型与数据 |
| `src/discovery.ts` | 提供首页、订阅渠道、目录筛选和搜索 |
| `src/media.ts` | 生成媒体卡片与详情，解析线路和备用地址 |
| `src/pages.ts`、`src/login.ts` | 定义自定义页面、导航和离线验证码 |
| `src/danmaku.ts` | 提供静态弹幕和可取消的实时订阅 |
| `test/` | 用模拟宿主验证搜索分页、页面操作和播放契约 |

在应用里搜索「双线路」可以检查跨线路续播和播放地址切换。搜索「登录测试」会打开验证码页，输入 `2468` 后重试搜索。「作品专题」还可以打开按播放格式筛选和无封面卡片页面。

## 素材来源

海报和剧照引用 Blender Studio 的官方素材，作品制作名单和授权信息见官方项目页。播放使用西瓜播放器的演示流。 [Blender Studio 电影库](https://studio.blender.org/films/) · [MP4 演示流](https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4) · [HLS 演示流](https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/hls/xgplayer-demo.m3u8)
