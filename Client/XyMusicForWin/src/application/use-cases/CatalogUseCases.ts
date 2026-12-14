import type { CatalogRepository } from "../ports/CatalogRepository";
import type { PlaylistRepository } from "../ports/PlaylistRepository";
import type { HomeFeed } from "../../domain/music";

export class CatalogUseCases {
  constructor(
    private readonly repository: CatalogRepository,
    private readonly playlists: PlaylistRepository,
  ) {}

  async home(signal?: AbortSignal): Promise<HomeFeed> {
    const [tracks, playlists] = await Promise.allSettled([
      this.repository.listPublishedTracks("PUBLISHED_DESC", undefined, 10, signal),
      this.playlists.list("UPDATED_DESC", undefined, 50, signal),
    ]);
    if (tracks.status === "rejected" && playlists.status === "rejected") throw tracks.reason;
    return {
      tracks: tracks.status === "fulfilled" ? tracks.value.items : [],
      playlists: playlists.status === "fulfilled" ? playlists.value.items : [],
    };
  }
  search(query: string, signal?: AbortSignal) { return this.repository.search(query, signal); }
  searchTracks(query: string, cursor: string, limit = 50, signal?: AbortSignal) { return this.repository.searchTracks(query, cursor, limit, signal); }
  searchArtists(query: string, cursor: string, limit = 50, signal?: AbortSignal) { return this.repository.searchArtists(query, cursor, limit, signal); }
  searchAlbums(query: string, cursor: string, limit = 50, signal?: AbortSignal) { return this.repository.searchAlbums(query, cursor, limit, signal); }
  lyrics(trackId: string, signal?: AbortSignal) { return this.repository.getLyrics(trackId, signal); }
  albumTracks(albumId: string, signal?: AbortSignal) { return this.repository.getAlbumTracks(albumId, signal); }
  artistTracks(artistId: string, signal?: AbortSignal) { return this.repository.getArtistTracks(artistId, signal); }
  albumTracksPage(albumId: string, cursor?: string, limit = 100, signal?: AbortSignal) { return this.repository.getAlbumTracksPage(albumId, cursor, limit, signal); }
  artistTracksPage(artistId: string, cursor?: string, limit = 100, signal?: AbortSignal) { return this.repository.getArtistTracksPage(artistId, cursor, limit, signal); }
  randomAlbums(limit: number, signal?: AbortSignal) { return this.repository.getRandomAlbums(limit, signal); }
  randomTracks(limit: number, signal?: AbortSignal) { return this.repository.getRandomTracks(limit, signal); }
}
