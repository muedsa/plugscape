import { SourceError, type DomOptions, type HttpRequestInit, type SourceDefinition } from "@plugscape/sdk";
import {
  builtinNative, decodeText, MAX_BYTES, missing, MockCookies, MockSockets, toHeader,
  type MockNativeHandlers, type MockWebSocketFactory,
} from "./native.js";
import { parseJson } from "./processing.js";
import { checkBridgeBudget, integerArg } from "./binary.js";
import { validateManifestSettings } from "./settings.js";

export { validateManifestSettings };
export type { MockNativeHandlers, MockWebSocket, MockWebSocketEvent, MockWebSocketFactory } from "./native.js";

export interface MockRequest {
  method: string;
  url: string;
  headers: Record<string, string>;
  body?: string | Uint8Array;
  /** 插件选择的重定向模式，供模拟响应处理器判断。 */
  redirect: NonNullable<HttpRequestInit["redirect"]>;
  /** SDK 请求的响应模式，直接读取 DOM 的请求为 `dom`。 */
  responseType: NonNullable<HttpRequestInit["responseType"]> | "dom";
  /** 本次请求实际使用的正文上限，插件未指定时为 8 MiB。 */
  maxResponseBytes: number;
  ipFamily: NonNullable<HttpRequestInit["ipFamily"]>;
}

export interface MockResponse {
  status?: number;
  headers?: Record<string, string | readonly string[]>;
  /** 跟随重定向时可由 fixture 指定实际地址。 */
  finalUrl?: string;
  /** 当未提供原始正文时，将此值序列化为 JSON 文本。 */
  json?: unknown;
  /** 原始文本正文的便捷写法。 */
  text?: string;
  /** 原始响应正文。宿主按请求的 `responseType` 生成结果字段。 */
  body?: string | Uint8Array;
}

/** 为单次测试提供连接、原生方法与插件包资源的 fixture，以及独立的存储初值。 */
export interface MockHostOptions {
  http?: (request: MockRequest) => MockResponse | Promise<MockResponse>;
  websocket?: MockWebSocketFactory;
  native?: MockNativeHandlers;
  assets?: Record<string, Uint8Array>;
  storage?: Record<string, unknown>;
  secrets?: Record<string, string>;
  /** 传入解析后的 plugin.json 时，先校验静态设置并为 settings.get 提供默认值。 */
  manifest?: unknown;
  /** 模拟用户已保存的值。提供 manifest 时仅已声明的键可读，未提供时可单独注入测试数据。 */
  settings?: Record<string, string>;
}

/** Node 测试使用的宿主句柄，可调用插件并检查请求、存储和日志。 */
export interface MockHost {
  call<T = unknown>(source: SourceDefinition, method: string, args?: unknown[]): Promise<T>;
  readonly http: {
    readonly requests: MockRequest[];
    setHandler(handler: MockHostOptions["http"]): void;
  };
  readonly storage: { snapshot(): Record<string, unknown> };
  readonly log: { entries: Array<{ level: string; message: string }> };
  restore(): void;
}

type Globals = Record<string, unknown>;

const globals = globalThis as Globals;

function errorEnvelope(code: string, message: string): string {
  return JSON.stringify({ __error: true, code, message });
}

/**
 * 在当前 Node 全局对象安装模拟宿主桥。请求由测试处理器响应，请求和日志会记录下来供断言。
 * 完成后调用 restore 恢复安装前的全局桥接函数。同一全局环境中的测试应按安装顺序的反向释放宿主。
 */
export function createMockHost(options: MockHostOptions = {}): MockHost {
  // 在修改全局桥接前校验，错误清单不能影响当前已经安装的模拟宿主。
  const defaults = options.manifest === undefined ? undefined : validateManifestSettings(options.manifest);
  const previousCall = globals.__plugscape_call;

  const values = new Map<string, string>();
  for (const [key, value] of Object.entries(options.storage ?? {})) {
    values.set(key, JSON.stringify(value));
  }

  const secretValues = new Map<string, string>(Object.entries(options.secrets ?? {}));
  const initializations = new WeakMap<SourceDefinition, Promise<void>>();
  const requests: MockRequest[] = [];
  const logEntries: Array<{ level: string; message: string }> = [];
  const jar = new MockCookies();
  const sockets = new MockSockets(options.websocket);
  let httpHandler = options.http;

  const dispatchLegacy = async (method: string, payloadJson: string): Promise<string> => {
    const payload = (payloadJson ? JSON.parse(payloadJson) : {}) as Record<string, any>;

    switch (method) {
      case "storage.get": {
        const raw = values.get(String(payload.key));
        return JSON.stringify({ value: raw === undefined ? null : JSON.parse(raw) });
      }
      case "storage.set": {
        values.set(String(payload.key), JSON.stringify(payload.value ?? null));
        return "null";
      }
      case "storage.delete": {
        values.delete(String(payload.key));
        return "null";
      }
      case "storage.keys": {
        return JSON.stringify({ keys: [...values.keys()] });
      }

      case "settings.get": {
        const key = String(payload.key);
        if (defaults && !Object.hasOwn(defaults, key)) return JSON.stringify({ value: null });
        const saved = options.settings && Object.hasOwn(options.settings, key) ? options.settings[key] : undefined;
        return JSON.stringify({ value: saved ?? defaults?.[key] ?? null });
      }

      case "secrets.get": {
        return JSON.stringify({ value: secretValues.get(String(payload.key)) ?? null });
      }
      case "secrets.set": {
        secretValues.set(String(payload.key), String(payload.value ?? ""));
        return "null";
      }
      case "secrets.delete": {
        secretValues.delete(String(payload.key));
        return "null";
      }

      case "log.write": {
        logEntries.push({
          level: String(payload.level ?? "info"),
          message: String(payload.message ?? ""),
        });
        return "null";
      }

      default:
        return errorEnvelope("UNIMPLEMENTED", `mock host does not implement ${method}`);
    }
  };

  async function native(method: string, args: readonly unknown[]): Promise<unknown> {
    if (options.native && Object.hasOwn(options.native, method)) return options.native[method](args);
    if (method === "http.fetch" || method === "http.fetchDom") return request(method, args);
    if (method.startsWith("cookies.")) return jar.dispatch(method, args);
    if (method.startsWith("ws.")) return sockets.dispatch(method, args);
    if (method === "assets.readBytes") {
      const path = String(args[0]).replaceAll("\\", "/");
      if (path.startsWith("/") || path.split("/").some((part) => part === ".." || part.includes(":"))) {
        throw new SourceError("INVALID_ARGUMENT", "插件资源路径无效");
      }
      const name = path.split("/").filter((part) => part !== "" && part !== ".").join("/");
      const value = options.assets && Object.hasOwn(options.assets, name) ? options.assets[name] : undefined;
      if (!value) throw new SourceError("NOT_FOUND", "插件资源不存在");
      if (value.length > MAX_BYTES) throw new SourceError("LIMIT_EXCEEDED", "插件资源超过 8 MiB");
      return new Uint8Array(value);
    }
    return builtinNative(method, args);
  }

  async function request(method: string, args: readonly unknown[]): Promise<unknown> {
    const init = (args[1] ?? {}) as HttpRequestInit;
    const maxResponseBytes = integerArg(init.maxResponseBytes ?? MAX_BYTES, 1, MAX_BYTES);
    const url = String(args[0]);
    const headers = { ...init.headers };
    const explicitKey = Object.keys(headers).find((name) => name.toLowerCase() === "cookie") ?? "Cookie";
    const explicit = headers[explicitKey];
    const names = new Set(explicit?.split(";").map((part) => part.trim().split("=", 1)[0]));
    const automatic = jar.list(url).filter((cookie) => !names.has(cookie.name)).map(toHeader);
    if (automatic.length) headers[explicitKey] = (explicit ? [explicit, ...automatic] : automatic).join("; ");
    const responseType = method === "http.fetchDom" ? "dom" : init.responseType ?? "text";
    const input: MockRequest = {
      method: (init.method ?? "GET").toUpperCase(), url, headers,
      body: init.body instanceof Uint8Array ? new Uint8Array(init.body) : typeof init.body === "string" ? init.body : undefined,
      redirect: init.redirect ?? "follow", responseType, maxResponseBytes, ipFamily: init.ipFamily ?? "auto",
    };
    requests.push(input);
    if (!httpHandler) throw new SourceError("NETWORK", `mock host has no http handler for ${url}`);
    const response = await httpHandler(input);
    const entries = Object.entries(response.headers ?? {}).map(([name, value]) =>
      [name, typeof value === "string" ? [value] : [...value]] as const,
    );
    const headerValues: Record<string, string[]> = {};
    for (const [name, values] of entries) {
      const key = name.toLowerCase();
      // 允许 HTTP fixture 使用服务端实际发送的名称与重复值。
      Object.defineProperty(headerValues, key, {
        value: [...(Object.hasOwn(headerValues, key) ? headerValues[key] : []), ...values],
        enumerable: true, configurable: true,
      });
    }
    const metadata = {
      status: response.status ?? 200,
      headers: Object.fromEntries(entries.map(([name, values]) => [name, values.join(",")])),
      headerValues,
      finalUrl: input.redirect === "manual" ? url : response.finalUrl ?? url,
    };
    for (const value of headerValues["set-cookie"] ?? []) {
      try {
        jar.set(metadata.finalUrl, value);
      } catch (cause) {
        // 自动接收时忽略服务端发送的越域或格式错误的 Cookie。
        if (!(cause instanceof SourceError)) throw cause;
      }
    }
    // HEAD 和 304 只返回元数据，此时 Content-Length 可以是整个视频的大小。
    // 其他响应同时检查声明长度和实际字节数，避免按字符串长度计数或先解析超限的 JSON、DOM。
    const noBody = input.method === "HEAD" || metadata.status === 304;
    const declaredLength = headerValues["content-length"]?.[0];
    const raw = noBody ? "" : response.body ?? response.text ?? (JSON.stringify(response.json) ?? "");
    if ((!noBody && declaredLength != null && Number(declaredLength) > maxResponseBytes)
      || Buffer.byteLength(raw) > maxResponseBytes) {
      throw new SourceError("PARSE", `response body exceeds ${maxResponseBytes} bytes`);
    }
    const data = typeof raw === "string" ? Buffer.from(raw, "utf8") : Buffer.from(raw);
    if (responseType === "bytes") return { ...metadata, bytes: new Uint8Array(data) };
    const declared = /charset\s*=\s*"?([^";\s]+)/i.exec(headerValues["content-type"]?.[0] ?? "")?.[1];
    if (responseType === "dom") {
      const parser = (args[2] ?? {}) as DomOptions;
      const queries = args[3];
      const field = queries == null ? "document" : "data";
      if (!data.length || (args[4] !== "any" && (metadata.status < 200 || metadata.status > 299))) {
        return { ...metadata, [field]: null };
      }
      const parseOptions = { ...parser, charset: parser.charset ?? init.charset ?? "auto", baseUrl: parser.baseUrl ?? metadata.finalUrl };
      const source = new Uint8Array(data);
      const value = queries == null
        ? await native("dom.parse", [source, parseOptions])
        : await native("dom.extract", [source, queries, parseOptions]);
      return { ...metadata, [field]: value };
    }
    const auto = init.charset === "auto";
    const charset = auto ? detectEncoding(data, declared) : init.charset ?? "utf-8";
    const text = decodeText(data, charset, false, auto);
    if (responseType === "text") return { ...metadata, text };
    const result = { ...metadata, json: parseJson(text, init.largeInteger) };
    checkBridgeBudget({ value: result });
    return result;
  }

  globals.__plugscape_call = async (method: string, payload: string | readonly unknown[]) => {
    if (typeof payload === "string") return dispatchLegacy(method, payload);
    try {
      return { value: await native(method, payload) ?? null };
    } catch (cause) {
      if (!(cause instanceof SourceError)) throw cause;
      const { code, message, pageId, args, retryAfterMs, permission } = cause;
      return { __error: true, code, message, pageId, args, retryAfterMs, permission };
    }
  };
  return {
    async call<T = unknown>(source: SourceDefinition, method: string, args: unknown[] = []): Promise<T> {
      if (method === "init") throw new Error("'init' is managed by the mock host");
      const target = source as unknown as Record<string, (...input: unknown[]) => unknown>;
      const fn = target[method];
      if (typeof fn !== "function") {
        throw new Error(`source does not implement '${method}'`);
      }
      const init = source.init;
      if (init) {
        let ready = initializations.get(source);
        if (!ready) {
          // 同一宿主内的首次并发调用共享初始化，失败后允许下次调用重试。
          ready = Promise.resolve().then(() => init.call(source)).catch((error: unknown) => {
            initializations.delete(source);
            throw error;
          });
          initializations.set(source, ready);
        }
        await ready;
      }
      // 按运行时的调用方式保留 this，并通过 JSON 往返模拟插件结果的传输边界。
      const result = await fn.apply(source, args);
      return JSON.parse(JSON.stringify(result ?? null)) as T;
    },
    http: {
      get requests(): MockRequest[] {
        return requests;
      },
      setHandler(handler: MockHostOptions["http"]): void {
        httpHandler = handler;
      },
    },
    storage: {
      snapshot(): Record<string, unknown> {
        return Object.fromEntries(
          [...values.entries()].map(([key, value]) => [key, JSON.parse(value)]),
        );
      },
    },
    log: { entries: logEntries },
    restore(): void {
      sockets.clear();
      globals.__plugscape_call = previousCall;
    },
  };
}

function detectEncoding(data: Uint8Array, declared?: string): string {
  if (data[0] === 0xef && data[1] === 0xbb && data[2] === 0xbf) return "utf-8";
  if (data[0] === 0xff && data[1] === 0xfe) return "utf-16le";
  if (data[0] === 0xfe && data[1] === 0xff) return "utf-16be";
  if (declared) {
    try {
      return new TextDecoder(declared).encoding === "windows-1252" ? declared : new TextDecoder(declared).encoding;
    } catch {
      // 宿主在响应头声明无法识别时按 UTF-8 解码。
    }
  }
  return "utf-8";
}
