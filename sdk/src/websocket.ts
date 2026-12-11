import { callNative } from "./internal/bridge.js";

export interface WebSocketOptions {
  headers?: Record<string, string>;
  protocols?: string[];
  /** 握手时限，默认 20,000 毫秒。 */
  timeoutMs?: number;
  ipFamily?: "auto" | "ipv4";
}

export interface WebSocketHandle {
  send(data: string | Uint8Array): Promise<void>;
  /** 等待对端确认关闭，默认使用状态码 1000。 */
  close(code?: number, reason?: string): Promise<void>;
  /** 注册消息处理器。回调返回的 Promise 完成后才读取下一条消息。 */
  onMessage(handler: (data: string | Uint8Array) => void | Promise<void>): () => void;
  onClose(handler: (code: number, reason: string) => void): () => void;
  onError(handler: (message: string) => void): () => void;
}

type SocketCloseEvent = { type: "close"; code: number; reason: string };
type SocketEvent = { type: "message"; data: string | Uint8Array } | SocketCloseEvent;

/** 需要 network 权限。连接随插件会话回收，接收队列满时通过 onError 通知插件。 */
export const ws = {
  async connect(url: string, options: WebSocketOptions = {}): Promise<WebSocketHandle> {
    const id = await callNative<number>("ws.connect", [url, options]);
    let message: Parameters<WebSocketHandle["onMessage"]>[0] | undefined;
    let close: Parameters<WebSocketHandle["onClose"]>[0] | undefined;
    let error: Parameters<WebSocketHandle["onError"]>[0] | undefined;
    let terminal: SocketCloseEvent | undefined;
    let failure: string | undefined;
    let running = false;
    let closing: Promise<SocketCloseEvent | null> | undefined;

    async function pump(): Promise<void> {
      if (running || terminal || failure) return;
      running = true;
      try {
        while (true) {
          let event: SocketEvent | null = closing ? await closing : null;
          if (event == null) {
            event = await callNative<SocketEvent>("ws.next", [id]);
            // 读取期间发起的关闭可能先回收句柄，优先交付它确认的关闭原因。
            if (closing) event = (await closing) ?? event;
          }
          if (event.type === "close") {
            terminal = event;
            close?.(event.code, event.reason);
            return;
          }
          if (!closing) await message?.(event.data);
        }
      } catch (cause) {
        failure = cause instanceof Error ? cause.message : "WebSocket 连接失败";
        await callNative("ws.close", [id]).catch(() => undefined);
        error?.(failure);
      } finally {
        running = false;
      }
    }

    return {
      async send(data) { await callNative("ws.send", [id, data]); },
      async close(code, reason) {
        if (terminal || closing || failure) return;
        const request = callNative<SocketCloseEvent | null>("ws.close", [id, code, reason]);
        // 关闭参数错误由调用者处理。读取协程仍可继续处理这个连接的事件。
        closing = request.catch(() => null);
        try {
          await request;
        } catch (cause) {
          closing = undefined;
          throw cause;
        }
        void pump();
      },
      onMessage(handler) {
        message = handler;
        void pump();
        return () => { if (message === handler) message = undefined; };
      },
      onClose(handler) {
        close = handler;
        if (terminal) handler(terminal.code, terminal.reason);
        else void pump();
        return () => { if (close === handler) close = undefined; };
      },
      onError(handler) {
        error = handler;
        if (failure) handler(failure);
        else void pump();
        return () => { if (error === handler) error = undefined; };
      },
    };
  },
};
