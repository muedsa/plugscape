import { afterEach, describe, expect, it } from "vitest";
import { SourceError, http, storage } from "../src/index";

const globals = globalThis as Record<string, unknown>;

afterEach(() => {
  delete globals.__plugscape_call;
});

describe("sdk bridge", () => {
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
