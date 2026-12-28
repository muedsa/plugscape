import { readFileSync } from "node:fs";
import { validateManifestSettings } from "@plugscape/testing";
import Ajv from "ajv";
import { expect, it } from "vitest";
import manifest from "../plugin.json";

// 从示例声明的相对路径加载 Schema，同时检验开发者在编辑器里使用的引用。
const manifestFile = new URL("../plugin.json", import.meta.url);
const schemaFile = new URL(manifest.$schema, manifestFile);
const ajv = new Ajv({ allErrors: true });
const validate = ajv.compile(JSON.parse(readFileSync(schemaFile, "utf8")));

it("Simple 清单符合 SDK 的 JSON Schema", () => {
  expect(validate(manifest), ajv.errorsText(validate.errors)).toBe(true);
  // Schema 无法比较不同对象的 key、value，也无法判断默认值是否属于当前选项。
  expect(validateManifestSettings(manifest)).toEqual({ spotlightLayout: "poster" });
});

it("清单缺少 entry 时无法通过校验", () => {
  const incomplete: Partial<typeof manifest> = { ...manifest };
  delete incomplete.entry;

  expect(validate(incomplete)).toBe(false);
  expect(validate.errors).toContainEqual(expect.objectContaining({
    keyword: "required",
    params: { missingProperty: "entry" },
  }));
});

it.each([
  { title: "非法插件 ID", changes: { id: "Bad/Plugin" }, path: "/id", keyword: "pattern" },
  { title: "不支持的 API 主版本", changes: { apiVersion: "2.0" }, path: "/apiVersion", keyword: "pattern" },
  { title: "未知权限", changes: { permissions: ["cookies"] }, path: "/permissions/0", keyword: "enum" },
  {
    title: "非字符串设置默认值",
    changes: { settings: [{ key: "enabled", type: "switch", label: "启用", default: true }] },
    path: "/settings/0/default",
    keyword: "type",
  },
  { title: "拼错的能力字段", changes: { capabilities: { hom: true } }, path: "/capabilities", keyword: "additionalProperties" },
])("清单校验拒绝$title", ({ changes, path, keyword }) => {
  expect(validate({ ...manifest, ...changes })).toBe(false);
  expect(validate.errors).toContainEqual(expect.objectContaining({ instancePath: path, keyword }));
});

const option = { value: "hls", label: "HLS" };
const base = { key: "format", label: "格式", type: "text" };

it.each([
  { ...base, key: " \t" },
  { ...base, type: "select" },
  { ...base, type: "multiselect", options: [] },
  { ...base, type: "select", options: [option, option] },
  { ...base, type: "select", options: [{ ...option, label: " " }] },
  { ...base, type: "switch", default: "TRUE" },
  { ...base, type: "checkbox", default: "0" },
  { ...base, type: "number", default: "NaN" },
  { ...base, type: "multiselect", options: [option], default: "[1]" },
])("Schema 和测试包均拒绝无效的静态设置 %#", (field) => {
  const invalid = { ...manifest, settings: [field] };
  expect(validate(invalid)).toBe(false);
  expect(() => validateManifestSettings(invalid)).toThrow(/settings\[0\]/);
});

it("允许显式空选项、特殊字符、科学计数法和未填写的必填项", () => {
  const options = [{ label: "自动", value: "" }, { label: "备用", value: '线路, "二"' }];
  const valid = {
    ...manifest,
    settings: [
      { ...base, type: "select", options, default: "" },
      { ...base, key: "formats", type: "multiselect", options, default: JSON.stringify(options.map(o => o.value)) },
      { ...base, key: "scale", type: "number", default: "-1.25e+2" },
      { ...base, key: "enable", type: "switch", default: null },
      { ...base, key: "account", required: true },
    ],
  };
  expect(validate(valid), ajv.errorsText(validate.errors)).toBe(true);
  expect(validateManifestSettings(valid)).toMatchObject({ format: "", scale: "-1.25e+2", enable: "false", account: "" });
});
