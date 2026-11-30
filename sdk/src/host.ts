import { call, hostCall } from "./internal/bridge.js";

/** 按插件 ID 隔离的 JSON 键值存储。清单需声明 `storage` 权限，适合保存普通配置和小型缓存。 */
export const storage = {
  /** 读取指定键，缺失或保存值为 `null` 时返回 `null`。泛型仅提供 TypeScript 类型提示。 */
  async get<T = unknown>(key: string): Promise<T | null> {
    const result = await call<{ value: T | null }>("storage.get", { key });
    return result?.value ?? null;
  },
  /** 写入能通过 JSON 序列化的值。同名键会覆盖，账号凭据应存入 `secrets`。 */
  async set(key: string, value: unknown): Promise<void> {
    await call("storage.set", { key, value });
  },
  /** 删除当前插件的一条存储记录。 */
  async delete(key: string): Promise<void> {
    await call("storage.delete", { key });
  },
  /** 列出当前插件 `storage` 命名空间的键。 */
  async keys(): Promise<string[]> {
    const result = await call<{ keys: string[] }>("storage.keys");
    return result?.keys ?? [];
  },
};

/** 读取用户在宿主设置页保存的插件设置。可在 `init` 中加载并在会话内使用。 */
export const settings = {
  /**
   * `key` 对应 `plugin.json` 的 `settings` 条目。优先返回用户保存值，再使用清单默认值。
   * 未声明的键返回 `null`。数字、布尔和多选都以字符串返回，使用前按字段类型转换。
   */
  async get(key: string): Promise<string | null> {
    const result = await call<{ value: string | null }>("settings.get", { key });
    return result?.value ?? null;
  },
};

/** App 按插件加密保存的凭据字符串，例如登录令牌。清单需声明 `secrets` 权限。 */
export const secrets = {
  /** 读取插件自己保存的凭据，缺失时返回 `null`。 */
  async get(key: string): Promise<string | null> {
    const result = await call<{ value: string | null }>("secrets.get", { key });
    return result?.value ?? null;
  },
  /** 保存一条凭据。需要保存多个字段时，可以把对象编码为 JSON 字符串。 */
  async set(key: string, value: string): Promise<void> {
    await call("secrets.set", { key, value });
  },
  /** 删除一条凭据，可在账号退出或确认登录失效时调用。 */
  async delete(key: string): Promise<void> {
    await call("secrets.delete", { key });
  },
};

function logAt(level: "info" | "warn" | "error", args: unknown[]): void {
  const message = args
    .map((value) => (typeof value === "string" ? value : JSON.stringify(value)))
    .join(" ");
  void Promise.resolve(hostCall()("log.write", JSON.stringify({ level, message }))).catch(
    () => undefined,
  );
}

/** 将诊断信息写到宿主日志。对象按 JSON 编码，记录状态和错误时请省略 Cookie 等凭据。 */
export const log = {
  info: (...args: unknown[]): void => logAt("info", args),
  warn: (...args: unknown[]): void => logAt("warn", args),
  error: (...args: unknown[]): void => logAt("error", args),
};
