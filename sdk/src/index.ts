/**
 * Plugscape 插件的公共入口。App 注入此入口的单文件构建产物。
 * Node 测试可使用 `@plugscape/testing` 调用同一个 SDK。
 *
 * @packageDocumentation
 */
import "./internal/dispatch.js";

export * from "./discovery.js";
export * from "./binary.js";
export * from "./cookies.js";
export * from "./crypto.js";
export { dom, type CleanTextOptions, type DomDocument, type DomField, type DomNode, type DomOptions, type DomQuery, type DomQueries, type DomResult, type DomRow } from "./dom.js";
export * from "./errors.js";
export * from "./hls.js";
export * from "./http.js";
export * from "./media.js";
export * from "./pages.js";
export * from "./playback.js";
export * from "./source.js";
export { log, secrets, settings, storage } from "./host.js";
export { ws, type WebSocketHandle, type WebSocketOptions } from "./websocket.js";
