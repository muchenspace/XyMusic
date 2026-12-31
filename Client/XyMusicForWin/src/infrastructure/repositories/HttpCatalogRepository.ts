import type { CancellationSignal } from "../../application/ports/Cancellation";
import type { CatalogRepository } from "../../application/ports/CatalogRepository";
import type { Album, Artist, Lyrics, SearchResults, Track } from "../../domain/music";
import type { AlbumSort, CursorPage, TrackSort } from "../../domain/pagination";
import { ApiError } from "../http/ApiError";
import { ApiClient } from "../http/ApiClient";
import { collectPages, paginationError } from "../http/cursorPagination";
import { mapAlbum, mapArtist, mapTrack } from "../http/musicMappers";
import type { AlbumDto, PageDto, RandomResponseDto, SearchResponseDto, TrackDetailDto, TrackDto } from "../http/musicDtos";
import type { LyricsDecoder } from "../lyrics/LyricsParser";

export class HttpCatalogRepository implements CatalogRepository {
  constructor(private readonly api: ApiClient, private readonly decodeLyrics: LyricsDecoder) {}

  async listPublishedTracks(sort: TrackSort, cursor?: string, limit = 50, signal?: CancellationSignal): Promise<CursorPage<Track>> {
    const page = await this.api.request<PageDto<TrackDto>>(pagePath("api/v1/tracks", { sort, cursor, limit }), { signal });
    return mapPage(page, mapTrack);
  }

  async search(query: string, signal?: CancellationSignal): Promise<SearchResults> {
    const params = new URLSearchParams({ q: query, scope: "ALL", limit: "20" });
    const response = await this.api.request<SearchResponseDto>(`api/v1/search?${params}`, { signal });
    const tracks = mapOptionalPage(response.tracks, mapTrack);
    const artists = mapOptionalPage(response.artists, mapArtist);
    const albums = mapOptionalPage(response.albums, mapAlbum);
    return {
      tracks: tracks.items,
      artists: artists.items,
      albums: albums.items,
      nextCursors: { tracks: tracks.nextCursor, artists: artists.nextCursor, albums: albums.nextCursor },
    };
  }

  searchTracks(query: string, cursor: string, limit = 50, signal?: CancellationSignal): Promise<CursorPage<Track>> {
    return this.searchPage(query, "TRACKS", cursor, limit, (response) => response.tracks, mapTrack, signal);
  }

  searchArtists(query: string, cursor: string, limit = 50, signal?: CancellationSignal): Promise<CursorPage<Artist>> {
    return this.searchPage(query, "ARTISTS", cursor, limit, (response) => response.artists, mapArtist, signal);
  }

  searchAlbums(query: string, cursor: string, limit = 50, signal?: CancellationSignal): Promise<CursorPage<Album>> {
    return this.searchPage(query, "ALBUMS", cursor, limit, (response) => response.albums, mapAlbum, signal);
  }

  async getLyrics(trackId: string, signal?: CancellationSignal): Promise<Lyrics | null> {
    const detail = await this.api.request<TrackDetailDto>(
      `api/v1/tracks/${encodeURIComponent(trackId)}`,
      { signal },
    );
    const resource = validateLyricDetail(detail, trackId);
    return resource ? this.decodeLyrics(trackId, resource, signal) : null;
  }

  getAlbumTracks(albumId: string, signal?: CancellationSignal): Promise<Track[]> {
    return this.trackPages(`api/v1/tracks?sort=ALBUM_ORDER_ASC&limit=100&albumId=${encodeURIComponent(albumId)}`, signal);
  }

  getArtistTracks(artistId: string, signal?: CancellationSignal): Promise<Track[]> {
    return this.trackPages(`api/v1/tracks?sort=PUBLISHED_DESC&limit=100&artistId=${encodeURIComponent(artistId)}`, signal);
  }

  async getAlbumTracksPage(albumId: string, cursor?: string, limit = 100, signal?: CancellationSignal): Promise<CursorPage<Track>> {
    return this.trackPage(trackFilterPath("ALBUM_ORDER_ASC", "albumId", albumId, cursor, limit), signal);
  }

  async getArtistTracksPage(artistId: string, cursor?: string, limit = 100, signal?: CancellationSignal): Promise<CursorPage<Track>> {
    return this.trackPage(trackFilterPath("PUBLISHED_DESC", "artistId", artistId, cursor, limit), signal);
  }

  async getRandomAlbums(limit: number, signal?: CancellationSignal): Promise<Album[]> {
    const response = await this.api.request<RandomResponseDto<AlbumDto>>("api/v1/albums/random", {
      method: "POST", body: JSON.stringify({ limit: randomLimit(limit) }), signal,
    });
    if (!response || !Array.isArray(response.items)) throw new ApiError("随机专辑响应格式无效", 0, "INVALID_RESPONSE");
    return response.items.map(mapAlbum);
  }

  async getRandomTracks(limit: number, signal?: CancellationSignal): Promise<Track[]> {
    const response = await this.api.request<RandomResponseDto<TrackDto>>("api/v1/tracks/random", {
      method: "POST", body: JSON.stringify({ limit: randomLimit(limit) }), signal,
    });
    if (!response || !Array.isArray(response.items)) throw new ApiError("随机歌曲响应格式无效", 0, "INVALID_RESPONSE");
    return response.items.map(mapTrack);
  }

  async listAlbums(sort: AlbumSort, cursor?: string, limit = 50, signal?: CancellationSignal): Promise<CursorPage<Album>> {
    const page = await this.api.request<PageDto<AlbumDto>>(pagePath("api/v1/albums", { sort, cursor, limit }), { signal });
    return mapPage(page, mapAlbum);
  }

  private async trackPages(path: string, signal?: CancellationSignal): Promise<Track[]> {
    return (await collectPages<TrackDto>(path, (nextPath) => this.api.request<PageDto<TrackDto>>(nextPath, { signal }), signal)).map(mapTrack);
  }

  private async trackPage(path: string, signal?: CancellationSignal): Promise<CursorPage<Track>> {
    const page = await this.api.request<PageDto<TrackDto>>(path, { signal });
    return mapPage(page, mapTrack);
  }

  private async searchPage<TDto, TDomain>(
    query: string,
    scope: "TRACKS" | "ARTISTS" | "ALBUMS",
    cursor: string,
    limit: number,
    select: (response: SearchResponseDto) => PageDto<TDto> | null | undefined,
    mapper: (value: TDto, index: number) => TDomain,
    signal?: CancellationSignal,
  ): Promise<CursorPage<TDomain>> {
    const params = new URLSearchParams({ q: query, scope, limit: String(Math.max(1, Math.min(100, Math.round(limit)))), cursor });
    const response = await this.api.request<SearchResponseDto>(`api/v1/search?${params}`, { signal });
    const page = select(response);
    if (!page || !Array.isArray(page.items)) throw new ApiError("搜索分页响应格式无效", 0, "INVALID_RESPONSE");
    return mapPage(page, mapper);
  }
}

function validateLyricDetail(
  detail: TrackDetailDto | null | undefined,
  trackId: string,
): TrackDetailDto["lyric"] {
  if (!detail || detail.id !== trackId || !Object.prototype.hasOwnProperty.call(detail, "lyric")) {
    throw paginationError("歌词响应格式无效");
  }
  const lyric = detail.lyric;
  if (lyric === null) return null;
  if (!lyric || typeof lyric.id !== "string" || !lyric.id || lyric.trackId !== trackId ||
      (lyric.timing !== "LINE" && lyric.timing !== "WORD") ||
      (lyric.translation !== undefined && lyric.translation !== null && typeof lyric.translation !== "string") ||
      (lyric.romanization !== undefined && lyric.romanization !== null && typeof lyric.romanization !== "string") ||
      !Number.isInteger(lyric.trackVersion) || lyric.trackVersion < 1) {
    throw paginationError("歌词资源格式无效");
  }
  return lyric;
}

function randomLimit(value: number): number {
  if (!Number.isInteger(value) || value < 1 || value > 50) throw new Error("随机内容数量必须在 1-50 之间");
  return value;
}

function pagePath(base: string, values: { sort: string; cursor?: string; limit: number }): string {
  const params = new URLSearchParams({ sort: values.sort, limit: String(values.limit) });
  if (values.cursor) params.set("cursor", values.cursor);
  return `${base}?${params}`;
}

function trackFilterPath(sort: string, filter: "albumId" | "artistId", id: string, cursor: string | undefined, limit: number): string {
  const params = new URLSearchParams({ sort, limit: String(Math.max(1, Math.min(100, Math.round(limit)))), [filter]: id });
  if (cursor) params.set("cursor", cursor);
  return `api/v1/tracks?${params}`;
}

function mapPage<TDto, TDomain>(page: PageDto<TDto>, mapper: (value: TDto, index: number) => TDomain): CursorPage<TDomain> {
  if (!page || !Array.isArray(page.items)) throw new ApiError("分页响应缺少数据列表", 0, "INVALID_PAGINATION");
  return { items: page.items.map(mapper), nextCursor: page.nextCursor || null };
}

function mapOptionalPage<TDto, TDomain>(page: PageDto<TDto> | null | undefined, mapper: (value: TDto, index: number) => TDomain): CursorPage<TDomain> {
  return page ? mapPage(page, mapper) : { items: [], nextCursor: null };
}
