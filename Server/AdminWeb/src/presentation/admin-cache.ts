import type { TrackCachePort } from "@/features/music/application/track-cache-port";
import type { PermanentDeleteTracksJob } from "@/features/music/domain/models";
import type { RuntimeSettings } from "@/features/settings/domain/models";
import type { ScanCachePort } from "@/features/sources/application/scan-cache-port";

/** Cache effects visible to a page. Request keys and cache implementations stay outside the contract. */
export interface AdminCache {
  readonly tracks: TrackCachePort & { setPermanentDeleteJob(job: PermanentDeleteTracksJob): void };
  readonly scans: ScanCachePort;
  refreshMusic(options?: { removedAlbumId?: string }): Promise<void>;
  refreshJobs(): Promise<void>;
  refreshJobEvents(): Promise<void>;
  refreshUsers(): Promise<void>;
  saveSettings(settings: RuntimeSettings): Promise<void>;
  invalidateSetup(): void;
  onBackgroundError(listener: (message: string) => void): () => void;
}
