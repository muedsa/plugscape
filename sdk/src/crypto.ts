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
  /** RFC 8439。密钥 32 字节，nonce 12 字节，16 字节认证标签附在密文末尾。 */
  | { name: "ChaCha20-Poly1305"; nonce: Uint8Array; additionalData?: Uint8Array }
  | { name: "RC4" };

/** 批次内共用一把密钥，每项独立指定算法和 IV / nonce，按输入顺序返回。 */
export interface CipherBatchItem {
  cipher: CipherOptions;
  data: Uint8Array;
}

/** 插件自行管理的临时密钥。不要把私钥和共享秘密写入日志。 */
export interface EcdhKeyPair {
  /** P-256 固定 32 字节大端标量。 */
  privateKey: Uint8Array;
  /** SEC1 未压缩公钥，0x04 后跟各 32 字节的大端 X、Y 坐标。 */
  publicKey: Uint8Array;
}

export interface HkdfOptions {
  /** 派生结果长度，单位为字节。SHA-256 允许 0–8160。 */
  length: number;
  /** 缺省或为空时按 RFC 5869 使用全零盐。 */
  salt?: Uint8Array;
  /** 业务上下文，最多 1024 字节。不同用途应使用不同的 info。 */
  info?: Uint8Array;
}

export interface Pbkdf2Options {
  /** 协议指定的原始盐值，最多 65536 字节。新协议应使用随机盐。 */
  salt: Uint8Array;
  /** 正整数。迭代次数乘以所需摘要块数不能超过 2,000,000。 */
  iterations: number;
  /** 输出长度，单位为字节，允许 1–1024。 */
  length: number;
}

export interface RsaOaep {
  /** 省略时使用 OAEP。失败后不会尝试其他填充。 */
  padding?: "oaep";
  hash: Sha;
  /** 默认与 hash 相同。Node 测试宿主不支持单独指定不同的 MGF1 摘要。 */
  mgf1Hash?: Sha;
  label?: Uint8Array;
}

/** 旧协议公钥加密选用 PKCS#1 v1.5 时不接受 OAEP 参数。配套解密使用独立的 rsaDecryptPkcs1v15。 */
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
  /** 由宿主生成一对临时密钥，握手时只发送 publicKey。 */
  generateEcdhKeyPair(curve: "P-256"): Promise<EcdhKeyPair> {
    return callNative("crypto.generateEcdhKeyPair", [curve]);
  },
  /** 输入本方私钥和对方未压缩公钥。返回 32 字节共享秘密，应按协议继续派生工作密钥。 */
  ecdh(curve: "P-256", privateKey: Uint8Array, peerPublicKey: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.ecdh", [curve, privateKey, peerPublicKey]);
  },
  /** RFC 5869 的 Extract 与 Expand 两步，ikm 是原始密钥材料。 */
  hkdf(hash: "SHA-256", ikm: Uint8Array, options: HkdfOptions): Promise<Uint8Array> {
    return callNative("crypto.hkdf", [hash, ikm, options]);
  },
  /** RFC 8018 PBKDF2-HMAC。密码按原始字节处理，文本密码请先用协议指定的编码转换。 */
  pbkdf2(hash: Sha, password: Uint8Array, options: Pbkdf2Options): Promise<Uint8Array> {
    return callNative("crypto.pbkdf2", [hash, password, options]);
  },
  /** CBC、ECB 默认 PKCS#7。GCM 接受 12 字节 nonce 并返回密文拼接认证标签。 */
  encrypt(options: CipherOptions, key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.encrypt", [options, key, data]);
  },
  decrypt(options: CipherOptions, key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.decrypt", [options, key, data]);
  },
  /** 一次最多 4096 项。调用方必须保证同一密钥下的 nonce 不重复，包括不同批次之间。 */
  encryptBatch(key: Uint8Array, items: readonly CipherBatchItem[]): Promise<Uint8Array[]> {
    return callNative("crypto.encryptBatch", [key, items]);
  },
  /** 任一项解密或认证失败时拒绝整个批次，不返回部分明文。 */
  decryptBatch(key: Uint8Array, items: readonly CipherBatchItem[]): Promise<Uint8Array[]> {
    return callNative("crypto.decryptBatch", [key, items]);
  },
  /** 用 SPKI 或 PKCS#1 公钥加密短消息，支持 DER 字节或 PUBLIC KEY / RSA PUBLIC KEY PEM。 */
  rsaEncrypt(options: RsaOptions, publicKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaEncrypt", [options, publicKey, data]);
  },
  /** 仅解密 OAEP。私钥为未加密的 PKCS#8 或 PKCS#1，支持 DER 或 PRIVATE KEY / RSA PRIVATE KEY PEM。 */
  rsaDecrypt(options: RsaOaep, privateKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaDecrypt", [options, privateKey, data]);
  },
  /**
   * 仅用于旧协议的 RSAES-PKCS1-v1_5 私钥解密。每次传入一个与模长等长的密文块。
   * 不要把解密成功与否暴露给远端。部分提供者会对无效密文返回替代字节，仍需验证协议完整性。
   */
  rsaDecryptPkcs1v15(privateKey: Uint8Array | string, data: Uint8Array): Promise<Uint8Array> {
    return callNative("crypto.rsaDecryptPkcs1v15", [privateKey, data]);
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
