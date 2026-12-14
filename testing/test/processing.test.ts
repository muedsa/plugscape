import { binary, crypto, dom, http, json, protobuf, type ProtoFields } from "@plugscape/sdk";
import { beforeEach, expect, expectTypeOf, it } from "vitest";
import { createMockHost } from "../src/index";

const jsonText = '{"a":9007199254740991,"b":9007199254740993,"c":[-9223372036854775809,12.5,1e2,"123"]}';
const expected = { a: 9007199254740991, b: "9007199254740993", c: ["-9223372036854775809", 12.5, 100, "123"] };
const hex = (s: string) => new Uint8Array(Buffer.from(s, "hex"));
const invalid = { code: "INVALID_ARGUMENT" };
const parse = { code: "PARSE" };
const limit = { code: "LIMIT_EXCEEDED" };
const key = new Uint8Array(32);

beforeEach(() => {
  const host = createMockHost({ http: () => ({ text: jsonText }) });
  return () => host.restore();
});

it("HTTP、原始字节和文本按原始整数的词法保留精度，普通数值保持原样", async () => {
  const options = { largeInteger: "string" } as const;
  expect(await json.parse(jsonText, options)).toEqual(expected);
  expect(await json.parse(new TextEncoder().encode(jsonText), options)).toEqual(expected);
  expect(await json.parse(jsonText)).toEqual(JSON.parse(jsonText));
  const url = "https://example.test/list";
  expect((await http.fetch(url, { responseType: "json", ...options })).json).toEqual(expected);
  expect((await http.fetch(url, { responseType: "json" })).json).toEqual(JSON.parse(jsonText));
  expect(await json.parse("[-9007199254740991,-9007199254740992,1e25,9007199254740994.0]", options))
    .toEqual([-9007199254740991, "-9007199254740992", 1e25, 9007199254740994]);
  expect(await json.parse("null")).toBeNull();
  await expect(json.parse("01", options)).rejects.toMatchObject(parse);
  await expect(json.parse(hex("ff"))).rejects.toMatchObject(parse);
  // @ts-expect-error 不支持在桥上传递 BigInt。
  await expect(json.parse("1", { largeInteger: "bigint" })).rejects.toMatchObject(invalid);
});

it("连续处理支持自定义 Base64、压缩、加密、JSON 与块内置换", async () => {
  const cipher = { name: "AES-GCM", iv: new Uint8Array(12) } as const;
  const alphabet = "/+9876543210zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA";
  const sealed = await binary.transform(jsonText, [
    { op: "encodeText" }, { op: "compress", format: "zlib" },
    { op: "encrypt", cipher, key }, { op: "base64Encode", alphabet, padding: false },
  ]);
  expectTypeOf(sealed).toEqualTypeOf<string>();
  const opened = await binary.transform(sealed, [
    { op: "base64Decode", alphabet }, { op: "decrypt", cipher, key },
    { op: "decompress", format: "zlib" }, { op: "decodeText" },
    { op: "parseJson", largeInteger: "string" },
  ]);
  expect(opened).toEqual(expected);
  expect(await binary.transform(hex("010203"), [
    { op: "permuteBlocks", order: [2, 0, 1] }, { op: "xor", key: hex("01") },
  ])).toEqual(hex("020003"));
  expect(await binary.transform("null", [{ op: "parseJson" }])).toBeNull();
});

it("连续处理检查每步类型、预算、允许的操作和结构化终点", async () => {
  const packed = await binary.transform("中文", [{ op: "encodeText" }, { op: "compress", format: "gzip" }]);
  expectTypeOf(packed).toEqualTypeOf<Uint8Array>();
  await expect(binary.transform(packed, [
    { op: "decompress", format: "gzip", maxOutputBytes: 1 }, { op: "decodeText" },
  ])).rejects.toMatchObject(limit);
  await expect(binary.transform(packed, [])).rejects.toMatchObject(invalid);
  await expect(binary.transform(packed, Array(17).fill({ op: "base64Encode" }))).rejects.toMatchObject(limit);
  await expect(binary.transform(packed, [{ op: "encodeText" }])).rejects.toMatchObject(invalid);
  await expect(binary.transform("null", [{ op: "parseJson" }, { op: "encodeText" }])).rejects.toMatchObject(invalid);
  // @ts-expect-error 连续处理不允许调用其他宿主 API。
  await expect(binary.transform("https://example.test", [{ op: "http.fetch" }])).rejects.toMatchObject(invalid);
  await expect(binary.transform(new Uint8Array(6 * 1024 * 1024 + 1), [
    { op: "base64Encode" }, { op: "base64Decode" },
  ])).rejects.toMatchObject(limit);
});

it("批量清洗只解码一次，清理、折叠和裁剪选项独立", async () => {
  const values = [" <em>海贼</em>王 ", "Tom &amp; Jerry", "第一季&nbsp;完结", "a<br>b",
    "&lt;b&gt;&amp;amp;", "<script>ignored()</script>正文<style>p{}</style>", ""];
  expect(await dom.cleanTextBatch(values)).toEqual(["海贼王", "Tom & Jerry", "第一季 完结", "a b", "<b>&amp;", "正文", ""]);
  expect(await dom.cleanTextBatch(["<em>&lt;A&gt;</em>"], { decodeEntities: false })).toEqual(["&lt;A&gt;"]);
  expect(await dom.cleanTextBatch([" <b>x</b> &amp;  y "], {
    stripTags: false, normalizeWhitespace: false, trim: false,
  })).toEqual([" <b>x</b> &  y "]);
  expect(await dom.cleanTextBatch(["a<br>b"], { normalizeWhitespace: false })).toEqual(["a\nb"]);
  expect(await dom.cleanTextBatch([])).toEqual([]);
  await expect(dom.cleanTextBatch(Array(4097).fill(""))).rejects.toMatchObject(limit);
  // @ts-expect-error 非布尔值也要在运行时拒绝。
  await expect(dom.cleanTextBatch(["a"], { trim: "true" })).rejects.toMatchObject(invalid);
});

it("同一把密钥独立处理每一项，任意一项认证失败即拒绝整批明文", async () => {
  const a = { name: "AES-CBC", iv: new Uint8Array(16) } as const;
  const b = { name: "ChaCha20-Poly1305", nonce: new Uint8Array(12) } as const;
  const data = Uint8Array.of(9, 1, 2, 9).subarray(1, 3);
  const [x, y] = await crypto.encryptBatch(key, [{ cipher: a, data }, { cipher: b, data: new Uint8Array() }]);
  expect(x).toEqual(await crypto.encrypt(a, key, data));
  const packets = [{ cipher: a, data: x }, { cipher: b, data: y }];
  expect(await crypto.decryptBatch(key, packets)).toEqual([hex("0102"), new Uint8Array()]);
  y[0] ^= 1;
  await expect(crypto.decryptBatch(key, packets)).rejects.toMatchObject({ code: "CRYPTO_FAILED" });
  await expect(crypto.encryptBatch(key, [{ cipher: { ...a, iv: data }, data }])).rejects.toMatchObject(invalid);
  expect(await crypto.decryptBatch(key, [])).toEqual([]);
  await expect(crypto.decryptBatch(key, Array(4097).fill(packets[0]))).rejects.toMatchObject(limit);
});

it("RC4 旧协议批量解密和连续处理符合 RFC 6229 的首个密钥流向量", async () => {
  const cipher = { name: "RC4" } as const;
  const key = hex("0102030405");
  const data = hex("b2396305f03dc027ccc3524a0a1118a8");
  expect(await crypto.decryptBatch(key, [{ cipher, data }, { cipher, data }]))
    .toEqual([new Uint8Array(16), new Uint8Array(16)]);
  expect(await binary.transform(data, [{ op: "decrypt", cipher, key }])).toEqual(new Uint8Array(16));
});

const fields = {
  videos: { field: 1, type: "message", repeated: true, fields: {
    id: { field: 1, type: "uint64" }, title: { field: 2, type: "string" },
    score: { field: 3, type: "float" }, tags: { field: 4, type: "string", repeated: true },
  } },
  ids: { field: 2, type: "sint32", repeated: true },
  count: { field: 3, type: "uint32" },
} as const satisfies ProtoFields;

it("Protobuf 只返回指定字段，批量保序，兼容嵌套、packed、缺失字段和大整数", async () => {
  const first = hex("08ffffffffffffffffff011203e58aa81d0000c03f");
  const second = hex("0809");
  const raw = await protobuf.decodeRawBatch([second, new Uint8Array(), first]);
  expect(raw).toEqual([await protobuf.decodeRaw(second), [], await protobuf.decodeRaw(first)]);
  const data = await protobuf.encodeRaw([
    { field: 1, type: "bytes", value: first }, { field: 1, type: "bytes", value: second },
    { field: 2, type: "bytes", value: hex("0104") }, { field: 2, type: "varint", value: 5 },
    { field: 3, type: "varint", value: 1 }, { field: 3, type: "varint", value: 2 },
    { field: 5, type: "bytes", value: hex("ff") },
  ]);
  const result = await protobuf.extract(data, fields);
  expectTypeOf(result.videos[0].id).toEqualTypeOf<string | undefined>();
  expectTypeOf(result.videos[0].score).toEqualTypeOf<number | undefined>();
  expectTypeOf(result.videos[0].tags).toEqualTypeOf<string[]>();
  expect(result).toEqual({ videos: [{ id: "18446744073709551615", title: "动", score: 1.5, tags: [] },
    { id: "9", tags: [] }], ids: [-1, 2, -3], count: 2 });
  const decoded = await binary.transform(data, [{ op: "extract", fields }]);
  expectTypeOf(decoded).toEqualTypeOf<typeof result>();
  expect(decoded).toEqual(result);
  expect(await binary.transform(first, [{ op: "decodeRaw" }])).toEqual(raw[2]);
});

it("Protobuf 标量的符号、ZigZag 和 IEEE 754 编码与宿主一致", async () => {
  const data = hex("08ffffffffffffffffff0110ffffffffffffffffff01180321ffffffffffffffff2dffffffff31000000000000f83f380142020102");
  expect(await protobuf.extract(data, {
    a: { field: 1, type: "int32" }, b: { field: 2, type: "int64" }, c: { field: 3, type: "sint64" },
    d: { field: 4, type: "sfixed64" }, e: { field: 5, type: "sfixed32" }, f: { field: 6, type: "double" },
    g: { field: 7, type: "bool" }, h: { field: 8, type: "bytes" },
  })).toEqual({ a: -1, b: "-1", c: "-2", d: "-1", e: -1, f: 1.5, g: true, h: hex("0102") });
});

it("无效规则、畸形嵌套和超出整批字段预算均失败", async () => {
  const invalidRules: ProtoFields[] = [
    {}, { bad: { field: 0, type: "bytes" } },
    { first: { field: 1, type: "bytes" }, duplicate: { field: 1, type: "string" } },
  ];
  for (const rules of invalidRules) {
    await expect(protobuf.extract(new Uint8Array(), rules)).rejects.toMatchObject(invalid);
  }
  await expect(protobuf.extract(hex("0a01ff"), { title: { field: 1, type: "string" } })).rejects.toMatchObject(parse);
  await expect(protobuf.extract(hex("0a0108"), fields)).rejects.toMatchObject(parse);
  await expect(protobuf.extract(hex("1201ff"), fields)).rejects.toMatchObject(parse);
  await expect(protobuf.decodeRawBatch([hex("0801"), hex("08")])).rejects.toMatchObject(parse);
  await expect(protobuf.decodeRawBatch(Array(4097).fill(new Uint8Array()))).rejects.toMatchObject(limit);
  const full = await protobuf.encodeRaw(Array(16384).fill({ field: 1, type: "varint", value: 0 }));
  await expect(protobuf.decodeRawBatch([full, hex("0801")])).rejects.toMatchObject(limit);
  const wide = Object.fromEntries(Array.from({ length: 257 }, (_, i) => ["k" + i, { field: i + 1, type: "bool" as const }]));
  await expect(protobuf.extract(new Uint8Array(), wide)).rejects.toMatchObject(limit);
});
