import type { TextEncoding } from "./binary.js";
import { callNative } from "./internal/bridge.js";

export type DomField =
  | { select?: string; read: "text" | "ownText" | "innerHtml" | "outerHtml" | "data" }
  | { select?: string; read: "attr" | "absUrl"; attr: string | readonly string[] };

/** 查询在当前文档或上层节点内执行，按文档顺序提取子列表。 */
export interface DomQuery {
  select: string;
  limit?: number;
  fields?: Record<string, DomField>;
  lists?: Record<string, DomQuery>;
}

export type DomQueries = Record<string, DomQuery>;
export type DomRow = { [key: string]: string | null | DomRow[] };
export type DomResult<Q extends DomQueries> = { [K in keyof Q]: DomRow[] };

export interface DomOptions {
  mode?: "html" | "xml";
  baseUrl?: string;
  charset?: TextEncoding | "auto";
}

export interface DomNode {
  select(css: string, options?: { limit?: number }): Promise<DomNode[]>;
  selectFirst(css: string): Promise<DomNode | null>;
  children(css?: string): Promise<DomNode[]>;
  move(relation: "parent" | "nextElementSibling" | "previousElementSibling"): Promise<DomNode | null>;
  /** 字段省略 select 时读取当前节点。无匹配字段返回 null。 */
  read<F extends Record<string, DomField>>(fields: F): Promise<{ [K in keyof F]: string | null }>;
  extract<Q extends DomQueries>(queries: Q): Promise<DomResult<Q>>;
}

export interface DomDocument extends DomNode {
  readonly baseUrl: string;
  /** 释放文档及其节点。会话销毁时也会回收。 */
  close(): Promise<void>;
}

export interface DomDocumentRef { id: number; baseUrl: string }

function node(document: number, id: number): DomNode {
  return {
    async select(css, options) {
      const ids = await callNative<number[]>("dom.select", [document, id, css, options?.limit]);
      return ids.map((next) => node(document, next));
    },
    async selectFirst(css) {
      const [next] = await callNative<number[]>("dom.select", [document, id, css, 1]);
      return next == null ? null : node(document, next);
    },
    async children(css) {
      const ids = await callNative<number[]>("dom.children", [document, id, css]);
      return ids.map((next) => node(document, next));
    },
    async move(relation) {
      const next = await callNative<number | null>("dom.move", [document, id, relation]);
      return next == null ? null : node(document, next);
    },
    read: (fields) => callNative("dom.read", [document, id, fields]),
    extract: (queries) => callNative("dom.extractFromNode", [document, id, queries]),
  };
}

/** 供 SDK 的 HTTP 入口包装宿主返回的文档。 */
export function wrapDomDocument(ref: DomDocumentRef): DomDocument {
  return {
    ...node(ref.id, 0),
    baseUrl: ref.baseUrl,
    close: () => callNative("dom.close", [ref.id]),
  };
}

/** 四项默认均开启。实体只解码一次，关闭标签清理时可单独解码纯文本中的实体。 */
export interface CleanTextOptions {
  stripTags?: boolean;
  decodeEntities?: boolean;
  normalizeWhitespace?: boolean;
  trim?: boolean;
}

export const dom = {
  /** 按顺序清理最多 4096 个 HTML 片段，适用于接口返回的标题和简介。结果用于纯文本展示。 */
  cleanTextBatch(inputs: readonly string[], options?: CleanTextOptions): Promise<string[]> {
    return callNative("dom.cleanTextBatch", [inputs, options]);
  },
  async parse(source: string | Uint8Array, options?: DomOptions): Promise<DomDocument> {
    return wrapDomDocument(await callNative("dom.parse", [source, options]));
  },
  extract<Q extends DomQueries>(source: string | Uint8Array, queries: Q, options?: DomOptions): Promise<DomResult<Q>> {
    return callNative("dom.extract", [source, queries, options]);
  },
};
