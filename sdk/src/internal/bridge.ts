import { SourceError, type SourceErrorCode } from "../errors.js";

type HostCall = (method: string, payload: string | readonly unknown[]) => unknown;

/** App 和测试宿主通过同一全局函数接收 SDK 请求。 */
export function hostCall(): HostCall {
  const call = (globalThis as Record<string, unknown>).__plugscape_call;
  if (typeof call !== "function") {
    throw new SourceError("HOST_UNAVAILABLE", "Plugscape host bridge is not installed");
  }
  return call as HostCall;
}

interface HostError {
  __error: true;
  code?: string;
  message?: string;
  retryAfterMs?: number;
  pageId?: string;
  args?: Record<string, string>;
  permission?: string;
}

/** 兼容同步和异步宿主响应，并把错误对象恢复为插件侧的 `SourceError`。 */
export async function call<T>(method: string, payload: unknown = {}): Promise<T> {
  const raw = await hostCall()(method, JSON.stringify(payload));
  const data = typeof raw === "string" && raw !== "" ? JSON.parse(raw) : null;
  return unwrap<T>(data);
}

/** 类型化方法直接接收 JS 值，字符串和 Uint8Array 保留原有类型。 */
export async function callNative<T>(method: string, args: readonly unknown[]): Promise<T> {
  return unwrap<{ value: T }>(await hostCall()(method, args)).value;
}

function unwrap<T>(data: unknown): T {
  if (data && typeof data === "object" && (data as HostError).__error === true) {
    const error = data as HostError;
    throw new SourceError((error.code as SourceErrorCode) ?? "UNKNOWN", error.message ?? "host error", {
      retryAfterMs: error.retryAfterMs,
      pageId: error.pageId,
      args: error.args,
      permission: error.permission,
    });
  }
  return data as T;
}
