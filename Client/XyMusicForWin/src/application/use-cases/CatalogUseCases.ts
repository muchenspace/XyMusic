import type { CancellationSignal } from "../ports/Cancellation";
import type { CatalogRepository } from "../ports/CatalogRepository";
import type { PlaylistRepository } from "../ports/PlaylistRepository";

export class CatalogUseCases {
  constructor(
    private readonly repository: CatalogRepository,
    private readonly playlists: PlaylistRepository,
  ) {}

  async homePlaylists(signal?: CancellationSignal) {
    return (await this.playlists.list("UPDATED_DESC", undefined, 50, signal)).items;
  }
  search(query: string, signal?: CancellationSignal) { return this.repository.search(query, signal); }
  searchTracks(query: string, cursor: string, limit = 50, signal?: CancellationSignal) { return this.repository.searchTracks(query, cursor, limit, signal); }
  searchArtists(query: string, cursor: string, limit = 50, signal?: CancellationSignal) { return this.repository.searchArtists(query, cursor, limit, signal); }
  searchAlbums(query: string, cursor: string, limit = 50, signal?: CancellationSignal) { return this.repository.searchAlbums(query, cursor, limit, signal); }
  lyrics(trackId: string, signal?: CancellationSignal) { return this.repository.getLyrics(trackId, signal); }
  albumTracks(albumId: string, signal?: CancellationSignal) { return this.repository.getAlbumTracks(albumId, signal); }
  artistTracks(artistId: string, signal?: CancellationSignal) { return this.repository.getArtistTracks(artistId, signal); }
  albumTracksPage(albumId: string, cursor?: string, limit = 100, signal?: CancellationSignal) { return this.repository.getAlbumTracksPage(albumId, cursor, limit, signal); }
  artistTracksPage(artistId: string, cursor?: string, limit = 100, signal?: CancellationSignal) { return this.repository.getArtistTracksPage(artistId, cursor, limit, signal); }
  randomAlbums(limit: number, signal?: CancellationSignal) { return this.repository.getRandomAlbums(limit, signal); }
  randomTracks(limit: number, signal?: CancellationSignal) { return this.repository.getRandomTracks(limit, signal); }
}
