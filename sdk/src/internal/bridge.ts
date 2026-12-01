import { SourceError, type SourceErrorCode } from "../errors.js";

type HostCall = (method: string, payloadJson: string) => Promise<string> | string;

/** App 和测试宿主都通过同一全局函数接收 JSON 请求。 */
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
  const data = raw === "" || raw == null ? null : JSON.parse(raw);
  if (data && typeof data === "object" && (data as HostError).__error) {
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

/** 二进制内容以 Base64 放入 JSON 消息，HTTP 和 WebSocket 共用此编码。 */
export function encodeBase64(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary);
}

export function decodeBase64(text: string): Uint8Array {
  const fromBase64 = (Uint8Array as unknown as { fromBase64?: (value: string) => Uint8Array })
    .fromBase64;
  if (typeof fromBase64 === "function") return fromBase64(text);
  const binary = atob(text);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) {
    bytes[index] = binary.charCodeAt(index);
  }
  return bytes;
}
