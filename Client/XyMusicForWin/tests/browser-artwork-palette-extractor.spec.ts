import { afterEach, describe, expect, it, vi } from "vitest";
import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { BrowserArtworkPaletteExtractor } from "../src/infrastructure/media/BrowserArtworkPaletteExtractor";
import type { PaletteCommand, PaletteReply } from "../src/infrastructure/media/artworkPalette.worker";

const url = "https://music.test/api/v1/assets/11111111-1111-1111-1111-111111111111/12345";
const palette = [{ color: { r: 40, g: 104, b: 188 }, weight: 1 }] as const;

class TestWorker {
  static instances: TestWorker[] = [];
  readonly messages: PaletteCommand[] = [];
  readonly terminate = vi.fn();
  onmessage: ((message: { data: PaletteReply }) => void) | null = null;
  onerror: ((error: { message: string }) => void) | null = null;
  constructor() { TestWorker.instances.push(this); }
  postMessage(command: PaletteCommand): void { this.messages.push(command); }
}

async function workerScope() {
  const data = new Uint8ClampedArray(64 * 64 * 4);
  for (let i = 0; i < data.length; i += 4) data.set([40, 104, 188, 255], i);
  const drawImage = vi.fn();
  const close = vi.fn();
  const postMessage = vi.fn<(reply: PaletteReply) => void>();
  const scope = { postMessage, onmessage: (_event: { data: PaletteCommand }) => {} };
  vi.stubGlobal("self", scope);
  vi.stubGlobal("OffscreenCanvas", class {
    getContext() { return { drawImage, clearRect: vi.fn(), getImageData: () => ({ data }) }; }
  });
  vi.stubGlobal("createImageBitmap", vi.fn(async () => ({ width: 128, height: 48, close })));
  await import("../src/infrastructure/media/artworkPalette.worker");
  return { scope, postMessage, drawImage, close };
}

afterEach(() => {
  TestWorker.instances = [];
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  vi.resetModules();
});

describe("browser artwork worker", () => {
  it("shares one lazy worker, cancels individual tasks, ignores late results and releases the worker", async () => {
    vi.stubGlobal("Worker", TestWorker);
    const extractor = new BrowserArtworkPaletteExtractor();
    expect(TestWorker.instances).toHaveLength(0);
    const first = createCancellation();
    const cancelled = extractor.extract(url, first);
    const second = extractor.extract(url, createCancellation());
    expect(TestWorker.instances).toHaveLength(1);
    const worker = TestWorker.instances[0];
    first.abort();
    await expect(cancelled).rejects.toMatchObject({ name: "AbortError" });
    expect(worker.messages).toEqual([
      { kind: "read", id: 1, url: `${url}?size=128` },
      { kind: "read", id: 2, url: `${url}?size=128` },
      { kind: "cancel", id: 1 },
    ]);
    worker.onmessage?.({ data: { id: 1, kind: "result", palette: null } });
    worker.onmessage?.({ data: { id: 2, kind: "result", palette } });
    const result = await second;
    expect(result).toEqual(palette);
    expect(Object.isFrozen(result?.[0].color)).toBe(true);
    const pending = extractor.extract(url, createCancellation());
    extractor.dispose();
    await expect(pending).rejects.toMatchObject({ name: "AbortError" });
    expect(worker.terminate).toHaveBeenCalledOnce();
    expect(worker.onmessage).toBeNull();
  });

  it("rejects worker failures and creates a fresh worker on the next request", async () => {
    vi.stubGlobal("Worker", TestWorker);
    const extractor = new BrowserArtworkPaletteExtractor();
    const one = extractor.extract(url, createCancellation());
    TestWorker.instances[0].onerror?.({ message: "render failure" });
    await expect(one).rejects.toThrow("render failure");
    const two = extractor.extract(url, createCancellation());
    TestWorker.instances[1].onmessage?.({ data: { id: 2, kind: "error", message: "decode failed" } });
    await expect(two).rejects.toThrow("decode failed");
    extractor.dispose();
  });

  it.each([true, false])("samples only the centered visible square and closes the bitmap (reload=%s)", async reload => {
    const fetchMock = vi.fn();
    if (reload) fetchMock.mockRejectedValueOnce(new TypeError("no-CORS HTTP cache entry"));
    fetchMock.mockResolvedValue({ ok: true, status: 200, blob: async () => new Blob(["bitmap"]) });
    vi.stubGlobal("fetch", fetchMock);
    const { scope, postMessage, drawImage, close } = await workerScope();
    scope.onmessage({ data: { kind: "read", id: 1, url } });
    await vi.waitFor(() => expect(postMessage).toHaveBeenCalledOnce());
    expect(fetchMock).toHaveBeenCalledTimes(reload ? 2 : 1);
    expect(fetchMock).toHaveBeenNthCalledWith(1, url, { mode: "cors", signal: expect.anything() });
    if (reload) expect(fetchMock).toHaveBeenNthCalledWith(2, url, { mode: "cors", cache: "reload", signal: expect.anything() });
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 40, 0, 48, 48, 0, 0, 64, 64);
    expect(close).toHaveBeenCalledOnce();
    expect(postMessage).toHaveBeenCalledWith({ id: 1, kind: "result", palette });
  });

  it("distinguishes a missing asset, a transient HTTP error and a cancelled fetch", async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({ status: 404 }).mockResolvedValueOnce({ status: 503 })
      .mockImplementationOnce((_url, { signal }) => new Promise((_resolve, reject) => {
        signal.addEventListener("abort", () => reject(signal.reason));
      }));
    vi.stubGlobal("fetch", fetchMock);
    const { scope, postMessage } = await workerScope();
    for (const id of [1, 2, 3]) scope.onmessage({ data: { kind: "read", id, url } });
    scope.onmessage({ data: { kind: "cancel", id: 3 } });
    await vi.waitFor(() => expect(postMessage).toHaveBeenCalledTimes(2));
    expect(postMessage).toHaveBeenCalledWith({ id: 1, kind: "result", palette: null });
    expect(postMessage).toHaveBeenCalledWith({ id: 2, kind: "error", message: "Artwork HTTP 503" });
    expect(fetchMock).toHaveBeenCalledTimes(3);
    expect(fetchMock.mock.calls[2][1].signal.aborted).toBe(true);
  });
});
