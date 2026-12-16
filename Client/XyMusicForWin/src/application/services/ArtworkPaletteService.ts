import type { ArtworkPalette } from "../../domain/artworkPalette";
import type { ArtworkPaletteExtractor } from "../ports/ArtworkPaletteExtractor";
import { CancellationSource } from "../ports/Cancellation";

export type ArtworkPaletteLoadOutcome =
  | { readonly kind: "resolved"; readonly palette: ArtworkPalette | null }
  | { readonly kind: "stale" };

export const MAX_ARTWORK_PALETTE_CACHE_ENTRIES = 256;

/**
 * Owns the bounded LRU artwork palette cache and single-active-request race so
 * presentation never touches AbortController, image decoding, or cache eviction.
 */
export class ArtworkPaletteService {
  private readonly cache = new Map<string, ArtworkPalette>();
  private request = 0;
  private clearGeneration = 0;
  private activeKey = "";
  private controller: CancellationSource | null = null;
  private inflight: Promise<ArtworkPaletteLoadOutcome> | null = null;
  private prefetchKey = "";
  private prefetchController: CancellationSource | null = null;
  private prefetchInflight: Promise<void> | null = null;

  constructor(
    private readonly extractor: ArtworkPaletteExtractor,
    private readonly maxEntries = MAX_ARTWORK_PALETTE_CACHE_ENTRIES,
  ) {}

  peek(url: string | null | undefined, cacheKey?: string | null): ArtworkPalette | null {
    const key = resolveArtworkPaletteKey(url, cacheKey);
    if (!key) return null;
    const cached = this.cache.get(key);
    if (!cached) return null;
    this.cache.delete(key);
    this.cache.set(key, cached);
    return cached;
  }

  async load(
    url: string | null | undefined,
    cacheKey?: string | null,
  ): Promise<ArtworkPaletteLoadOutcome> {
    const normalizedUrl = normalizeNonEmpty(url);
    const key = resolveArtworkPaletteKey(normalizedUrl, cacheKey);
    if (!normalizedUrl || !key) {
      this.cancel();
      return { kind: "resolved", palette: null };
    }

    const cached = this.peek(normalizedUrl, cacheKey);
    if (cached) {
      this.cancel();
      return { kind: "resolved", palette: cached };
    }

    if (this.activeKey === key && this.inflight) {
      return this.inflight;
    }

    if (this.prefetchKey === key) this.cancelPrefetch();
    this.cancel();
    const request = ++this.request;
    const clearGeneration = this.clearGeneration;
    const controller = new CancellationSource();
    this.activeKey = key;
    this.controller = controller;

    const task = (async (): Promise<ArtworkPaletteLoadOutcome> => {
      try {
        const palette = await this.extractor.extract(normalizedUrl, controller.signal);
        if (request !== this.request || clearGeneration !== this.clearGeneration || controller.aborted) {
          return { kind: "stale" };
        }
        if (palette) this.remember(key, palette);
        return { kind: "resolved", palette };
      } catch {
        if (request !== this.request || clearGeneration !== this.clearGeneration || controller.aborted) {
          return { kind: "stale" };
        }
        return { kind: "resolved", palette: null };
      } finally {
        if (request === this.request) {
          this.controller = null;
          this.activeKey = "";
          this.inflight = null;
        }
      }
    })();

    this.inflight = task;
    return task;
  }

  prefetch(
    url: string | null | undefined,
    cacheKey?: string | null,
  ): Promise<void> {
    const normalizedUrl = normalizeNonEmpty(url);
    const key = resolveArtworkPaletteKey(normalizedUrl, cacheKey);
    if (!normalizedUrl || !key || this.cache.has(key) || this.activeKey === key) {
      return Promise.resolve();
    }
    if (this.prefetchKey === key && this.prefetchInflight) {
      return this.prefetchInflight;
    }

    this.cancelPrefetch();
    const clearGeneration = this.clearGeneration;
    const controller = new CancellationSource();
    this.prefetchKey = key;
    this.prefetchController = controller;

    const task = (async (): Promise<void> => {
      try {
        const palette = await this.extractor.extract(normalizedUrl, controller.signal);
        if (clearGeneration !== this.clearGeneration || controller.aborted || !palette) return;
        this.remember(key, palette);
      } catch {
        // Prefetching is opportunistic; transient failures stay uncached.
      } finally {
        if (this.prefetchController === controller) {
          this.prefetchController = null;
          this.prefetchKey = "";
          this.prefetchInflight = null;
        }
      }
    })();

    this.prefetchInflight = task;
    return task;
  }

  cancel(): void {
    this.request += 1;
    this.controller?.abort();
    this.controller = null;
    this.activeKey = "";
    this.inflight = null;
  }

  clear(): void {
    this.clearGeneration += 1;
    this.cancel();
    this.cancelPrefetch();
    this.cache.clear();
  }

  private cancelPrefetch(): void {
    this.prefetchController?.abort();
    this.prefetchController = null;
    this.prefetchKey = "";
    this.prefetchInflight = null;
  }

  private remember(key: string, palette: ArtworkPalette): void {
    const limit = Math.max(1, Math.floor(this.maxEntries));
    this.cache.delete(key);
    this.cache.set(key, palette);
    while (this.cache.size > limit) {
      const oldest = this.cache.keys().next().value;
      if (oldest === undefined) break;
      this.cache.delete(oldest);
    }
  }
}

export function resolveArtworkPaletteKey(
  url: string | null | undefined,
  cacheKey?: string | null,
): string | null {
  const normalizedUrl = normalizeNonEmpty(url);
  if (!normalizedUrl) return null;
  return normalizeNonEmpty(cacheKey) ?? normalizedUrl;
}

function normalizeNonEmpty(value: string | null | undefined): string | null {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}
