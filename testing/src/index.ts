import type { HttpRequestInit, SourceDefinition } from "@plugscape/sdk";

export interface MockRequest {
  method: string;
  url: string;
  headers: Record<string, string>;
  body?: string | Uint8Array;
  /** 插件选择的重定向模式，供模拟响应处理器判断。 */
  redirect: NonNullable<HttpRequestInit["redirect"]>;
  /** SDK 请求的响应模式，省略选项时为 `text`。 */
  responseType: NonNullable<HttpRequestInit["responseType"]>;
}

export interface MockResponse {
  status?: number;
  headers?: Record<string, string>;
  /** 当未提供原始正文时，将此值序列化为 JSON 文本。 */
  json?: unknown;
  /** 原始文本正文的便捷写法。 */
  text?: string;
  /** 原始响应正文。宿主按请求的 `responseType` 生成结果字段。 */
  body?: string | Uint8Array;
}

/** 为单次测试提供 HTTP 响应处理器，以及独立的存储和凭据初值。 */
export interface MockHostOptions {
  http?: (request: MockRequest) => MockResponse | Promise<MockResponse>;
  storage?: Record<string, unknown>;
  secrets?: Record<string, string>;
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
const MAX_BODY_BYTES = 8 * 1024 * 1024;

function errorEnvelope(code: string, message: string): string {
  return JSON.stringify({ __error: true, code, message });
}

/**
 * 在当前 Node 全局对象安装模拟宿主桥。请求由测试处理器响应，请求和日志会记录下来供断言。
 * 完成后调用 restore 恢复安装前的全局桥接函数。同一全局环境中的测试应按安装顺序的反向释放宿主。
 */
export function createMockHost(options: MockHostOptions = {}): MockHost {
  const previousCall = globals.__plugscape_call;
  const previousEmit = globals.__plugscape_emit;

  const values = new Map<string, string>();
  for (const [key, value] of Object.entries(options.storage ?? {})) {
    values.set(key, JSON.stringify(value));
  }

  const secretValues = new Map<string, string>(Object.entries(options.secrets ?? {}));
  const initializations = new WeakMap<SourceDefinition, Promise<void>>();
  const requests: MockRequest[] = [];
  const logEntries: Array<{ level: string; message: string }> = [];
  let httpHandler = options.http;

  const dispatch = async (method: string, payloadJson: string): Promise<string> => {
    const payload = (payloadJson ? JSON.parse(payloadJson) : {}) as Record<string, any>;

    switch (method) {
      case "http.fetch": {
        const init = payload.init ?? {};
        const request: MockRequest = {
          method: String(init.method ?? "GET").toUpperCase(),
          url: String(payload.url ?? ""),
          headers: (init.headers ?? {}) as Record<string, string>,
          body: typeof init.bodyBase64 === "string"
            ? new Uint8Array(Buffer.from(init.bodyBase64, "base64"))
            : typeof init.body === "string" ? init.body : undefined,
          redirect: init.redirect === "manual" ? "manual" : "follow",
          responseType: init.responseType === "json" || init.responseType === "bytes"
            ? init.responseType : "text",
        };
        requests.push(request);
        if (!httpHandler) {
          return errorEnvelope("NETWORK", `mock host has no http handler for ${request.url}`);
        }
        const response = await httpHandler(request);
        const raw = response.body ?? response.text ?? (JSON.stringify(response.json) ?? "");
        const bytes = typeof raw === "string" ? Buffer.from(raw, "utf8") : Buffer.from(raw);
        if (bytes.length > MAX_BODY_BYTES) {
          return errorEnvelope("PARSE", `response body exceeds ${MAX_BODY_BYTES} bytes`);
        }
        const metadata = {
          status: response.status ?? 200,
          headers: response.headers ?? {},
          finalUrl: request.url,
        };
        if (request.responseType === "bytes") {
          return JSON.stringify({ ...metadata, bytesBase64: bytes.toString("base64") });
        }
        const text = bytes.toString("utf8");
        const body = request.responseType === "json" ? { jsonText: text } : { text };
        return JSON.stringify({ ...metadata, ...body });
      }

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
        return JSON.stringify({ value: options.settings?.[String(payload.key)] ?? null });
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

      case "ws.connect": {
        return JSON.stringify({ id: "mock-socket-1" });
      }
      case "ws.send":
      case "ws.close": {
        return "null";
      }

      default:
        return errorEnvelope("UNIMPLEMENTED", `mock host does not implement ${method}`);
    }
  };

  globals.__plugscape_call = dispatch;
  globals.__plugscape_emit = () => undefined;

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
      globals.__plugscape_call = previousCall;
      globals.__plugscape_emit = previousEmit;
    },
  };
}
