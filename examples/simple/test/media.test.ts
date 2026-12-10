import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DanmakuComment, LiveDanmakuComment, MediaDetail, PlaybackDescriptor, SearchResult } from "@plugscape/sdk";
import { createMockHost, type MockHost } from "@plugscape/testing";
import source from "../src/index.js";

const VIDEO_BASE = "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video";

describe("示例播放", () => {
  let host: MockHost;
  beforeEach(() => {
    host = createMockHost();
  });
  afterEach(() => host.restore());

  it("兼容旧作品 ID，提供实际测试流时长和另一种备用格式", async () => {
    const detail = await host.call<MediaDetail>(source, "getDetail", ["demo-hls"]);
    expect(detail.id).toBe("big-buck-bunny");
    expect(detail.cover?.aspect).toBe(0.707);
    expect(detail.backdrop?.aspect).toBe(16 / 9);
    const episodes = detail.episodes ?? [];
    expect(episodes.map((episode) => episode.id)).toEqual(["ep-mp4-1", "ep-hls-1"]);

    const streams = [
      { kind: "mp4", url: `${VIDEO_BASE}/mp4/xgplayer-demo-720p.mp4`, durationMs: 90_080 },
      { kind: "hls", url: `${VIDEO_BASE}/hls/xgplayer-demo.m3u8`, durationMs: 90_040 },
    ];
    for (const [index, episode] of episodes.entries()) {
      const play = await host.call<PlaybackDescriptor>(source, "resolvePlay", [episode]);
      const alternative = streams[1 - index];
      expect(play).toMatchObject(streams[index]);
      expect(play.durationMs).toBe(episode.durationMs);
      expect(play.alternatives).toEqual([{
        id: alternative.kind,
        label: `${alternative.kind.toUpperCase()} 备用地址`,
        url: alternative.url,
        kind: alternative.kind,
      }]);
    }
  });

  it("用统一剧集 ID 表示共享进度，用线路 ID 解析同名的独立剧集", async () => {
    const detail = await host.call<MediaDetail>(source, "getDetail", ["dual-line-demo"]);
    expect(detail.episodes).toBeUndefined();
    const lines = detail.playSources ?? [];
    expect(lines.map((line) => line.id)).toEqual(["primary", "backup"]);
    for (const line of lines) {
      expect(line.episodes.map((episode) => episode.index)).toEqual([1, 2]);
      expect(line.episodes.every((episode) => episode.durationMs === undefined)).toBe(true);
    }

    const [primary, backup] = lines;
    const [primaryShared, primarySecond] = primary.episodes;
    const [backupShared, backupSecond] = backup.episodes;
    expect(primaryShared.id).not.toBe(backupShared.id);
    expect([primaryShared.canonicalEpisodeId, backupShared.canonicalEpisodeId]).toEqual(["dual-line-1", "dual-line-1"]);
    expect(primarySecond.id).toBe(backupSecond.id);
    expect(primarySecond.canonicalEpisodeId).toBeUndefined();
    expect(backupSecond.canonicalEpisodeId).toBeUndefined();

    const primaryPlay = await host.call<PlaybackDescriptor>(source, "resolvePlay", [primarySecond, { lineId: primary.id }]);
    const backupPlay = await host.call<PlaybackDescriptor>(source, "resolvePlay", [backupSecond, { lineId: backup.id }]);
    expect(primaryPlay.kind).toBe("mp4");
    expect(backupPlay.kind).toBe("hls");
    expect(primaryPlay.durationMs).toBeUndefined();
    expect(backupPlay.durationMs).toBeUndefined();
    expect(primaryPlay.skipSegments).toEqual([
      { startMs: 0, endMs: 8_000, label: "片头" },
      { startMs: 84_000, endMs: 90_080, label: "片尾" },
    ]);
    expect(backupPlay.skipSegments).toEqual(primaryPlay.skipSegments);
    expect(primaryPlay.alternatives?.[0].url).toBe(backupPlay.url);

    await expect(host.call(source, "resolvePlay", [backupSecond, { lineId: "missing" }]))
      .rejects.toMatchObject({ code: "NOT_FOUND" });
  });

  it("按静态弹幕时间轴和基础字号返回各类弹幕", async () => {
    const detail = await host.call<MediaDetail>(source, "getDetail", ["big-buck-bunny"]);
    const episode = detail.episodes?.[0];
    expect(episode?.danmaku).toEqual({ type: "custom", static: true, stream: true });
    const comments = await host.call<DanmakuComment[]>(source, "getDanmaku", [episode]);

    expect(comments.map((comment) => comment.timeMs)).toEqual([1000, 3000, 5000, 7000, 9000, 12000]);
    expect(comments.map((comment) => comment.mode)).toEqual(["scroll", "scroll", "top", "bottom", "scroll", "scroll"]);
    expect(comments.map((comment) => comment.size)).toEqual([undefined, 22, 25, 12, undefined, undefined]);
    expect(comments[0].text).toBe(`示例弹幕：${episode?.title}`);
  });

  it("为葬送的芙莉莲第 1 话声明弹弹play的别名匹配", async () => {
    const { items } = await host.call<SearchResult>(source, "search", ["芙莉莲"]);
    expect(items.map((item) => item.id)).toEqual(["frieren-dandanplay-aliases"]);

    const detail = await host.call<MediaDetail>(source, "getDetail", [items[0].id]);
    expect(detail).toMatchObject({
      title: "葬送的芙莉莲",
      cover: { aspect: 400 / 565 },
      backdrop: { aspect: 1900 / 400 },
    });
    // 不填写弹幕库剧集 ID，确保宿主会进入标题与别名匹配流程。
    const episode = detail.episodes?.[0];
    expect(episode?.danmaku).toEqual({
      type: "dandanplay",
      match: {
        title: "葬送的芙莉莲（Plugscape 别名回退测试）",
        aliases: ["葬送のフリーレン", "葬送的芙莉莲", "Frieren: Beyond Journey's End"],
        episode: 1,
        db: "anime",
      },
    });

    const playback = await host.call<PlaybackDescriptor>(source, "resolvePlay", [episode]);
    expect(playback).toMatchObject({ kind: "mp4", url: `${VIDEO_BASE}/mp4/xgplayer-demo-720p.mp4` });
  });

  it("立即推送实时弹幕，并在释放订阅时停止定时器", async () => {
    const episode = { id: "ep-mp4-1", title: "测试流 · MP4" };
    const emit = vi.fn<(comments: LiveDanmakuComment[]) => void>();

    vi.useFakeTimers();
    try {
      // 宿主按回调接收弹幕批次。直接调用保留清理函数，普通 Mock 调用会对结果进行 JSON 往返。
      const cleanup = source.getDanmakuStream(episode, emit);
      expect(emit).toHaveBeenNthCalledWith(1, [{
        mode: "scroll",
        color: 0x79ffba,
        size: 18,
        text: "实时弹幕 1 · 测试流 · MP4",
      }]);
      vi.advanceTimersByTime(3000);
      expect(emit).toHaveBeenNthCalledWith(2, [expect.objectContaining({ text: "实时弹幕 2 · 测试流 · MP4" })]);

      await cleanup();
      vi.advanceTimersByTime(9000);
      expect(emit).toHaveBeenCalledTimes(2);
      expect(vi.getTimerCount()).toBe(0);
    } finally {
      vi.useRealTimers();
    }
  });
});
