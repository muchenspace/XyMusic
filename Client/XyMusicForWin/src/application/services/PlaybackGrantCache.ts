import type { PlaybackGrant } from "../../domain/music";
import type { PlaybackUseCases } from "../use-cases/PlaybackUseCases";

export interface PlaybackGrantResolution {
  grant: PlaybackGrant;
  refreshed: boolean;
}

export class PlaybackGrantCache {
  private readonly grants = new Map<string, PlaybackGrant>();
  private generation = 0;

  constructor(
    private readonly playback: PlaybackUseCases,
    private readonly now: () => number,
    private readonly maxEntries = DEFAULT_MAX_ENTRIES,
  ) {
    if (!Number.isInteger(maxEntries) || maxEntries < 1) throw new Error("Playback grant cache size must be positive");
  }

  async get(
    trackId: string,
    signal?: AbortSignal,
    force = false,
  ): Promise<PlaybackGrant> {
    return (await this.resolve(trackId, signal, force)).grant;
  }

  async getForResume(trackId: string, signal?: AbortSignal): Promise<PlaybackGrantResolution> {
    return this.resolve(trackId, signal, false);
  }

  private async resolve(
    trackId: string,
    signal?: AbortSignal,
    force = false,
  ): Promise<PlaybackGrantResolution> {
    const generation = this.generation;
    const cached = this.grants.get(trackId);
    if (!force && cached && remainsValid(cached.expiresAt, this.now())) {
      this.grants.delete(trackId);
      this.grants.set(trackId, cached);
      return { grant: cached, refreshed: false };
    }
    if (cached) this.grants.delete(trackId);
    const grant = await this.playback.grant(trackId, signal);
    if (generation !== this.generation || signal?.aborted) return { grant, refreshed: true };
    this.grants.set(trackId, grant);
    while (this.grants.size > this.maxEntries) {
      const oldest = this.grants.keys().next().value as string | undefined;
      if (!oldest) break;
      this.grants.delete(oldest);
    }
    return { grant, refreshed: true };
  }

  invalidate(trackId: string): void {
    this.grants.delete(trackId);
  }

  clear(): void {
    this.generation += 1;
    this.grants.clear();
  }
}

function remainsValid(expiresAt: string, now: number): boolean {
  if (!expiresAt.trim()) return true;
  const expires = Date.parse(expiresAt);
  return Number.isFinite(expires) && expires - now > 30_000;
}

const DEFAULT_MAX_ENTRIES = 64;
