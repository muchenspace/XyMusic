import type { ArtworkPalette } from "../../domain/artworkPalette";
import type { ArtworkPaletteExtractor } from "../ports/ArtworkPaletteExtractor";
import type { CancellationFactory, CancellationToken } from "../ports/Cancellation";

export type ArtworkPaletteLoadOutcome =
  | { readonly kind: "resolved"; readonly palette: ArtworkPalette | null }
  | { readonly kind: "stale" };

export const MAX_ARTWORK_PALETTE_CACHE_ENTRIES = 256;

interface PaletteExtraction {
  readonly key: string;
  readonly controller: CancellationToken;
  readonly result: Promise<ArtworkPaletteLoadOutcome>;
}

/**
 * Owns the bounded LRU artwork palette cache and single-active-request race so
 * presentation never touches AbortController, image decoding, or cache eviction.
 */
export class ArtworkPaletteService {
  private readonly cache = new Map<string, ArtworkPalette>();
  private readonly negativeCache = new Set<string>();
  private active: PaletteExtraction | null = null;
  private warming: PaletteExtraction | null = null;

  constructor(
    private readonly createCancellation: CancellationFactory,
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
    if (this.touchNegative(key)) {
      this.cancel();
      return { kind: "resolved", palette: null };
    }

    if (this.active?.key === key) return this.active.result;
    this.cancel();
    // A handoff can be accepted before decoding its preview finishes. Transfer
    // ownership so the next preview cannot cancel the now-playing cover.
    if (this.warming?.key === key) {
      this.active = this.warming;
      this.warming = null;
    } else {
      this.active = this.start(normalizedUrl, key);
    }
    return this.active.result;
  }

  async prefetch(url: string | null | undefined, cacheKey?: string | null): Promise<void> {
    const normalizedUrl = normalizeNonEmpty(url);
    const key = resolveArtworkPaletteKey(normalizedUrl, cacheKey);
    if (!normalizedUrl || !key || this.cache.has(key) || this.negativeCache.has(key) || this.active?.key === key) return;
    if (this.warming?.key !== key) {
      this.warming?.controller.abort();
      this.warming = this.start(normalizedUrl, key);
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
    this.negativeCache.clear();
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
    let palette: ArtworkPalette | null = null;
    let failedWithError = false;
    try {
      palette = await this.extractor.extract(url, controller.signal);
    } catch {
      // Transient extraction failures stay retryable instead of poisoning the negative cache.
      failedWithError = true;
    }
    if (controller.aborted) return { kind: "stale" };
    if (palette) {
      this.negativeCache.delete(key);
      this.remember(key, palette);
    } else if (!failedWithError) {
      this.rememberNegative(key);
    }
    return { kind: "resolved", palette };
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

  private touchNegative(key: string): boolean {
    if (!this.negativeCache.has(key)) return false;
    this.negativeCache.delete(key);
    this.negativeCache.add(key);
    return true;
  }

  private rememberNegative(key: string): void {
    const limit = Math.max(1, Math.floor(this.maxEntries));
    this.negativeCache.delete(key);
    this.negativeCache.add(key);
    while (this.negativeCache.size > limit) {
      const oldest = this.negativeCache.values().next().value;
      if (oldest === undefined) break;
      this.negativeCache.delete(oldest);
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
