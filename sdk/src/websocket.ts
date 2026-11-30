import { call, decodeBase64, encodeBase64, hostCall } from "./internal/bridge.js";

/** 宿主建立 WebSocket 连接后返回的操作和监听接口。每种事件保留最近注册的监听器。 */
export interface WebSocketHandle {
  /** 发送文本或二进制消息。 */
  send(data: string | Uint8Array): void;
  /** 关闭连接，可携带 WebSocket 关闭码和原因。 */
  close(code?: number, reason?: string): void;
  /** 接收文本或已解码的二进制消息。 */
  onMessage(cb: (data: string | Uint8Array) => void): void;
  /** 接收由宿主报告的关闭码和说明。 */
  onClose(cb: (code: number, reason: string) => void): void;
  /** 接收由宿主报告的错误信息。 */
  onError(cb: (message: string) => void): void;
}

type SocketListeners = {
  message?: (data: string | Uint8Array) => void;
  close?: (code: number, reason: string) => void;
  error?: (message: string) => void;
};

const sockets = new Map<string, SocketListeners>();

/** 预留的 WebSocket 桥接接口。当前 App 的连接调用会返回 `UNIMPLEMENTED`。 */
export const ws = {
  /**
   * 请求宿主连接 `ws://` 或 `wss://` 地址。
   * `headers` 是握手请求头，`protocols` 是子协议列表，`timeoutMs` 以毫秒计。
   */
  async connect(
    url: string,
    options: { headers?: Record<string, string>; protocols?: string[]; timeoutMs?: number } = {},
  ): Promise<WebSocketHandle> {
    const { id } = await call<{ id: string }>("ws.connect", { url, options });
    const listeners: SocketListeners = {};
    sockets.set(id, listeners);
    return {
      send(data: string | Uint8Array): void {
        const payload =
          typeof data === "string" ? { id, text: data } : { id, bytesBase64: encodeBase64(data) };
        void Promise.resolve(hostCall()("ws.send", JSON.stringify(payload))).catch(() => undefined);
      },
      close(code?: number, reason?: string): void {
        sockets.delete(id);
        void Promise.resolve(
          hostCall()("ws.close", JSON.stringify({ id, code, reason })),
        ).catch(() => undefined);
      },
      onMessage(cb): void {
        listeners.message = cb;
      },
      onClose(cb): void {
        listeners.close = cb;
      },
      onError(cb): void {
        listeners.error = cb;
      },
    };
  },
};

/** 按宿主的连接 ID 分发事件。连接关闭时清理监听器。 */
export function dispatchHostEvent(eventJson: string): void {
  const event = JSON.parse(eventJson) as {
    type?: string;
    id?: string;
    data?: string;
    bytesBase64?: string;
    code?: number;
    reason?: string;
    message?: string;
  };
  const listeners = event.id ? sockets.get(event.id) : undefined;
  if (!listeners) return;
  if (event.type === "message") {
    const data = event.bytesBase64 ? decodeBase64(event.bytesBase64) : (event.data ?? "");
    listeners.message?.(data);
  } else if (event.type === "close") {
    sockets.delete(event.id as string);
    listeners.close?.(event.code ?? 1000, event.reason ?? "");
  } else if (event.type === "error") {
    listeners.error?.(event.message ?? "websocket error");
  }
}
