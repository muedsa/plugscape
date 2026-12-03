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
  | "INVALID_ARGUMENT"
  | "LIMIT_EXCEEDED"
  | "CRYPTO_FAILED"
  | "UNKNOWN";

/**
 * 可跨 SDK 桥接传递的错误。业务方法可以直接抛出它，宿主根据 `code` 决定如何处理。
 *
 * @example
 * ```ts
 * throw new SourceError("AUTH_REQUIRED", "请先完成验证码验证", {
 *   pageId: "catalog-captcha",
 *   args: { challengeId: "challenge-42" },
 * });
 * ```
 */
export class SourceError extends Error {
  /** 宿主用于识别错误类别的代码。 */
  readonly code: SourceErrorCode;
  /** 随限流错误传递的建议重试等待时间，单位为毫秒。 */
  readonly retryAfterMs?: number;
  /** `AUTH_REQUIRED` 自动打开的插件页面 ID。省略或留空时，宿主只显示错误提示。 */
  readonly pageId?: string;
  /** 打开验证页时原样传入 `getPage` 的字符串参数。 */
  readonly args?: Record<string, string>;
  /** `PERMISSION_DENIED` 时缺少的清单权限，例如 `network`。 */
  readonly permission?: string;

  /**
   * @param code 错误类型。
   * @param message 错误说明。认证失败时由宿主展示，省略时使用默认提示。请勿放入访问令牌或 Cookie。
   * @param extra 可选的重试时间、验证页面及参数或缺少的权限。
   */
  constructor(
    code: SourceErrorCode,
    message?: string,
    extra?: { retryAfterMs?: number; pageId?: string; args?: Record<string, string>; permission?: string },
  ) {
    super(message);
    this.name = "SourceError";
    this.code = code;
    this.retryAfterMs = extra?.retryAfterMs;
    this.pageId = extra?.pageId;
    this.args = extra?.args;
    this.permission = extra?.permission;
  }
}
