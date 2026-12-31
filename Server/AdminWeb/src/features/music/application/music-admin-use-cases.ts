import type { CancellationSignal } from "@/shared/application/cancellation";
import type {
  BatchUpdateTrackMetadataResult,
  MergeAlbumsCommand,
  MusicAdminGateway,
  UpdateAlbumCommand,
  UpdateArtistCommand,
  UpdateTrackMetadataCommand,
} from "@/features/music/application/music-admin-gateway";
import {
  toMetadataUpdateTargets,
  type AlbumDetail,
  type AlbumDuplicateGroup,
  type AlbumDuplicateQuery,
  type AlbumDuplicateSummary,
  type AlbumMergeResult,
  type AlbumSummary,
  type ArtistSummary,
  type BatchArchiveTracksResult,
  type BatchRestoreTracksResult,
  type MusicListQuery,
  type MusicPage,
  type PermanentDeleteTracksJob,
  type TrackListQuery,
  type TrackMetadataRecord,
  type TrackMutationTarget,
  type TrackSummary,
  type TrackTagPatch,
} from "@/features/music/domain/models";

export class MusicAdminUseCases {
  constructor(private readonly gateway: MusicAdminGateway) {}

  listTracks(query: TrackListQuery, signal?: CancellationSignal): Promise<MusicPage<TrackSummary>> {
    return this.gateway.listTracks(query, signal);
  }

  getTrackMetadata(trackId: string, signal?: CancellationSignal): Promise<TrackMetadataRecord> {
    return this.gateway.getTrackMetadata(trackId, signal);
  }

  updateTrackMetadata(trackId: string, command: UpdateTrackMetadataCommand): Promise<TrackMetadataRecord> {
    return this.gateway.updateTrackMetadata(trackId, command);
  }

  setTrackState(trackId: string, expectedVersion: number, action: "publish" | "archive" | "restore"): Promise<void> {
    return this.gateway.setTrackState(trackId, expectedVersion, action);
  }

  batchRestoreTracks(tracks: readonly TrackSummary[]): Promise<BatchRestoreTracksResult> {
    return this.gateway.batchRestoreTracks(trackMutationTargets(tracks));
  }

  batchArchiveTracks(tracks: readonly TrackSummary[]): Promise<BatchArchiveTracksResult> {
    return this.gateway.batchArchiveTracks(activeTrackMutationTargets(tracks));
  }

  createPermanentDeleteTracksJob(tracks: readonly TrackSummary[]): Promise<PermanentDeleteTracksJob> {
    return this.gateway.createPermanentDeleteTracksJob(trackMutationTargets(tracks));
  }

  getPermanentDeleteTracksJob(jobId: string, signal?: CancellationSignal): Promise<PermanentDeleteTracksJob> {
    if (!jobId.trim()) throw new Error("永久删除任务 ID 无效");
    return this.gateway.getPermanentDeleteTracksJob(jobId, signal);
  }

  writeTrackMetadata(trackId: string, expectedVersion: number, reason = ""): Promise<void> {
    return this.gateway.writeTrackMetadata(trackId, expectedVersion, reason);
  }

  batchUpdateTrackMetadata(tracks: readonly TrackSummary[], patch: TrackTagPatch, reason = ""): Promise<BatchUpdateTrackMetadataResult> {
    return this.gateway.batchUpdateTrackMetadata({
      items: toMetadataUpdateTargets(tracks),
      patch,
      reason,
    });
  }

  listAlbums(query: MusicListQuery, signal?: CancellationSignal): Promise<MusicPage<AlbumSummary>> {
    return this.gateway.listAlbums(query, signal);
  }

  getAlbum(albumId: string, query: Pick<MusicListQuery, "page" | "pageSize" | "cursor">, signal?: CancellationSignal): Promise<AlbumDetail> {
    return this.gateway.getAlbum(albumId, query, signal);
  }

  getAlbumDuplicates(query: AlbumDuplicateQuery, signal?: CancellationSignal): Promise<AlbumDuplicateSummary> {
    return this.gateway.getAlbumDuplicates(query, signal);
  }

  async getCompleteAlbumDuplicateGroup(albumId: string, signal?: CancellationSignal): Promise<AlbumDuplicateGroup | undefined> {
    const albumPageSize = 100;
    const albums = new Map<string, AlbumDuplicateGroup["albums"][number]>();
    let albumPage = 1;
    let albumCursor = "";
    let firstGroup: AlbumDuplicateGroup | undefined;
    const visited = new Set<string>();
    for (;;) {
      if (signal?.aborted) throw signal.reason;
      const result = await this.gateway.getAlbumDuplicates({
        page: 1,
        pageSize: 1,
        albumId,
        albumPage,
        albumPageSize,
        albumCursor: albumCursor || undefined,
      }, signal);
      if (signal?.aborted) throw signal.reason;
      const group = result.groups[0];
      if (!group) {
        if (albumPage === 1) return undefined;
        throw new Error("Duplicate album group changed while loading; refresh and retry");
      }
      firstGroup ??= group;
      if (group.key !== firstGroup.key || group.albumTotal !== firstGroup.albumTotal
        || group.albumTotalPages !== firstGroup.albumTotalPages || group.albumPage !== albumPage
        || !Number.isSafeInteger(group.albumTotal) || group.albumTotal < 2
        || !Number.isSafeInteger(group.albumTotalPages) || group.albumTotalPages < 1) {
        throw new Error("同名专辑组已变化，请刷新后重试");
      }
      const before = albums.size;
      for (const album of group.albums) albums.set(album.id, album);
      if (albums.size > group.albumTotal || albums.size !== before + group.albums.length) {
        throw new Error("同名专辑组已变化，请刷新后重试");
      }
      if (albums.size === group.albumTotal) {
        if (!albums.has(albumId)) throw new Error("当前专辑已不在同名组中，请刷新后重试");
        return { ...firstGroup, albums: [...albums.values()], albumNextCursor: undefined };
      }
      if (albums.size === before || !group.albumNextCursor || visited.has(group.albumNextCursor)
        || albumPage >= firstGroup.albumTotalPages) {
        throw new Error(`Duplicate album group has ${group.albumTotal} albums, but cursor pagination stopped before loading all albums`);
      }
      visited.add(group.albumNextCursor);
      albumCursor = group.albumNextCursor;
      albumPage += 1;
    }
  }

  updateAlbum(albumId: string, command: UpdateAlbumCommand): Promise<void> {
    return this.gateway.updateAlbum(albumId, command);
  }

  mergeAlbums(command: MergeAlbumsCommand): Promise<AlbumMergeResult> {
    return this.gateway.mergeAlbums(command);
  }

  listArtists(query: MusicListQuery, signal?: CancellationSignal): Promise<MusicPage<ArtistSummary>> {
    return this.gateway.listArtists(query, signal);
  }

  updateArtist(artistId: string, command: UpdateArtistCommand): Promise<void> {
    return this.gateway.updateArtist(artistId, command);
  }
}

const MAX_BATCH_TRACK_MUTATIONS = 200;

function trackMutationTargets(tracks: readonly TrackSummary[]): TrackMutationTarget[] {
  if (!tracks.length) throw new Error("请先选择曲目");
  if (tracks.length > MAX_BATCH_TRACK_MUTATIONS) throw new Error(`一次最多处理 ${MAX_BATCH_TRACK_MUTATIONS} 首曲目`);
  const seen = new Set<string>();
  return tracks.map((track) => {
    if (track.status !== "ARCHIVED") throw new Error(`曲目“${track.title}”不是已归档状态，请刷新后重试`);
    if (!track.id || !Number.isSafeInteger(track.version) || track.version < 1) throw new Error(`曲目“${track.title}”版本无效，请刷新后重试`);
    if (seen.has(track.id)) throw new Error(`曲目“${track.title}”被重复选择`);
    seen.add(track.id);
    return { trackId: track.id, expectedVersion: track.version };
  });
}

function activeTrackMutationTargets(tracks: readonly TrackSummary[]): TrackMutationTarget[] {
  if (!tracks.length) throw new Error("请先选择曲目");
  const archived = tracks.find((track) => track.status === "ARCHIVED");
  if (archived) throw new Error(`曲目“${archived.title}”已经归档，请刷新后重试`);
  if (tracks.length > MAX_BATCH_TRACK_MUTATIONS) throw new Error(`一次最多处理 ${MAX_BATCH_TRACK_MUTATIONS} 首曲目`);
  const seen = new Set<string>();
  return tracks.map((track) => {
    if (!track.id || !Number.isSafeInteger(track.version) || track.version < 1) throw new Error(`曲目“${track.title}”版本无效，请刷新后重试`);
    if (seen.has(track.id)) throw new Error(`曲目“${track.title}”被重复选择`);
    seen.add(track.id);
    return { trackId: track.id, expectedVersion: track.version };
  });
}
