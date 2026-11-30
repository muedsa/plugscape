# Plugscape 示例插件（hello）

收录 Blender 开放电影和一部双线路测试作品，共 18 个条目。作品数据随插件打包，海报和剧照通过 HTTPS 加载。播放使用 MP4 和 HLS 测试流。

## 安装

在仓库根目录执行以下 PowerShell 命令打包。

```powershell
# 在仓库根目录
$src = "examples/hello"
$plugin = Get-Content -Raw -Encoding UTF8 "$src/plugin.json" | ConvertFrom-Json
$out = "$src/dist/$($plugin.id)-$($plugin.version).zip"
New-Item -ItemType Directory -Force -Path "$src/dist" | Out-Null
Compress-Archive -Path "$src/plugin.json", "$src/main.js" `
  -DestinationPath $out -Force
```

打包后得到 `examples/hello/dist/com.plugscape.demo-1.0.0.zip`。

- **桌面**：插件源 → 安装插件 → 选择 zip 文件。
- **Android 手机**：`adb push $out /sdcard/Download/`，然后在应用里选择 zip。
- **Android TV**：TV 通常没有文件选择器。把 zip 放到任意 HTTPS 地址（GitHub Release、静态站点等），安装插件 → URL 安装。

## 展示测试

| 页面 | 操作 | 可检查的展示 |
| --- | --- | --- |
| 应用首页和插件首页 | 订阅「Blender 开放电影」「科幻与奇幻」「5 分钟内」，或直接进入插件 | 竖版海报、横向封面和紧凑卡片，长标题单行滚动 |
| 目录 | 选「全部」，点查询，然后两次加载更多 | 8、8、2 张卡片依次追加，末页停止分页 |
| 目录 | 按播放格式选 HLS，或同时选「2D 动画」和「冒险」 | HLS 有《大雄兔》、双线路作品和《Wing It!》，2D 冒险有《HERO》。同一组内的多选题材匹配任意一项 |
| 搜索 | 搜 `Blender`、`Sintel 2010`、`羊驼`、`不存在的片名` | 多条作品、单条命中和空列表。插件搜索每页最多 12 条 |
| 详情和播放 | 打开《大雄兔》或搜索「双线路」 | 选择剧集和线路、验证跨线路续播、切换主备地址，以及查看静态和实时弹幕 |

## 素材来源

海报和剧照引用 Blender Studio 的官方素材，作品制作名单和授权信息见官方项目页。播放使用西瓜播放器的演示流。 [Blender Studio 电影库](https://studio.blender.org/films/) · [MP4 演示流](https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/mp4/xgplayer-demo-720p.mp4) · [HLS 演示流](https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/hls/xgplayer-demo.m3u8)
