# 插件内容与播放

本页用一个含三张卡片的片库演示内容入口。将清单和两个 TypeScript 文件放入[入门项目](PLUGIN_DEVELOPMENT.md#从零创建插件)即可构建。播放使用公开演示流，卡片标题用于区分测试场景。

## 清单与片库入口

~~~json
{
  "$schema": "https://raw.githubusercontent.com/muedsa/plugscape/main/sdk/schema/plugin.schema.json",
  "id": "com.example.content",
  "name": "内容与播放示例",
  "version": "1.0.0",
  "apiVersion": "1.0",
  "entry": "main.js",
  "capabilities": {
    "home": true,
    "search": true,
    "globalSearch": true,
    "catalog": true,
    "danmaku": ["custom"]
  },
  "channels": [
    { "id": "latest", "title": "演示片库" },
    { "id": "series", "title": "双线路作品" }
  ]
}
~~~

### 首页与订阅渠道

`home()` 返回插件内的栏目列表。App 首页从清单读取订阅选项，仅为用户订阅的渠道调用 `getChannel(channelId)`。两个入口可以复用片库数据。渠道不存在时可抛出 `NOT_FOUND`，有效渠道暂时没有作品时返回 `{ items: [] }`。

### 搜索与目录

- `search(query, { page })` 使用从 1 开始的页码。空结果返回空数组，末页设置 `hasMore: false`。单源搜索和聚合搜索共用方法。聚合搜索还受 App 总开关、插件启用状态和本插件的「参与聚合搜索」开关控制。
- `catalogConfig()` 声明筛选组，`key` 和选项的 `value` 是传给插件的稳定标识。用 `selected: true` 设置默认选项，`multiple: true` 允许多选。必选组使用 `required: true` 并提供可用默认项。
- `catalog(selection, cursor)` 收到 `Record<string, string[]>`，单选也通过数组传回。宿主首次查询省略游标，接近列表末尾时把上次的 `next` 传回。游标可以是上游令牌或偏移量字符串，要求后续页能够前进。到末页返回 `next: null`。`CatalogPage` 的版式取自卡片的 `cover.aspect`，每组比例可以在 `MediaRow` 或 `ChannelContent` 中设置。

将片库数据和首页、渠道、搜索、目录相关方法保存到 `src/discovery.ts`。

~~~ts
import {
  SourceError,
  type CatalogConfig, type CatalogPage, type ChannelContent,
  type MediaRow, type MediaSummary, type SearchOptions, type SearchResult,
} from "@plugscape/sdk";

const artwork = "https://studio.blender.org";
export const series: MediaSummary = {
  id: "series",
  title: "双线路演示",
  subtitle: "跨线路续播",
  badge: "2 集",
  cover: { url: artwork + "/files/public/thumbnail/bd/04/bd0431f8cc0400345741fa9e05036d7e_s.webp", aspect: 2 / 3 },
};
export const clip: MediaSummary = { id: "clip", title: "文字卡片短片", badge: "MP4" };
export const preview: MediaSummary = { id: "preview", title: "文字卡片预告", badge: "HLS" };
const library = [series, clip, preview];
const pageSize = 2;

export const discovery = {
  async home(): Promise<{ rows: MediaRow[] }> {
    return {
      rows: [
        { id: "series", title: "剧集", aspect: 2 / 3, layout: "poster", items: [series] },
        { id: "shorts", title: "短片与预告", layout: "text", items: [clip, preview] },
      ],
    };
  },

  getChannel(channelId: string): ChannelContent {
    if (channelId === "latest") return { items: library, layout: "auto", aspect: 2 / 3 };
    if (channelId === "series") return { items: [series], layout: "poster", aspect: 2 / 3 };
    throw new SourceError("NOT_FOUND", "渠道不存在");
  },

  search(query: string, options?: SearchOptions): SearchResult {
    const match = query.trim().toLowerCase();
    const items = library.filter((work) => work.title.toLowerCase().includes(match));
    const offset = (Math.max(1, options?.page ?? 1) - 1) * pageSize;
    return {
      title: "演示片库",
      layout: "auto",
      items: items.slice(offset, offset + pageSize),
      hasMore: offset + pageSize < items.length,
    };
  },

  catalogConfig(): CatalogConfig {
    return {
      groups: [
        {
          key: "category", title: "类型", required: true,
          options: [
            { label: "全部", value: "all", selected: true },
            { label: "剧集", value: "series" },
            { label: "短片", value: "shorts" },
          ],
        },
        {
          key: "format", title: "标注格式", multiple: true,
          options: [{ label: "MP4", value: "MP4" }, { label: "HLS", value: "HLS" }],
        },
      ],
    };
  },

  catalog(selection: Record<string, string[]>, cursor?: string): CatalogPage {
    const category = selection.category?.[0] ?? "all";
    const formats = selection.format ?? [];
    const items = library.filter((work) => {
      const categoryMatches = category === "all" ||
        (category === "series" ? work.id === series.id : work.id !== series.id);
      return categoryMatches && (formats.length === 0 || formats.includes(work.badge ?? ""));
    });
    const offset = Number(cursor ?? "0");
    if (!Number.isSafeInteger(offset) || offset < 0) {
      throw new SourceError("INVALID_ARGUMENT", "目录游标无效");
    }
    const end = offset + pageSize;
    return { items: items.slice(offset, end), next: end < items.length ? String(end) : null };
  },
};
~~~

### 封面、卡片样式与布局

`MediaSummary` 必须提供 `id`、`title`，可选的 `subtitle` 和 `badge` 适合放年份、状态或清晰度。`cover` 可省略，宿主显示占位。纯文字栏目将 `layout` 设置为 `"text"`。具有同一 `id` 的卡片始终指向这个插件的同一作品。

| 字段 | 使用方法 |
| --- | --- |
| `Image.url` | 提供宿主能访问的绝对地址。`cover` 用于卡片，`backdrop` 可用于详情及最近播放大图 |
| `Image.aspect` | 填写宽度除以高度的有效正数，例如 `600 / 900`、`1920 / 1080` 或 `1.08` |
| `Image.color` | 加载前的占位色，例如 `"#233044"` |
| `Image.headers` | 卡片和背景加载时会发送指定请求头，例如 `{ Referer: "https://media.example/" }`。相同 URL 按请求头摘要区分图片缓存。优先使用公开资源或短期签名地址，避免在可能随收藏、历史保存的图片信息中放入长期凭据 |
| `MediaRow.aspect`、`ChannelContent.aspect` | 为一组卡片固定统一比例。省略后取该组首张具有有效比例的封面，再回退到 `2 / 3` |
| `layout` | `poster` 竖图、`wide` 横图、`compact` 紧凑、`text` 纯文字、`auto` 自动。手机列数、TV 焦点和桌面网格由宿主处理 |

## 详情、单集与多线路

`getDetail(mediaId)` 返回相同的作品 ID，可以添加 `description`、`tags`、`status`、`backdrop` 和相关推荐 `rows`。单视频用一条 `episodes` 记录。有 `playSources` 时详情优先显示所选线路的剧集，清空或省略 `playSources` 时使用 `episodes`。

| 标识 | 作用范围 |
| --- | --- |
| `MediaSummary.id`、`MediaDetail.id` | 同一个插件内唯一，收藏和观看记录使用这个 ID |
| `PlaySource.id` | 当前作品内的线路标识，取流时通过 `options.lineId` 回传 |
| `Episode.id` | 在线路内唯一。两条线路可以重复使用 `"ep-1"` |
| `Episode.canonicalEpisodeId` | 同插件、同作品下的跨线路进度键。只有确认是同一集且时间轴一致时，给它们相同的值 |
| `Episode.extras` | 取流和弹幕方法随剧集接收的字符串字典。用它传上游内容 ID、格式、分段编号等 |

省略 `canonicalEpisodeId` 时按线路 ID 和剧集 ID 分开记录。`index` 只是序号，展示顺序取自数组。上游无时长可省略 `durationMs`。播放器读到的实际时长决定进度和拖动范围，有续播记录时优先使用记录中的起点。

### 取流、备用地址与自动跳过

将下面的入口保存为 `src/index.ts`。第一集跨线路共享进度，第二集在各线路独立保存。两个地址使用同一演示视频的不同格式，以便验证点播切换与续播。

~~~ts
import {
  defineSource, SourceError,
  type DanmakuComment, type Episode, type LiveDanmakuComment,
  type MediaDetail, type MediaRow, type PlaybackDescriptor, type PlaySource,
} from "@plugscape/sdk";
import { clip, discovery, preview, series } from "./discovery.js";

const media = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video";
const mp4 = media + "/mp4/xgplayer-demo-720p.mp4";
const hls = media + "/hls/xgplayer-demo.m3u8";
const related: MediaRow = { id: "related", title: "演示短片", layout: "text", items: [clip, preview] };

function line(id: string, name: string, format: "mp4" | "hls"): PlaySource {
  return {
    id, name,
    episodes: [
      {
        id: "ep-1", title: "第 1 集", index: 1, canonicalEpisodeId: "series-1",
        extras: { format, upstreamId: id + "-1001" },
      },
      {
        id: "ep-2", title: "第 2 集", index: 2,
        extras: { format, upstreamId: id + "-1002" },
        danmaku: { type: "none" },
      },
    ],
  };
}

export default defineSource({
  ...discovery,

  getDetail(mediaId): MediaDetail {
    if (mediaId === series.id) {
      return {
        ...series,
        description: "第 1 集共享观看记录，第 2 集按线路保存。",
        tags: ["示例", "双线路"],
        status: "可播放",
        playSources: [line("main", "主线路", "mp4"), line("backup", "备用线路", "hls")],
        rows: [related],
        danmaku: { type: "custom", static: true, stream: true },
      };
    }
    const work = [clip, preview].find((item) => item.id === mediaId);
    if (!work) throw new SourceError("NOT_FOUND", "作品不存在");
    return {
      ...work,
      episodes: [{ id: "full", title: "正片", extras: { format: work.id === preview.id ? "hls" : "mp4" } }],
    };
  },

  resolvePlay(episode, options): PlaybackDescriptor {
    const preferred = episode.extras?.format ?? (options?.lineId === "backup" ? "hls" : "mp4");
    if (preferred !== "mp4" && preferred !== "hls") {
      throw new SourceError("NOT_FOUND", "该剧集缺少可用的播放格式");
    }
    const useHls = preferred === "hls";
    return {
      url: useHls ? hls : mp4,
      kind: preferred,
      startPositionMs: 0,
      skipSegments: [{ startMs: 4000, endMs: 6000, label: "演示跳过区间" }],
      alternatives: [{ id: "alternate", label: useHls ? "MP4" : "HLS", url: useHls ? mp4 : hls, kind: useHls ? "mp4" : "hls" }],
    };
  },

  getDanmaku(episode): DanmakuComment[] {
    return [
      { id: episode.id + "-1", timeMs: 1000, text: "开始播放 " + episode.title, size: 20 },
      { id: episode.id + "-2", timeMs: 3000, mode: "top", color: 0xffcc00, text: "顶部弹幕", size: 24 },
      { id: episode.id + "-3", timeMs: 8000, mode: "bottom", text: "底部弹幕" },
    ];
  },

  getDanmakuStream(episode: Episode, emit: (batch: LiveDanmakuComment[]) => void) {
    let index = 0;
    const timer = setInterval(() => {
      emit([{ id: "live-" + ++index, mode: "scroll", color: 0x66ccff, text: "实时弹幕 · " + episode.title }]);
    }, 3000);
    return () => clearInterval(timer);
  },
});
~~~

在入门用例中将两次搜索的关键词都改为「双线路」，并把 `resolvePlay` 的参数数组改为 `[detail.playSources?.[0].episodes[0], { lineId: "main" }]`。主线路第 1 集返回 MP4，原有断言仍适用。

在 App 中选「备用线路」验证第 1 集能读取同一条进度，选第 2 集验证线路各自记录。选择播放页的「播放地址」切换 `alternatives`，点播会尝试在同一时间轴继续。`options.routeId` 是可选协议参数，当前 App 的剧集入口主要传 `lineId`，插件应能在 `routeId` 缺省时工作。

### 播放格式与协议

`url` 指向实际媒体资源。网页地址需要先在插件内解析。URL 协议决定传输方式，`kind` 描述媒体格式。主地址、备用地址和独立音轨分别填写。没有文件后缀的清单请显式填写格式，避免播放器误判。

| 媒体 | 插件返回 | 平台限制 |
| --- | --- | --- |
| HTTP(S) 点播或直播 | `hls`、`dash`、`mp4`、`flv`，其他封装可用 `other` | Android 使用 Media3，桌面使用 libmpv。设备还需支持实际音视频编码 |
| Smooth Streaming | HTTP(S) 清单，`kind: "smoothstreaming"` | Android 已接入 Media3 对应模块。桌面可转发清单，但随包 Windows libmpv 未能播放当前测试样例，建议提供 HLS 或 DASH 备用地址 |
| RTSP、UDP | `rtsp://camera.local/live` 或 `udp://239.0.0.1:1234`，`kind: "other"` | Android 按协议选数据源。UDP 单播填本机接收地址和端口。Android 17 及以上访问局域网时按提示授权。桌面由 libmpv 处理 |
| RTMP | `rtmp://` 地址，`kind: "other"` | Android 暂未接入。随包 Windows libmpv 已通过本地回环测试，其他桌面环境取决于系统库 |

`"smoothstreaming"` 是 `sdk-v3.6.0` 之后新增的类型，见[SDK 版本差异](PLUGIN_DEVELOPMENT.md#1-安装开发依赖)。直播还要声明 `live: true`。HTTP 请求头只用于 HTTP(S)，Android 的 RTSP 和 UDP 不支持 ClearKey。协议验证范围见[发布前审查](RELEASE_1.0.0_REVIEW.md#item-03)。

`skipSegments` 的起止单位是毫秒，满足 `0 <= startMs < endMs`。默认开启「自动跳过片段」。可拖动的点播进入区间时会跳到终点，并在画面角落提示。终点超出已知时长时按实际时长截断。直播不自动跳过。`subtitles` 可在类型中表达外部字幕，当前播放页尚未接入外部字幕加载与选择。 [播放类型](../sdk/src/playback.ts) · [播放页](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/media/PlayerScreen.kt)

### 带请求头的音视频分轨

主地址和每一个备用地址都可以携带 `audio`。每个视频和音轨有自己完整的 `headers`。切换地址时使用候选项的请求头和音轨，候选不填 `audio` 时从候选流读内置音轨。使用同一时间轴的资源，分别配置它们需要的 `Referer`、`User-Agent` 或授权头。

HTTP 播放期间，`Cookie` 和 `Authorization` 只发给对应入口的同源请求，协议、主机或端口改变时不会转发这两个头。其他自定义头没有同样的凭据保护。按播放 URL 取得匹配的 Cookie 请参阅[播放器请求头](PLUGIN_HOST_API.md#把-cookie-交给播放器)。

~~~ts
import type { PlaybackDescriptor } from "@plugscape/sdk";

export function separatedStreams(
  primary: { videoUrl: string; audioUrl: string },
  backup: { videoUrl: string; audioUrl: string },
  referer: string,
): PlaybackDescriptor {
  const headers = { Referer: referer };
  return {
    url: primary.videoUrl,
    kind: "mp4",
    headers,
    audio: { url: primary.audioUrl, kind: "mp4", headers },
    alternatives: [{
      id: "backup-cdn",
      label: "备用 CDN",
      url: backup.videoUrl,
      kind: "mp4",
      headers,
      audio: { url: backup.audioUrl, kind: "mp4", headers },
    }],
  };
}
~~~

对于单轨 fMP4，每个 URL 应包含可独立加载的初始化及索引信息。带有清单的 DASH 流使用 `kind: "dash"`。 [Android 媒体源](../player/src/androidMain/kotlin/com/muedsa/plugscape/player/PlayerSurface.android.kt) · [桌面播放器](../player/src/jvmMain/kotlin/com/muedsa/plugscape/player/MpvPlayerController.kt)

### CENC 与 ClearKey

当插件已获授权使用 CENC AES-CTR 的内容密钥时，在 `resolvePlay` 返回值中填写 `drm`。普通流直接省略该字段。此接口只在本地使用给定的密钥，不访问授权服务器，不处理 Widevine、PlayReady、FairPlay 或 HLS 的 AES-128 密钥请求。

**单密钥**的媒体可以省略 `kid`。下面的示例使用虚构的测试值，实际开发时在取流阶段传入当前播放所需的密钥。

~~~ts
import type { PlaybackDescriptor } from "@plugscape/sdk";

export function singleKeyPlayback(url: string, key: string, kind: "mp4" | "dash"): PlaybackDescriptor {
  return {
    url,
    kind,
    drm: { type: "clearkey", keys: [{ key }] },
  };
}

const testKey = "00112233445566778899aabbccddeeff";
const mp4 = singleKeyPlayback("https://example.test/movie.mp4", testKey, "mp4");
const dash = singleKeyPlayback("https://example.test/movie.mpd", testKey, "dash");
~~~

**多密钥**的媒体必须为每把密钥提供 `kid`，例如同一个 DASH 清单内的视频和音频使用不同密钥。每个 `key` 和 `kid` 均为 16 字节，写成 32 个十六进制字符，大小写不限。不要带 `0x`、空格或 UUID 连字符。`keys` 不能为空，大小写不同的同一个 KID 也算重复。即使只有一把密钥，只要已知 KID，就建议一起填写。

主地址、每个备用地址和独立音轨各自声明完整的 `drm`。下面的主地址用一个 DASH 清单包含两条轨道，第一条备用地址用两个单独的 fMP4，第二条备用地址未加密。切到普通流时不会沿用主地址的密钥或音轨。

~~~ts
import type { ClearKey, ClearKeyDrm, PlaybackDescriptor } from "@plugscape/sdk";

export function protectedPlayback(): PlaybackDescriptor {
  const video: ClearKey = {
    kid: "0123456789abcdef0123456789abcdef",
    key: "00112233445566778899aabbccddeeff",
  };
  const audio: ClearKey = {
    kid: "0123456789abcdef0123456789abcdea",
    key: "112233445566778899aabbccddeeff00",
  };
  const drm = (...keys: ClearKey[]): ClearKeyDrm => ({ type: "clearkey", keys });
  return {
    url: "https://example.test/movie.mpd",
    kind: "dash",
    drm: drm(video, audio),
    alternatives: [
      {
        id: "split", label: "分轨", url: "https://example.test/video.mp4",
        kind: "mp4", drm: drm(video),
        audio: { url: "https://example.test/audio.m4a", kind: "mp4", drm: drm(audio) },
      },
      {
        id: "clear", label: "普通线路", url: "https://example.test/clear.mp4", kind: "mp4",
      },
    ],
  };
}
~~~

| 平台 | 播放条件 |
| --- | --- |
| Android 手机与 TV，非分片 MP4 | 使用 `kind: "mp4"`。宿主从 `tenc` 读取 KID，按 `senc` 记录在内存中解密，再交给 Media3 解析。不要求文件包含 PSSH。 |
| Android 手机与 TV，DASH 与分片 MP4 | 由 Media3 和系统 MediaDrm 处理，需要设备支持 ClearKey。推荐带 `cenc:default_KID` 的 DASH 清单，或包含通用 PSSH 和加密采样信息的分片 MP4。 |
| Windows | 随包 libmpv 使用 FFmpeg 的 MP4 或 DASH 解密选项。无 `kid` 时使用该格式的默认密钥。视频和独立音轨使用同类解复用器且密钥不同时，须分别填写 KID。 |
| Linux 与 macOS | 取决于系统 libmpv 链接的 FFmpeg。单密钥省略 `kid` 需要 `decryption_key` 或 `cenc_decryption_key`，指定 KID 则需要支持 `decryption_keys` 或 `cenc_decryption_keys` 的版本。 |

#### Android 如何匹配密钥

省略 `kid` 时，宿主把密钥绑定到该播放源遇到的第一个 KID。同一文件内的音视频共用一个 KID 时，传一把密钥即可。若首次请求包含多个 KID，或后续轨道使用其他 KID，需要传入完整的 `{ kid, key }` 列表。外置 `audio` 和切换后的备用地址各自匹配。显式提供的 KID 必须与媒体一致。AES-CTR 不校验密钥内容，如果 KID 匹配却仍出现 NAL 长度或解码错误，请核对该地址实际使用的 `key`。

#### Android 非分片 MP4 的范围

支持 `cenc`（AES-CTR）整样本和子样本加密，要求每条加密轨道有固定的样本描述、`tenc` 和内嵌在 `stbl` 中的 `senc`，每个样本的 IV 为 8 或 16 字节。支持 `moov` 位于文件开头或末尾。建议服务器支持 HTTP Range，以便读取尾部索引和拖动进度。暂不支持同一轨道轮换 KID、仅靠 `saio`/`saiz` 定位外部加密记录或 `cbcs`。为限制内存占用，`moov` 最大为 32 MiB，最多 16 条加密轨道，加密样本合计最多 100 万个。

宿主只在播放会话内使用 `drm`，不会把它写入观看进度。不要把真实密钥放入 `Episode.extras`、URL、请求头、插件日志或示例仓库。开启 HTTP 调试时，插件请求的原始响应也可能包含敏感数据，请在分享日志前检查。 [Android 密钥匹配](../player/src/androidMain/kotlin/com/muedsa/plugscape/player/Media3ClearKey.kt) · [非分片 MP4 读取](../player/src/androidMain/kotlin/com/muedsa/plugscape/player/CencMp4DataSource.kt) · [样本索引与解密](../player/src/androidMain/kotlin/com/muedsa/plugscape/player/CencMp4Index.kt) · [桌面实现](../player/src/jvmMain/kotlin/com/muedsa/plugscape/player/MpvClearKey.kt)

### 直播与进度

取流返回 `live: true`。播放器为直播隐藏进度条，将播放操作换成「同步直播」，并从可用的最新位置重新加载流。直播不写点播进度。如果整个作品需要禁止记录，例如持续更新的节目入口，也在详情中设 `disableProgress: true`。

已起播且仍需播放的 Android 直播正常断流时，宿主尝试回到直播最新位置。桌面端已加载的 HTTP 直播也会处理正常断流。可恢复错误和断流共用重试次数，每次等待 1 秒，最多自动重试两次，连续稳定播放 10 秒后重置。重试沿用当前地址，若签名地址易过期，请提供可切换的备用地址。

~~~ts
import { defineSource, SourceError } from "@plugscape/sdk";

export function liveSource(liveHlsUrl: string) {
  const channel = { id: "live", title: "直播频道", badge: "直播" };
  return defineSource({
    async home() {
      return { rows: [{ id: "live", title: "正在直播", layout: "text", items: [channel] }] };
    },
    getDetail(id) {
      if (id !== channel.id) throw new SourceError("NOT_FOUND", "频道不存在");
      return { ...channel, disableProgress: true, episodes: [{ id: "stream", title: "观看直播" }] };
    },
    resolvePlay() {
      return { url: liveHlsUrl, kind: "hls", live: true };
    },
  });
}
~~~

将已知可访问的直播 HLS 传给 `liveSource`，把得到的对象作为默认导出。该示例的清单启用 `home` 和 `live`，把两个搜索开关设为 `false`。

## 弹幕来源

宿主先看 `Episode.danmaku`，再使用 `MediaDetail.danmaku`。调用 `resolvePlay` 时收到原始剧集。宿主在取流后才把作品级描述补到未声明弹幕的剧集上，供弹幕方法使用。`type: "none"` 可以让某一集覆盖作品级设置。透明度或屏占比为 0，或上下留白合计达到 100% 时，宿主跳过加载与绘制。

### 自定义静态与实时弹幕

上面的完整入口同时展示了两个方法。用 `static`、`stream` 指定需要调用哪一个，未填写时各自默认 `false`。静态弹幕是 `DanmakuComment[]`，`timeMs` 从视频开头计时。实时弹幕通过 `emit` 提交 `LiveDanmakuComment[]`，由宿主在收到时确定播放位置。

静态请求与视频预缓冲并行。视频就绪后最多再等待 3 秒，随后先播放，未完成的请求继续运行。弹幕返回后跟随当前进度显示。加载失败或需要登录时，视频继续播放，用户可从控制层单独处理弹幕错误。 [弹幕加载与重试](../ui/src/commonMain/kotlin/com/muedsa/plugscape/ui/screens/media/PlaybackDanmaku.kt)

点播弹幕跟随播放器位置。直播使用独立时钟，避免滑动窗口的位置变化引起时间回退。[订阅会话](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/PluginSession.kt)在插件返回清理函数后才开始交付 `emit` 的批次，消费落后时丢弃积压的旧批次。建议先过滤礼物和心跳，将同一时段内的多条弹幕合成小批次提交。

界面最多保留 64 条待显示消息，队满时移除最早一条。首次尝试显示后，滚动弹幕最多等 2.5 秒，固定弹幕最多等 4.5 秒。 [实时弹幕队列](../ui/src/jvmAndroidShared/kotlin/com/muedsa/plugscape/ui/screens/media/LiveDanmakuQueue.kt)

`mode` 可用 `scroll`、`top`、`bottom`，`color` 是 RGB 整数，`size` 是正整数的基础字号（sp），用户的缩放设置会应用到它。建议使用稳定的字符串 `id`。在真实取流逻辑中可用 `episode.extras` 查找弹幕对应的视频 ID。实时订阅尽快返回清理函数，停止播放时关闭计时器和连接。静态获取失败可继续播放，实时订阅在独立会话中运行。 [弹幕 SDK](../sdk/src/playback.ts) · [接入 WebSocket 实时弹幕](PLUGIN_HOST_API.md#websocket-实时消息)

### 弹弹play

已知弹幕库的剧集编号时可直接返回 `{ type: "dandanplay", episodeId: 123456 }`，请替换示例编号。未知时提供 `match.title` 和正整数 `match.episode`。`db` 默认为 `"anime"`，也可选 `"tmdb"`。TMDB 多季中相同集号存在多个候选时，需要用户手动选择。

可用 `match.aliases` 提供其他译名或原名。宿主先尝试主标题，无法唯一确定作品和剧集时再按顺序尝试别名。标题去除首尾空白，跳过不足两个字符的名称及重复项。手动匹配窗口也会列出这些标题。用户的选择按插件、作品和剧集进度键保存，下次优先于插件的 `episodeId` 和自动匹配。 [Simple 测试条目](../examples/simple/README.md#在-app-中验证示例)

~~~ts
import type { DanmakuDescriptor, Episode } from "@plugscape/sdk";

export function episodicDanmaku(db: "anime" | "tmdb", title: string, count: number, aliases: string[] = []): Episode[] {
  return Array.from({ length: count }, (_, index) => {
    const number = index + 1;
    const danmaku: DanmakuDescriptor = { type: "dandanplay", match: { title, aliases, episode: number, db } };
    return { id: "episode-" + number, title: "第 " + number + " 集", index: number, danmaku };
  });
}

export function knownDanmakuId(id: number): DanmakuDescriptor {
  return { type: "dandanplay", episodeId: id };
}

export const animeEpisodes = episodicDanmaku("anime", "葬送的芙莉莲", 3, ["葬送のフリーレン", "Frieren: Beyond Journey's End"]);
export const tmdbEpisodes = episodicDanmaku("tmdb", "某剧 第三季", 3);
~~~

在详情中把上面的剧集作为 `episodes` 返回，换成能匹配的作品全名。作品级描述适合单视频或将同一份弹幕用于所有入口的情况。每集内容不同的剧集应在 `Episode.danmaku` 填写具体集数或编号。 [匹配与请求实现](../plugin-runtime/src/commonMain/kotlin/com/muedsa/plugscape/plugin/runtime/content/DandanplayService.kt)
