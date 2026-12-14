import { constants, generateKeyPairSync, sign, verify } from "node:crypto";
import { crypto } from "@plugscape/sdk";
import { beforeEach, describe, expect, it } from "vitest";
import { createMockHost } from "../src/index";

beforeEach(() => {
  const host = createMockHost();
  return () => host.restore();
});

const data = Uint8Array.of(97, 98, 99);
const key = new Uint8Array(16);
const iv = new Uint8Array(16).fill(1);
const invalid = { code: "INVALID_ARGUMENT" };
const failed = { code: "CRYPTO_FAILED" };

it("HMAC-MD5 符合 RFC 2202，空密钥与未声明的算法会被拒绝", async () => {
  const mac = await crypto.hmac("MD5", new Uint8Array(16).fill(11), new TextEncoder().encode("Hi There"));
  expect(Buffer.from(mac).toString("hex")).toBe("9294727a3638bb1c13f48ef8158bfc9d");
  await expect(crypto.hmac("MD5", new Uint8Array(), data)).rejects.toMatchObject(invalid);
  // @ts-expect-error 模拟未使用 TypeScript 的插件，Node 支持的算法不一定在宿主协议内。
  await expect(crypto.hmac("sha224", key, data)).rejects.toMatchObject(invalid);
});

describe("AES 块填充", () => {
  it.each([
    ["zero", "fc13c208da14901ce7cc6bfd31b3c8b3", "d29999ea2b049ae79cb86ba27b1a5f55"],
    ["ansi-x923", "83ca89f9b1742a5b74dbb0b6b87ea829", "14b31882005d20abb353c4d8a2a6b825"],
    ["iso97971", "f46b81cd50f81d7d7bdadd05c2b0254e", "104bb3fe3a0545ba626af684d5f97c14"],
    ["pkcs7", "1de29a0fd42b9e73e72736c44fb71d72", "976a995f94cf4c1e24b6e2fb067e7a69"],
  ] as const)("%s 的密文与宿主测试向量一致", async (padding, cbc, ecb) => {
    for (const options of [{ name: "AES-CBC", iv, padding }, { name: "AES-ECB", padding }] as const) {
      const encrypted = await crypto.encrypt(options, key, data);
      expect(Buffer.from(encrypted).toString("hex")).toBe(options.name === "AES-CBC" ? cbc : ecb);
      expect(await crypto.decrypt(options, key, encrypted)).toEqual(data);
    }
  });

  it("整块、空输入、尾部零与跨块输入遵守各自的填充规则", async () => {
    for (const padding of ["zero", "ansi-x923", "iso97971", "pkcs7"] as const) {
      const options = { name: "AES-CBC", padding, iv } as const;
      for (const size of [0, 1, 15, 16, 17, 32]) {
        const message = new Uint8Array(size).fill(7);
        const encrypted = await crypto.encrypt(options, key, message);
        expect(encrypted.length).toBe(padding === "zero" ? Math.ceil(size / 16) * 16 : size + 16 - size % 16);
        expect(await crypto.decrypt(options, key, encrypted)).toEqual(message);
      }
      const trailing = Uint8Array.of(1, 0, 0);
      const cipher = await crypto.encrypt(options, key, trailing);
      expect(await crypto.decrypt(options, key, cipher)).toEqual(padding === "zero" ? Uint8Array.of(1) : trailing);
    }
    const zero = { name: "AES-ECB", padding: "zero" } as const;
    expect(await crypto.decrypt(zero, key, await crypto.encrypt(zero, key, key))).toHaveLength(0);
    expect(await crypto.encrypt({ name: "AES-ECB" }, key, data)).toEqual(
      await crypto.encrypt({ name: "AES-ECB", padding: "pkcs7" }, key, data),
    );
  });

  it("拒绝无效尾块、非整块密文和非块模式上的 padding", async () => {
    const raw = { name: "AES-ECB", padding: "none" } as const;
    const badZeros = new Uint8Array(16);
    badZeros.set([1, 2], 14);
    const badMarker = new Uint8Array(32);
    badMarker[15] = 0x80; // 若向前扫描超过一个块，会错误接受该标记。
    for (const [padding, plain] of [["iso97971", badMarker], ["ansi-x923", badZeros]] as const) {
      const options = { name: "AES-ECB", padding } as const;
      const malformed = await crypto.encrypt(raw, key, plain);
      await expect(crypto.decrypt(options, key, malformed)).rejects.toMatchObject(failed);
      await expect(crypto.decrypt(options, key, new Uint8Array())).rejects.toMatchObject(failed);
      await expect(crypto.decrypt(options, key, data)).rejects.toMatchObject(failed);
    }
    await expect(crypto.encrypt(raw, key, data)).rejects.toMatchObject(failed);
    // @ts-expect-error CTR 不接受 padding。
    await expect(crypto.encrypt({ name: "AES-CTR", counter: iv, padding: "zero" }, key, data)).rejects.toMatchObject(invalid);
  });
});

describe("RSA 密钥容器与运算填充", () => {
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const publicPem = publicKey.export({ format: "pem", type: "pkcs1" }).toString();
  const privatePem = privateKey.export({ format: "pem", type: "pkcs1" }).toString();
  const legacy = { padding: "pkcs1-v1_5" } as const;
  const pss = { padding: "pss", hash: "SHA-256" } as const;

  it("OAEP 保留旧调用并支持两种 PEM 和 DER 容器", async () => {
    for (const [pub, priv] of [
      [publicPem, privatePem],
      [publicKey.export({ format: "pem", type: "spki" }).toString(), privateKey.export({ format: "pem", type: "pkcs8" }).toString()],
      [publicKey.export({ format: "der", type: "spki" }), privateKey.export({ format: "der", type: "pkcs8" })],
      [publicKey.export({ format: "der", type: "pkcs1" }), privateKey.export({ format: "der", type: "pkcs1" })],
    ] as const) {
      const options = { hash: "SHA-256", label: Uint8Array.of(42) } as const;
      const encrypted = await crypto.rsaEncrypt(options, pub, data);
      expect(await crypto.rsaDecrypt({ ...options, padding: "oaep" }, priv, encrypted)).toEqual(data);
      await expect(crypto.rsaDecrypt({ hash: "SHA-256" }, priv, encrypted)).rejects.toMatchObject(failed);
    }
    await expect(crypto.rsaEncrypt({ hash: "SHA-256", mgf1Hash: "SHA-1" }, publicPem, data))
      .rejects.toMatchObject({ code: "CAPABILITY_MISSING" });
  });

  it("v1.5 使用独立解密入口，2048 位密钥最多加密 245 字节", async () => {
    const encrypted = await crypto.rsaEncrypt(legacy, publicPem, new Uint8Array(245));
    expect(encrypted).toHaveLength(256);
    await expect(crypto.rsaEncrypt(legacy, publicPem, new Uint8Array(246))).rejects.toMatchObject(failed);
    expect(await crypto.rsaDecryptPkcs1v15(privatePem, encrypted)).toEqual(new Uint8Array(245));
    await expect(crypto.rsaDecryptPkcs1v15(privatePem, encrypted.subarray(1))).rejects.toMatchObject(failed);
    await expect(crypto.rsaDecryptPkcs1v15(publicPem, encrypted)).rejects.toMatchObject(invalid);
    // @ts-expect-error rsaDecrypt 始终只允许 OAEP。
    await expect(crypto.rsaDecrypt(legacy, privatePem, encrypted)).rejects.toMatchObject(invalid);
    // @ts-expect-error 不混用 OAEP 参数。
    await expect(crypto.rsaEncrypt({ ...legacy, hash: "SHA-256" }, publicPem, data)).rejects.toMatchObject(invalid);
    await expect(crypto.rsaEncrypt(legacy, privatePem, data)).rejects.toMatchObject(invalid);
    for (const type of ["pkcs1", "pkcs8"] as const) {
      const privateDer = privateKey.export({ format: "der", type });
      expect(await crypto.rsaDecryptPkcs1v15(privateDer, encrypted)).toEqual(new Uint8Array(245));
      await expect(crypto.rsaEncrypt(legacy, privateDer, data)).rejects.toMatchObject(failed);
    }
    await expect(crypto.rsaSign(pss, publicPem, data)).rejects.toMatchObject(invalid);
    const other = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
    await expect(crypto.rsaSign(pss, other.privateKey.export({ format: "der", type: "pkcs8" }), data))
      .rejects.toMatchObject(failed);
  });

  it("两种签名都能与 node:crypto 互验，PSS 盐长度支持默认值和显式 0", async () => {
    for (const options of [{ ...legacy, hash: "SHA-256" }, pss, { ...pss, saltLength: 0 }, { ...pss, saltLength: 20 }] as const) {
      const params = options.padding === "pss"
        ? { padding: constants.RSA_PKCS1_PSS_PADDING, saltLength: "saltLength" in options ? options.saltLength : 32 }
        : { padding: constants.RSA_PKCS1_PADDING };
      const signature = await crypto.rsaSign(options, privatePem, data);
      expect(verify("sha256", data, { key: publicKey, ...params }, signature)).toBe(true);
      const external = sign("sha256", data, { key: privateKey, ...params });
      expect(await crypto.rsaVerify(options, publicPem, data, external)).toBe(true);
      expect(await crypto.rsaVerify(options, publicPem, new Uint8Array(), external)).toBe(false);
      expect(await crypto.rsaVerify(options, publicPem, data, external.subarray(1))).toBe(false);
      external[0] ^= 1;
      expect(await crypto.rsaVerify(options, publicPem, data, external)).toBe(false);
    }
    const zeroSalt = await crypto.rsaSign({ ...pss, saltLength: 0 }, privatePem, data);
    expect(await crypto.rsaVerify(pss, publicPem, data, zeroSalt)).toBe(false);
  });

  it("拒绝无效盐长度和不适用于签名的参数", async () => {
    for (const saltLength of [-1, 0.5, 223]) {
      await expect(crypto.rsaSign({ ...pss, saltLength }, privatePem, data)).rejects.toMatchObject(invalid);
    }
    // @ts-expect-error 只有 PSS 支持自定义盐长度。
    await expect(crypto.rsaSign({ ...legacy, hash: "SHA-256", saltLength: 0 }, privatePem, data)).rejects.toMatchObject(invalid);
    // @ts-expect-error 扩展 HMAC 不会开放 RSA-MD5。
    await expect(crypto.rsaSign({ ...pss, hash: "MD5" }, privatePem, data)).rejects.toMatchObject(invalid);
  });
});
