import type { TrackMetadataRecord } from "@/features/music/domain/models";

/**
 * Cache port used by music application use-cases to read and update cached
 * track data. The composition root injects an implementation backed by the
 * query cache; application code never imports the query library directly.
 */
export interface TrackCachePort {
  /** Reads a cached metadata record for the given track, if present. */
  getMetadataRecord(trackId: string): TrackMetadataRecord | undefined;
  /** Updates the cached full record without replacing a newer snapshot. */
  setMetadataRecord(record: TrackMetadataRecord): void;
  /** Advances version hints on cached track-list pages after scraping. */
  applyMetadataVersion(trackId: string, version: number): void;
  /** Marks music list/detail queries stale after a mutation. */
  invalidateMusicLists(): Promise<void>;
}
