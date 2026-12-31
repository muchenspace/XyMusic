import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { decodeLyrics } from "../src/infrastructure/lyrics/decodeLyrics";
import type { LyricResource } from "../src/infrastructure/lyrics/LyricsParser";
import type { DecodeResult } from "../src/infrastructure/lyrics/lyrics.worker";

const resource: LyricResource = { language: "und", format: "PLAIN", timing: "LINE", offsetTenths: 0, content: "line" };
const workers: TestWorker[] = [];

class TestWorker {
  onmessage: ((event: MessageEvent<DecodeResult>) => void) | null = null;
  onerror: ((event: ErrorEvent) => void) | null = null;
  onmessageerror: (() => void) | null = null;
  postMessage = vi.fn();
  terminate = vi.fn();

  constructor() {
    workers.push(this);
  }
}

describe("lyrics decoding lifetime", () => {
  beforeEach(() => {
    workers.length = 0;
    vi.stubGlobal("Worker", TestWorker);
  });
  afterEach(() => vi.unstubAllGlobals());

  it("does not start a worker for an already cancelled track", async () => {
    const controller = new AbortController();
    controller.abort();
    await expect(decodeLyrics("track", resource, controller.signal)).rejects.toMatchObject({ name: "AbortError" });
    expect(workers).toHaveLength(0);
  });

  it("releases only the superseded track and detaches callbacks on completion", async () => {
    const controller = new AbortController();
    const first = decodeLyrics("one", resource, controller.signal);
    const second = decodeLyrics("two", resource);
    controller.abort();
    await expect(first).rejects.toMatchObject({ name: "AbortError" });
    expect(workers[0]!.terminate).toHaveBeenCalledOnce();
    expect(workers[0]!.onmessage).toBeNull();
    expect(workers[1]!.terminate).not.toHaveBeenCalled();
    expect(workers[1]!.postMessage).toHaveBeenCalledWith({ trackId: "two", resource });
    workers[1]!.onmessage?.(new MessageEvent("message", { data: { lyrics: null } }));
    await expect(second).resolves.toBeNull();
    expect(workers[1]!.terminate).toHaveBeenCalledOnce();
    expect(workers[1]!.onmessage).toBeNull();
  });

  it("preserves parser errors and releases failed workers", async () => {
    const result = decodeLyrics("one", resource);
    workers[0]!.onmessage?.(new MessageEvent("message", { data: { error: "invalid timing" } }));
    await expect(result).rejects.toThrow("invalid timing");
    expect(workers[0]!.terminate).toHaveBeenCalledOnce();
    const second = decodeLyrics("two", resource);
    workers[1]!.onmessageerror?.();
    await expect(second).rejects.toThrow("Cannot deserialize lyrics");
    expect(workers[1]!.terminate).toHaveBeenCalledOnce();
  });
});
