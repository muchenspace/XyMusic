import type { CancellationSignal } from "./Cancellation";
import type { Album, Artist, Lyrics, SearchResults, Track } from "../../domain/music";
import type { AlbumSort, CursorPage, TrackSort } from "../../domain/pagination";

export interface CatalogRepository {
  listPublishedTracks(sort: TrackSort, cursor?: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Track>>;
  search(query: string, signal?: CancellationSignal): Promise<SearchResults>;
  searchTracks(query: string, cursor: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Track>>;
  searchArtists(query: string, cursor: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Artist>>;
  searchAlbums(query: string, cursor: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Album>>;
  getLyrics(trackId: string, signal?: CancellationSignal): Promise<Lyrics | null>;
  getAlbumTracks(albumId: string, signal?: CancellationSignal): Promise<Track[]>;
  getArtistTracks(artistId: string, signal?: CancellationSignal): Promise<Track[]>;
  getAlbumTracksPage(albumId: string, cursor?: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Track>>;
  getArtistTracksPage(artistId: string, cursor?: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Track>>;
  getRandomAlbums(limit: number, signal?: CancellationSignal): Promise<Album[]>;
  getRandomTracks(limit: number, signal?: CancellationSignal): Promise<Track[]>;
  listAlbums(sort: AlbumSort, cursor?: string, limit?: number, signal?: CancellationSignal): Promise<CursorPage<Album>>;
}
