import type { CancellationSignal } from "../../application/ports/Cancellation";
import type { MemoriesRepository } from "../../application/ports/MemoriesRepository";
import type { ListeningReport, ListeningSummary, MemoryTrack, Note, NoteWrite } from "../../domain/memories";
import type { Track } from "../../domain/music";
import type { ApiClient } from "../http/ApiClient";
import type { TrackDto } from "../http/musicDtos";
import { mapTrack } from "../http/musicMappers";

type TrackRow = Omit<MemoryTrack, "track"> & { track: TrackDto };
type Summary = Omit<ListeningSummary, "tracks"> & { tracks: TrackRow[] };
type Report = Pick<ListeningReport, "days"> & {
  month: Summary; year: Summary; allTime: Summary; timeline: TrackRow[]; onThisDay: TrackRow[];
};
type NoteRow = Omit<Note, "track"> & { track: TrackDto | null };

// Keep song objects shared within a single response, never across users or requests.
function trackMapper() {
  const tracks = new Map<string, Track>();
  return (dto: TrackDto): Track => {
    const cached = tracks.get(dto.id);
    if (cached) return cached;
    const track = mapTrack(dto);
    tracks.set(dto.id, track);
    return track;
  };
}

export class HttpMemoriesRepository implements MemoriesRepository {
  constructor(private readonly api: ApiClient) {}

  async report(date: string, zone: string, signal: CancellationSignal): Promise<ListeningReport> {
    const result = await this.api.request<Report>(`api/v1/library/memories?${new URLSearchParams({ date, zone })}`, { signal });
    const resolve = trackMapper();
    const mapRow = (row: TrackRow): MemoryTrack => ({ ...row, track: resolve(row.track) });
    const mapSummary = (data: Summary): ListeningSummary => ({ ...data, tracks: data.tracks.map(mapRow) });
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
    const resolve = trackMapper();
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
