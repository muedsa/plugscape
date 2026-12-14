import {
  constants, createCipheriv, createDecipheriv, createECDH, createHash, createHmac, createPrivateKey,
  createPublicKey, hkdfSync, pbkdf2Sync, privateDecrypt, publicEncrypt, randomBytes, sign, verify, type CipherGCMTypes, type KeyObject,
} from "node:crypto";
import {
  brotliDecompressSync, crc32, deflateRawSync, deflateSync, gunzipSync, gzipSync,
  inflateRawSync, inflateSync,
} from "node:zlib";
import {
  Base64, SourceError, type Base64Options, type CipherOptions, type CookieInput, type PluginCookie, type Padding,
  type HkdfOptions, type TextEncoding, type WebSocketOptions,
} from "@plugscape/sdk";

import { MAX_BYTES, batch, binaryOperation, bytes, checkBridgeBudget, integerArg, invalid, objectArg } from "./binary.js";
import { parseHls } from "./hls.js";
import { cleanTextBatch, parseJson, transform } from "./processing.js";

export { MAX_BYTES };

/** Node 无同等实现的能力可用固定输入输出替换，例如 DOM 查询和带描述集的 Protobuf。 */
export type MockNativeHandlers = Record<string, (args: readonly unknown[]) => unknown>;

export type MockWebSocketEvent =
  | { type: "message"; data: string | Uint8Array }
  | { type: "close"; code: number; reason: string };

export interface MockWebSocket {
  /** 每次宿主拉取时才交付下一项。可抛出 SourceError 模拟连接中断。 */
  next(): MockWebSocketEvent | Promise<MockWebSocketEvent>;
  send?(data: string | Uint8Array): void | Promise<void>;
  close?(code: number, reason: string): void | Promise<void>;
}

export type MockWebSocketFactory = (url: string, options: WebSocketOptions) => MockWebSocket | Promise<MockWebSocket>;

interface SocketState {
  socket: MockWebSocket;
  closed: Promise<MockWebSocketEvent>;
  finish(code: number, reason: string): void;
}

/** 按宿主的拉取协议驱动测试端事件，主动关闭时唤醒等待中的 next。 */
export class MockSockets {
  private readonly sockets = new Map<number, SocketState>();
  private sequence = 0;

  constructor(private readonly factory?: MockWebSocketFactory) {}

  async dispatch(method: string, args: readonly unknown[]): Promise<unknown> {
    if (method === "ws.connect") {
      if (!this.factory) throw new SourceError("NETWORK", "mock host has no WebSocket handler");
      const socket = await this.factory(String(args[0]), (args[1] ?? {}) as WebSocketOptions);
      let finish!: SocketState["finish"];
      const closed = new Promise<MockWebSocketEvent>((resolve) => {
        finish = (code, reason) => resolve({ type: "close", code, reason });
      });
      const id = ++this.sequence;
      this.sockets.set(id, { socket, closed, finish });
      return id;
    }

    const id = Number(args[0]);
    const state = this.sockets.get(id);
    if (method === "ws.close") {
      if (!state) return null;
      // 与 NativeSockets.close 的参数规则一致，不替插件转换类型。
      const code = args[1] ?? 1000;
      if (typeof code !== "number") {
        throw new SourceError("INVALID_ARGUMENT", "code 必须是整数");
      }
      if (!Number.isInteger(code) || code < 1000 || code > 4999) {
        throw new SourceError("INVALID_ARGUMENT", "code 超出范围 1000..4999");
      }
      if ((code >= 1004 && code <= 1006) || (code >= 1015 && code <= 2999)) {
        throw new SourceError("INVALID_ARGUMENT", "WebSocket 关闭码为保留值");
      }

      const reason = args[2] ?? "";
      if (typeof reason !== "string") {
        throw new SourceError("INVALID_ARGUMENT", "reason 必须是字符串");
      }
      // JVM 将孤立的 UTF-16 代理项编码为单字节问号。u 标志按码点匹配，只命中孤立代理项。
      const reasonBytes = Buffer.byteLength(reason.replace(/[\ud800-\udfff]/gu, "?"), "utf8");
      if (reasonBytes > 123) {
        throw new SourceError("INVALID_ARGUMENT", "关闭原因超过 123 字节");
      }
      await state.socket.close?.(code, reason);
      state.finish(code, reason);
      this.sockets.delete(id);
      return state.closed;
    }
    if (!state) {
      if (method === "ws.next") return { type: "close", code: 1006, reason: "" };
      throw new SourceError("INVALID_ARGUMENT", "WebSocket 已关闭");
    }
    if (method === "ws.send") return state.socket.send?.(args[1] as string | Uint8Array);
    if (method === "ws.next") {
      try {
        const event = await Promise.race([state.closed, Promise.resolve().then(() => state.socket.next())]);
        if (event.type === "close") this.sockets.delete(id);
        return event;
      } catch (cause) {
        this.sockets.delete(id);
        throw cause;
      }
    }
    throw missing(method);
  }

  clear(): void {
    for (const state of this.sockets.values()) state.finish(1001, "mock host restored");
    this.sockets.clear();
  }
}

/** 每个 mock host 有独立 Cookie 仓库，保留同名 Cookie 的域和路径。 */
export class MockCookies {
  private readonly cookies = new Map<string, PluginCookie>();

  set(address: string, value: CookieInput | string): void {
    const url = new URL(address);
    const fields = typeof value === "string" ? parseSetCookie(value) : value;
    const domain = (fields.domain?.replace(/^\.+/, "") ?? url.hostname).toLowerCase();
    if (!domain || !domainMatches(url.hostname, domain) || (fields.secure && url.protocol !== "https:")) {
      throw new SourceError("INVALID_ARGUMENT", "Cookie 域名或安全属性与 URL 不匹配");
    }
    const path = fields.path ?? (url.pathname.slice(0, url.pathname.lastIndexOf("/")) || "/");
    const key = JSON.stringify([domain, path, fields.name]);
    const expiresAt = fields.expiresAt ?? null;
    if (expiresAt !== null && expiresAt <= Date.now()) {
      this.cookies.delete(key);
      return;
    }
    this.cookies.set(key, {
      name: fields.name, value: fields.value, domain, path, expiresAt,
      hostOnly: fields.domain === undefined, secure: fields.secure ?? false, httpOnly: fields.httpOnly ?? false,
    });
  }

  list(address: string): PluginCookie[] {
    const url = new URL(address);
    return [...this.cookies.values()].filter((cookie) =>
      (cookie.hostOnly ? cookie.domain === url.hostname : domainMatches(url.hostname, cookie.domain)) &&
      (!cookie.secure || url.protocol === "https:" || url.protocol === "wss:") &&
      (cookie.expiresAt === null || cookie.expiresAt > Date.now()) &&
      (url.pathname === cookie.path || url.pathname.startsWith(cookie.path.endsWith("/") ? cookie.path : cookie.path + "/")),
    ).sort((a, b) => b.path.length - a.path.length).map((cookie) => ({ ...cookie }));
  }

  dispatch(method: string, args: readonly unknown[]): unknown {
    if (method === "cookies.clear") {
      const count = [...this.cookies.values()].filter((cookie) => cookie.expiresAt === null || cookie.expiresAt > Date.now()).length;
      this.cookies.clear();
      return count;
    }
    const url = String(args[0]);
    if (method === "cookies.set") return this.set(url, args[1] as CookieInput | string);
    const cookies = this.list(url);
    if (method === "cookies.list") return cookies;
    if (method === "cookies.get") return cookies.find((cookie) => cookie.name === args[1]) ?? null;
    if (method === "cookies.header") return cookies.length ? cookies.map(toHeader).join("; ") : null;
    if (method === "cookies.remove") {
      const filter = args[1] as { name: string; domain?: string; path?: string };
      let count = 0;
      for (const cookie of cookies) {
        if (cookie.name === filter.name && (!filter.path || filter.path === cookie.path) &&
          (!filter.domain || filter.domain.replace(/^\.+/, "").toLowerCase() === cookie.domain)) {
          this.cookies.delete(JSON.stringify([cookie.domain, cookie.path, cookie.name]));
          count++;
        }
      }
      return count;
    }
    throw missing(method);
  }
}

export function toHeader(cookie: Pick<PluginCookie, "name" | "value">): string {
  return `${cookie.name}=${cookie.value}`;
}

function domainMatches(host: string, domain: string): boolean {
  return host === domain || host.endsWith("." + domain);
}

function parseSetCookie(header: string): CookieInput {
  const [pair, ...attributes] = header.split(";");
  const equals = pair.indexOf("=");
  if (equals < 1) throw new SourceError("INVALID_ARGUMENT", "Set-Cookie 格式无效");
  const options = new Map(attributes.map((attr) => {
    const index = attr.indexOf("=");
    return index === -1 ? [attr.trim().toLowerCase(), ""] : [attr.slice(0, index).trim().toLowerCase(), attr.slice(index + 1).trim()];
  }));
  const maxAge = options.get("max-age");
  const expiresAt = maxAge != null && /^-?\d+$/.test(maxAge)
    ? Date.now() + Number(maxAge) * 1000 : Date.parse(options.get("expires") ?? "");
  return {
    name: pair.slice(0, equals).trim(), value: pair.slice(equals + 1).trim(),
    domain: options.get("domain"), path: options.get("path"),
    secure: options.has("secure"), httpOnly: options.has("httponly"),
    expiresAt: Number.isFinite(expiresAt) ? expiresAt : undefined,
  };
}

export function missing(method: string): SourceError {
  return new SourceError("CAPABILITY_MISSING", `mock host requires a fixture for ${method}`);
}

function textEncoding(value: unknown): TextEncoding {
  return (value ?? "utf-8") as TextEncoding;
}

/** 这些运算用 Node 的实现，使测试能断言实际字节。平台差异可用同名 fixture 注入。 */
export function builtinNative(method: string, args: readonly unknown[]): unknown {
  checkBridgeBudget(args);
  const value = computeNative(method, args);
  checkBridgeBudget({ value });
  return value;
}

function computeNative(method: string, args: readonly unknown[]): unknown {
  if (method === "hls.parse") return parseHls(args[0], objectArg(args[1] ?? {}));
  if (method === "checksum.calculate") {
    const data = bytes(args[1]);
    if (args[0] === "CRC32") return crc32(data);
    if (args[0] !== "Adler32") invalid("校验算法应为 CRC32 或 Adler32");
    // RFC 1950，低位为字节累加值，高位为累加值之和。乘法保留无符号结果。
    let a = 1, b = 0;
    for (const value of data) {
      a = (a + value) % 65521;
      b = (b + a) % 65521;
    }
    return b * 65536 + a;
  }
  if (method === "json.parse") return parseJson(args[0], objectArg(args[1] ?? {}).largeInteger);
  if (method === "binary.transform") return transform(args[0], args[1], computeNative);
  if (method === "dom.cleanTextBatch") return cleanTextBatch(args[0], args[1]);
  if (method === "protobuf.encodeRaw" || method === "protobuf.decodeRaw" || method === "protobuf.decodeRawBatch" ||
      method === "protobuf.extract" || method.startsWith("bytes.")) {
    return binaryOperation(method, args);
  }
  if (method.startsWith("crypto.")) return crypto(method, args);
  if (method.startsWith("compression.")) return compression(method, args);
  if (method === "codec.encodeBase64" || method === "codec.decodeBase64") {
    return base64(method === "codec.encodeBase64", args);
  }
  const encoding = textEncoding(args[1]);
  const fatal = (args[2] as { fatal?: boolean } | null | undefined)?.fatal ?? false;
  if (method === "codec.decodeText") return decodeText(bytes(args[0]), encoding, fatal);
  if (method === "codec.encodeText") {
    const text = String(args[0]);
    const bufferEncoding = {
      "utf-8": "utf8", "utf-16le": "utf16le", "utf-16be": "utf16le", "us-ascii": "ascii", "iso-8859-1": "latin1",
    } as const;
    if (!Object.hasOwn(bufferEncoding, encoding)) throw missing(`${method} (${encoding})`);
    const output = Buffer.from(text, bufferEncoding[encoding as keyof typeof bufferEncoding]);
    if (encoding === "utf-16be") output.swap16();
    if (fatal && decodeText(output, encoding, true) !== text) throw new SourceError("PARSE", "数据与指定字符集不匹配");
    return new Uint8Array(output);
  }
  throw missing(method);
}

export function decodeText(data: Uint8Array, encoding: string, fatal = false, stripBom = false): string {
  const label = encoding.toLowerCase();
  if (label === "iso-8859-1" || label === "latin1") return Buffer.from(data).toString("latin1");
  if (label === "us-ascii") {
    if (fatal && data.some((byte) => byte >= 128)) throw new SourceError("PARSE", "数据与指定字符集不匹配");
    return Buffer.from(data).toString("latin1").replace(/[\u0080-\u00ff]/g, "\uFFFD");
  }
  try {
    return new TextDecoder(label, { fatal, ignoreBOM: !stripBom }).decode(data);
  } catch {
    throw new SourceError("PARSE", "数据与指定字符集不匹配");
  }
}

/** Node 的 Base64 解码默认跳过非法字符，并混用 URL 安全表。先按插件表转换，再核对规范编码。 */
function base64(encode: boolean, args: readonly unknown[]): string | Uint8Array {
  const alphabet = args[1] ?? Base64.STANDARD_ALPHABET;
  const options = (args[2] ?? {}) as Base64Options;
  const { padding, ignoreWhitespace } = options;
  if (typeof options !== "object" || Array.isArray(options) ||
      (padding != null && typeof padding !== "boolean") ||
      (ignoreWhitespace != null && typeof ignoreWhitespace !== "boolean")) {
    throw new SourceError("INVALID_ARGUMENT", "Base64 选项无效");
  }
  if (typeof alphabet !== "string" || alphabet.length < 64 || alphabet.length > 128) {
    throw new SourceError("INVALID_ARGUMENT", "Base64 字符表必须恰好包含 64 个字符");
  }
  const table = Array.from(alphabet);
  const whitespace = " \t\r\n\f";
  if (table.length !== 64 || new Set(table).size !== 64 || /[\ud800-\udfff]/u.test(alphabet) ||
      (padding !== false && alphabet.includes("=")) || (ignoreWhitespace && table.some(c => whitespace.includes(c)))) {
    throw new SourceError("INVALID_ARGUMENT", "Base64 字符表含有重复、无效或与选项冲突的字符");
  }
  const standard = Base64.STANDARD_ALPHABET;
  if (encode) {
    const data = bytes(args[0]);
    if (data.length > MAX_BYTES / 4 * 3) throw new SourceError("LIMIT_EXCEEDED", "Base64 编码结果超过 8 MiB");
    const encoded = Buffer.from(data.buffer, data.byteOffset, data.length).toString("base64");
    const text = padding === false ? encoded.replace(/=+$/, "") : encoded;
    if (alphabet === standard) return text;
    const result = text.replace(/[^=]/g, symbol => table[standard.indexOf(symbol)]);
    if (result.length > MAX_BYTES) throw new SourceError("LIMIT_EXCEEDED", "Base64 编码结果超过 8 MiB");
    return result;
  }
  const text = args[0];
  if (typeof text !== "string") throw new SourceError("INVALID_ARGUMENT", "text 必须是字符串");
  const reverse = new Map(table.map((symbol, index) => [symbol, standard.charCodeAt(index)]));
  if (padding !== false) reverse.set("=", 61);
  const normalized = Buffer.alloc(text.length);
  let count = 0;
  for (const symbol of text) {
    if (ignoreWhitespace && whitespace.includes(symbol)) continue;
    const ascii = reverse.get(symbol);
    if (ascii == null) throw new SourceError("PARSE", "Base64 数据包含表外字符");
    normalized[count++] = ascii;
  }
  const raw = normalized.toString("ascii", 0, count);
  const data = Buffer.from(raw, "base64");
  const canonical = data.toString("base64");
  // 回编码也能检查最后 1–2 字节未用的低位，避免把不同的非法字符串解成相同字节。
  if (raw !== canonical && (padding === true || raw !== canonical.replace(/=+$/, ""))) {
    throw new SourceError("PARSE", "Base64 数据与填充规则不匹配");
  }
  return new Uint8Array(data);
}

/** Node 接受的算法别名多于 App。测试时也只允许插件协议中的算法名。 */
function hashName(value: unknown, allowMd5: boolean): string {
  if (allowMd5 && value === "MD5") return value;
  if (value === "SHA-1" || value === "SHA-256" || value === "SHA-384" || value === "SHA-512") return value;
  throw new SourceError("INVALID_ARGUMENT", "不支持的摘要算法");
}

function crypto(method: string, args: readonly unknown[]): unknown {
  try {
    if (method === "crypto.digest") return new Uint8Array(createHash(hashName(args[0], true)).update(bytes(args[1])).digest());
    if (method === "crypto.digestBatch") {
      const hash = hashName(args[0], true);
      return (args[1] as unknown[]).map((input) => new Uint8Array(createHash(hash).update(bytes(input)).digest()));
    }
    if (method === "crypto.hmac") {
      const key = bytes(args[1]);
      if (key.length === 0) throw new SourceError("INVALID_ARGUMENT", "HMAC 密钥不能为空");
      return new Uint8Array(createHmac(hashName(args[0], true), key).update(bytes(args[2])).digest());
    }
    if (method === "crypto.randomBytes") {
      const length = Number(args[0]);
      if (!Number.isInteger(length) || length < 0 || length > 65_536) throw new SourceError("INVALID_ARGUMENT", "随机字节长度无效");
      return new Uint8Array(randomBytes(length));
    }
    if (method === "crypto.generateEcdhKeyPair" || method === "crypto.ecdh") {
      return ecdh(method === "crypto.generateEcdhKeyPair", args);
    }
    if (method === "crypto.pbkdf2") {
      const hash = hashName(args[0], false);
      const password = bytes(args[1]);
      const options = objectArg(args[2]);
      const salt = bytes(options.salt);
      if (salt.length > 65_536) throw new SourceError("LIMIT_EXCEEDED", "PBKDF2 盐超过 65536 字节");
      const iterations = integerArg(options.iterations, 1, 0x7fffffff);
      const length = integerArg(options.length, 1, 1024);
      const size = createHash(hash).digest().length;
      if (Math.ceil(length / size) * iterations > 2_000_000) {
        throw new SourceError("LIMIT_EXCEEDED", "PBKDF2 的 HMAC 总次数超过 2000000");
      }
      return new Uint8Array(pbkdf2Sync(password, salt, iterations, length, hash));
    }
    if (method === "crypto.hkdf") {
      const options = args[2] as HkdfOptions;
      if (args[0] !== "SHA-256" || !Number.isInteger(options?.length) || options.length < 0 || options.length > 8160) {
        throw new SourceError("INVALID_ARGUMENT", "HKDF 要求 SHA-256，长度应为 0 到 8160 字节");
      }
      const salt = bytes(options.salt ?? new Uint8Array());
      const info = bytes(options.info ?? new Uint8Array());
      if (info.length > 1024) throw new SourceError("INVALID_ARGUMENT", "HKDF info 不能超过 1024 字节");
      const ikm = bytes(args[1]);
      // OpenSSL 会拒绝派生零字节，宿主在完成参数校验后允许空结果。
      if (options.length === 0) return new Uint8Array();
      return new Uint8Array(hkdfSync("sha256", ikm, salt, info, options.length));
    }
    if (method === "crypto.encryptBatch" || method === "crypto.decryptBatch") {
      const key = bytes(args[0]);
      const operation = method === "crypto.encryptBatch" ? "crypto.encrypt" : "crypto.decrypt";
      return Array.from(batch(args[1]), item => {
        const { cipher, data } = objectArg(item);
        return crypto(operation, [cipher, key, data]);
      });
    }
    if (method === "crypto.encrypt" || method === "crypto.decrypt") {
      const options = objectArg(args[0]) as CipherOptions;
      const encrypt = method === "crypto.encrypt";
      const key = bytes(args[1]);
      const data = bytes(args[2]);
      if ("padding" in options && options.padding != null && options.name !== "AES-CBC" && options.name !== "AES-ECB") {
        throw new SourceError("INVALID_ARGUMENT", "只有 AES-CBC 和 AES-ECB 支持 padding");
      }
      if (options.name === "RC4") return rc4(key, data);
      if (options.name === "ChaCha20-Poly1305") return chacha(encrypt, options, key, data);
      return aes(encrypt, options, key, data);
    }
    if (method === "crypto.rsaDecryptPkcs1v15") {
      const key = rsaKey(args[0], false);
      const data = bytes(args[1]);
      if (data.length !== Math.ceil(key.asymmetricKeyDetails!.modulusLength! / 8)) {
        throw new SourceError("CRYPTO_FAILED", "加解密失败，请检查密钥、参数和数据");
      }
      try {
        return new Uint8Array(privateDecrypt({ key, padding: constants.RSA_PKCS1_PADDING }, data));
      } catch (error) {
        // 缺少隐式拒绝保护的 Node/OpenSSL 会禁用此算法。保持安全限制，可由插件测试注入 fixture。
        if ((error as NodeJS.ErrnoException).code === "ERR_INVALID_ARG_VALUE") throw missing(method);
        throw error;
      }
    }
    if (method === "crypto.rsaEncrypt" || method === "crypto.rsaDecrypt") {
      return rsaCipher(method, args);
    }
    if (method === "crypto.rsaSign" || method === "crypto.rsaVerify") {
      return rsaSignature(method === "crypto.rsaVerify", args);
    }
  } catch (cause) {
    if (cause instanceof SourceError) throw cause;
    throw new SourceError("CRYPTO_FAILED", "加解密失败，请检查密钥、参数和数据");
  }
  throw missing(method);
}

/** Node 导出的标量可能省略前导零，SDK 对 P-256 始终传递 32 字节大端值。 */
function ecdh(generate: boolean, args: readonly unknown[]) {
  if (args[0] !== "P-256") throw new SourceError("INVALID_ARGUMENT", "仅支持 P-256 曲线");
  const context = createECDH("prime256v1");
  if (generate) {
    const publicKey = new Uint8Array(context.generateKeys());
    const raw = context.getPrivateKey();
    const privateKey = new Uint8Array(32);
    privateKey.set(raw, 32 - raw.length);
    return { publicKey, privateKey };
  }
  const privateKey = bytes(args[1]);
  const peer = bytes(args[2]);
  if (privateKey.length !== 32 || peer.length !== 65 || peer[0] !== 4) {
    throw new SourceError("INVALID_ARGUMENT", "需要 32 字节私钥和 65 字节未压缩公钥");
  }
  try {
    context.setPrivateKey(privateKey);
    return new Uint8Array(context.computeSecret(peer));
  } catch {
    throw new SourceError("INVALID_ARGUMENT", "P-256 私钥或公钥点无效");
  }
}

type ChaChaOptions = Extract<CipherOptions, { name: "ChaCha20-Poly1305" }>;

function chacha(encrypt: boolean, options: ChaChaOptions, key: Uint8Array, data: Uint8Array): Uint8Array {
  const nonce = bytes(options.nonce);
  if (key.length !== 32 || nonce.length !== 12 || ("tagBits" in options && options.tagBits != null)) {
    throw new SourceError("INVALID_ARGUMENT", "ChaCha20-Poly1305 需要 32 字节密钥、12 字节 nonce 和固定标签长度");
  }
  const aad = bytes(options.additionalData ?? new Uint8Array());
  if (encrypt) {
    const cipher = createCipheriv("chacha20-poly1305", key, nonce, { authTagLength: 16 });
    cipher.setAAD(aad, { plaintextLength: data.length });
    return new Uint8Array(Buffer.concat([cipher.update(data), cipher.final(), cipher.getAuthTag()]));
  }
  if (data.length < 16) throw new SourceError("CRYPTO_FAILED", "加解密失败，请检查密钥、参数和数据");
  const decipher = createDecipheriv("chacha20-poly1305", key, nonce, { authTagLength: 16 });
  decipher.setAuthTag(data.subarray(-16));
  decipher.setAAD(aad, { plaintextLength: data.length - 16 });
  return new Uint8Array(Buffer.concat([decipher.update(data.subarray(0, -16)), decipher.final()]));
}

/** Node 默认未启用旧 OpenSSL 提供者。测试宿主按每条消息独立重置 RC4 状态，不改变进程配置。 */
function rc4(key: Uint8Array, data: Uint8Array): Uint8Array {
  if (!key.length || key.length > 256) invalid("RC4 密钥长度应为 1 到 256 字节");
  const state = Uint8Array.from({ length: 256 }, (_, index) => index);
  let j = 0;
  for (let i = 0; i < 256; i++) {
    j = (j + state[i] + key[i % key.length]) & 255;
    [state[i], state[j]] = [state[j], state[i]];
  }
  j = 0;
  return Uint8Array.from(data, (byte, offset) => {
    const i = (offset + 1) & 255;
    j = (j + state[i]) & 255;
    [state[i], state[j]] = [state[j], state[i]];
    return byte ^ state[(state[i] + state[j]) & 255];
  });
}

function aes(encrypt: boolean, options: Exclude<CipherOptions, ChaChaOptions | { name: "RC4" }>, key: Uint8Array, data: Uint8Array): Uint8Array {
  if (![16, 24, 32].includes(key.length)) throw new SourceError("INVALID_ARGUMENT", "AES 密钥长度应为 16、24 或 32 字节");
  if (!["AES-ECB", "AES-CBC", "AES-CTR", "AES-GCM"].includes(options.name)) invalid("不支持的加密算法");
  if (options.name !== "AES-ECB") {
    const iv = bytes(options.name === "AES-CTR" ? options.counter : options.iv);
    if (iv.length !== (options.name === "AES-GCM" ? 12 : 16)) invalid("AES 的 IV 或计数器长度错误");
  }
  const algorithm = `aes-${key.length * 8}-${options.name.slice(4).toLowerCase()}`;
  if (options.name === "AES-GCM") {
    const authTagLength = (options.tagBits ?? 128) / 8;
    if (!Number.isInteger(authTagLength) || authTagLength < 12 || authTagLength > 16) invalid("GCM 标签长度错误");
    if (!encrypt && data.length < authTagLength) throw new SourceError("CRYPTO_FAILED", "认证标签缺失");
    const mode = algorithm as CipherGCMTypes;
    if (encrypt) {
      const cipher = createCipheriv(mode, key, options.iv, { authTagLength });
      if (options.additionalData) cipher.setAAD(options.additionalData);
      return new Uint8Array(Buffer.concat([cipher.update(data), cipher.final(), cipher.getAuthTag()]));
    }
    const decipher = createDecipheriv(mode, key, options.iv, { authTagLength });
    if (options.additionalData) decipher.setAAD(options.additionalData);
    decipher.setAuthTag(data.subarray(-authTagLength));
    return new Uint8Array(Buffer.concat([decipher.update(data.subarray(0, -authTagLength)), decipher.final()]));
  }
  const iv = options.name === "AES-ECB" ? null : options.name === "AES-CTR" ? options.counter : options.iv;
  const padding = options.name === "AES-CTR" ? "none" : options.padding ?? "pkcs7";
  if (!["pkcs7", "none", "zero", "ansi-x923", "iso97971"].includes(padding)) {
    throw new SourceError("INVALID_ARGUMENT", "不支持的 AES 填充方式");
  }
  const cipher = encrypt ? createCipheriv(algorithm, key, iv) : createDecipheriv(algorithm, key, iv);
  cipher.setAutoPadding(padding === "pkcs7");
  const input = encrypt ? padBlocks(data, padding) : data;
  const output = new Uint8Array(Buffer.concat([cipher.update(input), cipher.final()]));
  return encrypt ? output : unpadBlocks(output, padding);
}

/** OpenSSL 负责 PKCS#7 和块对齐检查。只在兼容协议需要时复制并填充明文。 */
function padBlocks(data: Uint8Array, padding: Padding): Uint8Array {
  const count = 16 - data.length % 16;
  if (padding === "none" || padding === "pkcs7" || (padding === "zero" && count === 16)) return data;
  const result = new Uint8Array(data.length + count);
  result.set(data);
  if (padding === "ansi-x923") result[result.length - 1] = count;
  if (padding === "iso97971") result[data.length] = 0x80;
  return result;
}

function unpadBlocks(data: Uint8Array, padding: Padding): Uint8Array {
  if (padding === "pkcs7" || padding === "none") return data;
  if (padding === "ansi-x923") {
    const count = data[data.length - 1];
    if (count >= 1 && count <= 16 && data.subarray(-count, -1).every((byte) => byte === 0)) {
      return data.slice(0, -count);
    }
  } else {
    let end = data.length;
    const start = padding === "zero" ? 0 : data.length - 16;
    while (end > start && data[end - 1] === 0) end--;
    if (padding === "zero") return data.slice(0, end);
    if (end > start && data[end - 1] === 0x80) return data.slice(0, end - 1);
  }
  throw new SourceError("CRYPTO_FAILED", "加解密失败，请检查密钥、参数和数据");
}

/** createPublicKey 也能从私钥导出公钥。显式验证容器方向，避免测试通过后 App 拒绝相同输入。 */
function rsaKey(input: unknown, isPublic: boolean): KeyObject {
  let key: KeyObject;
  if (typeof input === "string") {
    const text = input.trim();
    const label = isPublic ? "PUBLIC KEY" : "PRIVATE KEY";
    const type = text.startsWith(`-----BEGIN RSA ${label}-----`) ? `RSA ${label}` : label;
    const start = `-----BEGIN ${type}-----`;
    const end = `-----END ${type}-----`;
    if (!text.startsWith(start) || !text.endsWith(end)) {
      throw new SourceError("INVALID_ARGUMENT", `需要 ${label} 或 RSA ${label} 格式的 PEM`);
    }
    const body = text.slice(start.length, -end.length).replace(/\s/g, "");
    if (!/^[A-Za-z0-9+/]*={0,2}$/.test(body) || body.length % 4 === 1) {
      throw new SourceError("INVALID_ARGUMENT", "PEM 字节编码无效");
    }
    const pem = [start, body, end].join("\n");
    key = isPublic ? createPublicKey(pem) : createPrivateKey(pem);
  } else {
    const der = Buffer.from(bytes(input));
    try {
      key = isPublic ? createPublicKey({ key: der, format: "der", type: "spki" })
        : createPrivateKey({ key: der, format: "der", type: "pkcs8" });
    } catch {
      const options = { key: der, format: "der", type: "pkcs1" } as const;
      key = isPublic ? createPublicKey(options) : createPrivateKey(options);
      // Node 即使收到 type: "pkcs1" 也能读取私钥并提取公钥。合法 PKCS#1 公钥的 DER 应与导出结果完全相同。
      if (isPublic && !key.export({ format: "der", type: "pkcs1" }).equals(der)) {
        throw new SourceError("CRYPTO_FAILED", "需要 RSA 公钥");
      }
    }
  }
  if (key.asymmetricKeyType !== "rsa") throw new SourceError("CRYPTO_FAILED", "需要 RSA 密钥");
  return key;
}

function rsaCipher(method: string, args: readonly unknown[]): Uint8Array {
  const options = args[0] as Record<string, unknown>;
  const encrypt = method === "crypto.rsaEncrypt";
  const data = bytes(args[2]);
  if (options.saltLength != null) throw new SourceError("INVALID_ARGUMENT", "RSA 加解密不接受签名盐长度");
  if (options.padding === "pkcs1-v1_5") {
    if (!encrypt) throw new SourceError("INVALID_ARGUMENT", "rsaDecrypt 仅支持 OAEP");
    if (options.hash != null || options.mgf1Hash != null || options.label != null) {
      throw new SourceError("INVALID_ARGUMENT", "PKCS#1 v1.5 加密不接受 OAEP 参数");
    }
    return new Uint8Array(publicEncrypt({ key: rsaKey(args[1], true), padding: constants.RSA_PKCS1_PADDING }, data));
  }
  if (options.padding != null && options.padding !== "oaep") {
    throw new SourceError("INVALID_ARGUMENT", "不支持的 RSA 加密填充方式");
  }
  const hash = hashName(options.hash, false);
  // Node 只提供 oaepHash。显式报错便于注入 fixture，避免悄悄忽略插件指定的独立摘要。
  if (options.mgf1Hash != null && hashName(options.mgf1Hash, false) !== hash) throw missing(`${method} (MGF1)`);
  const params = {
    key: rsaKey(args[1], encrypt), padding: constants.RSA_PKCS1_OAEP_PADDING,
    oaepHash: hash, oaepLabel: options.label == null ? undefined : bytes(options.label),
  };
  return new Uint8Array(encrypt ? publicEncrypt(params, data) : privateDecrypt(params, data));
}

function rsaSignature(check: boolean, args: readonly unknown[]): Uint8Array | boolean {
  const options = args[0] as Record<string, unknown>;
  if (options.mgf1Hash != null || options.label != null) throw new SourceError("INVALID_ARGUMENT", "RSA 签名不接受 OAEP 参数");
  const hash = hashName(options.hash, false);
  const data = bytes(args[2]);
  const key = rsaKey(args[1], check);
  const bits = key.asymmetricKeyDetails!.modulusLength!;
  let params;
  if (options.padding === "pss") {
    // Node 默认使用最大盐长签名，并在验签时自动探测。两处都要明确指定 SDK 的盐长。
    const digestBytes = createHash(hash).digest().length;
    const saltLength = options.saltLength ?? digestBytes;
    const maxSalt = Math.ceil((bits - 1) / 8) - digestBytes - 2;
    if (typeof saltLength !== "number" || !Number.isInteger(saltLength) || saltLength < 0 || saltLength > maxSalt) {
      throw new SourceError("INVALID_ARGUMENT", "saltLength 超出范围");
    }
    params = { key, padding: constants.RSA_PKCS1_PSS_PADDING, saltLength };
  } else if (options.padding === "pkcs1-v1_5") {
    if (options.saltLength != null) throw new SourceError("INVALID_ARGUMENT", "只有 PSS 支持 saltLength");
    params = { key, padding: constants.RSA_PKCS1_PADDING };
  } else {
    throw new SourceError("INVALID_ARGUMENT", "不支持的 RSA 签名填充方式");
  }
  if (!check) return new Uint8Array(sign(hash, data, params));
  const signature = bytes(args[3]);
  return signature.length === Math.ceil(bits / 8) && verify(hash, data, params, signature);
}

function compression(method: string, args: readonly unknown[]): Uint8Array {
  const format = String(args[0]);
  const data = bytes(args[1]);
  const options = (args[2] ?? {}) as { level?: number; maxOutputBytes?: number };
  const limit = method === "compression.compress" ? MAX_BYTES : options.maxOutputBytes ?? MAX_BYTES;
  if (!Number.isInteger(limit) || limit < 0 || limit > MAX_BYTES) throw new SourceError("INVALID_ARGUMENT", "输出字节限制无效");
  const settings = { level: options.level, maxOutputLength: Math.max(1, limit) };
  if (method === "compression.compress" && options.level != null &&
      (!Number.isInteger(options.level) || options.level < 0 || options.level > 9)) invalid("压缩等级应在 0–9 之间");
  const compress = { gzip: gzipSync, zlib: deflateSync, "deflate-raw": deflateRawSync };
  const decompress = { gzip: gunzipSync, zlib: inflateSync, "deflate-raw": inflateRawSync, brotli: brotliDecompressSync };
  const formats = method === "compression.compress" ? compress : decompress;
  if (!Object.hasOwn(formats, format)) throw new SourceError("INVALID_ARGUMENT", "不支持的压缩格式");
  try {
    const result = formats[format as keyof typeof formats](data, settings);
    if (result.length > limit) throw new SourceError("LIMIT_EXCEEDED", "压缩或解压结果超过限制");
    return new Uint8Array(result);
  } catch (cause) {
    if (cause instanceof SourceError) throw cause;
    if ((cause as NodeJS.ErrnoException)?.code === "ERR_BUFFER_TOO_LARGE") {
      throw new SourceError("LIMIT_EXCEEDED", "压缩或解压结果超过限制");
    }
    throw new SourceError("PARSE", "压缩数据不完整或格式不符");
  }
}
