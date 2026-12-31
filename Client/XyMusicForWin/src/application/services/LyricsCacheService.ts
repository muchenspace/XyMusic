import type { Lyrics } from "../../domain/music";
import type { CatalogRepository } from "../ports/CatalogRepository";
import type { CancellationFactory, CancellationToken } from "../ports/Cancellation";
import { isConnectionFailure } from "../errors/RequestFailure";

export type LyricsLoadOutcome =
  | { readonly kind: "success"; readonly value: Lyrics | null }
  | { readonly kind: "error"; readonly cause: unknown }
  | { readonly kind: "stale" };

export interface CachedLyricsRestore {
  readonly found: boolean;
  readonly value: Lyrics | null;
}

/**
 * Owns the bounded lyrics cache (most recently used last) and the per-track
 * request race so presentation only projects the resolved value. The catalog
 * port keeps the CancellationSignal boundary and infrastructure access out of
 * presentation.
 */
export class LyricsCacheService {
  private currentTrackId = "";
  private request = 0;
  private controller: CancellationToken | null = null;
  private readonly cache = new Map<string, Lyrics | null>();

  constructor(
    private readonly createCancellation: CancellationFactory,
    private readonly catalog: Pick<CatalogRepository, "getLyrics">,
  ) {}

  /** True while the same track already has an in-flight request. */
  isDuplicate(trackId: string): boolean {
    return this.currentTrackId === trackId && this.controller !== null;
  }

  /** Returns a cached entry (including a cached "no lyrics") without fetching. */
  restore(trackId: string): CachedLyricsRestore {
    if (!this.cache.has(trackId)) return { found: false, value: null };
    const value = this.cache.get(trackId) ?? null;
    this.cache.delete(trackId);
    this.cache.set(trackId, value);
    return { found: true, value };
  }

  async load(trackId: string): Promise<LyricsLoadOutcome> {
    this.controller?.abort();
    this.controller = null;
    const request = ++this.request;
    this.currentTrackId = trackId;
    const controller = this.createCancellation();
    this.controller = controller;
    try {
      const latest = await this.catalog.getLyrics(trackId, controller.signal);
      if (request !== this.request || controller.aborted) return { kind: "stale" };
      const cached = this.cache.get(trackId);
      const value = cached && latest && sameLyrics(cached, latest) ? cached : latest;
      this.remember(trackId, value);
      return { kind: "success", value };
    } catch (cause) {
      if (request !== this.request || controller.aborted) return { kind: "stale" };
      if (!isConnectionFailure(cause)) this.cache.delete(trackId);
      return { kind: "error", cause };
    } finally {
      if (request === this.request) this.controller = null;
    }
  }

  /** Aborts in-flight work without touching the cache (used on track/session changes). */
  reset(): void {
    this.request += 1;
    this.controller?.abort();
    this.controller = null;
    this.currentTrackId = "";
  }

  clear(): void {
    this.reset();
    this.cache.clear();
  }

  private remember(trackId: string, value: Lyrics | null): void {
    this.cache.delete(trackId);
    this.cache.set(trackId, value);
    while (this.cache.size > MAX_LYRICS_CACHE_ENTRIES) this.cache.delete(this.cache.keys().next().value!);
  }
}

export const MAX_LYRICS_CACHE_ENTRIES = 30;

// Preserve line and word identity when a background refresh returns identical content.
function sameLyrics(previous: Lyrics, next: Lyrics): boolean {
  return previous === next || (
    previous.trackId === next.trackId && previous.source === next.source && previous.translationSource === next.translationSource
    && previous.synchronized === next.synchronized && previous.timing === next.timing
    && previous.lines.length === next.lines.length
    && previous.lines.every((line, index) => {
      const other = next.lines[index]!;
      if (line.time !== other.time || line.text !== other.text
        || line.translation !== other.translation || line.romanization !== other.romanization) return false;
      if (line.words === other.words) return true;
      if (!line.words || line.words.length !== other.words?.length) return false;
      return line.words.every((word, i) => {
        const candidate = other.words![i]!;
        return word.time === candidate.time && word.endTime === candidate.endTime && word.text === candidate.text;
      });
    })
  );
}
