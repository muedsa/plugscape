import { settings } from "@plugscape/sdk";
import { describe, expect, it } from "vitest";
import { createMockHost, validateManifestSettings } from "../src/index";

const base = { key: "quality", label: "优先清晰度", type: "select" };
const options = [{ label: "自动", value: "" }, { label: "高清", value: "hd" }];
const select = { ...base, options };
const multiple = { ...select, key: "formats", type: "multiselect" };

describe("清单静态设置", () => {
  it("按控件类型补齐缺省值，保留显式默认值的原始字符串", () => {
    expect(validateManifestSettings({})).toEqual({});
    const manifest = {
      settings: [
        { ...select, default: "" },
        multiple,
        { key: "tags", type: "multiselect", label: "标签", options, default: '[ "hd", "" ]' },
        { key: "enabled", type: "switch", label: "启用" },
        { key: "confirm", type: "checkbox", label: "确认", default: null, required: true },
        { key: "pages", type: "number", label: "数量", default: "1e2" },
        { key: "account", type: "text", label: "账号", required: true },
        { key: "token", type: "password", label: "令牌" },
        { key: "note", type: "textarea", label: "备注", default: "一\n二" },
        { key: "id", type: "hidden", label: "", default: "1" },
      ],
    };
    expect(validateManifestSettings(manifest)).toEqual({
      quality: "", formats: "[]", tags: '[ "hd", "" ]', enabled: "false", confirm: "false", pages: "1e2",
      account: "", token: "", note: "一\n二", id: "1",
    });
  });

  it.each([
    { fields: [null], path: "settings[0]" },
    { fields: [select, { ...base, label: "另一个字段", type: "hidden" }], path: "settings[1].key" },
    { fields: [{ ...base, type: "unknown" }], path: "settings[0].type" },
    { fields: [{ ...base, options: [...options, { label: "重复", value: "" }] }], path: "settings[0].options[2].value" },
    { fields: [{ ...base, options: [{ label: "标签", value: 2 }] }], path: "settings[0].options[0].value" },
    { fields: [{ ...base, type: "switch", default: true }], path: "settings[0].default" },
    { fields: [{ ...base, type: "number", default: "1e999" }], path: "settings[0].default" },
    { fields: [{ ...select, default: "missing" }], path: "settings[0].default" },
    { fields: [{ ...multiple, default: "hd" }], path: "settings[0].default" },
    { fields: [{ ...multiple, default: '["hd", "hd"]' }], path: "settings[0].default" },
    { fields: [{ ...multiple, default: '["missing"]' }], path: "settings[0].default" },
  ])("校验失败指出具体路径 $path", ({ fields, path }) => {
    expect(() => validateManifestSettings({ settings: fields })).toThrow(path);
  });

  it("模拟宿主优先返回已保存的值，只允许读取清单中声明的键", async () => {
    const host = createMockHost({
      manifest: { settings: [
        { ...select, default: "hd" },
        multiple,
        { key: "__proto__", label: "原样保留", type: "text", default: "ok" },
      ] },
      settings: { quality: "", removed: "old" },
    });
    try {
      expect(await settings.get("quality")).toBe("");
      expect(await settings.get("formats")).toBe("[]");
      expect(await settings.get("removed")).toBeNull();
      expect(await settings.get("__proto__")).toBe("ok");
      expect(await settings.get("constructor")).toBeNull();
    } finally {
      host.restore();
    }
  });

  it("错误清单不替换已安装的模拟桥，也不在错误中包含字段值", async () => {
    const host = createMockHost({ settings: { layout: "wide" } });
    try {
      const manifest = { settings: [{ ...multiple, default: "private-value" }] };
      expect(() => createMockHost({ manifest })).toThrow(/^settings\[0\]\.default (?!.*private-value)/);
      expect(await settings.get("layout")).toBe("wide");
    } finally {
      host.restore();
    }
  });
});
