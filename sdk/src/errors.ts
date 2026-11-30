import type { PageSpec } from "./pages.js";

/**
 * SDK 约定的错误分类。插件可用 `AUTH_REQUIRED` 请求登录，用 `RATE_LIMITED` 表示站点限流，
 * 用 `NOT_FOUND` 表示条目不可用。网络请求超时使用 `TIMEOUT`，其他网络失败使用 `NETWORK`。
 */
export type SourceErrorCode =
  | "AUTH_REQUIRED"
  | "RATE_LIMITED"
  | "NOT_FOUND"
  | "PARSE"
  | "NETWORK"
  | "TIMEOUT"
  | "PERMISSION_DENIED"
  | "CAPABILITY_MISSING"
  | "UNIMPLEMENTED"
  | "HOST_UNAVAILABLE"
  | "UNKNOWN";

/**
 * 可跨 SDK 桥接传递的错误。业务方法可以直接抛出它，宿主根据 `code` 决定如何处理。
 *
 * @example
 * ```ts
 * throw new SourceError("AUTH_REQUIRED", "请先登录", { page: loginPage });
 * ```
 */
export class SourceError extends Error {
  /** 宿主用于识别错误类别的代码。 */
  readonly code: SourceErrorCode;
  /** 随限流错误传递的建议重试等待时间，单位为毫秒。 */
  readonly retryAfterMs?: number;
  /** 随 `AUTH_REQUIRED` 错误传递的登录页面定义。 */
  readonly page?: PageSpec;
  /** `PERMISSION_DENIED` 时缺少的清单权限，例如 `network`。 */
  readonly permission?: string;

  /**
   * @param code 错误类型。
   * @param message 可用于诊断的说明，避免包含访问令牌或 Cookie 值。
   * @param extra 可选的重试时间、交互页面或缺少的权限。
   */
  constructor(
    code: SourceErrorCode,
    message: string,
    extra?: { retryAfterMs?: number; page?: PageSpec; permission?: string },
  ) {
    super(message);
    this.name = "SourceError";
    this.code = code;
    this.retryAfterMs = extra?.retryAfterMs;
    this.page = extra?.page;
    this.permission = extra?.permission;
  }
}
