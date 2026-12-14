import { callNative } from "./internal/bridge.js";

export type Digest = "MD5" | "SHA-1" | "SHA-256" | "SHA-384" | "SHA-512";
export type Sha = Exclude<Digest, "MD5">;

/**
 * 仅适用于 AES-CBC / AES-ECB，默认 pkcs7。none 要求输入按 16 字节对齐。
 * zero 仅补到块边界，解密会移除所有末尾零字节，不能用于需要保留这些字节的数据。
 * ansi-x923 使用零字节和末尾长度，iso97971 使用 0x80 后补零，两者对齐时仍补一块。
 */
export type Padding = "pkcs7" | "none" | "zero" | "ansi-x923" | "iso97971";

export type CipherOptions =
  | { name: "AES-CBC"; iv: Uint8Array; padding?: Padding }
  | { name: "AES-ECB"; padding?: Padding }
  | { name: "AES-CTR"; counter: Uint8Array }
  | { name: "AES-GCM"; iv: Uint8Array; additionalData?: Uint8Array; tagBits?: 96 | 104 | 112 | 120 | 128 }
  | { name: "RC4" };

export interface RsaOaep {
  /** 省略时使用 OAEP。失败后不会尝试其他填充。 */
  padding?: "oaep";
  hash: Sha;
  /** 默认与 hash 相同。Node 测试宿主不支持单独指定不同的 MGF1 摘要。 */
  mgf1Hash?: Sha;
  label?: Uint8Array;
}

/** PKCS#1 v1.5 仅供旧协议公钥加密，不接受 OAEP 的摘要与标签参数。 */
export type RsaOptions =
  | RsaOaep
  | { padding: "pkcs1-v1_5"; hash?: never; mgf1Hash?: never; label?: never };

/** 对原始消息签名或验签。PSS 的 MGF1 使用同一摘要，盐长度以字节计，默认等于摘要长度。 */
export type RsaSignatureOptions =
  | { padding: "pkcs1-v1_5"; hash: Sha; saltLength?: never }
  | { padding: "pss"; hash: Sha; saltLength?: number };

/** 插件传入全部字节参数。MD5、SHA-1、ECB 和 RC4 供已有站点协议使用。 */
export const crypto = {
  digest(algorithm: Digest, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.digest", [algorithm, data]);
  },
  /** 按输入顺序返回结果。 */
  digestBatch(algorithm: Digest, inputs: readonly Uint8Array[]): Promise<Uint8Array[]> {
    return callNative("crypto.digestBatch", [algorithm, inputs]);
  },
  /** 密钥非空。HMAC-MD5 仅用于兼容已有协议。 */
  hmac(algorithm: Digest, key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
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
  /** 用 SPKI 或 PKCS#1 公钥加密短消息，支持 DER 字节或 PUBLIC KEY / RSA PUBLIC KEY PEM。 */
  rsaEncrypt(options: RsaOptions, publicKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaEncrypt", [options, publicKey, data]);
  },
  /** 仅解密 OAEP。私钥为未加密的 PKCS#8 或 PKCS#1，支持 DER 或 PRIVATE KEY / RSA PRIVATE KEY PEM。 */
  rsaDecrypt(options: RsaOaep, privateKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaDecrypt", [options, privateKey, data]);
  },
  /** 使用与 rsaDecrypt 相同格式的私钥。宿主计算摘要，传入原始消息即可。 */
  rsaSign(options: RsaSignatureOptions, privateKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaSign", [options, privateKey, data]);
  },
  /** 使用与 rsaEncrypt 相同格式的公钥。签名不匹配返回 false，参数或密钥错误会拒绝 Promise。 */
  rsaVerify(
    options: RsaSignatureOptions,
    publicKey: Uint8Array | string,
    data: Uint8Array,
    signature: Uint8Array,
  ): Promise<boolean> {
    return callNative("crypto.rsaVerify", [options, publicKey, data, signature]);
  },
};
