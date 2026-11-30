/**
 * Plugscape 插件的公共入口。App 注入此入口的单文件构建产物。
 * Node 测试可使用 `@plugscape/testing` 调用同一个 SDK。
 *
 * @packageDocumentation
 */
import "./internal/dispatch.js";

export * from "./discovery.js";
export * from "./errors.js";
export * from "./http.js";
export * from "./media.js";
export * from "./pages.js";
export * from "./playback.js";
export * from "./source.js";
export { log, secrets, settings, storage } from "./host.js";
export { ws, type WebSocketHandle } from "./websocket.js";
