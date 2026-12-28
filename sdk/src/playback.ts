/**
 * HTTP 清单地址没有可识别的后缀时，请显式指定 hls、dash 或 smoothstreaming。
 * Android 使用 Media3 解析 Smooth Streaming，桌面端的支持情况取决于本机 libmpv，建议提供备用地址。
 * RTSP 和 UDP 由 URL 协议识别，kind 填 other。直播请同时设置 live: true。
 * 例如 rtsp://camera.local/live、udp://239.0.0.1:1234。UDP 单播用本机接收地址和端口。
 */
export type StreamKind = "hls" | "dash" | "smoothstreaming" | "mp4" | "flv" | "other";

/** CENC AES-CTR 的一把内容密钥。两个字段均为 32 个十六进制字符，大小写不限，不带前缀或连字符。 */
export interface ClearKey {
  /** 媒体中的密钥 ID。只有一个密钥且整路流只使用它时可以省略。 */
  kid?: string;
  /** 已获授权的 128 位内容密钥。只在取流时提供，不要放入剧集、请求头或日志。 */
  key: string;
}

/** 本地 ClearKey 播放配置。宿主不会向媒体清单中的授权服务请求密钥。 */
export interface ClearKeyDrm {
  type: "clearkey";
  /** 至少一项。多密钥必须逐项指定不同的 kid，音视频分轨时建议始终指定。 */
  keys: ClearKey[];
}

/** 播放时间轴上的可跳过片段，例如片头或片尾。 */
export interface SkipSegment {
  /** 相对于媒体起点的起始位置，单位为毫秒。 */
  startMs: number;
  /** 相对于媒体起点的结束位置，单位为毫秒。 */
  endMs: number;
  label?: string;
}

/** 与播放流分开加载的字幕资源。 */
export interface Subtitle {
  url: string;
  /** 字幕语言，例如 `zh-Hans` 或 `en`。 */
  lang: string;
  /** 字幕选择界面显示的名称，例如「简体中文」。 */
  label?: string;
  /** 字幕资源需要的请求头。 */
  headers?: Record<string, string>;
}

/** 与对应视频共用时间轴的独立音轨，例如 B 站返回的 AAC 分轨。 */
export interface ExternalAudio {
  url: string;
  /** 对于带初始化信息和索引的单轨 fMP4 文件，填写 `mp4`。 */
  kind?: StreamKind;
  /** 独立音频的 HTTP 请求头，省略时使用空请求头。 */
  headers?: Record<string, string>;
  /** 独立音轨自己的密钥配置，省略时不继承视频配置。 */
  drm?: ClearKeyDrm;
}

/** 播放页可切换的备用媒体地址，使用和主地址相同的时间轴。 */
export interface Alternative {
  /** 在本次播放描述中区分候选项的 ID。 */
  id: string;
  /** 播放地址列表中显示的名称。 */
  label: string;
  url: string;
  kind: StreamKind;
  /** 此地址使用的完整 HTTP 请求头，省略时使用空请求头。 */
  headers?: Record<string, string>;
  /** 此备用地址对应的独立音轨。省略时从本地址读取内置音轨。 */
  audio?: ExternalAudio;
  /** 只对本备用地址生效，省略时不继承主地址的密钥。 */
  drm?: ClearKeyDrm;
}

/**
 * `resolvePlay` 返回给宿主播放器的播放描述。
 * 附加的字幕、跳过区间和候选地址由各平台播放器按其支持的能力消费。
 */
export interface PlaybackDescriptor {
  /** 可交给播放器请求的实际媒体 URL，例如 MP4 文件或 HLS 播放列表。 */
  url: string;
  /** 已知流类别时可填写它，便于宿主选择合适的播放器策略。 */
  kind?: StreamKind;
  /** 仅用于 HTTP(S) 请求，例如 Referer 和 User-Agent。其他播放协议不继承这些头。 */
  headers?: Record<string, string>;
  /** 是否为直播或持续更新的流。 */
  live?: boolean;
  /** 可选的参考时长，单位为毫秒。播放进度和跳转使用播放器读到的实际时长。 */
  durationMs?: number;
  /** 期望的初始播放位置，单位为毫秒。宿主也可以根据续播记录计算起点。 */
  startPositionMs?: number;
  skipSegments?: SkipSegment[];
  subtitles?: Subtitle[];
  /** 可在播放页手动选择的备用地址，点播切换时接续当前进度。 */
  alternatives?: Alternative[];
  /** 此主地址对应的独立音轨。播放器会同步载入视频和音频。 */
  audio?: ExternalAudio;
  /** 主地址的 CENC 配置。建议明确填写 kind 为 dash 或 mp4。 */
  drm?: ClearKeyDrm;
}

/** 一条与视频时间轴对齐的弹幕。 */
export interface DanmakuComment {
  /** 上游能提供稳定标识时可填写。 */
  id?: string | number;
  /** 从视频开头算起的出现时间，单位为毫秒。 */
  timeMs: number;
  /** 滚动、顶部固定或底部固定。 */
  mode?: "scroll" | "top" | "bottom";
  /** RGB 整数，例如白色为 `0xffffff`。 */
  color?: number;
  /** 基础字号，单位为 sp，使用正整数。宿主应用缩放设置，省略时采用宿主的基础字号。 */
  size?: number;
  text: string;
}

/** 实时弹幕在收到时对齐播放器的位置。插件只需提供弹幕内容。 */
export type LiveDanmakuComment = Omit<DanmakuComment, "timeMs">;

/** 由弹弹play搜索作品和剧集。TMDB 的 episode 表示所选季中的集数。 */
export interface DanmakuMatch {
  title: string;
  episode?: number;
  /** 省略时使用弹弹play的 anime 数据库。 */
  db?: "anime" | "tmdb";
  /** 主标题未匹配到唯一剧集时按数组顺序尝试。播放页手动匹配也可选择这些别名。 */
  aliases?: string[];
}

/** 弹幕来源声明。剧集声明优先于作品声明。 */
export type DanmakuDescriptor =
  | {
      type: "dandanplay";
      /** 已知弹幕库编号时由宿主直接取弹幕。 */
      episodeId?: number;
      match?: DanmakuMatch;
    }
  | {
      type: "custom";
      /** 为 true 时，开播前调用 `getDanmaku` 加载静态弹幕。默认为 false。 */
      static?: boolean;
      /** 为 true 时，进入播放会话后调用 `getDanmakuStream` 接收实时弹幕。默认为 false。 */
      stream?: boolean;
    }
  | { type: "none" };
