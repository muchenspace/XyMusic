import type { CancellationSignal } from "../../application/ports/Cancellation";
import type { MemoriesRepository } from "../../application/ports/MemoriesRepository";
import type { ListeningReport, ListeningSummary, MemoryTrack, Note, NoteWrite, Ranking } from "../../domain/memories";
import type { ApiClient } from "../http/ApiClient";
import { ApiError } from "../http/ApiError";
import type { AlbumDto, ArtistDto, TrackDto } from "../http/musicDtos";
import { mapAlbum, mapArtist, mapTrack } from "../http/musicMappers";

type TrackRow = Omit<MemoryTrack, "track"> & { track: TrackDto };
type Summary = Omit<ListeningSummary, "tracks" | "artists" | "albums"> & {
  tracks: TrackRow[];
  artists: Ranking<ArtistDto>[];
  albums: Ranking<AlbumDto>[];
};
type Report = Pick<ListeningReport, "days"> & {
  month: Summary; year: Summary; allTime: Summary; timeline: TrackRow[]; onThisDay: TrackRow[];
};
type NoteRow = Omit<Note, "track"> & { track: TrackDto | null };

// Only the media object is shared. Each period keeps its own play count.
function responseMapper<D extends { id: string }, M extends { id: string }>(map: (dto: D) => M) {
  const items = new Map<string, M>();
  return (dto: D): M => {
    if (!dto || typeof dto.id !== "string" || !dto.id.trim()) {
      throw new ApiError("音乐回忆中的媒体标识无效", 0, "INVALID_RESPONSE");
    }
    const cached = items.get(dto.id);
    if (cached) return cached;
    const item = map(dto);
    items.set(dto.id, item);
    return item;
  };
}

function mapRankings<D, M extends { id: string }>(rows: Ranking<D>[], resolve: (dto: D) => M): Ranking<M>[] {
  const seen = new Set<string>();
  return rows.map(({ item, plays }) => {
    if (!Number.isSafeInteger(plays) || plays < 0) throw new ApiError("常听榜播放次数无效", 0, "INVALID_RESPONSE");
    const media = resolve(item);
    if (seen.has(media.id)) throw new ApiError("常听榜出现重复条目", 0, "INVALID_RESPONSE");
    seen.add(media.id);
    return { item: media, plays };
  });
}

export class HttpMemoriesRepository implements MemoriesRepository {
  constructor(private readonly api: Pick<ApiClient, "request">) {}

  async report(date: string, zone: string, signal: CancellationSignal): Promise<ListeningReport> {
    const result = await this.api.request<Report>(`api/v1/library/memories?${new URLSearchParams({ date, zone })}`, { signal });
    const track = responseMapper(mapTrack);
    const artist = responseMapper(mapArtist);
    const album = responseMapper(mapAlbum);
    const mapRow = (row: TrackRow): MemoryTrack => ({ ...row, track: track(row.track) });
    const mapSummary = (data: Summary): ListeningSummary => ({
      ...data,
      tracks: data.tracks.map(mapRow),
      artists: mapRankings(data.artists, artist),
      albums: mapRankings(data.albums, album),
    });
    return {
      days: result.days, allTime: mapSummary(result.allTime), month: mapSummary(result.month), year: mapSummary(result.year),
      timeline: result.timeline.map(mapRow), onThisDay: result.onThisDay.map(mapRow),
    };
  }
  async notes(query: string, cursor: string | null, signal: CancellationSignal) {
    const params = new URLSearchParams({ limit: "30" });
    if (query) params.set("q", query);
    if (cursor) params.set("cursor", cursor);
    const result = await this.api.request<{ items: NoteRow[]; nextCursor: string | null }>(`api/v1/library/journal?${params}`, { signal });
    const resolve = responseMapper(mapTrack);
    return {
      items: result.items.map(row => ({ ...row, track: row.track ? resolve(row.track) : null })),
      nextCursor: result.nextCursor,
    };
  }
  save({ id, ...input }: NoteWrite): Promise<Omit<Note, "track">> {
    return this.api.request(`api/v1/library/journal/${encodeURIComponent(id)}`, { method: "PUT", body: JSON.stringify(input) });
  }
  async remove(note: Pick<Note, "id" | "version">): Promise<void> {
    await this.api.request(`api/v1/library/journal/${encodeURIComponent(note.id)}?version=${note.version}`, { method: "DELETE" });
  }
}
