import { SourceError, type FrameResult, type ProtoField, type ProtoRawField } from "@plugscape/sdk";

export const MAX_BYTES = 8 * 1024 * 1024;
const FIELD_LIMIT = 16_384;
const MAX_ITEMS = 100_000;

export function invalid(message: string): never {
  throw new SourceError("INVALID_ARGUMENT", message);
}

function checkSize(size: number): void {
  if (size > MAX_BYTES) throw new SourceError("LIMIT_EXCEEDED", "宿主字节参数或结果超过 8 MiB");
}

/**
 * 与 Kotlin 桥的 JsValues 一致，输入与输出分别计费。多个小视图、字段类型字符串和密钥
 * 也占同一份预算，不能只检查每个 Uint8Array 的长度。先限制嵌套深度，避免循环引用。
 */
export function checkBridgeBudget(value: unknown): void {
  let size = 0;
  let items = 0;
  function visit(item: unknown, depth: number): void {
    if (++items > MAX_ITEMS || depth > 32) throw new SourceError("LIMIT_EXCEEDED", "宿主参数或结果过大");
    if (typeof item === "string") {
      size += item.length;
    } else if (ArrayBuffer.isView(item)) {
      if (!(item instanceof Uint8Array)) invalid("需要 Uint8Array");
      size += item.byteLength;
    } else if (Array.isArray(item)) {
      if (item.length > MAX_ITEMS) throw new SourceError("LIMIT_EXCEEDED", "宿主数组过大");
      for (const child of item) visit(child, depth + 1);
    } else if (item && typeof item === "object") {
      for (const child of Object.values(item)) visit(child, depth + 1);
    }
    checkSize(size);
  }
  visit(value, 0);
}

export function bytes(value: unknown): Uint8Array {
  if (!(value instanceof Uint8Array)) invalid("需要 Uint8Array");
  checkSize(value.byteLength);
  return value;
}

export function batch(value: unknown): unknown[] {
  if (!Array.isArray(value)) invalid("批次必须是数组");
  if (value.length > 4096) throw new SourceError("LIMIT_EXCEEDED", "单次批处理超过 4096 项");
  return value;
}

export function objectArg(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value) || ArrayBuffer.isView(value)) invalid("需要普通对象");
  return value as Record<string, unknown>;
}

export function integerArg(value: unknown, min: number, max: number): number {
  if (typeof value !== "number" || !Number.isInteger(value) || value < min || value > max) {
    invalid(`需要 ${min} 到 ${max} 的整数`);
  }
  return value;
}

export function binaryOperation(method: string, args: readonly unknown[]): unknown {
  if (method === "protobuf.encodeRaw") return encodeRaw(args[0]);
  if (method === "protobuf.decodeRaw") return decodeRaw(bytes(args[0]));
  if (method === "protobuf.decodeRawBatch") {
    const budget = { fields: 0 };
    return Array.from(batch(args[0]), input => decodeRaw(bytes(input), budget));
  }
  if (method === "protobuf.extract") return extract(bytes(args[0]), args[1]);
  if (method === "bytes.concat") {
    if (!Array.isArray(args[0])) invalid("parts 必须是数组");
    // Array.from 与宿主一样读取每个槽，稀疏数组的空槽也要报参数错误。
    const parts = Array.from(args[0], bytes);
    return new Uint8Array(Buffer.concat(parts));
  }
  const data = bytes(args[0]);
  if (method === "bytes.splitFrames") return splitFrames(data, objectArg(args[1]));
  if (method === "bytes.xor") {
    const key = bytes(args[1]);
    if (!key.length) invalid("异或密钥不能为空");
    return Uint8Array.from(data, (source, i) => source ^ key[i % key.length]);
  }
  if (method !== "bytes.permuteBlocks") throw new SourceError("CAPABILITY_MISSING", "未知的字节操作");
  const order = args[1];
  if (!Array.isArray(order) || !order.length || order.length > 256 || data.length % order.length) {
    invalid("块长应为 1 到 256，输入必须按块对齐");
  }
  const seen = new Set<number>();
  for (const index of order) {
    if (!Number.isInteger(index) || index < 0 || index >= order.length || seen.has(index)) invalid("无效的置换下标");
    seen.add(index);
  }
  return Uint8Array.from(data, (_, i) => data[i - i % order.length + order[i % order.length]]);
}

function fieldWidth(type: unknown): number {
  switch (type) {
    case "uint8": return 1;
    case "uint16": return 2;
    case "uint24": return 3;
    case "uint32": return 4;
    default: invalid("不支持的长度字段类型");
  }
}

function splitFrames(data: Uint8Array, options: Record<string, unknown>): FrameResult {
  const max = integerArg(options.maxFrameSize ?? 1024 * 1024, 1, MAX_BYTES);
  const fixed = integerArg(options.headerSize, 1, max);
  const width = fieldWidth(options.lengthType);
  const offset = integerArg(options.lengthOffset ?? 0, 0, fixed - width);
  const header = options.headerLength == null ? null : objectArg(options.headerLength);
  const headerWidth = header ? fieldWidth(header.type) : 0;
  const headerOffset = header ? integerArg(header.offset, 0, fixed - headerWidth) : 0;
  const endian = options.endian ?? "big";
  if (endian !== "big" && endian !== "little") invalid("endian 应为 big 或 little");
  const includesHeader = options.lengthIncludesHeader ?? true;
  if (typeof includesHeader !== "boolean") invalid("lengthIncludesHeader 必须是布尔值");
  const adjustment = integerArg(options.lengthAdjustment ?? 0, -MAX_BYTES, MAX_BYTES);
  const input = Buffer.from(data.buffer, data.byteOffset, data.byteLength);
  const read = (pos: number, size: number) =>
    endian === "little" ? input.readUIntLE(pos, size) : input.readUIntBE(pos, size);
  const frames: FrameResult["frames"] = [];
  let start = 0;
  while (input.length - start >= offset + width) {
    const available = input.length - start;
    const length = read(start + offset, width) + adjustment;
    const minimum = includesHeader ? length : length + fixed;
    if (minimum < fixed) throw new SourceError("PARSE", "包长小于包头");
    if (minimum > max) throw new SourceError("LIMIT_EXCEEDED", "单包超过 maxFrameSize");
    if (available < headerOffset + headerWidth) break;
    const actual = header ? read(start + headerOffset, headerWidth) : fixed;
    const total = includesHeader ? length : length + actual;
    if (actual < fixed || total < actual) throw new SourceError("PARSE", "包头长度无效");
    if (total > max) throw new SourceError("LIMIT_EXCEEDED", "单包超过 maxFrameSize");
    if (available < total) break;
    if (frames.length >= 4096) throw new SourceError("LIMIT_EXCEEDED", "单次分包超过 4096 个");
    // Buffer.slice 共享内存，显式复制以模拟宿主交付的独立 Uint8Array。
    frames.push({
      header: new Uint8Array(input.subarray(start, start + actual)),
      body: new Uint8Array(input.subarray(start + actual, start + total)),
    });
    start += total;
  }
  return { frames, remaining: new Uint8Array(input.subarray(start)) };
}

// 仅在模拟宿主内部用 BigInt，进出 SDK 的值与 Kotlin 端一致，避免 JSON 或 JS Number 损失精度。
function unsigned(value: unknown): bigint {
  if (typeof value === "number" && Number.isSafeInteger(value) && value >= 0) return BigInt(value);
  if (typeof value === "string" && /^[0-9]{1,20}$/.test(value)) {
    const n = BigInt(value);
    if (n <= 0xffffffffffffffffn) return n;
  }
  invalid("需要无符号安全整数或 uint64 十进制字符串");
}

function varint(n: bigint): Uint8Array {
  const result: number[] = [];
  while (n >= 128n) {
    result.push(Number(n & 127n) | 128);
    n >>= 7n;
  }
  result.push(Number(n));
  return Uint8Array.from(result);
}

function checkFields(count: number): void {
  if (count > FIELD_LIMIT) throw new SourceError("LIMIT_EXCEEDED", "Protobuf 原始字段超过 16384 项");
}

function encodeRaw(fields: unknown): Uint8Array {
  if (!Array.isArray(fields)) invalid("fields 必须是数组");
  checkFields(fields.length);
  const parts: Uint8Array[] = [];
  let size = 0;
  function append(part: Uint8Array): void {
    size += part.length;
    checkSize(size);
    parts.push(part);
  }
  for (const item of fields) {
    if (!item || typeof item !== "object") invalid("无效的 Protobuf 原始字段");
    const { field, type, value } = item as ProtoRawField;
    if (!Number.isInteger(field) || field < 1 || field > 0x1fffffff) invalid("Protobuf 字段号无效");
    const tag = BigInt(field) << 3n;
    switch (type) {
      case "varint":
        append(varint(tag));
        append(varint(unsigned(value)));
        break;
      case "fixed64": {
        append(varint(tag | 1n));
        const block = Buffer.alloc(8);
        block.writeBigUInt64LE(unsigned(value));
        append(block);
        break;
      }
      case "bytes": {
        const data = bytes(value);
        append(varint(tag | 2n));
        append(varint(BigInt(data.length)));
        append(data);
        break;
      }
      case "fixed32": {
        if (!Number.isInteger(value) || value < 0 || value > 0xffffffff) invalid("需要 uint32");
        append(varint(tag | 5n));
        const block = Buffer.alloc(4);
        block.writeUInt32LE(value);
        append(block);
        break;
      }
      default: invalid("不支持的 Protobuf 原始字段类型");
    }
  }
  return new Uint8Array(Buffer.concat(parts, size));
}

function malformed(): never {
  throw new SourceError("PARSE", "Protobuf 原始字段无效");
}

/** packed 数据只有连续值，使用规则提供的 wire type，和普通消息共用变长整数校验及字段预算。 */
function decodeRaw(data: Uint8Array, budget = { fields: 0 }, packedWire?: number): ProtoRawField[] {
  const input = Buffer.from(data.buffer, data.byteOffset, data.byteLength);
  const result: ProtoRawField[] = [];
  let offset = 0;
  function readVarint(): bigint {
    let value = 0n;
    for (let shift = 0n; shift <= 63n; shift += 7n) {
      if (offset >= input.length) malformed();
      const part = input[offset++];
      if (shift === 63n && part > 1) malformed();
      value |= BigInt(part & 127) << shift;
      if (part < 128) return value;
    }
    malformed();
  }
  function jsUnsigned(n: bigint): string | number {
    return n > Number.MAX_SAFE_INTEGER ? n.toString() : Number(n);
  }
  while (offset < input.length) {
    checkFields(++budget.fields);
    const tag = packedWire == null ? readVarint() : BigInt(8 | packedWire);
    if (tag < 8n || tag > 0xffffffffn) malformed();
    const field = Number(tag >> 3n);
    switch (Number(tag & 7n)) {
      case 0:
        result.push({ field, type: "varint", value: jsUnsigned(readVarint()) });
        break;
      case 1:
        if (offset + 8 > input.length) malformed();
        result.push({ field, type: "fixed64", value: jsUnsigned(input.readBigUInt64LE(offset)) });
        offset += 8;
        break;
      case 2: {
        const length = readVarint();
        if (length > input.length - offset) malformed();
        const end = offset + Number(length);
        result.push({ field, type: "bytes", value: new Uint8Array(input.subarray(offset, end)) });
        offset = end;
        break;
      }
      case 5:
        if (offset + 4 > input.length) malformed();
        result.push({ field, type: "fixed32", value: input.readUInt32LE(offset) });
        offset += 4;
        break;
      default: malformed();
    }
  }
  return result;
}

const wireTypes = {
  bool: 0, int32: 0, uint32: 0, sint32: 0, int64: 0, uint64: 0, sint64: 0,
  fixed64: 1, sfixed64: 1, double: 1,
  string: 2, bytes: 2, message: 2,
  fixed32: 5, sfixed32: 5, float: 5,
} as const;
const rawTypes = { varint: 0, fixed64: 1, bytes: 2, fixed32: 5 } as const;
type Rule = { name: string; type: ProtoField["type"]; repeated: boolean; child?: Map<number, Rule> };

/** 按位解释 wire 值，不先转成 JS number。与描述集模式相同，所有 64 位整数都返回字符串。 */
function numeric(type: Rule["type"], value: string | number): unknown {
  const bits = BigInt(value);
  switch (type) {
    case "bool": return bits !== 0n;
    case "uint32": case "fixed32": return Number(BigInt.asUintN(32, bits));
    case "int32": case "sfixed32": return Number(BigInt.asIntN(32, bits));
    case "uint64": case "fixed64": return String(bits);
    case "int64": case "sfixed64": return String(BigInt.asIntN(64, bits));
    case "sint32": {
      const v = Number(BigInt.asUintN(32, bits));
      return (v >>> 1) ^ -(v & 1);
    }
    case "sint64": return String((bits >> 1n) ^ -(bits & 1n));
    case "float": {
      const view = Buffer.alloc(4);
      view.writeUInt32LE(Number(bits));
      return view.readFloatLE();
    }
    case "double": {
      const view = Buffer.alloc(8);
      view.writeBigUInt64LE(bits);
      return view.readDoubleLE();
    }
    default: malformed();
  }
}

function extract(data: Uint8Array, fields: unknown): Record<string, unknown> {
  let rules = 0;
  let items = 0;
  const budget = { fields: 0 };
  const utf8 = new TextDecoder("utf-8", { fatal: true, ignoreBOM: true });
  function compile(config: unknown, depth: number): Map<number, Rule> {
    if (depth > 12) throw new SourceError("LIMIT_EXCEEDED", "Protobuf 提取规则嵌套过深");
    const map = new Map<number, Rule>();
    for (const [name, raw] of Object.entries(objectArg(config))) {
      if (++rules > 256) throw new SourceError("LIMIT_EXCEEDED", "Protobuf 提取规则超过 256 项");
      const { field, type, repeated, fields } = objectArg(raw);
      if (!name.trim() || typeof field !== "number" || !Number.isInteger(field) || field < 1 ||
          field > 0x1fffffff || map.has(field)) invalid("无效或重复的字段号");
      if (typeof type !== "string" || !Object.hasOwn(wireTypes, type)) invalid("不支持的 Protobuf 字段类型");
      if (repeated != null && typeof repeated !== "boolean") invalid("repeated 必须是布尔值");
      if (type !== "message" && fields != null) invalid("仅 message 可包含 fields");
      map.set(field, {
        name, type: type as Rule["type"], repeated: repeated === true,
        child: type === "message" ? compile(fields, depth + 1) : undefined,
      });
    }
    if (!map.size) invalid("提取规则不能为空");
    return map;
  }
  function message(input: Uint8Array, plan: Map<number, Rule>): Record<string, unknown> {
    // 使用 Map，保证 __proto__、constructor 等合法输出名称也按普通数据字段处理。
    const result = new Map<string, unknown>();
    for (const rule of plan.values()) if (rule.repeated) result.set(rule.name, []);
    items += result.size + 1;
    if (items > MAX_ITEMS) throw new SourceError("LIMIT_EXCEEDED", "Protobuf 提取结果过大");
    for (const field of decodeRaw(input, budget)) {
      const rule = plan.get(field.field);
      if (!rule) continue;
      const wire = wireTypes[rule.type];
      const list = rule.repeated ? result.get(rule.name) as unknown[] : undefined;
      if (field.type === "bytes" && wire !== 2 && list) {
        for (const item of decodeRaw(field.value, budget, wire)) {
          if (item.type === "bytes") malformed();
          list.push(numeric(rule.type, item.value));
        }
        continue;
      }
      if (rawTypes[field.type] !== wire) malformed();
      let value: unknown;
      if (field.type !== "bytes") value = numeric(rule.type, field.value);
      else if (rule.child) value = message(field.value, rule.child);
      else if (rule.type === "bytes") value = field.value;
      else {
        try { value = utf8.decode(field.value); } catch { malformed(); }
      }
      if (list) list.push(value);
      else result.set(rule.name, value);
    }
    return Object.fromEntries(result);
  }
  return message(data, compile(fields, 0));
}
