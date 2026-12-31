import { describe, expect, it, vi } from "vitest";
import type { ApiRequestInit } from "../src/infrastructure/http/ApiClient";
import { ApiError } from "../src/infrastructure/http/ApiError";
import { ApiClient } from "../src/infrastructure/http/ApiClient";
import type { Playlist, PlaylistDetail } from "../src/domain/music";
import { buildLyrics, type LyricsDecoder } from "../src/infrastructure/lyrics/LyricsParser";
import { HttpCatalogRepository } from "../src/infrastructure/repositories/HttpCatalogRepository";
import { HttpLibraryRepository } from "../src/infrastructure/repositories/HttpLibraryRepository";
import { HttpPlaybackRepository } from "../src/infrastructure/repositories/HttpPlaybackRepository";
import { HttpPlaylistRepository } from "../src/infrastructure/repositories/HttpPlaylistRepository";
import type {
  AlbumDto,
  ArtistDto,
  PlaylistDetailDto,
  PlaylistDto,
  TrackDetailDto,
  TrackDto,
} from "../src/infrastructure/http/musicDtos";

const decodeLyrics: LyricsDecoder = async (id, resource) => buildLyrics(id, resource);

describe("desktop catalog API contract", () => {
  it("requests one lyric resource without lyric pagination", async () => {
    const detail = { ...trackDetailDto() } as unknown as Record<string, unknown>;
    const api = new RecordingApi([detail]);

    const lyrics = await new HttpCatalogRepository(api.client, decodeLyrics).getLyrics("track/1");

    expect(api.paths()).toEqual(["api/v1/tracks/track%2F1"]);
    expect(lyrics).toMatchObject({ trackId: "track/1", timing: "LINE" });
  });

  it("uses the catalog list, search, detail, and album routes", async () => {
    const api = new RecordingApi([
      { items: [trackDto()], nextCursor: "track-next" },
      {
        tracks: { items: [trackDto()], nextCursor: null },
        artists: { items: [artistDto()], nextCursor: "artist-next" },
        albums: { items: [albumDto()], nextCursor: null },
      },
      trackDetailDto(),
      { items: [albumDto()], nextCursor: null },
    ]);
    const repository = new HttpCatalogRepository(api.client, decodeLyrics);

    const tracks = await repository.listPublishedTracks("TITLE_ASC", "next/value", 25);
    const search = await repository.search("rock & roll");
    const lyrics = await repository.getLyrics("track/1");
    const albums = await repository.listAlbums("TITLE_DESC", "album/page", 30);

    expect(api.paths()).toEqual([
      "api/v1/tracks?sort=TITLE_ASC&limit=25&cursor=next%2Fvalue",
      "api/v1/search?q=rock+%26+roll&scope=ALL&limit=20",
      "api/v1/tracks/track%2F1",
      "api/v1/albums?sort=TITLE_DESC&limit=30&cursor=album%2Fpage",
    ]);
    expect(tracks).toMatchObject({ nextCursor: "track-next", items: [{ id: "track-1", duration: 181 }] });
    expect(search).toMatchObject({
      tracks: [{ id: "track-1" }],
      artists: [{ id: "artist-1" }],
      albums: [{ id: "album-1" }],
      nextCursors: { tracks: null, artists: "artist-next", albums: null },
    });
    expect(lyrics).toMatchObject({ trackId: "track/1", synchronized: true, timing: "LINE", lines: [{ time: 1, text: "Line" }] });
    expect(albums.items[0]).toMatchObject({ id: "album-1", year: 2025 });
  });

  it("accepts a track detail without lyrics when the server returns lyric null", async () => {
    const api = new RecordingApi([trackDetailDto({ lyric: null })]);

    await expect(new HttpCatalogRepository(api.client, decodeLyrics).getLyrics("track/1")).resolves.toBeNull();
    expect(api.paths()).toEqual(["api/v1/tracks/track%2F1"]);
  });

  it("rejects invalid timing on the returned lyric resource", async () => {
    const api = new RecordingApi([trackDetailDto({
      lyric: lyricDto({ timing: unsafeWireTiming("UNKNOWN") }),
    })]);

    await expect(new HttpCatalogRepository(api.client, decodeLyrics).getLyrics("track/1"))
      .rejects.toMatchObject<ApiError>({ code: "INVALID_PAGINATION" });
  });

  it("rejects a missing timing field on the returned lyric resource", async () => {
    const lyric = lyricDto();
    Reflect.deleteProperty(lyric, "timing");
    const api = new RecordingApi([trackDetailDto({ lyric })]);

    await expect(new HttpCatalogRepository(api.client, decodeLyrics).getLyrics("track/1"))
      .rejects.toMatchObject<ApiError>({ code: "INVALID_PAGINATION" });
  });

  it("applies the global integer offset once to words, lines and translations", async () => {
    const api = new RecordingApi([trackDetailDto({
      lyric: lyricDto({
        timing: "WORD", offsetTenths: 5008,
        content: "[00:01.234]<00:01.234>A<00:01.567>",
        translation: "[00:01.234]译文",
        romanization: "[00:01.234]A",
      }),
    })]);
    const lyrics = await new HttpCatalogRepository(api.client, decodeLyrics).getLyrics("track/1");
    const line = lyrics?.lines[0];
    expect(line).toMatchObject({ text: "A", translation: "译文", romanization: "A" });
    expect(line?.time).toBeCloseTo(502.034, 6);
    expect(line?.words?.[0]?.time).toBeCloseTo(502.034, 6);
    expect(line?.words?.[0]?.endTime).toBeCloseTo(502.367, 6);
  });

  it("rejects missing or fractional offset counts", async () => {
    const missing = lyricDto();
    Reflect.deleteProperty(missing, "offsetTenths");
    const api = new RecordingApi([
      trackDetailDto({ lyric: missing }),
      trackDetailDto({ lyric: lyricDto({ offsetTenths: 1.2 }) }),
    ]);
    const repository = new HttpCatalogRepository(api.client, decodeLyrics);
    await expect(repository.getLyrics("track/1")).rejects.toThrow("Lyrics offset is invalid");
    await expect(repository.getLyrics("track/1")).rejects.toThrow("Lyrics offset is invalid");
  });

  it("parses optional lyric translation and rejects non-string translation values", async () => {
    const api = new RecordingApi([
      trackDetailDto({
        lyric: { ...lyricDto(), content: "[00:01.00]Hello", translation: "[00:01.00]你好" },
      }),
      trackDetailDto({
        lyric: { ...lyricDto(), translation: 123 as unknown as string },
      }),
    ]);
    const repository = new HttpCatalogRepository(api.client, decodeLyrics);

    await expect(repository.getLyrics("track/1")).resolves.toMatchObject({
      lines: [{ time: 1, text: "Hello", translation: "你好" }],
    });
    await expect(repository.getLyrics("track/1"))
      .rejects.toMatchObject<ApiError>({ code: "INVALID_PAGINATION" });
  });

  it("uses every scoped search route and validates scoped responses", async () => {
    const api = new RecordingApi([
      { tracks: { items: [trackDto()], nextCursor: "tracks-next" } },
      { artists: { items: [artistDto()], nextCursor: "artists-next" } },
      { albums: { items: [albumDto()], nextCursor: "albums-next" } },
      { tracks: null },
    ]);
    const repository = new HttpCatalogRepository(api.client, decodeLyrics);

    await expect(repository.searchTracks("needle", "cursor/1", 200)).resolves.toMatchObject({ nextCursor: "tracks-next" });
    await expect(repository.searchArtists("needle", "cursor/2", 0)).resolves.toMatchObject({ nextCursor: "artists-next" });
    await expect(repository.searchAlbums("needle", "cursor/3", 20)).resolves.toMatchObject({ nextCursor: "albums-next" });
    await expect(repository.searchTracks("needle", "cursor/4", 20)).rejects.toMatchObject({ code: "INVALID_RESPONSE" });

    expect(api.paths()).toEqual([
      "api/v1/search?q=needle&scope=TRACKS&limit=100&cursor=cursor%2F1",
      "api/v1/search?q=needle&scope=ARTISTS&limit=1&cursor=cursor%2F2",
      "api/v1/search?q=needle&scope=ALBUMS&limit=20&cursor=cursor%2F3",
      "api/v1/search?q=needle&scope=TRACKS&limit=20&cursor=cursor%2F4",
    ]);
  });

  it("uses filtered track pagination and both random-content routes", async () => {
    const api = new RecordingApi([
      { items: [trackDto("track-a")], nextCursor: "next/page" },
      { items: [trackDto("track-b")], nextCursor: null },
      { items: [trackDto("track-c")], nextCursor: null },
      { items: [trackDto("track-d")], nextCursor: "album-next" },
      { items: [trackDto("track-e")], nextCursor: "artist-next" },
      { items: [albumDto()] },
      { items: [trackDto()] },
    ]);
    const repository = new HttpCatalogRepository(api.client, decodeLyrics);

    await expect(repository.getAlbumTracks("album/1")).resolves.toHaveLength(2);
    await expect(repository.getArtistTracks("artist/1")).resolves.toHaveLength(1);
    await expect(repository.getAlbumTracksPage("album/2", "cursor/a", 500)).resolves.toMatchObject({ nextCursor: "album-next" });
    await expect(repository.getArtistTracksPage("artist/2", "cursor/b", -5)).resolves.toMatchObject({ nextCursor: "artist-next" });
    await repository.getRandomAlbums(6);
    await repository.getRandomTracks(7);

    expect(api.paths()).toEqual([
      "api/v1/tracks?sort=ALBUM_ORDER_ASC&limit=100&albumId=album%2F1",
      "api/v1/tracks?sort=ALBUM_ORDER_ASC&limit=100&albumId=album%2F1&cursor=next%2Fpage",
      "api/v1/tracks?sort=PUBLISHED_DESC&limit=100&artistId=artist%2F1",
      "api/v1/tracks?sort=ALBUM_ORDER_ASC&limit=100&albumId=album%2F2&cursor=cursor%2Fa",
      "api/v1/tracks?sort=PUBLISHED_DESC&limit=1&artistId=artist%2F2&cursor=cursor%2Fb",
      "api/v1/albums/random",
      "api/v1/tracks/random",
    ]);
    expect(api.calls[5]?.init).toMatchObject({ method: "POST" });
    expect(parseBody(api.calls[5])).toEqual({ limit: 6 });
    expect(parseBody(api.calls[6])).toEqual({ limit: 7 });
    await expect(repository.getRandomTracks(0)).rejects.toThrow("1-50");
    expect(api.calls).toHaveLength(7);
  });
});

describe("desktop library and playback API contract", () => {
  it("covers favorite mutations, favorites paging, and history paging", async () => {
    const api = new RecordingApi([
      undefined,
      undefined,
      { items: [{ track: trackDto() }], nextCursor: "favorite-next" },
      { items: [{ track: trackDto() }], nextCursor: "history-next" },
    ]);
    const repository = new HttpLibraryRepository(api.client);
    const controller = new AbortController();

    await repository.setFavorite("track/1", true, controller.signal);
    await repository.setFavorite("track/1", false, controller.signal);
    const favorites = await repository.getFavoriteTracks("FAVORITED_DESC", "fav/page", 150, controller.signal);
    const history = await repository.getHistoryTracks("history/page", 0, controller.signal);

    expect(api.paths()).toEqual([
      "api/v1/library/favorites/track%2F1",
      "api/v1/library/favorites/track%2F1",
      "api/v1/library/favorites?sort=FAVORITED_DESC&limit=100&cursor=fav%2Fpage",
      "api/v1/library/history?limit=1&cursor=history%2Fpage",
    ]);
    expect(api.calls.map((call) => call.init.method)).toEqual(["PUT", "DELETE", undefined, undefined]);
    expect(api.calls.every((call) => call.init.signal === controller.signal)).toBe(true);
    expect(favorites).toMatchObject({ nextCursor: "favorite-next", items: [{ id: "track-1" }] });
    expect(history).toMatchObject({ nextCursor: "history-next", items: [{ id: "track-1" }] });
  });

  it("sends only valid local watermarks before fetching a handoff queue", async () => {
    const api = new RecordingApi([{ snapshot: null }, { snapshot: null }]);
    const repository = new HttpPlaybackRepository(api.client);
    const { signal } = new AbortController();
    const pause = "00000000-0000-4000-8000-000000000012";
    const localTime = "2026-10-18T12:30:00.100Z";
    await repository.readSnapshot(signal, {
      handledRevision: 8, handledPauseId: pause, lastLocalEventMs: Date.parse(localTime),
    });
    const params = new URLSearchParams(api.calls[0]!.path.split("?")[1]);
    expect(Object.fromEntries(params)).toEqual({
      afterRevision: "8", excludePauseId: pause, afterOccurredAt: localTime,
    });
    await repository.readSnapshot(signal, {
      handledRevision: -1, handledPauseId: "invalid", lastLocalEventMs: Number.MAX_VALUE,
    });
    expect(api.calls[1]!.path).toBe("api/v1/library/playback-snapshot");
  });

  it("maps ordered handoff queues and distinguishes queue conflicts from other failures", async () => {
    const update = {
      queueId: "d3ed9078-67d1-4082-88c5-3b19e0b14d19", currentIndex: 2,
      positionMs: 84_333, occurredAt: "2026-07-17T00:05:00.000Z", state: "PAUSED" as const,
      pauseId: "00000000-0000-0000-0000-000000000011",
    };
    const snapshot = {
      ...update, revision: 15, sourcePlatform: "ANDROID",
      tracks: [trackDto("one"), trackDto("two"), trackDto("one")],
    };
    const api = new RecordingApi([
      { snapshot: null }, { snapshot }, new ApiError("conflict", 409), undefined,
      new ApiError("offline", 503), { snapshot: { ...snapshot, currentIndex: -1 } },
      { valid: true }, { valid: false },
    ]);
    const repository = new HttpPlaybackRepository(api.client);
    const { signal } = new AbortController();
    const progress = { handledRevision: 0, handledPauseId: "", lastLocalEventMs: 0 };
    await expect(repository.readSnapshot(signal, progress)).resolves.toBeNull();
    const remote = await repository.readSnapshot(signal, progress);
    expect(remote).toMatchObject({ ...update, revision: 15, sourcePlatform: "ANDROID" });
    expect(remote?.tracks.map((track) => track.id)).toEqual(["one", "two", "one"]);
    await expect(repository.writeSnapshot(update, signal)).resolves.toBe("queue-conflict");
    const full = { ...update, trackIds: ["one", "two", "one"] };
    await expect(repository.writeSnapshot(full, signal)).resolves.toBe("saved");
    expect(parseBody(api.calls[2])).toEqual(update);
    expect(parseBody(api.calls[3])).toEqual(full);
    expect(api.calls.map((call) => call.init.method)).toEqual([undefined, undefined, "PUT", "PUT"]);
    await expect(repository.writeSnapshot(update, signal)).rejects.toMatchObject({ status: 503 });
    await expect(repository.readSnapshot(signal, progress)).rejects.toMatchObject({ code: "INVALID_PLAYBACK_SNAPSHOT" });
    expect(api.calls.every((call) => call.init.signal === signal && call.path === "api/v1/library/playback-snapshot")).toBe(true);
    await expect(repository.confirmPlayback(remote!, false, signal)).resolves.toBe(true);
    await expect(repository.confirmPlayback(remote!, true, signal)).resolves.toBe(false);
    expect(api.calls[7].path).toBe("api/v1/library/playback-snapshot/confirm");
    expect(parseBody(api.calls[7])).toEqual({ revision: 15, pauseId: update.pauseId, claim: true });
  });

  it("covers on-demand playback grants and idempotent history events", async () => {
    const grant = {
      trackId: "track/1",
      streamUrl: "https://media.example/api/v1/playback/streams/track/1?ticket=abc",
      expiresAt: "2026-07-17T01:00:00Z", mimeType: "audio/mp4", codec: "aac",
      container: "m4a", bitrate: 256000, sampleRate: 44100, contentLength: null,
    };
    const api = new RecordingApi([grant, undefined]);
    const repository = new HttpPlaybackRepository(api.client);

    await expect(repository.getPlaybackGrant("track/1")).resolves.toEqual(grant);
    await repository.recordPlayback("track/1", "session-1", 1234.6, "PROGRESS", 456.3);

    expect(api.paths()).toEqual([
      "api/v1/tracks/track%2F1/playback",
      "api/v1/library/history/track%2F1",
    ]);
    expect(api.calls[0]?.init.method).toBe("POST");
    expect(parseBody(api.calls[0])).toEqual({});
    expect(api.calls[1]?.init.method).toBe("PUT");
    expect(new Headers(api.calls[1]?.init.headers).get("Idempotency-Key")).toBeTruthy();
    expect(parseBody(api.calls[1])).toMatchObject({ playbackSessionId: "session-1", positionMs: 1235, listenedMs: 456, event: "PROGRESS" });
    expect(Number.isNaN(Date.parse(String(parseBody(api.calls[1]).occurredAt)))).toBe(false);
  });

  it("adjusts recorded playback timestamps using the server Date header", async () => {
    const serverTime = "2030-01-02T03:04:05.000Z";
    const api = new ApiClient();
    await api.setSession({
      serverUrl: "https://music.example.com",
      accessToken: "access-token",
      refreshToken: "refresh-token",
      user: { id: "user-1", username: "listener", displayName: "Listener", bio: null, role: "USER", version: 1 },
    });
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(new Response(JSON.stringify({ items: [] }), {
        status: 200,
        headers: { "Content-Type": "application/json", Date: new Date(serverTime).toUTCString() },
      }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    try {
      await api.request("api/v1/tracks");
      await new HttpPlaybackRepository(api).recordPlayback("track-1", "session-1", 500, "STARTED", 0);
      const recordCall = fetchMock.mock.calls[1];
      const sentBody = JSON.parse(String((recordCall?.[1] as RequestInit | undefined)?.body)) as { occurredAt: string };
      expect(Math.abs(Date.parse(sentBody.occurredAt) - Date.parse(serverTime))).toBeLessThan(5_000);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it("keeps terminal playback writes alive and never rounds a short listen up to one second", async () => {
    const api = new RecordingApi([undefined, undefined]);
    const repository = new HttpPlaybackRepository(api.client);
    await repository.recordPlayback("song", "first", 50_000, "PAUSED", 999.9);
    await repository.recordPlayback("song", "second", 51_000, "COMPLETED", 1000);
    expect(api.calls.every(call => call.init.keepalive)).toBe(true);
    expect(api.calls.map(call => parseBody(call).listenedMs)).toEqual([999, 1000]);
  });
});

describe("desktop playlist API contract", () => {
  it("covers list, detail continuation, and explicit detail pages", async () => {
    const api = new RecordingApi([
      { items: [playlistDto()], nextCursor: "playlist-next" },
      playlistDetailDto(["entry-2"], "entry-next", [1]),
      playlistDetailDto(["entry-1"], null, [0]),
      playlistDetailDto(["entry-1", "entry-3", "entry-2"], "page-next", [0, 2, 1]),
    ]);
    const repository = new HttpPlaylistRepository(api.client);

    await expect(repository.list("UPDATED_DESC", "list/page", 500)).resolves.toMatchObject({ nextCursor: "playlist-next" });
    const complete = await repository.get("playlist/1");
    const page = await repository.getPage("playlist/1", "entry/page", 0);

    expect(api.paths()).toEqual([
      "api/v1/playlists?sort=UPDATED_DESC&limit=100&cursor=list%2Fpage",
      "api/v1/playlists/playlist%2F1?limit=100",
      "api/v1/playlists/playlist%2F1?limit=100&cursor=entry-next",
      "api/v1/playlists/playlist%2F1?limit=1&cursor=entry%2Fpage",
    ]);
    expect(complete.entries.map((entry) => entry.id)).toEqual(["entry-2", "entry-1"]);
    expect(complete.nextCursor).toBeNull();
    expect(page.entries.map((entry) => entry.id)).toEqual(["entry-3", "entry-2", "entry-1"]);
    expect(page.nextCursor).toBe("page-next");
  });

  it("covers every playlist mutation with versioning and idempotency", async () => {
    const api = new RecordingApi([
      playlistDto({ id: "created", version: 1 }),
      playlistDto({ version: 4, name: "Updated" }),
      undefined,
      { version: 5 },
      { version: 6 },
      { version: 7 },
    ]);
    const repository = new HttpPlaylistRepository(api.client);
    const playlist = playlistDomain();
    const detail = playlistDetailDomain();

    await repository.create("Created", "");
    await repository.update(playlist, { name: "Updated" });
    await repository.delete(playlist);
    await expect(repository.addTrack(playlist, "track/1")).resolves.toBe(5);
    await expect(repository.removeTrack(detail, "entry/1")).resolves.toBe(6);
    await expect(repository.reorder(detail, ["entry-2", "entry-1"])).resolves.toBe(7);

    expect(api.paths()).toEqual([
      "api/v1/playlists",
      "api/v1/playlists/playlist-1",
      "api/v1/playlists/playlist-1?expectedVersion=3",
      "api/v1/playlists/playlist-1/tracks",
      "api/v1/playlists/playlist-1/tracks/entry%2F1?expectedVersion=3",
      "api/v1/playlists/playlist-1/tracks/order",
    ]);
    expect(api.calls.map((call) => call.init.method)).toEqual(["POST", "PATCH", "DELETE", "POST", "DELETE", "PATCH"]);
    for (const call of api.calls) expect(new Headers(call.init.headers).get("Idempotency-Key")).toBeTruthy();
    expect(parseBody(api.calls[0])).toEqual({ name: "Created", description: null });
    expect(parseBody(api.calls[1])).toEqual({ expectedVersion: 3, name: "Updated" });
    expect(parseBody(api.calls[3])).toEqual({ expectedVersion: 3, trackId: "track/1", insertAfterEntryId: null });
    expect(parseBody(api.calls[5])).toEqual({ expectedVersion: 3, orderedEntryIds: ["entry-2", "entry-1"] });
  });

  it("rejects a continuation page for a different playlist", async () => {
    const api = new RecordingApi([
      playlistDetailDto(["entry-1"], "next"),
      { ...playlistDetailDto(["entry-2"], null), id: "other-playlist" },
    ]);

    await expect(new HttpPlaylistRepository(api.client).get("playlist-1"))
      .rejects.toMatchObject<ApiError>({ code: "INVALID_PAGINATION" });
  });
});

interface RecordedCall {
  path: string;
  init: ApiRequestInit;
}

class RecordingApi {
  readonly calls: RecordedCall[] = [];
  private readonly responses: unknown[];

  constructor(responses: unknown[]) {
    this.responses = [...responses];
  }

  get client(): ApiClient {
    return this as unknown as ApiClient;
  }

  serverTimeIsoString(): string {
    return "2026-07-17T00:05:00.000Z";
  }

  request<T>(path: string, init: ApiRequestInit = {}): Promise<T> {
    this.calls.push({ path, init });
    if (!this.responses.length) return Promise.reject(new Error(`No response queued for ${path}`));
    const response = this.responses.shift();
    return response instanceof Error ? Promise.reject(response) : Promise.resolve(response as T);
  }

  paths(): string[] {
    return this.calls.map((call) => call.path);
  }
}

function parseBody(call: RecordedCall | undefined): Record<string, unknown> {
  return JSON.parse(String(call?.init.body)) as Record<string, unknown>;
}

function trackDto(id = "track-1"): TrackDto {
  return {
    id,
    title: "Track",
    artists: [{ id: "artist-1", name: "Artist" }],
    album: { id: "album-1", title: "Album" },
    artwork: { url: "https://media.example/cover", cacheKey: "cover-1" },
    durationMs: 180_500,
    isFavorite: false,
    publishedAt: "2026-07-17T00:00:00Z",
  };
}

function trackDetailDto(overrides: Partial<TrackDetailDto> = {}): TrackDetailDto {
  return {
    ...trackDto("track/1"),
    lyric: lyricDto(),
    ...overrides,
  };
}

type LyricDto = NonNullable<TrackDetailDto["lyric"]>;

function lyricDto(overrides: Partial<LyricDto> = {}): LyricDto {
  return {
    id: "lyric-1",
    trackId: "track/1",
    language: "zh",
    format: "LRC",
    timing: "LINE",
    offsetTenths: 0,
    content: "[00:01.00]Line",
    trackVersion: 7,
    updatedAt: "2026-07-17T00:00:00Z",
    ...overrides,
  };
}

function unsafeWireTiming(value: unknown): LyricDto["timing"] {
  return value as LyricDto["timing"];
}

function albumDto(): AlbumDto {
  return {
    id: "album-1",
    title: "Album",
    artists: [{ id: "artist-1", name: "Artist" }],
    cover: { url: "https://media.example/album", cacheKey: "album-1" },
    releaseDate: "2025-04-03",
    trackCount: 1,
  };
}

function artistDto(): ArtistDto {
  return {
    id: "artist-1",
    name: "Artist",
    artwork: { url: "https://media.example/artist", cacheKey: "artist-1" },
    description: "Description",
  };
}

function playlistDto(overrides: Partial<PlaylistDto> = {}): PlaylistDto {
  return {
    id: "playlist-1",
    name: "Playlist",
    description: "Description",
    cover: null,
    trackCount: 2,
    version: 3,
    ...overrides,
  };
}

function playlistDetailDto(entryIds: string[], nextCursor: string | null, positions?: number[]): PlaylistDetailDto {
  return {
    ...playlistDto(),
    entries: entryIds.map((id, index) => ({
      id,
      position: positions?.[index] ?? index,
      track: trackDto(`track-${index + 1}`),
    })),
    nextCursor,
  };
}

function playlistDomain(): Playlist {
  return {
    id: "playlist-1",
    title: "Playlist",
    description: "Description",
    coverUrl: "",
    trackCount: 2,
    accent: "#000000",
    version: 3,
  };
}

function playlistDetailDomain(): PlaylistDetail {
  return { ...playlistDomain(), entries: [], nextCursor: null };
}
