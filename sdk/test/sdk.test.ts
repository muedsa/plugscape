import { afterEach, describe, expect, it } from "vitest";
import { Base64, SourceError, codec, crypto, http, storage } from "../src/index";

const globals = globalThis as Record<string, unknown>;

afterEach(() => {
  delete globals.__plugscape_call;
});

describe("sdk bridge", () => {
  it("Base64 实例复用字符表，每次编解码只向宿主提交一次原始输入", async () => {
    const alphabet = Base64.STANDARD_ALPHABET.split("").reverse().join("");
    const options = { padding: false };
    const custom = new Base64(alphabet, options);
    const data = Uint8Array.of(0, 251, 255).subarray(1);
    const calls: unknown[] = [];
    globals.__plugscape_call = (method: string, args: unknown[]) => {
      calls.push([method, args]);
      return { value: method === "codec.encodeBase64" ? "BAD" : data };
    };
    expect(await custom.encode(data)).toBe("BAD");
    expect(await custom.decode("BAD")).toBe(data);
    await codec.encodeBase64(data);
    expect(calls).toEqual([
      ["codec.encodeBase64", [data, alphabet, options]],
      ["codec.decodeBase64", ["BAD", alphabet, options]],
      ["codec.encodeBase64", [data, undefined, undefined]],
    ]);
  });

  it("RSA 按原始字节和参数顺序调用宿主，并保留验签返回的 false", async () => {
    const options = { padding: "pss", hash: "SHA-256", saltLength: 0 } as const;
    const data = Uint8Array.of(0, 1, 2).subarray(1);
    const signature = Uint8Array.of(3, 4);
    const calls: unknown[] = [];
    globals.__plugscape_call = (method: string, args: unknown[]) => {
      calls.push([method, args]);
      return { value: method === "crypto.rsaSign" ? signature : false };
    };
    expect(await crypto.rsaSign(options, "private", data)).toBe(signature);
    expect(await crypto.rsaVerify(options, "public", data, signature)).toBe(false);
    expect(calls).toEqual([
      ["crypto.rsaSign", [options, "private", data]],
      ["crypto.rsaVerify", [options, "public", data, signature]],
    ]);
  });

  it("calls the host with typed arguments and returns its JSON value", async () => {
    globals.__plugscape_call = async (method: string, payload: [string, { responseType?: string }]) => {
      expect(method).toBe("http.fetch");
      const [url, init] = payload;
      expect(init.responseType).toBe("json");
      return { value: {
        status: 200,
        headers: { "content-type": "application/json" },
        headerValues: { "content-type": ["application/json"] },
        finalUrl: url,
        json: { ok: true },
      } };
    };

    const response = await http.fetch("https://example.com/api", { responseType: "json" });
    expect(response.status).toBe(200);
    expect(response.json).toEqual({ ok: true });
  });

  it("maps a host error envelope to SourceError", async () => {
    globals.__plugscape_call = async () =>
      JSON.stringify({
        __error: true,
        code: "AUTH_REQUIRED",
        message: "login required",
        pageId: "verify",
        args: { challengeId: "a-12" },
      });

    await expect(storage.get("token")).rejects.toMatchObject({
      name: "SourceError",
      code: "AUTH_REQUIRED",
      message: "login required",
      pageId: "verify",
      args: { challengeId: "a-12" },
    });
  });

  it("fails fast when the host bridge is missing", async () => {
    await expect(http.fetch("https://example.com")).rejects.toBeInstanceOf(SourceError);
  });
});
