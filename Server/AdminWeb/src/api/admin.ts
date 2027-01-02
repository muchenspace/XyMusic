import type { CancellationSignal } from "@/shared/application/cancellation";
import { openEventStream } from "@/api/stream";
import type { QueryValue } from "@/api/http-core";
import { apiRequest } from "@/api/transport";
import type {
  AlbumDetail,
  AlbumDuplicateSummary,
  AlbumMergeResult,
  AlbumSummary,
  ArtistSummary,
  CreateUserInput,
  DashboardData,
  DatabaseSettingsInput,
  JobDetail,
  JobSummary,
  LibrarySource,
  ListQuery,
  MediaToolsConfig,
  MetadataWritebackJob,
  BatchRestoreTracksResult,
  BatchArchiveTracksResult,
  PageResult,
  PermanentDeleteTracksJob,
  RuntimeSettings,
  RuntimeSettingsUpdate,
  SettingsValidationResult,
  LibrarySourceInput,
  SourceScan,
  SystemInformation,
  TrackDetail,
  TrackMetadataRecord,
  TrackMutationTarget,
  TrackSummary,
  TrackTagPatch,
  UpdateUserInput,
  UserDetail,
  UserSummary,
} from "@/api/types";
import type { DirectoryListing, FailedSourceFilePage, ScanFailurePage, SourcePageQuery, StartSourceScanInput } from "@/features/sources/domain/models";
import type {
  BatchUpdateTrackMetadataResult,
  MergeAlbumsCommand,
  UpdateAlbumCommand,
  UpdateArtistCommand,
  UpdateTrackMetadataCommand,
} from "@/features/music/application/music-admin-gateway";

function toQuery<T extends Record<string, QueryValue>>(value: T): Record<string, QueryValue> {
  return value;
}

export const adminApi = {
  dashboard: (signal?: CancellationSignal) => apiRequest<DashboardData>("/api/v1/admin/dashboard", { signal }),

  users: (params: ListQuery & { status?: string; role?: string }, signal?: CancellationSignal) => {
    return apiRequest<PageResult<UserSummary>>("/api/v1/admin/users", { query: toQuery({ page: params.page, pageSize: params.pageSize, query: params.search, status: params.status, role: params.role, cursor: params.cursor }), signal });
  },
  user: (id: string, params: Pick<ListQuery, "page" | "pageSize" | "cursor">, signal?: CancellationSignal) => apiRequest<UserDetail>(`/api/v1/admin/users/${id}`, { query: toQuery({ ...params }), signal }),
  createUser: (input: CreateUserInput) => apiRequest<UserDetail>("/api/v1/admin/users", { method: "POST", body: input }),
  updateUser: (id: string, input: UpdateUserInput) => apiRequest<UserDetail>(`/api/v1/admin/users/${id}`, { method: "PATCH", body: input }),
  resetUserPassword: (id: string, expectedVersion: number, password: string, reason = "") => apiRequest<void>(`/api/v1/admin/users/${id}/password`, { method: "POST", body: { expectedVersion, password, reason } }),
  revokeUserSession: (id: string, sessionId: string, reason = "") => apiRequest<void>(`/api/v1/admin/users/${id}/sessions/${sessionId}/revoke`, { method: "POST", body: { reason } }),
  deleteUser: (id: string, expectedVersion: number, reason = "") => apiRequest<void>(`/api/v1/admin/users/${id}`, { method: "DELETE", body: { expectedVersion, reason } }),
  restoreUser: (id: string, expectedVersion: number, reason = "") => apiRequest<UserDetail>(`/api/v1/admin/users/${id}/restore`, { method: "POST", body: { expectedVersion, reason } }),

  sources: (params: Pick<ListQuery, "page" | "pageSize" | "cursor">, signal?: CancellationSignal) => apiRequest<PageResult<LibrarySource>>("/api/v1/admin/sources", { query: toQuery({ ...params }), signal }),
  createSource: (input: LibrarySourceInput) => apiRequest<LibrarySource>("/api/v1/admin/sources", { method: "POST", body: input }),
  updateSource: (id: string, input: Partial<LibrarySourceInput> & { expectedVersion: number }) => apiRequest<LibrarySource>(`/api/v1/admin/sources/${id}`, { method: "PATCH", body: input }),
  deleteSource: (id: string, expectedVersion: number) => apiRequest<void>(`/api/v1/admin/sources/${id}`, { method: "DELETE", body: { expectedVersion } }),
  browseSourceDirectories: (path: string, params: Pick<ListQuery, "page" | "pageSize" | "cursor">, signal?: CancellationSignal) => apiRequest<DirectoryListing>("/api/v1/admin/sources/browse", { query: toQuery({ path, ...params }), signal }),
  scanSource: (id: string, input?: StartSourceScanInput) => apiRequest<SourceScan>(`/api/v1/admin/sources/${id}/scans`, input
    ? { method: "POST", body: input }
    : { method: "POST" }),
  scans: (sourceId: string, params: Pick<ListQuery, "page" | "pageSize" | "cursor">, signal?: CancellationSignal) => apiRequest<PageResult<SourceScan>>(`/api/v1/admin/sources/${sourceId}/scans`, { query: toQuery({ ...params }), signal }),
  scanFailures: (sourceId: string, scanId: string, params: SourcePageQuery, signal?: CancellationSignal) =>
    apiRequest<ScanFailurePage>(`/api/v1/admin/sources/${sourceId}/scans/${scanId}/failures`, { query: toQuery({ ...params }), signal }),
  failedSourceFiles: (sourceId: string, params: SourcePageQuery, signal?: CancellationSignal) =>
    apiRequest<FailedSourceFilePage>(`/api/v1/admin/sources/${sourceId}/files`, { query: toQuery({ ...params, status: "FAILED" }), signal }),
  cancelScan: (sourceId: string, scanId: string) => apiRequest<void>(`/api/v1/admin/sources/${sourceId}/scans/${scanId}/cancel`, { method: "POST" }),
  scanEvents: (sourceId: string, scanId: string) => openEventStream(`/api/v1/admin/sources/${sourceId}/scans/${scanId}/events`),

  tracks: (params: ListQuery & { status?: string; metadataStatus?: string; sourceId?: string }, signal?: CancellationSignal) => apiRequest<PageResult<TrackSummary>>("/api/v1/admin/tracks", { query: toQuery({ ...params }), signal }),
  track: (id: string, params: { lyricPage?: number; lyricPageSize?: number; lyricCursor?: string } = {}, signal?: CancellationSignal) => {
    const options = Object.keys(params).length > 0 ? { query: toQuery({ ...params }), signal } : { signal };
    return apiRequest<TrackDetail>(`/api/v1/admin/tracks/${id}`, options);
  },
  trackMetadata: (id: string, signal?: CancellationSignal) => apiRequest<TrackMetadataRecord>(`/api/v1/admin/tracks/${id}/metadata`, { signal }),
  updateTrackMetadata: (id: string, input: UpdateTrackMetadataCommand) => apiRequest<TrackMetadataRecord>(`/api/v1/admin/tracks/${id}/metadata`, { method: "PATCH", body: input }),
  publishTrack: (id: string, expectedVersion: number) => apiRequest<void>(`/api/v1/admin/tracks/${id}/publish`, { method: "POST", body: { expectedVersion } }),
  archiveTrack: (id: string, expectedVersion: number) => apiRequest<void>(`/api/v1/admin/tracks/${id}/archive`, { method: "POST", body: { expectedVersion } }),
  restoreTrack: (id: string, expectedVersion: number) => apiRequest<void>(`/api/v1/admin/tracks/${id}/restore`, { method: "POST", body: { expectedVersion } }),
  batchRestoreTracks: (items: TrackMutationTarget[]) => apiRequest<BatchRestoreTracksResult>("/api/v1/admin/tracks/batch/restore", { method: "POST", body: { items } }),
  batchArchiveTracks: (items: TrackMutationTarget[]) => apiRequest<BatchArchiveTracksResult>("/api/v1/admin/tracks/batch/archive", { method: "POST", body: { items } }),
  createPermanentDeleteTracksJob: (items: TrackMutationTarget[]) => apiRequest<PermanentDeleteTracksJob>("/api/v1/admin/tracks/batch/delete-permanently", { method: "POST", body: { items } }),
  permanentDeleteTracksJob: (jobId: string, signal?: CancellationSignal) => apiRequest<PermanentDeleteTracksJob>(`/api/v1/admin/tracks/batch/delete-permanently/${jobId}`, { signal }),
  writeTrackMetadata: (id: string, expectedVersion: number, reason = "") => apiRequest<{ id: string; status: string }>(`/api/v1/admin/tracks/${id}/metadata/writeback`, { method: "POST", body: { expectedVersion, reason } }),
  bulkUpdateTracks: (items: TrackMutationTarget[], patch: TrackTagPatch, reason = "") => apiRequest<BatchUpdateTrackMetadataResult>("/api/v1/admin/metadata/batch", { method: "POST", body: { items, patch, reason } }),

  albums: (params: ListQuery, signal?: CancellationSignal) => apiRequest<PageResult<AlbumSummary>>("/api/v1/admin/albums", { query: toQuery({ ...params }), signal }),
  albumDuplicates: (params: Pick<ListQuery, "page" | "pageSize" | "cursor"> & { albumId?: string; albumPage?: number; albumPageSize?: number; albumCursor?: string }, signal?: CancellationSignal) => apiRequest<AlbumDuplicateSummary>("/api/v1/admin/albums/duplicates", { query: toQuery({ ...params }), signal }),
  album: (id: string, params: Pick<ListQuery, "page" | "pageSize" | "cursor">, signal?: CancellationSignal) => apiRequest<AlbumDetail>(`/api/v1/admin/albums/${id}`, { query: toQuery({ ...params }), signal }),
  updateAlbum: (id: string, input: Partial<UpdateAlbumCommand> & { expectedVersion: number }) => apiRequest<void>(`/api/v1/admin/albums/${id}`, { method: "PATCH", body: input }),
  mergeAlbums: (input: MergeAlbumsCommand) => apiRequest<AlbumMergeResult>("/api/v1/admin/albums/merge", { method: "POST", body: input }),
  artists: (params: ListQuery, signal?: CancellationSignal) => apiRequest<PageResult<ArtistSummary>>("/api/v1/admin/artists", { query: toQuery({ ...params }), signal }),
  updateArtist: (id: string, input: Partial<UpdateArtistCommand> & { expectedVersion: number }) => apiRequest<void>(`/api/v1/admin/artists/${id}`, { method: "PATCH", body: input }),

  jobs: (params: ListQuery & { status?: string; type?: string }, signal?: CancellationSignal) => apiRequest<PageResult<JobSummary>>("/api/v1/admin/jobs", { query: toQuery({ ...params }), signal }),
  job: (id: string, signal?: CancellationSignal) => apiRequest<JobDetail>(`/api/v1/admin/jobs/${id}`, { signal }),
  retryJob: (id: string) => apiRequest<JobSummary>(`/api/v1/admin/jobs/${id}/retry`, { method: "POST" }),
  cancelJob: (id: string) => apiRequest<void>(`/api/v1/admin/jobs/${id}/cancel`, { method: "POST" }),
  jobEvents: () => openEventStream("/api/v1/admin/jobs/events"),
  writebackJobs: (params: Pick<ListQuery, "page" | "pageSize" | "cursor"> & { status?: string; trackId?: string }, signal?: CancellationSignal) => apiRequest<PageResult<MetadataWritebackJob>>("/api/v1/admin/metadata/writeback-jobs", { query: toQuery({ ...params }), signal }),
  retryWritebackJob: (id: string, expectedVersion: number, reason = "") => apiRequest<MetadataWritebackJob>(`/api/v1/admin/metadata/writeback-jobs/${id}/retry`, { method: "POST", body: { expectedVersion, reason } }),
  cancelWritebackJob: (id: string, expectedVersion: number, reason = "") => apiRequest<MetadataWritebackJob>(`/api/v1/admin/metadata/writeback-jobs/${id}/cancel`, { method: "POST", body: { expectedVersion, reason } }),


  settings: (signal?: CancellationSignal) => apiRequest<RuntimeSettings>("/api/v1/admin/settings", { signal }),
  updateSettings: (input: RuntimeSettingsUpdate) => apiRequest<RuntimeSettings>("/api/v1/admin/settings", { method: "PATCH", body: input }),
  testDatabase: (input: DatabaseSettingsInput) => apiRequest<SettingsValidationResult>("/api/v1/admin/settings/test/database", { method: "POST", body: input }),
  testStorage: (input: NonNullable<RuntimeSettingsUpdate["storage"]>) => apiRequest<SettingsValidationResult>("/api/v1/admin/settings/test/storage", { method: "POST", body: input }),
  testMediaTools: (input: Partial<MediaToolsConfig>) => apiRequest<SettingsValidationResult>("/api/v1/admin/settings/test/media-tools", { method: "POST", body: input }),
  testLocalLibrary: (directory?: string) => apiRequest<SettingsValidationResult>("/api/v1/admin/settings/test/local-library", { method: "POST", body: { directory } }),
  systemInformation: (signal?: CancellationSignal) => apiRequest<SystemInformation>("/api/v1/admin/system", { signal }),
};
