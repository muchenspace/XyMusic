import type { LyricsDecoder } from "./LyricsParser";
import type { DecodeRequest, DecodeResult } from "./lyrics.worker";

// A track owns its parse job. Cancelling it must also stop synchronous work inside the worker.
export const decodeLyrics: LyricsDecoder = (trackId, resource, signal) => new Promise((resolve, reject) => {
  const cancellation = () => signal?.reason ?? new DOMException("Lyrics cancelled", "AbortError");
  if (signal?.aborted) {
    reject(cancellation());
    return;
  }

  const worker = new Worker(new URL("./lyrics.worker.ts", import.meta.url), { type: "module" });
  function cleanup(): void {
    signal?.removeEventListener("abort", abort);
    worker.onmessage = worker.onerror = worker.onmessageerror = null;
    worker.terminate();
  }
  function fail(cause: unknown): void {
    cleanup();
    reject(cause);
  }
  function abort(): void {
    fail(cancellation());
  }
  signal?.addEventListener("abort", abort, { once: true });
  worker.onmessage = ({ data }: MessageEvent<DecodeResult>) => {
    cleanup();
    if ("error" in data) reject(new Error(data.error));
    else resolve(data.lyrics);
  };
  worker.onerror = event => fail(new Error(event.message || "Lyrics decoding failed"));
  worker.onmessageerror = () => fail(new Error("Cannot deserialize lyrics"));
  try {
    worker.postMessage({ trackId, resource } satisfies DecodeRequest);
  } catch (cause) {
    fail(cause);
  }
});
