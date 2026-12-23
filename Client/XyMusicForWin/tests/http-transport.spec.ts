import { afterEach, describe, expect, it, vi } from "vitest";
import { HttpTransport } from "../src/infrastructure/http/HttpTransport";

const url = new URL("https://music.example.test/api/v1/tracks");

describe("streamed HTTP response decoding", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("preserves UTF-8 characters and a leading BOM across byte boundaries", async () => {
    const data = { title: "旋律 🎵" };
    const bytes = new TextEncoder().encode("\uFEFF" + JSON.stringify(data));
    const response = new Response(new ReadableStream({
      start(controller) {
        for (const byte of bytes) controller.enqueue(Uint8Array.of(byte));
        controller.close();
      },
    }));
    vi.stubGlobal("fetch", vi.fn(async () => response));
    const transport = new HttpTransport(1_000, bytes.length);
    expect(await transport.parse(await transport.send(url))).toEqual(data);
  });

  it.each([true, false])("cancels oversized responses, declared length=%s", async (declared) => {
    const cancel = vi.fn();
    const response = new Response(new ReadableStream({
      start(controller) { controller.enqueue(new Uint8Array(8)); },
      cancel,
    }), { headers: declared ? { "Content-Length": "8" } : {} });
    vi.stubGlobal("fetch", vi.fn(async () => response));
    await expect(new HttpTransport(1_000, 7).send(url)).rejects.toMatchObject({ code: "RESPONSE_TOO_LARGE" });
    expect(cancel).toHaveBeenCalledOnce();
    expect(response.body?.locked).toBe(false);
  });
});
