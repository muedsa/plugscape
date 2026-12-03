import { callNative } from "./internal/bridge.js";

export type Digest = "MD5" | "SHA-1" | "SHA-256" | "SHA-384" | "SHA-512";
export type Sha = Exclude<Digest, "MD5">;
export type Padding = "pkcs7" | "none";

export type CipherOptions =
  | { name: "AES-CBC"; iv: Uint8Array; padding?: Padding }
  | { name: "AES-ECB"; padding?: Padding }
  | { name: "AES-CTR"; counter: Uint8Array }
  | { name: "AES-GCM"; iv: Uint8Array; additionalData?: Uint8Array; tagBits?: 96 | 104 | 112 | 120 | 128 }
  | { name: "RC4" };

export interface RsaOaep {
  hash: Sha;
  /** 默认与 hash 相同，明确选择 MGF1 的摘要算法。 */
  mgf1Hash?: Sha;
  label?: Uint8Array;
}

/** 插件传入全部字节参数。MD5、SHA-1、ECB 和 RC4 供已有站点协议使用。 */
export const crypto = {
  digest(algorithm: Digest, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.digest", [algorithm, data]);
  },
  /** 按输入顺序返回结果。 */
  digestBatch(algorithm: Digest, inputs: readonly Uint8Array[]): Promise<Uint8Array[]> {
    return callNative("crypto.digestBatch", [algorithm, inputs]);
  },
  hmac(algorithm: Sha, key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.hmac", [algorithm, key, data]);
  },
  /** 生成 0 到 65,536 个随机字节。 */
  randomBytes(length: number): Promise<Uint8Array> {
    return callNative("crypto.randomBytes", [length]);
  },
  /** CBC、ECB 默认 PKCS#7。GCM 接受 12 字节 nonce 并返回密文拼接认证标签。 */
  encrypt(options: CipherOptions, key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.encrypt", [options, key, data]);
  },
  decrypt(options: CipherOptions, key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.decrypt", [options, key, data]);
  },
  /** 公钥为 SPKI DER 字节或 PUBLIC KEY PEM 文本。 */
  rsaEncrypt(options: RsaOaep, publicKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaEncrypt", [options, publicKey, data]);
  },
  /** 私钥为 PKCS#8 DER 字节或 PRIVATE KEY PEM 文本。 */
  rsaDecrypt(options: RsaOaep, privateKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaDecrypt", [options, privateKey, data]);
  },
};
