import { callNative } from "./internal/bridge.js";
import type { CipherOptions } from "./crypto.js";

export type TextEncoding =
  | "utf-8" | "utf-16le" | "utf-16be" | "us-ascii" | "iso-8859-1"
  | "gbk" | "gb18030" | "big5";

export type CompressFormat = "gzip" | "zlib" | "deflate-raw";
export type DecompressFormat = CompressFormat | "brotli";

export interface JsonParseOptions {
  /** JSON 数值默认按 JS number 读取。string 仅保留超出安全整数范围的十进制整数字面量。 */
  largeInteger?: "number" | "string";
}

export const json = {
  /** 在转换成 JS number 前判断精度。传入原始 JSON 文本或 UTF-8 字节。 */
  parse(input: string | Uint8Array, options?: JsonParseOptions): Promise<unknown> {
    return callNative("json.parse", [input, options]);
  },
};

export interface Base64Options {
  /**
   * 省略时编码补 "="，解码接受规范填充或完全省略填充。
   * true 要求按四字符一组补齐，false 禁用填充，允许 "=" 作为自定义表中的普通字符。
   */
  padding?: boolean;
  /** 解码时忽略 ASCII 空格、制表、换行、回车和换页符。默认关闭，开启时字符表不能包含这些字符。 */
  ignoreWhitespace?: boolean;
}

/** 文本与二进制编解码均由宿主执行。文本默认使用 UTF-8，fatal 开启时对非法输入报错。 */
export const codec = {
  encodeText(text: string, encoding?: TextEncoding, options?: { fatal?: boolean }): Promise<Uint8Array> {
    return callNative("codec.encodeText", [text, encoding, options]);
  },
  decodeText(data: Uint8Array, encoding?: TextEncoding, options?: { fatal?: boolean }): Promise<string> {
    return callNative("codec.decodeText", [data, encoding, options]);
  },
  /** 将字节编码为 Base64。alphabet 按 0–63 排列，省略时使用 RFC 4648 标准表。 */
  encodeBase64(data: Uint8Array, alphabet?: string, options?: Base64Options): Promise<string> {
    return callNative("codec.encodeBase64", [data, alphabet, options]);
  },
  /** 解出原始字节。表外字符、错误填充或非零尾部填充位会导致 PARSE 错误。 */
  decodeBase64(text: string, alphabet?: string, options?: Base64Options): Promise<Uint8Array> {
    return callNative("codec.decodeBase64", [text, alphabet, options]);
  },
};

/**
 * 复用同一协议的字符表和选项。实例只保存配置，不持有宿主资源，无需 close。
 * 自定义表必须包含 64 个互不重复的 Unicode 码点，不要在末尾追加填充符。
 * 宿主在调用 encode / decode 时校验配置，无效配置会抛出 INVALID_ARGUMENT。
 *
 * @example
 * ```ts
 * const base64 = new Base64(Base64.URL_SAFE_ALPHABET, { padding: false });
 * const text = await base64.encode(Uint8Array.of(251, 255)); // "-_8"
 * const data = await base64.decode(text);
 * ```
 */
export class Base64 {
  static readonly STANDARD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  static readonly URL_SAFE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

  constructor(
    readonly alphabet: string = Base64.STANDARD_ALPHABET,
    private readonly options?: Base64Options,
  ) {}

  encode(data: Uint8Array): Promise<string> {
    return codec.encodeBase64(data, this.alphabet, this.options);
  }

  decode(text: string): Promise<Uint8Array> {
    return codec.decodeBase64(text, this.alphabet, this.options);
  }
}

export type FrameLengthType = "uint8" | "uint16" | "uint24" | "uint32";

/** 面向有长度前缀的二进制协议。偏移从每个包的起点计算，长度单位均为字节。 */
export interface FrameOptions {
  /** 固定包头长度。设置 headerLength 后，此值表示允许的最小包头长度。 */
  headerSize: number;
  /** 包长字段必须完整位于固定包头内，偏移默认为 0。 */
  lengthOffset?: number;
  lengthType: FrameLengthType;
  /** 两个长度字段共用字节序，默认大端。 */
  endian?: "big" | "little";
  /** 默认 true。为 false 时，包长字段仅表示正文长度，宿主会加上实际包头长度。 */
  lengthIncludesHeader?: boolean;
  /** 额外加到总包长的有符号偏移，默认 0。例如长度不含自身的 4 字节时填 4。 */
  lengthAdjustment?: number;
  /** 有扩展包头时，从固定部分读出完整包头长度，包含固定部分自身。 */
  headerLength?: { offset: number; type: FrameLengthType };
  /** 单个完整包的上限，默认 1 MiB，最大 8 MiB。 */
  maxFrameSize?: number;
}

export interface FrameResult {
  /** 按输入顺序返回完整包，正文保留协议可能使用的终止符。 */
  frames: { header: Uint8Array; body: Uint8Array }[];
  /** 尚未凑齐一包的尾部。由插件在同一连接下次收到数据时拼接，断线时丢弃。 */
  remaining: Uint8Array;
}

export const checksum = {
  /** 返回 0 到 0xffffffff 的无符号整数。仅用于校验传输差错，不能代替消息认证。 */
  calculate(algorithm: "CRC32" | "Adler32", data: Uint8Array): Promise<number> {
    return callNative("checksum.calculate", [algorithm, data]);
  },
};

/** 操作不会修改输入，只读取视图内的字节。 */
export const bytes = {
  /** 无状态分包，每次最多 4096 个完整包。长度非法或超限时整次调用失败。 */
  splitFrames(data: Uint8Array, options: FrameOptions): Promise<FrameResult> {
    return callNative("bytes.splitFrames", [data, options]);
  },
  /** 按顺序拼接，空列表得到空数组。 */
  concat(parts: readonly Uint8Array[]): Promise<Uint8Array> {
    return callNative("bytes.concat", [parts]);
  },
  /** 逐字节与非空 key 循环异或。仅用于协议字节处理，不提供安全加密。 */
  xor(data: Uint8Array, key: Uint8Array): Promise<Uint8Array> {
    return callNative("bytes.xor", [data, key]);
  },
  /**
   * 每个块内输出位置 i 取自输入位置 order[i]。order 须为 0 到块长减一的完整排列。
   * 块长为 1–256，data 必须由完整的块组成。
   */
  permuteBlocks(data: Uint8Array, order: readonly number[]): Promise<Uint8Array> {
    return callNative("bytes.permuteBlocks", [data, order]);
  },
};

export const compression = {
  /** level 允许 0 到 9，省略时使用宿主的默认压缩级别。 */
  compress(format: CompressFormat, data: Uint8Array, options?: { level?: number }): Promise<Uint8Array> {
    return callNative("compression.compress", [format, data, options]);
  },
  /** 读取时按实际输出字节限制大小，默认上限 8 MiB。 */
  decompress(format: DecompressFormat, data: Uint8Array, options?: { maxOutputBytes?: number }): Promise<Uint8Array> {
    return callNative("compression.decompress", [format, data, options]);
  },
};

export const assets = {
  /** relativePath 相对于当前插件包的根目录。 */
  readBytes(relativePath: string): Promise<Uint8Array> {
    return callNative("assets.readBytes", [relativePath]);
  },
};

export type ProtoValue = number | string | boolean | Uint8Array | ProtoObject | ProtoValue[];
export type ProtoObject = { [key: string]: ProtoValue };

export interface ProtoSchema {
  /** 使用完整消息名与原始字段名，64 位整数为十进制字符串。 */
  decode(messageType: string, data: Uint8Array): Promise<ProtoObject>;
  encode(messageType: string, value: ProtoObject): Promise<Uint8Array>;
  close(): Promise<void>;
}

/**
 * 无描述集时仅表示线上的无符号数值和字节。64 位值超过 JS 安全整数范围时使用十进制字符串。
 * bytes 可能表示文本、嵌套消息或 packed 数组，具体含义由插件决定。
 */
export type ProtoRawField =
  | { field: number; type: "varint" | "fixed64"; value: number | string }
  | { field: number; type: "fixed32"; value: number }
  | { field: number; type: "bytes"; value: Uint8Array };

/** 只声明需要的字段。嵌套消息须提供 fields，同层中字段号不能重复。 */
export type ProtoField = { field: number; repeated?: boolean } & (
  | { type: "bool" | "bytes" | "string" | "float" | "double"
      | "uint32" | "int32" | "sint32" | "fixed32" | "sfixed32"
      | "uint64" | "int64" | "sint64" | "fixed64" | "sfixed64"; fields?: never }
  | { type: "message"; fields: ProtoFields }
);
export interface ProtoFields { [name: string]: ProtoField }

type ScalarValue<T extends ProtoField["type"]> =
  T extends "bytes" ? Uint8Array :
  T extends "bool" ? boolean :
  T extends "string" | "uint64" | "int64" | "sint64" | "fixed64" | "sfixed64" ? string : number;

type ExtractedValue<F extends ProtoField> =
  F extends { type: "message"; fields: infer Q extends ProtoFields } ? ProtoResult<Q> : ScalarValue<F["type"]>;

// 字面量没有声明 repeated 时只返回单值。规则来自运行时且 repeated 为 boolean 时保留两种可能。
type OptionalValue<F extends ProtoField> = ExtractedValue<F> | (
  "repeated" extends keyof F ? true extends F["repeated"] ? ExtractedValue<F>[] : never : never
);

/** 64 位整数字段一律使用十进制字符串。未出现的单值字段省略，重复字段返回空数组。 */
export type ProtoResult<Q extends ProtoFields> = {
  -readonly [K in keyof Q as Q[K] extends { repeated: true } ? K : never]: ExtractedValue<Q[K]>[];
} & {
  -readonly [K in keyof Q as Q[K] extends { repeated: true } ? never : K]?: OptionalValue<Q[K]>;
};

export const protobuf = {
  /** 按数组顺序编码，保留重复字段。字段号为 1–536870911，单次最多 16384 项。 */
  encodeRaw(fields: readonly ProtoRawField[]): Promise<Uint8Array> {
    return callNative("protobuf.encodeRaw", [fields]);
  },
  /** 顺序解出一层消息，不猜测长度前缀字段的类型。仅支持 wire type 0、1、2、5。 */
  decodeRaw(data: Uint8Array): Promise<ProtoRawField[]> {
    return callNative("protobuf.decodeRaw", [data]);
  },
  /** 按输入顺序逐条解码，最多 4096 条消息，整批共用 16384 个字段的预算。 */
  decodeRawBatch(inputs: readonly Uint8Array[]): Promise<ProtoRawField[][]> {
    return callNative("protobuf.decodeRawBatch", [inputs]);
  },
  /** 一次提取嵌套字段，跳过未声明的内容。重复数值字段兼容 packed 与非 packed 编码。 */
  extract<const Q extends ProtoFields>(data: Uint8Array, fields: Q): Promise<ProtoResult<Q>> {
    return callNative("protobuf.extract", [data, fields]);
  },
  /** 加载包含传递依赖的 protoc FileDescriptorSet。 */
  async load(descriptorSet: Uint8Array): Promise<ProtoSchema> {
    const id = await callNative<number>("protobuf.load", [descriptorSet]);
    return {
      decode: (messageType, data) => callNative("protobuf.decode", [id, messageType, data]),
      encode: (messageType, value) => callNative("protobuf.encode", [id, messageType, value]),
      close: () => callNative("protobuf.close", [id]),
    };
  },
};

/** 连续处理只允许本地数据操作。JSON 与 Protobuf 的结构化结果只能出现在最后一步。 */
export type TransformStep =
  | ({ op: "base64Decode" | "base64Encode"; alphabet?: string } & Base64Options)
  | { op: "decodeText" | "encodeText"; encoding?: TextEncoding; fatal?: boolean }
  | { op: "encrypt" | "decrypt"; cipher: CipherOptions; key: Uint8Array }
  | { op: "decompress"; format: DecompressFormat; maxOutputBytes?: number }
  | { op: "compress"; format: CompressFormat; level?: number }
  | { op: "xor"; key: Uint8Array }
  | { op: "permuteBlocks"; order: readonly number[] }
  | ({ op: "parseJson" } & JsonParseOptions)
  | { op: "decodeRaw" }
  | { op: "extract"; fields: ProtoFields };

type BinaryOutput<T extends TransformStep["op"]> =
  T extends "base64Encode" | "decodeText" ? string : Uint8Array;

type TransformResult<S extends readonly TransformStep[]> =
  S extends readonly [...unknown[], infer Last extends TransformStep] ?
    Last extends { op: "parseJson" } ? unknown :
    Last extends { op: "decodeRaw" } ? ProtoRawField[] :
    Last extends { op: "extract"; fields: infer Q extends ProtoFields } ? ProtoResult<Q> :
    BinaryOutput<Last["op"]>
  : unknown;

export const binary = {
  /** 顺序执行 1–16 步，每一步都受宿主大小限制。任一步失败立即终止，仅返回最后的结果。 */
  transform<const S extends readonly TransformStep[]>(input: string | Uint8Array, steps: S): Promise<TransformResult<S>> {
    return callNative("binary.transform", [input, steps]);
  },
};
