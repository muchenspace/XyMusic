import type { ArtworkCancellation, ArtworkPaletteExtractor } from "../../application/ports/ArtworkPaletteExtractor";
import { artworkPalette, type ArtworkPalette } from "../../domain/artworkPalette";
import { artworkVariantUrl } from "../../shared/artworkVariant";
import type { PaletteCommand, PaletteReply } from "./artworkPalette.worker";

interface PendingExtraction {
  resolve(palette: ArtworkPalette | null): void;
  reject(error: unknown): void;
  unsubscribe(): void;
}

/** One lazy worker per app. Only a URL and the final weighted swatches cross threads. */
export class BrowserArtworkPaletteExtractor implements ArtworkPaletteExtractor {
  private worker: Worker | null = null;
  private sequence = 0;
  private readonly pending = new Map<number, PendingExtraction>();

  async extract(url: string, cancellation: ArtworkCancellation): Promise<ArtworkPalette | null> {
    if (cancellation.aborted) throw new DOMException("Artwork cancelled", "AbortError");
    const source = new URL(artworkVariantUrl(url, 128), document.baseURI).href;
    const worker = this.worker ?? this.createWorker();
    const id = ++this.sequence;
    return new Promise((resolve, reject) => {
      const unsubscribe = cancellation.onAbort(() => {
        if (!this.take(id)) return;
        reject(new DOMException("Artwork cancelled", "AbortError"));
        worker.postMessage({ id, kind: "cancel" } satisfies PaletteCommand);
      });
      this.pending.set(id, { resolve, reject, unsubscribe });
      try {
        worker.postMessage({ id, kind: "read", url: source } satisfies PaletteCommand);
      } catch (cause) {
        this.take(id)?.reject(cause);
      }
    });
  }

  dispose(): void {
    this.stop(new DOMException("Artwork worker disposed", "AbortError"));
  }

  private createWorker(): Worker {
    const worker = new Worker(new URL("./artworkPalette.worker.ts", import.meta.url), { type: "module" });
    worker.onmessage = ({ data }: MessageEvent<PaletteReply>) => {
      const pending = this.take(data.id);
      if (!pending) return;
      if (data.kind === "error") {
        pending.reject(new Error(data.message));
        return;
      }
      try {
        pending.resolve(data.palette ? artworkPalette(data.palette) : null);
      } catch (cause) {
        pending.reject(cause);
      }
    };
    worker.onerror = event => this.stop(new Error(event.message));
    worker.onmessageerror = () => this.stop(new Error("Cannot deserialize artwork palette"));
    this.worker = worker;
    return worker;
  }

  private take(id: number): PendingExtraction | undefined {
    const job = this.pending.get(id);
    this.pending.delete(id);
    job?.unsubscribe();
    return job;
  }

  private stop(cause: Error): void {
    if (this.worker) {
      this.worker.onmessage = this.worker.onerror = this.worker.onmessageerror = null;
      this.worker.terminate();
      this.worker = null;
    }
    for (const id of this.pending.keys()) this.take(id)?.reject(cause);
  }
}
