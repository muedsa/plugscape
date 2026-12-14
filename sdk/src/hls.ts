import { callNative } from "./internal/bridge.js";

export interface HlsParseOptions {
  /** 推荐传入 HTTP 响应的 finalUrl。省略时原样返回清单中的 URI。 */
  baseUrl?: string;
  /** 默认返回分片明细。只需时长和直播状态时可关闭，减少跨桥传输。 */
  includeSegments?: boolean;
}

export interface HlsVariant {
  url: string;
  width?: number;
  height?: number;
  /** BANDWIDTH 的单位为 bit/s。 */
  bandwidth?: number;
  frameRate?: number;
  codecs?: string[];
  /** 关联 audioTracks 中相同 groupId 的音轨。 */
  audioGroupId?: string;
  /** 保留 EXT-X-STREAM-INF 中的所有属性，属性值去掉外层引号。 */
  attributes: Record<string, string>;
}

export interface HlsAudioTrack {
  groupId: string;
  name: string;
  language?: string;
  /** 音频已包含在变体内时可以没有独立 URI。 */
  url?: string;
  isDefault: boolean;
  autoSelect: boolean;
  /** 保留 EXT-X-MEDIA 的原始属性，其中 URI 不会改写。 */
  attributes: Record<string, string>;
}

export interface HlsSegment {
  url: string;
  durationMs: number;
  title?: string;
  /** 分片前出现 EXT-X-DISCONTINUITY 时为 true。 */
  discontinuity?: boolean;
}

export type HlsPlaylist =
  | { type: "master"; variants: HlsVariant[]; audioTracks: HlsAudioTrack[] }
  | {
    type: "media";
    /** 没有 EXT-X-ENDLIST 时为 true。 */
    live: boolean;
    /** 当前清单内完整分片的累计时长，直播时仅代表当前窗口。 */
    durationMs: number;
    segmentCount: number;
    /** includeSegments 为 false 时省略该字段。 */
    segments?: HlsSegment[];
  };

export const hls = {
  /** 只解析本地 M3U8 文本，不请求子清单、密钥或分片。 */
  parse(text: string, options?: HlsParseOptions): Promise<HlsPlaylist> {
    return callNative("hls.parse", [text, options]);
  },
};
