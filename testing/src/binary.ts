import { SourceError, type ProtoRawField } from "@plugscape/sdk";

export const MAX_BYTES = 8 * 1024 * 1024;
const FIELD_LIMIT = 16_384;
const MAX_ITEMS = 100_000;

function invalid(message: string): never {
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

export function binaryOperation(method: string, args: readonly unknown[]): unknown {
  if (method === "protobuf.encodeRaw") return encodeRaw(args[0]);
  if (method === "protobuf.decodeRaw") return decodeRaw(bytes(args[0]));
  if (method === "bytes.concat") {
    if (!Array.isArray(args[0])) invalid("parts 必须是数组");
    // Array.from 与宿主一样读取每个槽，稀疏数组的空槽也要报参数错误。
    const parts = Array.from(args[0], bytes);
    return new Uint8Array(Buffer.concat(parts));
  }
  const data = bytes(args[0]);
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

function decodeRaw(data: Uint8Array): ProtoRawField[] {
  const input = Buffer.from(data.buffer, data.byteOffset, data.byteLength);
  const result: ProtoRawField[] = [];
  let offset = 0;
  function malformed(): never {
    throw new SourceError("PARSE", "Protobuf 原始字段无效");
  }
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
    checkFields(result.length + 1);
    const tag = readVarint();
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
