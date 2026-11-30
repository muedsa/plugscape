import { SourceError } from "../errors.js";
import type { Episode } from "../media.js";
import type { SourceDefinition } from "../source.js";
import { dispatchHostEvent } from "../websocket.js";

/** 宿主从插件入口调用方法。保留 `this`，等待异步结果并编码成 JSON。 */
async function invoke(source: SourceDefinition, method: string, argsJson: string): Promise<string> {
  const args = JSON.parse(argsJson) as unknown[];
  const target = source as unknown as Record<string, (...input: unknown[]) => unknown>;
  const fn = target[method];
  if (typeof fn !== "function") {
    throw new SourceError("CAPABILITY_MISSING", `plugin does not implement '${method}'`);
  }
  const result = await fn.apply(source, args);
  return JSON.stringify(result ?? null);
}

/** 通过独立回调把实时弹幕编码成 JSON，保留插件返回的清理函数。 */
async function openDanmakuStream(
  source: SourceDefinition,
  episodeJson: string,
  send: (batchJson: string) => void,
) {
  if (typeof source.getDanmakuStream !== "function") {
    throw new SourceError("CAPABILITY_MISSING", "plugin does not implement 'getDanmakuStream'");
  }
  const episode = JSON.parse(episodeJson) as Episode;
  return source.getDanmakuStream(episode, (batch) => send(JSON.stringify(batch)));
}

const globals = globalThis as Record<string, unknown>;
globals.__plugscape_invoke = invoke;
globals.__plugscape_open_danmaku_stream = openDanmakuStream;
globals.__plugscape_emit = dispatchHostEvent;
