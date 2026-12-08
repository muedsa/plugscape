import { readFileSync } from "node:fs";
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
