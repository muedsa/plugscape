import {
  constants, createCipheriv, createDecipheriv, createHash, createHmac, createPrivateKey,
  createPublicKey, privateDecrypt, publicEncrypt, randomBytes, type CipherGCMTypes,
} from "node:crypto";
import {
  brotliDecompressSync, deflateRawSync, deflateSync, gunzipSync, gzipSync,
  inflateRawSync, inflateSync,
} from "node:zlib";
import {
  SourceError, type CipherOptions, type CookieInput, type PluginCookie, type RsaOaep,
  type TextEncoding, type WebSocketOptions,
} from "@plugscape/sdk";

export const MAX_BYTES = 8 * 1024 * 1024;

/** Node 无同等实现的能力可用固定输入输出替换，例如 DOM 查询和 Protobuf。 */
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

function bytes(value: unknown): Uint8Array {
  if (!(value instanceof Uint8Array)) throw new SourceError("INVALID_ARGUMENT", "需要 Uint8Array");
  if (value.byteLength > MAX_BYTES) throw new SourceError("LIMIT_EXCEEDED", "输入超过 8 MiB");
  return value;
}

function textEncoding(value: unknown): TextEncoding {
  return (value ?? "utf-8") as TextEncoding;
}

/** 这些运算用 Node 的实现，使测试能断言实际字节。平台差异可用同名 fixture 注入。 */
export function builtinNative(method: string, args: readonly unknown[]): unknown {
  if (method.startsWith("crypto.")) return crypto(method, args);
  if (method.startsWith("compression.")) return compression(method, args);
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

function crypto(method: string, args: readonly unknown[]): unknown {
  try {
    if (method === "crypto.digest") return new Uint8Array(createHash(String(args[0])).update(bytes(args[1])).digest());
    if (method === "crypto.digestBatch") {
      return (args[1] as unknown[]).map((input) => new Uint8Array(createHash(String(args[0])).update(bytes(input)).digest()));
    }
    if (method === "crypto.hmac") return new Uint8Array(createHmac(String(args[0]), bytes(args[1])).update(bytes(args[2])).digest());
    if (method === "crypto.randomBytes") {
      const length = Number(args[0]);
      if (!Number.isInteger(length) || length < 0 || length > 65_536) throw new SourceError("INVALID_ARGUMENT", "随机字节长度无效");
      return new Uint8Array(randomBytes(length));
    }
    if (method === "crypto.encrypt" || method === "crypto.decrypt") {
      return aes(method === "crypto.encrypt", args[0] as CipherOptions, bytes(args[1]), bytes(args[2]));
    }
    if (method === "crypto.rsaEncrypt" || method === "crypto.rsaDecrypt") {
      const { hash, mgf1Hash, label } = args[0] as RsaOaep;
      if (mgf1Hash && mgf1Hash !== hash) throw missing(`${method} (MGF1)`);
      const options = { padding: constants.RSA_PKCS1_OAEP_PADDING, oaepHash: hash, oaepLabel: label };
      const key = args[1];
      if (method === "crypto.rsaEncrypt") {
        const publicKey = createPublicKey(typeof key === "string" ? key : { key: Buffer.from(bytes(key)), format: "der", type: "spki" });
        return new Uint8Array(publicEncrypt({ ...options, key: publicKey }, bytes(args[2])));
      }
      const privateKey = createPrivateKey(typeof key === "string" ? key : { key: Buffer.from(bytes(key)), format: "der", type: "pkcs8" });
      return new Uint8Array(privateDecrypt({ ...options, key: privateKey }, bytes(args[2])));
    }
  } catch (cause) {
    if (cause instanceof SourceError) throw cause;
    throw new SourceError("CRYPTO_FAILED", "加解密失败，请检查密钥、参数和数据");
  }
  throw missing(method);
}

function aes(encrypt: boolean, options: CipherOptions, key: Uint8Array, data: Uint8Array): Uint8Array {
  if (options.name === "RC4") throw missing("crypto.encrypt/decrypt (RC4)");
  const algorithm = `aes-${key.length * 8}-${options.name.slice(4).toLowerCase()}`;
  if (options.name === "AES-GCM") {
    const authTagLength = (options.tagBits ?? 128) / 8;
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
  const cipher = encrypt ? createCipheriv(algorithm, key, iv) : createDecipheriv(algorithm, key, iv);
  cipher.setAutoPadding("padding" in options ? options.padding !== "none" : options.name !== "AES-CTR");
  return new Uint8Array(Buffer.concat([cipher.update(data), cipher.final()]));
}

function compression(method: string, args: readonly unknown[]): Uint8Array {
  const format = String(args[0]);
  const data = bytes(args[1]);
  const options = (args[2] ?? {}) as { level?: number; maxOutputBytes?: number };
  const limit = method === "compression.compress" ? MAX_BYTES : options.maxOutputBytes ?? MAX_BYTES;
  if (!Number.isInteger(limit) || limit < 0 || limit > MAX_BYTES) throw new SourceError("INVALID_ARGUMENT", "输出字节限制无效");
  const settings = { level: options.level, maxOutputLength: Math.max(1, limit) };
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
