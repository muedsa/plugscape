import type { JsonParseOptions, TextEncoding } from "./binary.js";
import { wrapDomDocument, type DomDocument, type DomDocumentRef, type DomOptions, type DomQueries, type DomResult } from "./dom.js";
import { callNative } from "./internal/bridge.js";

export type RequestBody = string | Uint8Array
  | { kind: "json"; value: unknown }
  | { kind: "form"; fields: readonly (readonly [name: string, value: string])[] };

/** 插件请求沿用宿主 Cookie 仓库和会话时限。 */
export interface HttpRequestInit extends JsonParseOptions {
  method?: string;
  headers?: Record<string, string>;
  body?: RequestBody;
  /** 单次请求时限，默认 20,000 毫秒。 */
  timeoutMs?: number;
  /**
   * 单次响应正文的字节上限，取 1 到 8,388,608 的整数，默认 8 MiB。
   * 可配合 Range 防止服务器忽略范围后返回大文件。超限抛出 PARSE，不返回截断的正文。
   * HEAD 和 304 的 Content-Length 表示资源大小，不占用该额度。
   */
  maxResponseBytes?: number;
  /** manual 返回首跳，首跳的 Set-Cookie 仍会处理。 */
  redirect?: "follow" | "manual";
  responseType?: "text" | "json" | "bytes";
  /** auto 使用系统解析，ipv4 仅使用 IPv4 地址。 */
  ipFamily?: "auto" | "ipv4";
  /** 默认 UTF-8，auto 优先识别 BOM 和响应头声明。 */
  charset?: TextEncoding | "auto";
}

export interface HttpMeta {
  status: number;
  /** 兼容按响应头原有名称查询的插件，同名字段用逗号合并。 */
  headers: Record<string, string>;
  /** 保留同名响应头的独立值，键为小写。 */
  headerValues: Record<string, string[]>;
  /** 手动重定向返回首跳地址，跟随模式返回最后一跳地址。 */
  finalUrl: string;
}

export interface HttpResponse extends HttpMeta {
  text?: string;
  json?: unknown;
  bytes?: Uint8Array;
}

export interface FetchDomOptions {
  request?: Omit<HttpRequestInit, "responseType">;
  parser?: DomOptions;
  /** 默认仅解析有正文的 2xx 响应。 */
  parseOn?: "success" | "any";
}

/** 规范化结构化正文，保留插件显式传入的 Content-Type。 */
function requestOptions(init: HttpRequestInit): HttpRequestInit {
  const body = init.body;
  if (body == null || typeof body === "string" || body instanceof Uint8Array) return init;
  const headers = { ...init.headers };
  if (!Object.keys(headers).some((name) => name.toLowerCase() === "content-type")) {
    headers["Content-Type"] = body.kind === "json" ? "application/json" : "application/x-www-form-urlencoded";
  }
  if (body.kind === "json") return { ...init, headers, body: JSON.stringify(body.value) ?? "null" };
  const params = new URLSearchParams();
  for (const [name, value] of body.fields) params.append(name, value);
  return { ...init, headers, body: params.toString() };
}

/** 需要 network 权限。HTTP 错误状态依然返回给插件。 */
function fetch(url: string, options?: HttpRequestInit & { responseType?: "text" }): Promise<HttpMeta & { text: string }>;
function fetch(url: string, options: HttpRequestInit & { responseType: "json" }): Promise<HttpMeta & { json: unknown }>;
function fetch(url: string, options: HttpRequestInit & { responseType: "bytes" }): Promise<HttpMeta & { bytes: Uint8Array }>;
function fetch(url: string, options?: HttpRequestInit): Promise<HttpResponse>;
function fetch(url: string, options: HttpRequestInit = {}): Promise<HttpResponse> {
  return callNative("http.fetch", [url, requestOptions(options)]);
}

/** 提供 queries 时直接返回提取结果，否则返回可关闭的文档。 */
function fetchDom<Q extends DomQueries>(url: string, options: FetchDomOptions & { queries: Q }):
  Promise<HttpMeta & { data: DomResult<Q> | null }>;
function fetchDom(url: string, options?: FetchDomOptions): Promise<HttpMeta & { document: DomDocument | null }>;
async function fetchDom(url: string, options: FetchDomOptions & { queries?: DomQueries } = {}):
  Promise<HttpMeta & ({ data: DomResult<DomQueries> | null } | { document: DomDocument | null })> {
  const { document, data, ...metadata } = await callNative<HttpMeta & { data?: DomResult<DomQueries> | null; document?: DomDocumentRef | null }>(
    "http.fetchDom", [url, requestOptions(options.request ?? {}), options.parser, options.queries, options.parseOn],
  );
  if (options.queries !== undefined) return { ...metadata, data: data ?? null };
  return { ...metadata, document: document ? wrapDomDocument(document) : null };
}

export const http = { fetch, fetchDom };
