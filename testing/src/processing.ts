import { SourceError } from "@plugscape/sdk";
import { decodeHTML } from "entities";
import { parse } from "node-html-parser";
import { batch, bytes, checkBridgeBudget, invalid, objectArg } from "./binary.js";

/** 模拟宿主直接读取字面量。先转成 number 再调用 toString 会永久丢失低位。 */
export function parseJson(input: unknown, mode: unknown): unknown {
  if (mode != null && mode !== "number" && mode !== "string") invalid("largeInteger 必须是 number 或 string");
  const raw = typeof input === "string" ? input : bytes(input);
  try {
    const text = typeof raw === "string" ? raw : new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(raw);
    const value = mode !== "string" ? JSON.parse(text) : JSON.parse(text, (
      _key: string, item: unknown, context?: { source?: string },
    ) => {
      if (typeof item !== "number" || Math.abs(item) <= Number.MAX_SAFE_INTEGER) return item;
      const source = context?.source;
      if (source == null) throw new SourceError("CAPABILITY_MISSING", "请使用支持 JSON.parse 源文本的 Node.js 版本");
      return /^-?\d+$/.test(source) ? source : item;
    });
    return value;
  } catch (cause) {
    if (cause instanceof SourceError) throw cause;
    throw new SourceError("PARSE", "response is not valid JSON");
  }
}

export function cleanTextBatch(inputs: unknown, config: unknown): string[] {
  const options = objectArg(config ?? {});
  for (const key of ["stripTags", "decodeEntities", "normalizeWhitespace", "trim"]) {
    if (options[key] != null && typeof options[key] !== "boolean") invalid("清理选项必须是布尔值");
  }
  return Array.from(batch(inputs), raw => {
    if (typeof raw !== "string") invalid("清理内容必须是字符串");
    let text = raw;
    if (options.stripTags !== false && text.includes("<")) {
      const root = parse(text);
      for (const node of root.querySelectorAll("script,style")) node.remove();
      // rawText 保留原始实体和 br 换行，随后统一解码一次。
      text = root.rawText;
    }
    if (options.decodeEntities !== false) text = decodeHTML(text);
    if (options.normalizeWhitespace !== false) text = text.replace(/\s+/gu, " ");
    return options.trim === false ? text : text.trim();
  });
}

/** 显式分派到与单步相同的内置操作，不允许任意宿主方法名、嵌套处理链或外部副作用。 */
export function transform(
  initial: unknown, steps: unknown,
  compute: (method: string, args: readonly unknown[]) => unknown,
): unknown {
  if (!Array.isArray(steps) || !steps.length) invalid("至少需要一个转换步骤");
  if (steps.length > 16) throw new SourceError("LIMIT_EXCEEDED", "连续处理最多 16 步");
  let data = initial;
  for (const [i, raw] of steps.entries()) {
    const step = objectArg(raw);
    switch (step.op) {
      case "base64Encode": case "base64Decode":
        data = compute(step.op === "base64Encode" ? "codec.encodeBase64" : "codec.decodeBase64", [data, step.alphabet, step]);
        break;
      case "encodeText": case "decodeText":
        if (step.op === "encodeText" && typeof data !== "string") invalid("需要字符串");
        data = compute("codec." + step.op, [data, step.encoding, step]);
        break;
      case "encrypt": case "decrypt":
        data = compute("crypto." + step.op, [step.cipher, step.key, data]);
        break;
      case "compress": case "decompress":
        data = compute("compression." + step.op, [step.format, data, step]);
        break;
      case "xor": case "permuteBlocks":
        data = compute("bytes." + step.op, [data, step.op === "xor" ? step.key : step.order]);
        break;
      case "parseJson": case "decodeRaw": case "extract":
        if (i !== steps.length - 1) invalid("结构化解析只能放在最后一步");
        return step.op === "parseJson" ? parseJson(data, step.largeInteger) : compute("protobuf." + step.op, [data, step.fields]);
      default: invalid("不支持的连续处理步骤");
    }
    checkBridgeBudget(data);
  }
  return data;
}
