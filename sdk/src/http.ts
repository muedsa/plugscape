import { call, decodeBase64, encodeBase64 } from "./internal/bridge.js";
import { SourceError } from "./errors.js";

/** 插件发起 HTTP 请求时传给宿主的选项。 */
export interface HttpRequestInit {
  /** HTTP 方法，默认为 `GET`。提交表单时可显式指定 `POST` 等方法。 */
  method?: string;
  /** 自定义请求头，例如 Referer、Authorization 或与请求体对应的 Content-Type。 */
  headers?: Record<string, string>;
  /** 原始字符串或字节。发送 JSON 时使用 `JSON.stringify` 并设置 Content-Type。 */
  body?: string | Uint8Array;
  /** 单次请求时限，单位为毫秒，默认 20_000。插件方法本身也受宿主调用时限约束。 */
  timeoutMs?: number;
  /**
   * 默认使用 `follow`，按宿主策略跟随重定向。`manual` 返回首跳响应，保留状态码与 `Location`。
   * 首跳的 `Set-Cookie` 仍由宿主处理。读取没有正文的重定向响应时可使用默认的 `text` 模式。
   */
  redirect?: "follow" | "manual";
  /**
   * 选择宿主如何返回响应体，默认 `text`。`json` 会解析 JSON，`bytes` 用于图片等二进制内容。
   * 当 `json` 模式解析失败时，`fetch` 以错误码为 `PARSE` 的 `SourceError` 拒绝。
   */
  responseType?: "text" | "json" | "bytes";
}

/** HTTP 响应。宿主按 `responseType` 选择响应体字段，字段值在 `fetch` 返回前生成。 */
export interface HttpResponse {
  /** 服务端 HTTP 状态码，可用于处理登录过期、限流等响应。 */
  status: number;
  /**
   * 所返回响应的头字段。查找 `Location` 等头字段时应不区分大小写，宿主用逗号合并同名头。
   * 解析 `Set-Cookie` 时需要保留 `Expires` 日期中的逗号。
   */
  headers: Record<string, string>;
  /** 所返回响应的请求地址。手动模式下是首跳地址，跟随模式下是最后一跳地址。 */
  finalUrl: string;
  /** `text` 模式下由宿主按 UTF-8 解码得到的正文。 */
  text?: string;
  /** `json` 模式下由 SDK 解析出的 JSON 值。使用前应按站点契约校验数据结构。 */
  json?: unknown;
  /** `bytes` 模式下的二进制正文。空正文返回零长度数组。 */
  bytes?: Uint8Array;
}

interface HttpResponseWire extends Omit<HttpResponse, "bytes" | "json"> {
  bytesBase64?: string;
  jsonText?: string;
}

/** 插件的 HTTP 客户端。清单需声明 `network` 权限，二进制内容在桥接层通过 Base64 传输。 */
export const http = {
  /**
   * App 按插件隔离并自动携带匹配 URL 的 Cookie。显式 `Cookie` 请求头可覆盖当次请求的同名值。
   * 响应体可按所选模式读取时，HTTP 错误状态也通过 `status` 返回，插件可自行处理。
   *
   * @example
   * ```ts
   * const response = await http.fetch("https://example.com/api/videos", { responseType: "json" });
   * if (response.status === 200) {
   *   const data = response.json;
   *   // 按站点响应结构校验并映射成 MediaSummary。
   * }
   * ```
   */
  async fetch(url: string, init: HttpRequestInit = {}): Promise<HttpResponse> {
    const body =
      typeof init.body === "string"
        ? { body: init.body }
        : init.body
          ? { bodyBase64: encodeBase64(init.body) }
          : {};
    const { body: _ignored, ...rest } = init;
    const response = await call<HttpResponseWire>("http.fetch", {
      url,
      init: { ...rest, ...body },
    });
    const { bytesBase64, jsonText, ...metadata } = response;
    if (bytesBase64 !== undefined) {
      return { ...metadata, bytes: decodeBase64(bytesBase64) };
    }
    if (jsonText !== undefined) {
      // 两种宿主都传回原始 JSON 文本，由 SDK 统一负责解析和报错。
      try {
        const json: unknown = JSON.parse(jsonText);
        return { ...metadata, json };
      } catch {
        throw new SourceError("PARSE", "response is not valid JSON");
      }
    }
    return metadata;
  },
};
