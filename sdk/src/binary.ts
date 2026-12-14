import { callNative } from "./internal/bridge.js";

export type TextEncoding =
  | "utf-8" | "utf-16le" | "utf-16be" | "us-ascii" | "iso-8859-1"
  | "gbk" | "gb18030" | "big5";

export type CompressFormat = "gzip" | "zlib" | "deflate-raw";
export type DecompressFormat = CompressFormat | "brotli";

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

/** 所有操作都返回新的字节数组，输入视图的偏移和长度会保留。 */
export const bytes = {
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

export const protobuf = {
  /** 按数组顺序编码，保留重复字段。字段号为 1–536870911，单次最多 16384 项。 */
  encodeRaw(fields: readonly ProtoRawField[]): Promise<Uint8Array> {
    return callNative("protobuf.encodeRaw", [fields]);
  },
  /** 顺序解出一层消息，不猜测长度前缀字段的类型。仅支持 wire type 0、1、2、5。 */
  decodeRaw(data: Uint8Array): Promise<ProtoRawField[]> {
    return callNative("protobuf.decodeRaw", [data]);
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
