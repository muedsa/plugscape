import { bytes, checksum, codec, crypto, hls, type FrameOptions } from "@plugscape/sdk";
import { beforeEach, expect, it } from "vitest";
import { createMockHost } from "../src/index";

const hex = (value: string) => new Uint8Array(Buffer.from(value, "hex"));
const invalid = { code: "INVALID_ARGUMENT" };
const parse = { code: "PARSE" };
const limit = { code: "LIMIT_EXCEEDED" };

beforeEach(() => {
  const host = createMockHost();
  return () => host.restore();
});

it("主清单处理多音轨、扩展属性、带逗号的引号值和签名 URL", async () => {
  const text = [
    "\uFEFF#EXTM3U",
    '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="中文,原声",LANGUAGE="zh",DEFAULT=YES,AUTOSELECT=YES,URI="../a.m3u8"',
    '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="b",NAME="内置"',
    '#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="字幕",URI="sub.m3u8"',
    '#EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080,FRAME-RATE=59.94,CODECS="avc1.640028, mp4a.40.2",AUDIO="a",BILI-QN=10000,PATHWAY-ID="cdn1"',
    "# comment", "?v=1%2F2&sig=ab%2Bc", "#EXT-X-STREAM-INF:BANDWIDTH=1000", "//cdn.test/v.m3u8",
  ].join("\r\n");
  const playlist = await hls.parse(text, { baseUrl: "https://a.test/v/master.m3u8?old" });
  if (playlist.type !== "master") throw new Error("应识别为主清单");
  expect(playlist.variants).toHaveLength(2);
  expect(playlist.variants[0]).toMatchObject({
    url: "https://a.test/v/master.m3u8?v=1%2F2&sig=ab%2Bc", width: 1920, height: 1080,
    bandwidth: 2400000, frameRate: 59.94, codecs: ["avc1.640028", "mp4a.40.2"], audioGroupId: "a",
    attributes: { "BILI-QN": "10000", "PATHWAY-ID": "cdn1", CODECS: "avc1.640028, mp4a.40.2" },
  });
  expect(playlist.variants[1].url).toBe("https://cdn.test/v.m3u8");
  expect(playlist.audioTracks).toHaveLength(2);
  expect(playlist.audioTracks[0]).toMatchObject({
    url: "https://a.test/a.m3u8", groupId: "a", name: "中文,原声", language: "zh",
    isDefault: true, autoSelect: true, attributes: { URI: "../a.m3u8" },
  });
  expect(playlist.audioTracks[1]).not.toHaveProperty("url");
});

it("媒体清单只累计完整分片，按整个播放窗口取整，可省略所有分片明细", async () => {
  const text = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:1.0004,片头,上\none.ts\n" +
    "#EXT-X-DISCONTINUITY\n#EXTINF:1.0004,\n#EXT-X-BYTERANGE:2@0\ntwo.ts\n#EXT-X-PART:DURATION=0.3,URI=\"part\"";
  expect(await hls.parse(text)).toEqual({
    type: "media", live: true, durationMs: 2001, segmentCount: 2,
    segments: [{ url: "one.ts", durationMs: 1000, title: "片头,上" }, { url: "two.ts", durationMs: 1000, discontinuity: true }],
  });
  expect(await hls.parse(text + "\n#EXT-X-ENDLIST", { includeSegments: false }))
    .toEqual({ type: "media", live: false, durationMs: 2001, segmentCount: 2 });
  expect(await hls.parse("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:123\n"))
    .toEqual({ type: "media", live: true, durationMs: 0, segmentCount: 0, segments: [] });
});

it("无效的 HLS 参数、截断的清单和超限结果使用不同错误码", async () => {
  for (const text of [
    "", "html", "#EXTM3U", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1",
    '#EXTM3U\n#EXT-X-STREAM-INF:CODECS="a,b\nv', "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,BANDWIDTH=2\nu",
    "#EXTM3U\n#EXTINF:-1,\na", "#EXTM3U\n#EXTINF:1,\n#EXTINF:2,\na", "#EXTM3U\nx",
    "#EXTM3U\n#EXTINF:1,\na\n#EXT-X-STREAM-INF:BANDWIDTH=1\nb", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO",
  ]) await expect(hls.parse(text)).rejects.toMatchObject(parse);
  const valid = "#EXTM3U\n#EXTINF:1,\na";
  await expect(hls.parse("#EXTM3U" + " ".repeat(65536))).rejects.toMatchObject(limit);
  await expect(hls.parse(valid, { baseUrl: "file:///test" })).rejects.toMatchObject(invalid);
  await expect(hls.parse(valid + "\n#" + "x".repeat(65536))).rejects.toMatchObject(limit);
  const codecs = Array(128).fill("a").join(",");
  await expect(hls.parse("#EXTM3U\n" + ('#EXT-X-STREAM-INF:CODECS="' + codecs + '"\nv.m3u8\n').repeat(129)))
    .rejects.toMatchObject(limit);
  const long = "#EXTM3U\n" + "#EXTINF:1,\na\n".repeat(16_385);
  await expect(hls.parse(long)).rejects.toMatchObject(limit);
  expect(await hls.parse(long, { includeSegments: false })).toMatchObject({ segmentCount: 16_385 });
  await expect(hls.parse("#EXTM3U\n" + "#EXTINF:1,\na\n".repeat(140), {
    baseUrl: "https://example.test/" + "a".repeat(64_000) + "/index.m3u8",
  })).rejects.toMatchObject(limit);
});

it("任意位置截断后续接仍能分出含扩展包头的 B 站格式数据", async () => {
  const config: FrameOptions = { headerSize: 16, lengthType: "uint32", headerLength: { offset: 4, type: "uint16" } };
  const stream = hex("ff00000013001200000000000500000001abcf440000001100100000000000050000000155ff").subarray(1, -1);
  for (let cut = 0; cut <= stream.length; cut++) {
    const first = await bytes.splitFrames(stream.subarray(0, cut), config);
    const second = await bytes.splitFrames(await bytes.concat([first.remaining, stream.subarray(cut)]), config);
    expect([...first.frames, ...second.frames]).toEqual([
      { header: stream.slice(0, 18), body: hex("44") }, { header: stream.slice(19, 35), body: hex("55") },
    ]);
    expect(second.remaining).toHaveLength(0);
  }
});

it("斗鱼小端长度额外加四，零结尾保留，正文长度模式也支持空包", async () => {
  const packets = Buffer.from("0a0000000a000000b202000061000900000009000000b20200000001", "hex");
  const result = await bytes.splitFrames(packets, {
    headerSize: 12, endian: "little", lengthType: "uint32", lengthAdjustment: 4,
  });
  packets.fill(0);
  expect(result.frames.map(frame => frame.body)).toEqual([hex("6100"), hex("00")]);
  expect(result.remaining).toEqual(hex("01"));
  const bodyOnly = await bytes.splitFrames(hex("aa00000111bb000000"), {
    headerSize: 4, lengthOffset: 1, lengthType: "uint24", lengthIncludesHeader: false,
  });
  expect(bodyOnly.frames.map(frame => frame.body)).toEqual([hex("11"), hex("")]);
  const adjusted = await bytes.splitFrames(hex("0300"), {
    headerSize: 2, lengthType: "uint16", endian: "little", lengthAdjustment: -1,
  });
  expect(adjusted.frames).toEqual([{ header: hex("0300"), body: hex("") }]);
});

it("分包在读到异常长度时立即失败，不按声明的长度分配内存", async () => {
  const options: FrameOptions = { headerSize: 4, lengthType: "uint32" };
  await expect(bytes.splitFrames(hex("ffffffff"), options)).rejects.toMatchObject(limit);
  await expect(bytes.splitFrames(hex("00000000"), options)).rejects.toMatchObject(parse);
  await expect(bytes.splitFrames(hex("00000020"), { ...options, maxFrameSize: 32, lengthIncludesHeader: false }))
    .rejects.toMatchObject(limit);
  await expect(bytes.splitFrames(hex(""), { ...options, lengthOffset: 1 })).rejects.toMatchObject(invalid);
  await expect(bytes.splitFrames(hex(""), { ...options, maxFrameSize: 8 * 1024 * 1024 + 1 })).rejects.toMatchObject(invalid);
  const dynamic: FrameOptions = { headerSize: 2, lengthType: "uint8", headerLength: { offset: 1, type: "uint8" } };
  for (const prefix of ["04", "0303"]) {
    await expect(bytes.splitFrames(hex(prefix), { ...dynamic, maxFrameSize: 5, lengthIncludesHeader: false }))
      .rejects.toMatchObject(limit);
  }
  for (const packet of ["0405", "0401"]) await expect(bytes.splitFrames(hex(packet), dynamic)).rejects.toMatchObject(parse);
  await expect(bytes.splitFrames(new Uint8Array(4097).fill(1), { headerSize: 1, lengthType: "uint8" }))
    .rejects.toMatchObject(limit);
});

it("CRC32 与 Adler32 使用标准向量、空值和无符号结果", async () => {
  const data = (await codec.encodeText("_123456789_")).subarray(1, -1);
  expect(await checksum.calculate("CRC32", data)).toBe(0xcbf43926);
  expect(await checksum.calculate("Adler32", data)).toBe(0x091e01de);
  expect(await checksum.calculate("CRC32", hex(""))).toBe(0);
  expect(await checksum.calculate("Adler32", hex(""))).toBe(1);
  // @ts-expect-error CRC32C 使用不同的多项式，不能按 CRC32 计算。
  await expect(checksum.calculate("CRC32C", data)).rejects.toMatchObject(invalid);
});

it("PBKDF2 兼容 RFC 6070、二进制口令、跨摘要块和空输入", async () => {
  const password = await codec.encodeText("password");
  const salt = await codec.encodeText("salt");
  expect(await crypto.pbkdf2("SHA-1", password, { salt, iterations: 2, length: 20 }))
    .toEqual(hex("ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957"));
  expect(await crypto.pbkdf2("SHA-256", password, { salt, iterations: 4096, length: 32 }))
    .toEqual(hex("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a"));
  expect(await crypto.pbkdf2("SHA-384", hex("0080ff"), { salt: hex("ff0061"), iterations: 3, length: 52 }))
    .toEqual(hex("9c9f20522bef286a27d53a5afd8bfcde1447b43a5ceda499fde3a6dc543c9b69a955533672e6babc9a968ff5920aabd5855e9014"));
  expect(await crypto.pbkdf2("SHA-512", hex(""), { salt: hex(""), iterations: 7, length: 24 }))
    .toEqual(hex("2525a297cff2207aeffa6519a19150751fae92a896b0433e"));
});

it("PBKDF2 限制盐、派生长度、整数参数与 HMAC 总次数", async () => {
  const password = hex("00");
  const options = { salt: hex("00"), iterations: 1, length: 32 };
  for (const config of [{ iterations: 0 }, { iterations: 1.5 }, { length: 0 }, { length: 1025 }]) {
    await expect(crypto.pbkdf2("SHA-256", password, { ...options, ...config })).rejects.toMatchObject(invalid);
  }
  await expect(crypto.pbkdf2("SHA-256", password, { ...options, length: 33, iterations: 1_000_001 }))
    .rejects.toMatchObject(limit);
  await expect(crypto.pbkdf2("SHA-1", password, { ...options, salt: new Uint8Array(65_537) })).rejects.toMatchObject(limit);
  // @ts-expect-error PBKDF2 只接受四种 SHA 算法。
  await expect(crypto.pbkdf2("MD5", password, options)).rejects.toMatchObject(invalid);
});
