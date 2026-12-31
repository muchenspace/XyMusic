import { QueryCache, QueryClient, type VueQueryPluginOptions } from "@tanstack/vue-query";
import { appQueryKeys } from "@/presentation/query-keys";
import { apiErrorMessage } from "@/shared/presentation/error-message";
import { ConnectionFailure, ServiceFailure } from "@/shared/application/failure";
import type { RuntimeSettings } from "@/features/settings/domain/models";
import type { TrackCachePort } from "@/features/music/application/track-cache-port";
import type { ScanCachePort } from "@/features/sources/application/scan-cache-port";
import type { PermanentDeleteTracksJob, TrackMetadataRecord, TrackSummary } from "@/features/music/domain/models";
import type { SourceScan, SourceScanPage } from "@/features/sources/domain/models";
import { canAdvanceScan } from "@/features/sources/application/scan-queue-health";
import { sourceQueryKeys } from "@/features/sources/presentation/query-keys";
import { jobQueryKeys } from "@/features/jobs/presentation/query-keys";
import { musicQueryKeys } from "@/features/music/presentation/query-keys";

const errorListeners = new Set<(message: string) => void>();

export function onBackgroundError(listener: (message: string) => void): () => void {
  errorListeners.add(listener);
  return () => errorListeners.delete(listener);
}

export function shouldRetryQuery(failureCount: number, error: unknown): boolean {
  if (error instanceof ConnectionFailure && error.kind === "aborted") return false;
  if (error instanceof ServiceFailure && error.reason !== "unavailable" && error.reason !== "unexpected") return false;
  return failureCount < 2;
}

export function shouldNotifyQueryError(cachedData: unknown): boolean {
  return cachedData !== undefined;
}

export const queryClient = new QueryClient({
  queryCache: new QueryCache({
    onError: (error, query) => {
      if (!shouldNotifyQueryError(query.state.data)) return;
      const message = apiErrorMessage(error, "数据加载失败，请稍后重试。");
      for (const listener of errorListeners) listener(message);
    },
  }),
  defaultOptions: {
    queries: {
      staleTime: 60_000,
      // Release inactive pages promptly while preserving quick back navigation.
      gcTime: 60_000,
      refetchOnWindowFocus: false,
      retry: shouldRetryQuery,
    },
    mutations: { retry: false },
  },
});

export const vueQueryPluginOptions: VueQueryPluginOptions = { queryClient };

/**
 * Music mutations can change the membership and counts of several catalog
 * views at once (for example archiving the last track of an album). Keep the
 * invalidation scope in one place so every mutation observes the same data
 * contract.
 */
const ADMIN_MUSIC_LIST_QUERY_PREFIXES = [
  musicQueryKeys.tracksPrefix,
  musicQueryKeys.albumsPrefix,
  musicQueryKeys.artistsPrefix,
] as const;

const ADMIN_MUSIC_ACTIVE_QUERY_PREFIXES = [
  musicQueryKeys.trackPrefix,
  musicQueryKeys.albumPrefix,
  appQueryKeys.dashboard,
] as const;

export async function invalidateAdminMusicQueries(options: { removedAlbumId?: string } = {}): Promise<void> {
  const removedAlbumId = options.removedAlbumId;
  await Promise.all([
    // Mark inactive cursor pages stale without refetching every page the
    // operator has visited. Only the visible page needs an immediate refresh.
    ...ADMIN_MUSIC_LIST_QUERY_PREFIXES.map((queryKey) =>
      queryClient.invalidateQueries({ queryKey, refetchType: "active" }),
    ),
    // A detail can legitimately disappear after archiving its last track; mark inactive details stale without fetching them.
    ...ADMIN_MUSIC_ACTIVE_QUERY_PREFIXES.map((queryKey) =>
      queryClient.invalidateQueries({
        queryKey,
        refetchType: "active",
        predicate: (query) => !removedAlbumId || query.queryKey[1] !== "album" || query.queryKey[2] !== removedAlbumId,
      }),
    ),
    ...(removedAlbumId ? [queryClient.invalidateQueries({
      queryKey: ["admin", "album", removedAlbumId], refetchType: "none",
    })] : []),
  ]);
}

export async function clearAdminQueryCache(): Promise<void> {
  await queryClient.cancelQueries();
  queryClient.clear();
}

/** Advances track-list version hints after scraping. The detail query's version
 * belongs to its full snapshot, which the subsequent invalidation refetches. */
export function applyTrackMetadataVersion(trackId: string, version: number): void {
  for (const [queryKey, current] of queryClient.getQueriesData<{ items: TrackSummary[] }>({ queryKey: musicQueryKeys.tracksPrefix })) {
    const isTrackList = queryKey[0] === "admin" && queryKey[1] === "tracks"
      && typeof queryKey[2] === "object" && queryKey[2] !== null && !Array.isArray(queryKey[2]);
    if (!isTrackList || !current || !Array.isArray(current.items)) continue;
    const index = current.items.findIndex((track) => track.id === trackId);
    const track = current.items[index];
    if (!track || (track.metadataVersion !== null && track.metadataVersion >= version)) continue;
    const items = current.items.slice();
    items[index] = { ...track, metadataVersion: version };
    queryClient.setQueryData(queryKey, { ...current, items });
  }
}

/** Query-cache implementation of the music application cache port. */
export const trackCachePort: TrackCachePort & {
  setPermanentDeleteJob(job: PermanentDeleteTracksJob): void;
} = {
  getMetadataRecord(trackId: string): TrackMetadataRecord | undefined {
    return queryClient.getQueryData<TrackMetadataRecord>(musicQueryKeys.trackMetadata(trackId));
  },
  setMetadataRecord(record: TrackMetadataRecord): void {
    queryClient.setQueryData<TrackMetadataRecord>(musicQueryKeys.trackMetadata(record.trackId), (current) =>
      current && current.version > record.version ? undefined : record);
  },
  applyMetadataVersion(trackId: string, version: number): void {
    applyTrackMetadataVersion(trackId, version);
  },
  setPermanentDeleteJob(job: PermanentDeleteTracksJob): void {
    queryClient.setQueryData(musicQueryKeys.permanentDeleteJob(job.id), job);
  },
  invalidateMusicLists(): Promise<void> {
    return invalidateAdminMusicQueries();
  },
};

/** Writes the freshly saved settings snapshot into the settings query cache. */
export function applyAdminSettings(settings: RuntimeSettings): void {
  queryClient.setQueryData(appQueryKeys.adminSettings, settings);
}

/** Marks queries that depend on applied runtime settings stale, then refreshes service readiness. */
export async function invalidateAdminSettingsDependents(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ predicate: (query) => query.queryKey[0] === "admin" && query.queryKey[1] !== "settings" }),
    queryClient.invalidateQueries({ queryKey: ["service", "readiness"] }),
  ]);
}

/** Marks user list and dashboard queries stale. */
export async function invalidateAdminUserQueries(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: ["admin", "users"] }),
    queryClient.invalidateQueries({ queryKey: appQueryKeys.dashboard }),
  ]);
}

/** Marks job list and dashboard queries stale after job mutations. */
export async function invalidateAdminJobQueries(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: jobQueryKeys.jobsPrefix }),
    queryClient.invalidateQueries({ queryKey: appQueryKeys.dashboard }),
  ]);
}

/** Marks job list, writeback list and dashboard queries stale (SSE refresh path). */
export async function invalidateAdminJobEventQueries(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: jobQueryKeys.jobsPrefix }, { cancelRefetch: false }),
    queryClient.invalidateQueries({ queryKey: jobQueryKeys.writebacksPrefix }, { cancelRefetch: false }),
    queryClient.invalidateQueries({ queryKey: appQueryKeys.dashboard }, { cancelRefetch: false }),
  ]);
}

/** Merges an SSE scan snapshot into every cached scan list of that source. */
export function upsertCachedScan(sourceId: string, scan: SourceScan): void {
  if (sourceId !== scan.rootId) return;
  queryClient.setQueriesData<SourceScanPage>({ queryKey: sourceQueryKeys.scansPrefix(sourceId) }, (current) => {
    if (!current) return current;
    const index = current.items.findIndex((item) => item.id === scan.id);
    const previous = current.items[index];
    if (previous && !canAdvanceScan(previous, scan)) return undefined;
    if (index < 0 && current.page !== 1) return undefined;
    // A long-running scan may have moved off the first page. Its subsequent
    // SSE samples need not insert it ahead of newer runs.
    const oldest = current.items.at(-1);
    if (index < 0 && oldest && current.items.length === current.pageSize && Date.parse(scan.createdAt) < Date.parse(oldest.createdAt)) return undefined;
    const items = index < 0 ? [scan, ...current.items].slice(0, current.pageSize) : current.items.slice();
    if (index >= 0) items[index] = scan;
    const total = index >= 0 ? current.total : current.total + 1;
    return { ...current, items, total, totalPages: Math.ceil(total / current.pageSize) };
  });
}

/** Marks source list and dashboard queries stale. */
export async function invalidateAdminSourceQueries(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: sourceQueryKeys.sourcesPrefix }),
    queryClient.invalidateQueries({ queryKey: appQueryKeys.dashboard }),
  ]);
}

/** Marks catalog queries stale after a scan finishes. */
export async function invalidateAdminCatalogQueries(): Promise<void> {
  await Promise.all([
    invalidateAdminMusicQueries(),
    queryClient.invalidateQueries({ queryKey: sourceQueryKeys.sourcesPrefix }),
    queryClient.invalidateQueries({ queryKey: jobQueryKeys.jobsPrefix }),
  ]);
}

/** Query-cache implementation of the sources application scan cache port. */
export const scanCachePort: ScanCachePort = {
  upsertScan(sourceId: string, scan: SourceScan): void {
    upsertCachedScan(sourceId, scan);
  },
  refresh(): Promise<void> {
    return invalidateAdminSourceQueries();
  },
  refreshCatalog(): Promise<void> {
    return invalidateAdminCatalogQueries();
  },
};
