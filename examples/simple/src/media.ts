import { SourceError, type Episode, type Image, type MediaDetail, type MediaRow, type MediaSummary, type PlaybackDescriptor } from "@plugscape/sdk";
import { STUDIO, WORK_TYPES, WORKS, type Video, type VideoKind, type Work } from "./library.js";

const IMAGES = `${STUDIO}/files/public/thumbnail/`;
const DEMO_VIDEO_BASE = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video";

// 卡片上的片长来自作品资料，播放时长以这两个测试流为准。
const DEMO_STREAMS = {
  mp4: { url: `${DEMO_VIDEO_BASE}/mp4/xgplayer-demo-720p.mp4`, durationMs: 90_080 },
  hls: { url: `${DEMO_VIDEO_BASE}/hls/xgplayer-demo.m3u8`, durationMs: 90_040 },
} satisfies Record<VideoKind, { url: string; durationMs: number }>;

export type SpotlightLayout = "poster" | "wide";
type ImageLayout = SpotlightLayout | "compact";

export const POSTER_ASPECT = 0.707;
export const STILL_ASPECT = 16 / 9;
const ROW_ASPECTS: Record<ImageLayout, number> = { poster: POSTER_ASPECT, wide: STILL_ASPECT, compact: 1.5 };

export function libraryImage(image: string | Image, aspect: number): Image {
  return typeof image === "string" ? { url: `${IMAGES}${image}`, aspect } : image;
}

function formatDuration(seconds: number): string {
  const minutes = Math.floor(seconds / 60);
  return `${minutes}:${String(seconds % 60).padStart(2, "0")}`;
}

/** 竖版卡片取海报，横版和紧凑卡片共用剧照。封面的原始比例随图片返回。 */
export function summarizeWork(work: Work, layout: ImageLayout = "poster"): MediaSummary {
  let length = formatDuration(work.videos[0].seconds);
  if (work.lines) {
    length = `${work.lines.length} 条线路`;
  } else if (work.type === "collection") {
    length = `${work.videos.length} 段视频`;
  }
  return {
    id: work.id,
    title: work.title,
    subtitle: `${work.year} · ${length} · ${WORK_TYPES[work.type]}`,
    cover: layout === "poster" ? libraryImage(work.poster, POSTER_ASPECT) : libraryImage(work.still, STILL_ASPECT),
    badge: work.badge,
  };
}

/** 栏目的 aspect 决定整行的排版比例，紧凑栏目可以在 3:2 卡片中裁切 16:9 剧照。 */
export function mediaRow(id: string, title: string, layout: ImageLayout, works: readonly Work[]): MediaRow {
  return { id, title, layout, aspect: ROW_ASPECTS[layout], items: works.map((work) => summarizeWork(work, layout)) };
}

const DUPLICATE_DETAIL_ID = "duplicate-key-detail";

/** 第二张卡故意复用第一张的 ID；第三张是真正不同的作品，用来核对未被误删。 */
export function duplicateKeyCards(layout: SpotlightLayout = "poster"): MediaSummary[] {
  const first = { ...summarizeWork(WORKS[0], layout), id: DUPLICATE_DETAIL_ID, title: "重复栏目测试（打开详情）" };
  return [
    first,
    { ...first, title: "同 ID 第二张（TV 应隐藏）" },
    summarizeWork(WORKS[1], layout),
  ];
}

function duplicateKeyRows(): MediaRow[] {
  const first = mediaRow("duplicate-related", "相同栏目 ID · 第一栏", "poster", [WORKS[1]]);
  const second = mediaRow("duplicate-related", "相同栏目 ID · 第二栏", "poster", [WORKS[2]]);
  const withoutId = (row: MediaRow): MediaRow => ({ ...row, id: undefined, title: "无 ID 同名栏目" });
  // 两组分别验证显式 ID 重复、缺失 ID 时标题重复；四栏应全部保留。
  return [first, second, withoutId(first), withoutId(second)];
}

function findWork(id: string): Work {
  // 早期测试插件曾为 MP4 和 HLS 各建一张卡，保留原收藏的入口。
  const workId = id === "demo-hls" || id === "demo-mp4" ? "big-buck-bunny" : id;
  const work = WORKS.find((item) => item.id === workId);
  if (!work) throw new SourceError("NOT_FOUND", `找不到作品 ${id}`);
  return work;
}

function episodes(work: Work, lineId?: string): Episode[] {
  return work.videos
    .filter((video) => video.lineId === lineId)
    .map((video, index) => ({
      id: video.id,
      title: video.title,
      index: index + 1,
      // 多线路样例省略参考时长，交给播放器读取，以覆盖未知总时长的情况。
      durationMs: video.lineId ? undefined : DEMO_STREAMS[video.kind].durationMs,
      canonicalEpisodeId: video.canonicalEpisodeId,
      danmaku: video.danmaku ?? { type: "custom", static: true, stream: true },
    }));
}

/** 单线路作品直接提供剧集，多线路作品把剧集分组交给宿主。 */
export function getDetail(id: string): MediaDetail {
  const duplicateFixture = id === DUPLICATE_DETAIL_ID;
  const work = duplicateFixture ? WORKS[0] : findWork(id);
  const project = work.project ?? work.id;
  const related = WORKS.filter((item) =>
    item.id !== work.id && item.tags.some((tag) => work.tags.includes(tag)),
  ).slice(0, 6);

  return {
    id: duplicateFixture ? id : work.id,
    title: duplicateFixture ? "重复栏目测试" : work.title,
    cover: libraryImage(work.poster, POSTER_ASPECT),
    backdrop: libraryImage(work.still, STILL_ASPECT),
    description: work.description,
    status: `${work.year} · ${WORK_TYPES[work.type]}`,
    tags: work.tags,
    episodes: work.lines ? undefined : episodes(work),
    playSources: work.lines?.map((line) => ({ ...line, episodes: episodes(work, line.id) })),
    rows: duplicateFixture
      ? duplicateKeyRows()
      : related.length ? [mediaRow("related", "相关作品", "poster", related)] : [],
    extras: { projectUrl: project.startsWith("https://") ? project : `${STUDIO}/projects/${project}/` },
  };
}

function findVideo(id: string, lineId?: string): Video {
  // 同一剧集 ID 可以出现在多条线路，宿主会传入当前选择的线路。
  for (const work of WORKS) {
    const video = work.videos.find((item) => item.id === id && (lineId == null || item.lineId === lineId));
    if (video) return video;
  }
  throw new SourceError("NOT_FOUND", `找不到视频 ${id}`);
}

export function resolvePlay(episode: Episode, options?: { lineId?: string }): PlaybackDescriptor {
  const video = findVideo(episode.id, options?.lineId);
  const stream = DEMO_STREAMS[video.kind];
  // 两种测试格式是同一段视频，切换备用地址时可沿用当前播放位置。
  const alternativeKind = video.kind === "mp4" ? "hls" : "mp4";
  return {
    url: stream.url,
    kind: video.kind,
    durationMs: video.lineId ? undefined : stream.durationMs,
    // 双线路作品提供两个测试区间，片尾终点使用当前播放器的实际时长校验。
    skipSegments: video.lineId ? [
      { startMs: 0, endMs: 8_000, label: "片头" },
      { startMs: 84_000, endMs: 90_080, label: "片尾" },
    ] : undefined,
    alternatives: [{
      id: alternativeKind,
      label: `${alternativeKind.toUpperCase()} 备用地址`,
      url: DEMO_STREAMS[alternativeKind].url,
      kind: alternativeKind,
    }],
  };
}
