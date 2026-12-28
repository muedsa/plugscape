import type { SettingField } from "@plugscape/sdk";

const supportedTypes = new Set<string>([
  "text", "textarea", "password", "number", "switch", "checkbox", "select", "multiselect", "hidden",
] satisfies SettingField["type"][]);
const decimal = /^[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?$/;

function objectAt(value: unknown, path: string): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new TypeError(`${path} 必须是对象`);
  return value as Record<string, unknown>;
}

function stringAt(value: unknown, path: string): string {
  if (typeof value !== "string") throw new TypeError(`${path} 必须是字符串`);
  return value;
}

/**
 * 读取完整的 plugin.json 对象，只校验静态 settings 声明并返回宿主使用的默认值字典。
 * 可与 JSON Schema 校验配合使用，补充键、选项值唯一性及默认值是否属于候选项等跨字段检查。
 * 无 settings 时返回空字典。失败抛出含字段路径的 TypeError，避免输出默认值等敏感内容。
 */
export function validateManifestSettings(manifest: unknown): Record<string, string> {
  const { settings } = objectAt(manifest, "plugin.json");
  if (settings === undefined) return {};
  if (!Array.isArray(settings)) throw new TypeError("settings 必须是数组");
  const defaults = new Map<string, string>();
  for (const [index, item] of settings.entries()) {
    const path = `settings[${index}]`;
    const field = objectAt(item, path);
    const key = stringAt(field.key, `${path}.key`);
    if (!key.trim()) throw new TypeError(`${path}.key 不能为空`);
    if (defaults.has(key)) throw new TypeError(`${path}.key 与前面的设置键重复`);
    const type = stringAt(field.type, `${path}.type`);
    if (!supportedTypes.has(type)) throw new TypeError(`${path}.type 不是宿主支持的设置类型`);
    stringAt(field.label, `${path}.label`);
    if (field.placeholder != null) stringAt(field.placeholder, `${path}.placeholder`);
    if (field.required !== undefined && typeof field.required !== "boolean") {
      throw new TypeError(`${path}.required 必须是布尔值`);
    }

    const options = field.options === undefined ? [] : field.options;
    if (!Array.isArray(options)) throw new TypeError(`${path}.options 必须是数组`);
    if ((type === "select" || type === "multiselect") && options.length === 0) {
      throw new TypeError(`${path}.options 必须提供至少一个选项`);
    }
    const values = new Set<string>();
    for (const [i, entry] of options.entries()) {
      const optionPath = `${path}.options[${i}]`;
      const option = objectAt(entry, optionPath);
      if (!stringAt(option.label, `${optionPath}.label`).trim()) throw new TypeError(`${optionPath}.label 不能为空`);
      // 空字符串可表示“自动”。值按原文比较，显示名称允许相同。
      const value = stringAt(option.value, `${optionPath}.value`);
      if (values.has(value)) throw new TypeError(`${optionPath}.value 与同一设置的其他选项重复`);
      values.add(value);
    }
    defaults.set(key, settingDefault(type, field.default, values, `${path}.default`));
  }
  return Object.fromEntries(defaults);
}

function settingDefault(type: string, raw: unknown, values: Set<string>, path: string): string {
  const isBoolean = type === "switch" || type === "checkbox";
  // required 只约束用户提交，允许插件在用户首次填写前没有默认值。
  if (raw == null) return isBoolean ? "false" : type === "multiselect" ? "[]" : "";
  const value = stringAt(raw, path);
  if (isBoolean && value !== "true" && value !== "false") throw new TypeError(`${path} 必须是字符串 true 或 false`);
  if (type === "number" && (!decimal.test(value) || !Number.isFinite(Number(value)))) {
    throw new TypeError(`${path} 必须是有限的十进制数字字符串`);
  }
  if (type === "select" && !values.has(value)) throw new TypeError(`${path} 必须是已声明的选项值`);
  if (type === "multiselect") {
    let selected: unknown;
    try {
      selected = JSON.parse(value);
    } catch {
      throw new TypeError(`${path} 必须是有效的 JSON 数组字符串`);
    }
    if (!Array.isArray(selected) || !selected.every(item => typeof item === "string")) {
      throw new TypeError(`${path} 必须是由字符串数组编码而成的 JSON 字符串`);
    }
    if (selected.some(item => !values.has(item))) throw new TypeError(`${path} 包含未声明的选项值`);
    if (new Set(selected).size !== selected.length) throw new TypeError(`${path} 不能重复选择同一选项`);
  }
  return value;
}
