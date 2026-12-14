import { SourceError, type HlsAudioTrack, type HlsPlaylist, type HlsSegment, type HlsVariant } from "@plugscape/sdk";
import { invalid, MAX_BYTES } from "./binary.js";

const MAX_LINE = 65_536;
const decimal = /^[0-9]+(?:\.[0-9]+)?$/;

function malformed(message: string): never {
  throw new SourceError("PARSE", message);
}

function limit(message: string): never {
  throw new SourceError("LIMIT_EXCEEDED", message);
}

/** 只在引号外结束一个属性，保留包含逗号的音轨名和编码列表。 */
function attributes(text: string): Record<string, string> {
  const result: Record<string, string> = Object.create(null);
  let start = 0, count = 0, quoted = false;
  for (let i = 0; i <= text.length; i++) {
    if (i < text.length) {
      if (text[i] === '"') quoted = !quoted;
      if (quoted || text[i] !== ",") continue;
    }
    if (quoted) malformed("HLS 属性引号未闭合");
    const pair = text.slice(start, i).trim();
    const index = pair.indexOf("=");
    const key = pair.slice(0, index).trim();
    const raw = pair.slice(index + 1).trim();
    if (index < 1 || !/^[a-zA-Z0-9_-]+$/.test(key) || !raw || Object.hasOwn(result, key)) malformed("HLS 属性无效或重复");
    const value = raw.startsWith('"') && raw.endsWith('"') ? raw.slice(1, -1) : raw;
    if (value.includes('"')) malformed("HLS 属性引号无效");
    if (++count > 128) limit("单行 HLS 属性超过 128 项");
    result[key] = value;
    start = i + 1;
  }
  return result;
}

function variant(attrs: Record<string, string>, url: string): HlsVariant {
  const result: HlsVariant = { url, attributes: attrs };
  const resolution = /^([0-9]+)[xX]([0-9]+)$/.exec(attrs.RESOLUTION);
  if (resolution) {
    const width = Number(resolution[1]), height = Number(resolution[2]);
    if (width > 0 && height > 0 && width <= 0x7fffffff && height <= 0x7fffffff) {
      result.width = width;
      result.height = height;
    }
  }
  const bandwidth = Number(attrs.BANDWIDTH);
  if (/^\+?[0-9]+$/.test(attrs.BANDWIDTH) && Number.isSafeInteger(bandwidth) && bandwidth > 0) result.bandwidth = bandwidth;
  const rate = Number(attrs["FRAME-RATE"]);
  if (decimal.test(attrs["FRAME-RATE"]) && Number.isFinite(rate) && rate > 0) result.frameRate = rate;
  if (attrs.AUDIO != null) result.audioGroupId = attrs.AUDIO;
  return result;
}

function httpUrl(value: string, base?: URL): URL | undefined {
  const url = URL.parse(value, base);
  return url && (url.protocol === "https:" || url.protocol === "http:") ? url : undefined;
}

/** 与 App 一样只识别选流和分片信息。逐行扫描，避免把大量空行拆成一个巨大的字符串数组。 */
export function parseHls(text: unknown, options: Record<string, unknown>): HlsPlaylist {
  if (typeof text !== "string") invalid("text 必须是字符串");
  const includeSegments = options.includeSegments ?? true;
  if (typeof includeSegments !== "boolean") invalid("includeSegments 必须是布尔值");
  let base: URL | undefined;
  if (options.baseUrl != null) {
    if (typeof options.baseUrl !== "string") invalid("baseUrl 必须是字符串");
    if (options.baseUrl.length > MAX_LINE) limit("HLS 基准地址过长");
    base = httpUrl(options.baseUrl) ?? invalid("baseUrl 应为 HTTP 或 HTTPS 地址");
  }
  let urlBudget = MAX_BYTES, attributeBudget = 16_384, codecBudget = 16_384;
  const variants: HlsVariant[] = [], audioTracks: HlsAudioTrack[] = [], segments: HlsSegment[] = [];
  let master = false, media = false, ended = false, discontinuity = false;
  let pendingVariant: Record<string, string> | undefined;
  let pendingUs: number | undefined;
  let title = "", segmentCount = 0, durationUs = 0;

  function resolve(uri: string): string {
    if (!uri.trim()) malformed("HLS 地址为空");
    const url = base ? httpUrl(uri, base)?.href ?? malformed("HLS 地址无效") : uri;
    urlBudget -= url.length;
    if (urlBudget < 0) limit("HLS 地址总长度超过 8 MiB");
    return url;
  }
  function markMedia(): void {
    if (master) malformed("HLS 主清单与媒体标签混用");
    media = true;
  }

  let first = true;
  for (const [raw] of text.matchAll(/^[^\r\n]*/gm)) {
    if (raw.length > MAX_LINE) limit("HLS 清单行过长");
    const line = raw.trim();
    if (first) {
      if (line !== "#EXTM3U") malformed("缺少 #EXTM3U 清单头");
      first = false;
      continue;
    }
    if (!line) continue;
    if (line.startsWith("#EXT-X-STREAM-INF:") || line.startsWith("#EXT-X-MEDIA:")) {
      if (media || pendingVariant) malformed("HLS 主清单与媒体标签混用或变体缺少 URI");
      master = true;
      if (variants.length + audioTracks.length >= 4096) limit("HLS 变体和音轨超过 4096 项");
      const attrs = attributes(line.slice(line.indexOf(":") + 1));
      attributeBudget -= Object.keys(attrs).length;
      if (attributeBudget < 0) limit("HLS 属性总数超过 16384 项");
      if (line.startsWith("#EXT-X-STREAM-INF:")) {
        pendingVariant = attrs;
      } else if (attrs.TYPE === "AUDIO") {
        if (!attrs["GROUP-ID"]?.trim() || !attrs.NAME?.trim()) malformed("音轨缺少 GROUP-ID 或 NAME");
        const track: HlsAudioTrack = {
          groupId: attrs["GROUP-ID"], name: attrs.NAME, isDefault: attrs.DEFAULT === "YES",
          autoSelect: attrs.AUTOSELECT === "YES", attributes: attrs,
        };
        if (attrs.LANGUAGE != null) track.language = attrs.LANGUAGE;
        if (attrs.URI != null) track.url = resolve(attrs.URI);
        audioTracks.push(track);
      }
    } else if (line.startsWith("#EXTINF:")) {
      markMedia();
      if (pendingUs != null) malformed("HLS 分片缺少 URI");
      const info = line.slice("#EXTINF:".length);
      const comma = info.indexOf(",");
      const seconds = (comma < 0 ? info : info.slice(0, comma)).trim();
      if (!decimal.test(seconds)) malformed("HLS 分片时长无效");
      pendingUs = Math.round(Number(seconds) * 1_000_000);
      if (!Number.isSafeInteger(durationUs + pendingUs)) limit("HLS 累计时长过大");
      title = comma < 0 ? "" : info.slice(comma + 1).trim();
    } else if (line === "#EXT-X-ENDLIST") {
      markMedia();
      ended = true;
    } else if (line === "#EXT-X-DISCONTINUITY") {
      markMedia();
      discontinuity = true;
    } else if (/^#EXT-X-(TARGETDURATION|MEDIA-SEQUENCE|PLAYLIST-TYPE):/.test(line)) {
      markMedia();
    } else if (!line.startsWith("#")) {
      if (pendingVariant) {
        const item = variant(pendingVariant, resolve(line));
        if (pendingVariant.CODECS != null) {
          const codecs = pendingVariant.CODECS.split(",", 129);
          codecBudget -= codecs.length;
          if (codecs.length > 128 || codecBudget < 0) limit("HLS 编码项数量超限");
          item.codecs = codecs.map(value => value.trim()).filter(Boolean);
        }
        variants.push(item);
        pendingVariant = undefined;
        continue;
      }
      if (pendingUs == null) malformed("HLS 地址前缺少分片或变体标签");
      if (++segmentCount > (includeSegments ? 16_384 : 100_000)) limit("HLS 分片数量超限");
      durationUs += pendingUs;
      if (includeSegments) {
        const segment: HlsSegment = { url: resolve(line), durationMs: Math.round(pendingUs / 1000) };
        if (title) segment.title = title;
        if (discontinuity) segment.discontinuity = true;
        segments.push(segment);
      }
      pendingUs = undefined;
      discontinuity = false;
    }
  }
  if (pendingVariant || pendingUs != null) malformed("HLS 清单缺少对应的 URI");
  if (master) return { type: "master", variants, audioTracks };
  if (!media) malformed("清单中没有可识别的 HLS 标签");
  return {
    type: "media", live: !ended, durationMs: Math.round(durationUs / 1000), segmentCount,
    ...(includeSegments ? { segments } : {}),
  };
}
