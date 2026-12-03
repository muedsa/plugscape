import { crypto, type PageSpec } from "@plugscape/sdk";

const SAMPLE_BYTES = 1024;
const DOM_CARD_COUNT = 24;
// 一次页面操作内完成全部测量，为宿主默认的解释器步数限制留出余量。
const ITERATIONS = 2;
const SAMPLE_SHA256 = "785b0751fc2c53dc14a4ce3d800e69ef9ce1009eb327ccf458afe09c242c26c9";

interface Measurement {
  name: string;
  elapsedMs: number;
}

export function performancePage(measurements?: Measurement[], benchmark: "crypto" | "dom" = "crypto"): PageSpec {
  return {
    id: "performance",
    type: "screen",
    title: "性能测试",
    description: benchmark === "dom"
      ? `用包含 ${DOM_CARD_COUNT} 张媒体卡片的固定 HTML 测试，每项运行 ${ITERATIONS} 次。`
      : `加解密使用 ${SAMPLE_BYTES / 1024} KiB 固定数据，DOM 使用 ${DOM_CARD_COUNT} 张媒体卡片。每项运行 ${ITERATIONS} 次。宿主原生加解密耗时包含 SDK 调用和字节传输。`,
    actions: [
      { id: "run-benchmark", label: measurements && benchmark === "crypto" ? "重新测试加解密" : "测试加解密", style: "primary" },
      { id: "run-dom-benchmark", label: measurements && benchmark === "dom" ? "重新测试 DOM" : "测试 DOM" },
    ],
    status: measurements && `计算总耗时 ${formatTime(measurements.reduce((sum, item) => sum + item.elapsedMs, 0))}`,
    blocks: measurements?.map(({ name, elapsedMs }) => ({
      type: "text",
      text: `${name}\n累计 ${formatTime(elapsedMs)} · 平均 ${
        elapsedMs > 0 ? `${(elapsedMs / ITERATIONS).toFixed(2)} ms/次` : "低于毫秒计时精度"
      }`,
    })),
  };
}

function formatTime(elapsedMs: number): string {
  return elapsedMs > 0 ? `${elapsedMs} ms` : "<1 ms";
}

/** 每项单独计时。输入准备和计算结果校验都在各项的计时区间之外。 */
function measure(name: string, operation: (index: number) => void): Measurement {
  const started = Date.now();
  for (let index = 0; index < ITERATIONS; index++) operation(index);
  return { name, elapsedMs: Math.max(0, Date.now() - started) };
}

/** 串行等待每次原生调用，使累计时间对应相同次数的完整往返。 */
async function measureNative(name: string, operation: (index: number) => Promise<void>): Promise<Measurement> {
  const started = Date.now();
  for (let index = 0; index < ITERATIONS; index++) await operation(index);
  return { name, elapsedMs: Math.max(0, Date.now() - started) };
}

/** 仅在点击测试按钮后执行，使用相同数据比较解释器库与宿主实现。 */
export async function runPerformanceTest(): Promise<PageSpec> {
  // 打包后库仍位于同一个入口文件中，模块初始化延迟到首次测试并独立于算法计时。
  const [{ sha256 }, { bytesToHex }, { gcm }] = await Promise.all([
    import("@noble/hashes/sha2.js"),
    import("@noble/hashes/utils.js"),
    import("@noble/ciphers/aes.js"),
  ]);
  const sample = new Uint8Array(SAMPLE_BYTES);
  for (let index = 0; index < sample.length; index++) sample[index] = index & 0xff;

  // 密钥、nonce 和数据均为公开的测试样本。每轮加密使用不同 nonce，密文仅在本轮测试中回读。
  const key = new Uint8Array(16);
  const nonces = Array.from({ length: ITERATIONS }, (_, index) => {
    const nonce = new Uint8Array(12);
    nonce[11] = index;
    return nonce;
  });

  let digest: Uint8Array | undefined;
  const ciphertexts: Uint8Array[] = [];
  const plaintexts: Uint8Array[] = [];
  const nativeCiphertexts: Uint8Array[] = [];
  const nativePlaintexts: Uint8Array[] = [];
  let nativeDigest: Uint8Array | undefined;
  const measurements = [
    measure("SHA-256 · @noble/hashes", () => { digest = sha256(sample); }),
    measure("AES-128-GCM 加密 · @noble/ciphers", (index) => {
      ciphertexts[index] = gcm(key, nonces[index]).encrypt(sample);
    }),
    measure("AES-128-GCM 解密 · @noble/ciphers", (index) => {
      plaintexts[index] = gcm(key, nonces[index]).decrypt(ciphertexts[index]);
    }),
  ];
  measurements.push(
    await measureNative("SHA-256 · 宿主原生", async () => { nativeDigest = await crypto.digest("SHA-256", sample); }),
    await measureNative("AES-128-GCM 加密 · 宿主原生", async (index) => {
      nativeCiphertexts[index] = await crypto.encrypt({ name: "AES-GCM", iv: nonces[index] }, key, sample);
    }),
    await measureNative("AES-128-GCM 解密 · 宿主原生", async (index) => {
      nativePlaintexts[index] = await crypto.decrypt({ name: "AES-GCM", iv: nonces[index] }, key, nativeCiphertexts[index]);
    }),
  );

  if (!digest || !nativeDigest || [digest, nativeDigest].some((value) => bytesToHex(value) !== SAMPLE_SHA256)) {
    throw new Error("SHA-256 结果校验失败");
  }
  if (![...plaintexts, ...nativePlaintexts].every((plain) => sameBytes(plain, sample))) {
    throw new Error("AES-128-GCM 解密结果校验失败");
  }
  if (nativeCiphertexts.some((value, index) => !sameBytes(value, ciphertexts[index]))) {
    throw new Error("AES-128-GCM 密文校验失败");
  }
  return performancePage(measurements);
}

/** 用本地媒体列表测量完整的解析和提取流程，每阶段沿用本轮的上一步结果。 */
export async function runDomPerformanceTest(): Promise<PageSpec> {
  // 首次加载解析库的耗时留在本次页面调用中，三项耗时只统计对应的 DOM 操作。
  const { parse } = await import("node-html-parser");
  const expected = Array.from({ length: DOM_CARD_COUNT }, (_, index) => ({
    title: `示例视频 ${index + 1} & 预告`,
    href: `/video/${index + 1}`,
    cover: `/cover/${index + 1}.jpg`,
  }));
  const markup = expected.map(({ title, href, cover }) =>
    `<a class="video-card" href="${href}"><img data-src="${cover}"><h3 class="title">${title.replace("&", "&amp;")}</h3></a>`,
  ).join("");
  const html = `<main id="catalog"><section class="video-grid">${markup}</section></main>`;
  const documents: ReturnType<typeof parse>[] = [];
  const selections: ReturnType<typeof parse>[][] = [];
  const results: (typeof expected)[] = [];

  const measurements = [
    measure("HTML 解析 · node-html-parser", (index) => {
      documents[index] = parse(html);
    }),
    measure("CSS 查询 · node-html-parser", (index) => {
      selections[index] = documents[index].querySelectorAll("#catalog .video-grid > a.video-card");
    }),
    measure("文字和属性提取 · node-html-parser", (index) => {
      results[index] = selections[index].map((card) => ({
        title: card.querySelector(".title")?.text ?? "",
        href: card.getAttribute("href") ?? "",
        cover: card.querySelector("img")?.getAttribute("data-src") ?? "",
      }));
    }),
  ];

  // 同时检查顺序、实体解码和属性内容，避免空匹配或漏提取产生偏低的测试耗时。
  const valid = results.every((items) => items.length === expected.length &&
    items.every((item, index) => {
      const target = expected[index];
      return item.title === target.title && item.href === target.href && item.cover === target.cover;
    }));
  if (!valid) throw new Error("DOM 提取结果校验失败");
  return performancePage(measurements, "dom");
}

function sameBytes(left: Uint8Array, right: Uint8Array): boolean {
  return left.length === right.length && left.every((byte, index) => byte === right[index]);
}
