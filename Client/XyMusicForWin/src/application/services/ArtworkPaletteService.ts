import type { ArtworkPalette } from "../../domain/artworkPalette";
import type { ArtworkPaletteExtractor } from "../ports/ArtworkPaletteExtractor";
import type { CancellationFactory, CancellationToken } from "../ports/Cancellation";

export type ArtworkPaletteLoadOutcome =
  | { readonly kind: "resolved"; readonly palette: ArtworkPalette }
  | { readonly kind: "empty" }
  | { readonly kind: "failed"; readonly cause: unknown }
  | { readonly kind: "cancelled" };

const MAX_ARTWORK_PALETTE_CACHE_ENTRIES = 256;

interface PaletteExtraction {
  readonly key: string;
  readonly controller: CancellationToken;
  readonly result: Promise<ArtworkPaletteLoadOutcome>;
}

/** The current track and a handoff preview can overlap. Each owns at most one task. */
export class ArtworkPaletteService {
  private readonly cache = new Map<string, ArtworkPalette | null>();
  private active: PaletteExtraction | null = null;
  private warming: PaletteExtraction | null = null;
  private disposed = false;

  constructor(
    private readonly createCancellation: CancellationFactory,
    private readonly extractor: ArtworkPaletteExtractor,
    private readonly maxEntries = MAX_ARTWORK_PALETTE_CACHE_ENTRIES,
  ) {
    if (!Number.isInteger(maxEntries) || maxEntries < 1 || maxEntries > MAX_ARTWORK_PALETTE_CACHE_ENTRIES) {
      throw new RangeError("Invalid artwork palette cache capacity");
    }
  }

  peek(url: string, cacheKey?: string | null): ArtworkPalette | null | undefined {
    const key = cacheKey?.trim() || url.trim();
    const cached = this.cache.get(key);
    if (cached !== undefined) {
      this.cache.delete(key);
      this.cache.set(key, cached);
    }
    return cached;
  }

  async load(url: string, cacheKey?: string | null): Promise<ArtworkPaletteLoadOutcome> {
    if (this.disposed) return { kind: "cancelled" };
    const source = url.trim();
    if (!source) {
      this.cancel();
      return { kind: "empty" };
    }
    const key = cacheKey?.trim() || source;
    const cached = this.peek(source, key);
    if (cached !== undefined) {
      this.cancel();
      return cached ? { kind: "resolved", palette: cached } : { kind: "empty" };
    }
    if (this.active?.key === key) return this.active.result;
    this.cancel();
    if (this.warming?.key === key) {
      this.active = this.warming;
      this.warming = null;
    } else {
      this.active = this.start(source, key);
    }
    return this.active.result;
  }

  async prefetch(url: string, cacheKey?: string | null): Promise<void> {
    const source = url.trim();
    const key = cacheKey?.trim() || source;
    if (this.disposed || !source || this.cache.has(key) || this.active?.key === key) return;
    if (this.warming?.key !== key) {
      this.warming?.controller.abort();
      this.warming = this.start(source, key);
    }
    await this.warming.result;
  }

  cancel(): void {
    this.active?.controller.abort();
    this.active = null;
  }

  clear(): void {
    this.cancel();
    this.warming?.controller.abort();
    this.warming = null;
    this.cache.clear();
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.clear();
    this.extractor.dispose();
  }

  private start(url: string, key: string): PaletteExtraction {
    const controller = this.createCancellation();
    const result = this.extract(url, key, controller);
    const job = { key, controller, result };
    void result.then(() => {
      if (this.active === job) this.active = null;
      if (this.warming === job) this.warming = null;
    });
    return job;
  }

  private async extract(url: string, key: string, controller: CancellationToken): Promise<ArtworkPaletteLoadOutcome> {
    try {
      const palette = await this.extractor.extract(url, controller);
      if (controller.aborted) return { kind: "cancelled" };
      this.cache.set(key, palette);
      if (this.cache.size > this.maxEntries) {
        const oldest = this.cache.keys().next();
        if (!oldest.done) this.cache.delete(oldest.value);
      }
      return palette ? { kind: "resolved", palette } : { kind: "empty" };
    } catch (cause) {
      return controller.aborted ? { kind: "cancelled" } : { kind: "failed", cause };
    }
  }
}
