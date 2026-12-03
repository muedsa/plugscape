import { callNative } from "./internal/bridge.js";

export interface PluginCookie {
  name: string;
  value: string;
  domain: string;
  path: string;
  hostOnly: boolean;
  secure: boolean;
  httpOnly: boolean;
  /** Unix 毫秒。null 表示未设截止时间。 */
  expiresAt: number | null;
}

export type CookieInput = Pick<PluginCookie, "name" | "value"> &
  Partial<Omit<PluginCookie, "name" | "value" | "hostOnly" | "expiresAt">> & { expiresAt?: number };

/** 通过 network 权限访问当前插件的加密 Cookie 仓库。 */
export const cookies = {
  list(url: string): Promise<PluginCookie[]> {
    return callNative("cookies.list", [url]);
  },
  /** 同名值按路径具体程度排序后取第一个。 */
  get(url: string, name: string): Promise<PluginCookie | null> {
    return callNative("cookies.get", [url, name]);
  },
  /** 字符串形式为一条 Set-Cookie 响应头值。 */
  set(url: string, value: CookieInput | string): Promise<void> {
    return callNative("cookies.set", [url, value]);
  },
  remove(url: string, filter: { name: string; domain?: string; path?: string }): Promise<number> {
    return callNative("cookies.remove", [url, filter]);
  },
  clear(): Promise<number> {
    return callNative("cookies.clear", []);
  },
  /** 按目标 URL 生成可用于播放器的 Cookie 头。 */
  header(url: string): Promise<string | null> {
    return callNative("cookies.header", [url]);
  },
};
