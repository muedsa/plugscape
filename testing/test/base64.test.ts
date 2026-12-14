import { Base64, codec } from "@plugscape/sdk";
import { beforeEach, describe, expect, it } from "vitest";
import { createMockHost } from "../src/index";

beforeEach(() => {
  const host = createMockHost();
  return () => host.restore();
});

const standard = Base64.STANDARD_ALPHABET;
const reverse = standard.split("").reverse().join("");
const data = Uint8Array.of(0xfb, 0xff);

describe("原生 Base64 的测试宿主", () => {
  it("标准表、自定义表和 URL 安全表按各自的顺序编码，尊重视图范围", async () => {
    const view = Uint8Array.of(0, 0xfb, 0xff, 1).subarray(1, 3);
    expect(await codec.encodeBase64(view)).toBe("+/8=");
    expect(await codec.encodeBase64(view, reverse)).toBe("BAD=");
    expect(await codec.decodeBase64("BAD", reverse)).toEqual(data);
    const url = new Base64(Base64.URL_SAFE_ALPHABET, { padding: false });
    expect(await url.encode(view)).toBe("-_8");
    expect(await url.decode("-_8")).toEqual(data);
    await expect(url.decode("+/8")).rejects.toMatchObject({ code: "PARSE" });
    await expect(codec.decodeBase64("-_8")).rejects.toMatchObject({ code: "PARSE" });
  });

  it("覆盖全部字节值、空输入、所有尾块长度以及非 ASCII 码点", async () => {
    const unicode = "🌙星" + standard.slice(2);
    for (const alphabet of [standard, reverse, unicode]) {
      for (const padding of [true, false]) {
        const base64 = new Base64(alphabet, { padding });
        for (const length of [0, 1, 2, 3, 256, 257, 258]) {
          const bytes = Uint8Array.from({ length }, (_, index) => index);
          expect(await base64.decode(await base64.encode(bytes))).toEqual(bytes);
        }
      }
    }
    expect(await codec.encodeBase64(Uint8Array.of(0), unicode)).toBe("🌙🌙==");
    const custom = new Base64("=" + standard.slice(1), { padding: false });
    expect(await custom.decode("==")).toEqual(Uint8Array.of(0));
  });

  it("默认允许省略整个填充，空白和部分填充不能被 Node 静默吞掉", async () => {
    expect(await codec.decodeBase64("Zg")).toEqual(Uint8Array.of(102));
    const strict = new Base64(standard, { padding: true, ignoreWhitespace: true });
    expect(await strict.decode("\r Z\ng\t==\f")).toEqual(Uint8Array.of(102));
    await expect(strict.decode("Zg")).rejects.toMatchObject({ code: "PARSE" });
    await expect(new Base64(standard, { padding: false }).decode("Zg==")).rejects.toMatchObject({ code: "PARSE" });
    for (const text of ["A", "=AAA", "AA=A", "A===", "Zg=", "Zg===", "Zg==AA", "Z g==", "Zg!=", "Zh", "Zh==", "Zm9="]) {
      await expect(codec.decodeBase64(text)).rejects.toMatchObject({ code: "PARSE" });
    }
  });

  it("非法字符表和配置在两种操作中都被拒绝", async () => {
    for (const alphabet of ["", standard.slice(1), standard + "=", "B" + standard.slice(1),
      "=" + standard.slice(1), "\ud800" + standard.slice(1), " " + standard.slice(1)]) {
      const custom = new Base64(alphabet, { ignoreWhitespace: true });
      await expect(custom.encode(data)).rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
      await expect(custom.decode("")).rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
    }
    // @ts-expect-error JS 插件可能传入字符串，测试宿主也应拒绝。
    await expect(codec.encodeBase64(data, reverse, { padding: "false" })).rejects.toMatchObject({ code: "INVALID_ARGUMENT" });
    await expect(codec.encodeBase64(new Uint8Array(6 * 1024 * 1024 + 1))).rejects.toMatchObject({ code: "LIMIT_EXCEEDED" });
  });
});
