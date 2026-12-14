import { bytes, crypto, protobuf, type ProtoRawField } from "@plugscape/sdk";
import { beforeEach, describe, expect, it } from "vitest";
import { createMockHost } from "../src/index";

beforeEach(() => {
  const host = createMockHost();
  return () => host.restore();
});

const invalid = { code: "INVALID_ARGUMENT" };
const failed = { code: "CRYPTO_FAILED" };
const limit = { code: "LIMIT_EXCEEDED" };
const hex = (value: string) => new Uint8Array(Buffer.from(value, "hex"));

it("P-256 双方得到相同的共享秘密，标量和坐标按固定宽度大端编码", async () => {
  const a = await crypto.generateEcdhKeyPair("P-256");
  const b = await crypto.generateEcdhKeyPair("P-256");
  expect(a.privateKey).toHaveLength(32);
  expect(a.publicKey).toHaveLength(65);
  expect(a.publicKey[0]).toBe(4);
  expect(await crypto.ecdh("P-256", a.privateKey, b.publicKey))
    .toEqual(await crypto.ecdh("P-256", b.privateKey, a.publicKey));

  // 与宿主测试使用同一个前导零向量，避免某一端把横坐标转换成无固定长度的整数。
  const one = new Uint8Array(32);
  one[31] = 1;
  const x = "005543894af3d00ed7d740abdbd75c96b06877b787db5f70eea78b90a8d7c00a";
  const peer = hex("04" + x + "bb4c85a3d8ea29efaafa24406912dd84d5b14dc32bf656ef6c6bd58a5d943f92");
  expect(await crypto.ecdh("P-256", one, peer)).toEqual(hex(x));
  await expect(crypto.ecdh("P-256", new Uint8Array(32), peer)).rejects.toMatchObject(invalid);
  await expect(crypto.ecdh("P-256", one, peer.subarray(1))).rejects.toMatchObject(invalid);
  await expect(crypto.ecdh("P-256", one, new Uint8Array(65).fill(4))).rejects.toMatchObject(invalid);
  // @ts-expect-error 普通 JS 也必须拒绝其他曲线。
  await expect(crypto.generateEcdhKeyPair("P-384")).rejects.toMatchObject(invalid);
});

it("HKDF 对齐 RFC 5869 A.1、空盐、零长度与最大块序号", async () => {
  const ikm = new Uint8Array(22).fill(11);
  const output = await crypto.hkdf("SHA-256", ikm, {
    length: 42, salt: hex("000102030405060708090a0b0c"), info: hex("f0f1f2f3f4f5f6f7f8f9"),
  });
  expect(output).toEqual(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"));
  expect(await crypto.hkdf("SHA-256", ikm, { length: 0 })).toHaveLength(0);
  const full = await crypto.hkdf("SHA-256", ikm, { length: 8160 });
  expect(full).toHaveLength(8160);
  expect(await crypto.hkdf("SHA-256", ikm, { length: 32, salt: new Uint8Array() })).toEqual(full.slice(0, 32));
  for (const length of [-1, 1.2, 8161]) {
    await expect(crypto.hkdf("SHA-256", ikm, { length })).rejects.toMatchObject(invalid);
  }
  await expect(crypto.hkdf("SHA-256", ikm, { length: 0, info: new Uint8Array(1025) })).rejects.toMatchObject(invalid);
});

it("ChaCha20-Poly1305 按 RFC 8439 2.8.2 追加标签，拒绝篡改和错误参数", async () => {
  const key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f");
  const options = {
    name: "ChaCha20-Poly1305", nonce: hex("070000004041424344454647"),
    additionalData: hex("50515253c0c1c2c3c4c5c6c7"),
  } as const;
  const data = new TextEncoder().encode(
    "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.",
  );
  const sealed = await crypto.encrypt(options, key, data);
  expect(sealed).toEqual(hex(
    "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6" +
    "3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36" +
    "92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
    "3ff4def08e4b7a9de576d26586cec64b61161ae10b594f09e26a7e902ecbd0600691",
  ));
  expect(await crypto.decrypt(options, key, sealed)).toEqual(data);
  await expect(crypto.decrypt({ ...options, additionalData: undefined }, key, sealed)).rejects.toMatchObject(failed);
  sealed[sealed.length - 1] ^= 1;
  await expect(crypto.decrypt(options, key, sealed)).rejects.toMatchObject(failed);
  await expect(crypto.decrypt(options, key, sealed.subarray(0, 15))).rejects.toMatchObject(failed);
  await expect(crypto.encrypt(options, key.subarray(1), data)).rejects.toMatchObject(invalid);
  await expect(crypto.encrypt({ ...options, nonce: new Uint8Array(24) }, key, data)).rejects.toMatchObject(invalid);
  // @ts-expect-error 标签固定为 16 字节，不接受 GCM 的 tagBits。
  await expect(crypto.encrypt({ ...options, tagBits: 96 }, key, data)).rejects.toMatchObject(invalid);
  const emptyOptions = { name: "ChaCha20-Poly1305", nonce: new Uint8Array(12) } as const;
  const tag = await crypto.encrypt(emptyOptions, key, new Uint8Array());
  expect(tag).toHaveLength(16);
  expect(await crypto.decrypt(emptyOptions, key, tag)).toHaveLength(0);
});

it("字节操作只读取视图，不修改源数组，按目标位置定义置换顺序", async () => {
  const view = Uint8Array.of(9, 1, 2, 3, 4, 5, 6, 9).subarray(1, 7);
  const mixed = await bytes.permuteBlocks(view, [2, 0, 1]);
  expect(mixed).toEqual(hex("030102060405"));
  const joined = await bytes.concat([view.subarray(0, 2), mixed.subarray(3)]);
  expect(joined).toEqual(hex("0102060405"));
  expect(await bytes.xor(joined, Uint8Array.of(255, 1))).toEqual(hex("fe03f905fa"));
  expect(view).toEqual(hex("010203040506"));
  expect(await bytes.concat([])).toHaveLength(0);
  await expect(bytes.concat(new Array<Uint8Array>(1))).rejects.toMatchObject(invalid);
  await expect(bytes.permuteBlocks(view, new Array<number>(2))).rejects.toMatchObject(invalid);
  await expect(bytes.xor(view, new Uint8Array())).rejects.toMatchObject(invalid);
  for (const order of [[], [0, 1, 1], [0, 1, 2, 3], [-1, 1], [1, 2]]) {
    await expect(bytes.permuteBlocks(view, order)).rejects.toMatchObject(invalid);
  }
  await expect(bytes.concat([new Uint8Array(8 * 1024 * 1024), view])).rejects.toMatchObject(limit);
});

it("字节预算累计同一次调用内的每个视图、密钥和嵌套字段", async () => {
  const half = new Uint8Array(4 * 1024 * 1024);
  await expect(crypto.hkdf("SHA-256", half, { length: 32, salt: half })).rejects.toMatchObject(limit);
  await expect(crypto.encrypt({
    name: "ChaCha20-Poly1305", nonce: new Uint8Array(12), additionalData: half,
  }, new Uint8Array(32), half)).rejects.toMatchObject(limit);
  await expect(bytes.concat(Array<Uint8Array>(100_000).fill(new Uint8Array()))).rejects.toMatchObject(limit);
});

describe("不依赖描述集的 Protobuf", () => {
  it("保留重复字段和顺序，按小端序处理定宽字段，64 位值无损往返", async () => {
    const fields: ProtoRawField[] = [
      { field: 1, type: "varint", value: 150 },
      { field: 3, type: "bytes", value: hex("0102060405") },
      { field: 1, type: "varint", value: "18446744073709551615" },
      { field: 2, type: "fixed32", value: 4294967295 },
      { field: 4, type: "fixed64", value: "9007199254740992" },
    ];
    const data = hex("0896011a05010206040508ffffffffffffffffff0115ffffffff210000000000002000");
    expect(await protobuf.encodeRaw(fields)).toEqual(data);
    const view = (await bytes.concat([Uint8Array.of(0), data])).subarray(1);
    const decoded = await protobuf.decodeRaw(view);
    view.fill(0);
    expect(decoded).toEqual(fields);
    const max: ProtoRawField = { field: 536870911, type: "fixed64", value: "18446744073709551615" };
    expect(await protobuf.decodeRaw(await protobuf.encodeRaw([max]))).toEqual([max]);
    expect(await protobuf.decodeRaw(hex("0a00"))).toEqual([{ field: 1, type: "bytes", value: new Uint8Array() }]);
    expect(await protobuf.decodeRaw(new Uint8Array())).toEqual([]);
  });

  it("拒绝字段号越界、不安全整数、截断消息、过长 varint 和不支持的 wire type", async () => {
    for (const value of [-1, 1.2, 9007199254740992, "+1", "0xff", "18446744073709551616"]) {
      await expect(protobuf.encodeRaw([{ field: 1, type: "varint", value }])).rejects.toMatchObject(invalid);
    }
    for (const field of [0, 1.1, 536870912]) {
      await expect(protobuf.encodeRaw([{ field, type: "fixed32", value: 1 }])).rejects.toMatchObject(invalid);
    }
    await expect(protobuf.encodeRaw([{ field: 1, type: "fixed32", value: 4294967296 }])).rejects.toMatchObject(invalid);
    for (const data of ["00", "0b", "0c", "0e", "0f", "808080801000", "0880", "09ff", "0dffffff",
      "0a0200", "0a8080808010", "08ffffffffffffffffff02", "088080808080808080808000"]) {
      await expect(protobuf.decodeRaw(hex(data))).rejects.toMatchObject({ code: "PARSE" });
    }
  });

  it("每次最多处理 16384 项，编码时计入字段头开销", async () => {
    const fields = Array<ProtoRawField>(16384).fill({ field: 1, type: "varint", value: 0 });
    const encoded = await protobuf.encodeRaw(fields);
    expect(await protobuf.decodeRaw(encoded)).toHaveLength(fields.length);
    await expect(protobuf.encodeRaw([...fields, fields[0]])).rejects.toMatchObject(limit);
    await expect(protobuf.decodeRaw(await bytes.concat([encoded, hex("0800")]))).rejects.toMatchObject(limit);
    const full = new Uint8Array(8 * 1024 * 1024);
    await expect(protobuf.encodeRaw([{ field: 1, type: "bytes", value: full }])).rejects.toMatchObject(limit);
  });
});
