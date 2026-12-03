import { callNative } from "./internal/bridge.js";

export type TextEncoding =
  | "utf-8" | "utf-16le" | "utf-16be" | "us-ascii" | "iso-8859-1"
  | "gbk" | "gb18030" | "big5";

export type CompressFormat = "gzip" | "zlib" | "deflate-raw";
export type DecompressFormat = CompressFormat | "brotli";

/** 编码默认使用 UTF-8，fatal 开启时对非法输入报错。 */
export const codec = {
  encodeText(text: string, encoding?: TextEncoding, options?: { fatal?: boolean }): Promise<Uint8Array> {
    return callNative("codec.encodeText", [text, encoding, options]);
  },
  decodeText(data: Uint8Array, encoding?: TextEncoding, options?: { fatal?: boolean }): Promise<string> {
    return callNative("codec.decodeText", [data, encoding, options]);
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

export const protobuf = {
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
