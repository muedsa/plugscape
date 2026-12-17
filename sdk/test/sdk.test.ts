import { afterEach, describe, expect, it } from "vitest";
import { Base64, SourceError, binary, bytes, checksum, codec, crypto, dom, hls, http, json, protobuf, storage } from "../src/index";

const globals = globalThis as Record<string, unknown>;

afterEach(() => {
  delete globals.__plugscape_call;
});

describe("sdk bridge", () => {
  it("HLS、分包、校验和派生各使用一次原生调用，保留字节视图和参数顺序", async () => {
    const calls: unknown[] = [];
    globals.__plugscape_call = (method: string, args: unknown[]) => {
      calls.push([method, args]);
      return { value: method === "checksum.calculate" ? 0 : null };
    };
    const data = Uint8Array.of(9, 1).subarray(1);
    const frame = { headerSize: 1, lengthType: "uint8" } as const;
    const derive = { salt: data, iterations: 1, length: 32 };
    await hls.parse("#EXTM3U", { includeSegments: false });
    await bytes.splitFrames(data, frame);
    expect(await checksum.calculate("CRC32", data)).toBe(0);
    await crypto.pbkdf2("SHA-256", data, derive);
    expect(calls).toEqual([
      ["hls.parse", ["#EXTM3U", { includeSegments: false }]],
      ["bytes.splitFrames", [data, frame]],
      ["checksum.calculate", ["CRC32", data]],
      ["crypto.pbkdf2", ["SHA-256", data, derive]],
    ]);
  });

  it("连续处理和批次各只调用一次宿主，原始数据不会在 JS 侧展开或转为 JSON", async () => {
    const data = Uint8Array.of(9, 8, 1).subarray(1);
    const fields = { id: { field: 1, type: "uint64" } } as const;
    const steps = [{ op: "base64Decode" }, { op: "extract", fields }] as const;
    const calls: unknown[] = [];
    globals.__plugscape_call = (method: string, args: unknown[]) => {
      calls.push([method, args]);
      return { value: method === "binary.transform" ? { id: "1" } : null };
    };
    const result = await binary.transform("CAE=", steps);
    expect(result.id).toBe("1");
    await protobuf.decodeRawBatch([data, data]);
    await protobuf.extract(data, fields);
    await json.parse("null", { largeInteger: "string" });
    await dom.cleanTextBatch(["<b>a</b>", "b"]);
    await crypto.encryptBatch(data, []);
    await crypto.decryptBatch(data, []);
    expect(calls).toEqual([
      ["binary.transform", ["CAE=", steps]], ["protobuf.decodeRawBatch", [[data, data]]],
      ["protobuf.extract", [data, fields]], ["json.parse", ["null", { largeInteger: "string" }]],
      ["dom.cleanTextBatch", [["<b>a</b>", "b"], undefined]],
      ["crypto.encryptBatch", [data, []]], ["crypto.decryptBatch", [data, []]],
    ]);
  });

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

  it("按请求传递字节上限，结构化正文和 DOM 查询也保留该选项", async () => {
    const url = "https://example.test/item";
    const calls: unknown[] = [];
    globals.__plugscape_call = (method: string, [target, options]: unknown[]) => {
      calls.push([method, target, options]);
      return { value: { status: 200, text: "", document: null } };
    };
    await http.fetch(url, { method: "POST", body: { kind: "json", value: {} }, maxResponseBytes: 256 });
    await http.fetchDom(url, { request: { maxResponseBytes: 512 } });
    await http.fetch(url);
    expect(calls).toEqual([
      ["http.fetch", url, {
        method: "POST", headers: { "Content-Type": "application/json" }, body: "{}", maxResponseBytes: 256,
      }],
      ["http.fetchDom", url, { maxResponseBytes: 512 }],
      ["http.fetch", url, {}],
    ]);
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
