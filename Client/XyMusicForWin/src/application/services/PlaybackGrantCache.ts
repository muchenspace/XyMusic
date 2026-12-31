import type { PlaybackGrant } from "../../domain/music";
import { createAbortError, type CancellationFactory, type CancellationSignal, type CancellationToken } from "../ports/Cancellation";
import type { PlaybackUseCases } from "../use-cases/PlaybackUseCases";

export interface PlaybackGrantResolution {
  grant: PlaybackGrant;
  refreshed: boolean;
}

interface GrantConsumer {
  resolve(grant: PlaybackGrant): void;
  reject(reason: unknown): void;
}

interface GrantRequest {
  readonly controller: CancellationToken;
  readonly consumers: Set<GrantConsumer>;
}

export class PlaybackGrantCache {
  private readonly grants = new Map<string, PlaybackGrant>();
  private readonly pending = new Map<string, GrantRequest>();

  constructor(
    private readonly playback: Pick<PlaybackUseCases, "grant">,
    private readonly now: () => number,
    private readonly createCancellation: CancellationFactory,
    private readonly maxEntries = DEFAULT_MAX_ENTRIES,
  ) {
    if (!Number.isInteger(maxEntries) || maxEntries < 1) throw new Error("Playback grant cache size must be positive");
  }

  async get(trackId: string, signal?: CancellationSignal, force = false): Promise<PlaybackGrant> {
    return (await this.resolve(trackId, signal, force)).grant;
  }

  getForResume(trackId: string, signal?: CancellationSignal): Promise<PlaybackGrantResolution> {
    return this.resolve(trackId, signal, false);
  }

  private async resolve(trackId: string, signal?: CancellationSignal, force = false): Promise<PlaybackGrantResolution> {
    if (signal?.aborted) throw signal.reason ?? createAbortError("Playback cancelled");
    if (force) this.invalidate(trackId);
    const cached = this.grants.get(trackId);
    this.grants.delete(trackId);
    if (cached && remainsValid(cached.expiresAt, this.now())) {
      this.grants.set(trackId, cached);
      return { grant: cached, refreshed: false };
    }

    const pending = this.pending.get(trackId);
    const request = pending ?? { controller: this.createCancellation(), consumers: new Set<GrantConsumer>() };
    const result = new Promise<PlaybackGrant>((resolve, reject) => {
      const detach = () => {
        signal?.removeEventListener("abort", cancel);
        request.consumers.delete(consumer);
      };
      const cancel = () => {
        consumer.reject(signal?.reason ?? createAbortError("Playback cancelled"));
        if (!request.consumers.size && this.pending.get(trackId) === request) this.cancel(trackId);
      };
      const consumer: GrantConsumer = {
        resolve(grant) { detach(); resolve(grant); },
        reject(reason) { detach(); reject(reason); },
      };
      request.consumers.add(consumer);
      signal?.addEventListener("abort", cancel, { once: true });
    });
    if (!pending) {
      this.pending.set(trackId, request);
      void this.load(trackId, request);
    }
    return { grant: await result, refreshed: true };
  }

  private async load(trackId: string, request: GrantRequest): Promise<void> {
    try {
      const grant = await this.playback.grant(trackId, request.controller.signal);
      if (this.pending.get(trackId) !== request) return;
      this.pending.delete(trackId);
      this.grants.set(trackId, grant);
      if (this.grants.size > this.maxEntries) {
        const oldest = this.grants.keys().next();
        if (!oldest.done) this.grants.delete(oldest.value);
      }
      for (const consumer of request.consumers) consumer.resolve(grant);
    } catch (error) {
      if (this.pending.get(trackId) !== request) return;
      this.pending.delete(trackId);
      for (const consumer of request.consumers) consumer.reject(error);
    }
  }

  private cancel(trackId: string): void {
    const request = this.pending.get(trackId);
    if (!request) return;
    this.pending.delete(trackId);
    const reason = createAbortError("Playback grant invalidated");
    for (const consumer of request.consumers) consumer.reject(reason);
    request.controller.abort(reason);
  }

  invalidate(trackId: string): void {
    this.grants.delete(trackId);
    this.cancel(trackId);
  }

  clear(): void {
    for (const trackId of this.pending.keys()) this.cancel(trackId);
    this.grants.clear();
  }
}

function remainsValid(expiresAt: string, now: number): boolean {
  if (!expiresAt.trim()) return true;
  const expires = Date.parse(expiresAt);
  return Number.isFinite(expires) && expires - now > 30_000;
}

const DEFAULT_MAX_ENTRIES = 64;
