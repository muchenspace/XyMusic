import type { CancellationSignal } from "./Cancellation";
import type { Track } from "../../domain/music";
import type { CursorPage, FavoriteSort } from "../../domain/pagination";

export interface LibraryRepository {
  setFavorite(trackId: string, favorite: boolean, signal?: CancellationSignal): Promise<void>;
  getFavoriteTracks(sort: FavoriteSort, cursor?: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Track>>;
  getHistoryTracks(cursor?: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Track>>;
}
