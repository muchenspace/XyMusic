import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { createApp, defineComponent, h, nextTick } from "vue";
import { createPinia } from "pinia";
import { flushPromises } from "@vue/test-utils";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { PlaybackSnapshot } from "../src/application/ports/PlaybackSnapshotRepository";
import type { ApplicationServices } from "../src/application/services";
import { HomeFeedService } from "../src/application/services/HomeFeedService";
import { ApiError } from "../src/infrastructure/http/ApiError";
import { LibraryBrowserService } from "../src/application/services/LibraryBrowserService";
import { LyricsCacheService } from "../src/application/services/LyricsCacheService";
import type { Track } from "../src/domain/music";
import { useSessionLifecycle } from "../src/presentation/composables/useSessionLifecycle";
import { applicationServicesKey } from "../src/presentation/services";
import { useHomeStore } from "../src/presentation/stores/homeStore";
import { useLibraryStore } from "../src/presentation/stores/libraryStore";
import { useNavigationStore } from "../src/presentation/stores/navigationStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { useSessionStore } from "../src/presentation/stores/sessionStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";

describe("session workspace restoration", () => {
  beforeEach(() => {
    localStorage.clear();
  });
  afterEach(() => vi.restoreAllMocks());

  it("recovers only interrupted reads on reconnect and removes the listener on teardown", async () => {
    const services = createServices(() => null);
    const offline = new ApiError("离线", 0, "NETWORK_ERROR");
    vi.mocked(services.session.restore).mockResolvedValueOnce({
      kind: "success", current: true,
      value: { user: { id: "user-1", username: "user", displayName: "User", role: "USER", bio: null, version: 1 } },
    });
    vi.mocked(services.catalog.homePlaylists).mockRejectedValueOnce(offline).mockResolvedValueOnce([]);
    vi.mocked(services.catalog.randomAlbums).mockRejectedValueOnce(new ApiError("禁止", 403));
    vi.mocked(services.catalog.randomTracks).mockRejectedValueOnce(offline);
    const favorites = vi.fn().mockRejectedValueOnce(offline).mockResolvedValueOnce({ items: [], nextCursor: null });
    services.library.favorites = favorites;
    const app = createApp(defineComponent({
      setup() {
        useSessionLifecycle(() => undefined, () => undefined);
        return () => h("div");
      },
    }));
    const pinia = createPinia();
    app.use(pinia);
    app.provide(applicationServicesKey, services);
    app.mount(document.createElement("div"));
    const home = useHomeStore(pinia);
    const recover = vi.spyOn(home, "recoverConnection");
    try {
      await flushPromises();
      const library = useLibraryStore(pinia);
      await library.navigate("favorites");
      expect(library.retryAvailable).toBe(true);
      window.dispatchEvent(new Event("online"));
      window.dispatchEvent(new Event("online"));
      await flushPromises();
      expect(services.catalog.homePlaylists).toHaveBeenCalledTimes(2);
      expect(services.catalog.randomTracks).toHaveBeenCalledTimes(2);
      expect(services.catalog.randomAlbums).toHaveBeenCalledOnce();
      expect(favorites).toHaveBeenCalledTimes(2);
      expect(library.retryAvailable).toBe(false);
      expect(home.randomTracksError).toBe("");
      expect(home.randomAlbumsError).toBe("禁止");
    } finally {
      app.unmount();
    }
    recover.mockClear();
    window.dispatchEvent(new Event("online"));
    expect(recover).not.toHaveBeenCalled();
  });

  it("checks once when a restored account gains native window focus even if document.hasFocus() is false, and only acknowledges its completed entrance", async () => {
    vi.spyOn(document, "hasFocus").mockReturnValue(false);
    const windowState = createWindowController(false);
    const services = createServices(() => null, windowState.controller);
    vi.mocked(services.session.restore).mockResolvedValueOnce({
      kind: "success", current: true,
      value: { user: { id: "user-1", username: "user", displayName: "User", role: "USER", bio: null, version: 1 } },
    });
    const hidden = vi.spyOn(document, "hidden", "get").mockReturnValue(false);
    let lifecycle!: ReturnType<typeof useSessionLifecycle>;
    const app = createApp(defineComponent({
      setup() {
        lifecycle = useSessionLifecycle(() => undefined, () => undefined);
        return () => h("div");
      },
    }));
    app.use(createPinia());
    app.provide(applicationServicesKey, services);
    const element = document.createElement("div");
    document.body.appendChild(element);
    app.mount(element);
    try {
      await flushPromises();
      const handoff = services.playbackHandoff;
      const [, present] = vi.mocked(handoff.attach).mock.calls[0]!;
      document.dispatchEvent(new Event("visibilitychange"));
      expect(handoff.check).not.toHaveBeenCalled();
      windowState.setFocused(true);
      await nextTick();
      document.dispatchEvent(new Event("visibilitychange"));
      expect(handoff.check).toHaveBeenCalledOnce();

      const snapshot: PlaybackSnapshot = {
        state: "PAUSED", tracks: [createTrack()], currentIndex: 0, positionMs: 500, revision: 3, pauseId: "pause-3",
        queueId: "queue-1", sourcePlatform: "ANDROID", occurredAt: "2026-12-16T09:00:00.000Z",
      };
      present(snapshot);
      const interrupted = element.appendChild(document.createElement("aside"));
      lifecycle.beforeHandoffEnter(interrupted);
      hidden.mockReturnValue(true);
      document.dispatchEvent(new Event("visibilitychange"));
      windowState.setFocused(false);
      await nextTick();
      expect(handoff.dismiss).toHaveBeenCalledOnce();
      present(null);
      windowState.setFocused(true);
      await nextTick();
      expect(handoff.check).toHaveBeenCalledOnce();
      hidden.mockReturnValue(false);
      document.dispatchEvent(new Event("visibilitychange"));
      expect(handoff.check).toHaveBeenCalledTimes(2);
      const next = { ...snapshot };
      present(next);
      const visible = element.appendChild(document.createElement("aside"));
      lifecycle.beforeHandoffEnter(visible);
      lifecycle.afterHandoffEnter(interrupted);
      expect(handoff.markPresented).not.toHaveBeenCalled();
      lifecycle.afterHandoffEnter(visible);
      expect(handoff.markPresented).toHaveBeenCalledOnce();
      expect(vi.mocked(handoff.markPresented).mock.calls[0]![0]).toBe(next);
      lifecycle.dismissHandoff();
      expect(handoff.ignore).toHaveBeenCalledOnce();
    } finally {
      app.unmount();
      element.remove();
    }
  });

  it("restores the local playback queue even when the home request fails", async () => {
    const track = createTrack();
    const restorePlayback = vi.fn((_ownerKey: string) => ({
      ownerKey: "http://music.test:3000|user-1",
      queue: [track],
      currentIndex: 0,
      position: 42,
      shuffled: false,
      repeatMode: "all" as const,
      source: null,
      savedAt: "2026-07-17T00:00:00.000Z",
    }));
    const windowState = createWindowController(true);
    const services = createServices(restorePlayback, windowState.controller);
    let session!: ReturnType<typeof useSessionStore>;
    let player!: ReturnType<typeof usePlayerStore>;
    let home!: ReturnType<typeof useHomeStore>;
    const Root = defineComponent({
      setup() {
        useSessionLifecycle(() => undefined, () => undefined);
        session = useSessionStore();
        player = usePlayerStore();
        home = useHomeStore();
        return () => h("div");
      },
    });
    const app = createApp(Root);
    app.use(createPinia());
    app.provide(applicationServicesKey, services);
    const element = document.createElement("div");
    document.body.appendChild(element);
    app.mount(element);
    await flushPromises();

    windowState.setFocused(true);
    await nextTick();
    expect(services.playbackHandoff.check).not.toHaveBeenCalled();
    session.session = {
      user: {
        id: "user-1",
        username: "listener",
        displayName: "Listener",
        bio: null,
        role: "USER",
        version: 1,
      },
    };
    await nextTick();

    expect(restorePlayback).toHaveBeenCalledWith("http://music.test:3000|user-1");
    expect(player.currentTrack?.id).toBe(track.id);
    expect(player.currentTime).toBe(42);
    await flushPromises();
    expect(home.playlists).toEqual([]);
    expect(home.playlistsError).toBe("歌单加载失败");
    expect(home.randomAlbumsError).toBe("");
    expect(home.randomTracksError).toBe("");
    expect(services.playbackHandoff.attach).toHaveBeenCalledWith("http://music.test:3000|user-1", expect.any(Function));
    expect(services.playbackHandoff.check).toHaveBeenCalledOnce();
    windowState.setFocused(true);
    await nextTick();
    expect(services.playbackHandoff.check).toHaveBeenCalledOnce();
    useNavigationStore().push({ kind: "library", view: "recent" });
    const refresh = vi.spyOn(useLibraryStore(), "refreshRecent").mockResolvedValue();
    windowState.setFocused(false);
    await nextTick();
    expect(services.playbackHandoff.dismiss).toHaveBeenCalledOnce();
    windowState.setFocused(true);
    await nextTick();
    document.dispatchEvent(new Event("visibilitychange"));
    expect(services.playbackHandoff.check).toHaveBeenCalledTimes(2);
    expect(refresh).toHaveBeenCalledOnce();

    session.session = null;
    await nextTick();
    expect(services.playbackHandoff.detach).toHaveBeenCalledTimes(2);
    windowState.setFocused(false);
    await nextTick();
    windowState.setFocused(true);
    await nextTick();
    expect(services.playbackHandoff.check).toHaveBeenCalledTimes(2);
    expect(services.desktopWindowController.resetMiniMode).toHaveBeenCalledOnce();
    expect(player.queue).toEqual([]);
    expect(player.currentTrack).toBeUndefined();

    app.unmount();
    element.remove();
  });
});

function createWindowController(initialFocused: boolean) {
  let state = { maximized: false, fullscreen: false, miniMode: false, focused: initialFocused };
  const listeners = new Set<(next: typeof state) => void>();
  return {
    setFocused(focused: boolean) {
      if (state.focused === focused) return;
      state = { ...state, focused };
      for (const listener of listeners) listener(state);
    },
    controller: {
      state: () => state,
      subscribe: (listener: (next: typeof state) => void) => {
        listeners.add(listener);
        listener(state);
        return () => listeners.delete(listener);
      },
      resetMiniMode: vi.fn(async () => undefined),
    },
  };
}

function createServices(
  restorePlayback: (ownerKey: string) => unknown,
  desktopWindowController = createWindowController(true).controller,
): ApplicationServices {
  const catalog = {
    homePlaylists: vi.fn(async () => { throw new Error("offline"); }),
    randomAlbums: vi.fn(async () => []),
    randomTracks: vi.fn(async () => []),
  };
  return {
    catalog,
    homeFeed: new HomeFeedService(createCancellation, catalog as never, {
      delay: (callback: () => void) => {
        const handle = window.setTimeout(callback, 0);
        return () => window.clearTimeout(handle);
      },
      whenIdle: (callback: () => void) => {
        const handle = window.setTimeout(callback, 0);
        return () => window.clearTimeout(handle);
      },
    }),
    library: {},
    playbackHandoff: {
      preference: "capsule", check: vi.fn(), attach: vi.fn(), detach: vi.fn(), dismiss: vi.fn(),
      markPresented: vi.fn(), ignore: vi.fn(),
    },
    libraryBrowser: new LibraryBrowserService(createCancellation, {} as never),
    playlists: {},
    playbackSession: new FakePlaybackSession({
      restore: (ownerKey) => {
        const restored = restorePlayback(ownerKey) as {
          queue?: Track[];
          currentIndex?: number;
          position?: number;
          shuffled?: boolean;
          repeatMode?: "off" | "all" | "one";
        } | null;
        if (!restored?.queue?.length || restored.currentIndex === undefined) return null;
        const currentTrack = restored.queue[restored.currentIndex];
        const currentTime = restored.position ?? 0;
        return {
          queue: restored.queue,
          currentIndex: restored.currentIndex,
          currentTime,
          duration: currentTrack?.duration ?? 0,
          progress: currentTrack?.duration ? currentTime / currentTrack.duration * 100 : 0,
          shuffled: restored.shuffled ?? false,
          repeatMode: restored.repeatMode ?? "all",
        };
      },
    }),
    desktopLyricsController: {
      state: () => ({
        visible: false,
        actuallyVisible: false,
        locked: false,
        hiddenForFullscreen: false,
        fullscreenBehavior: "show" as const,
        fontScale: 1,
        textColor: "#f4f5f7",
        highlightColor: "#cf9437",
      }),
      subscribe(listener: (state: { visible: boolean; actuallyVisible: boolean; locked: boolean; hiddenForFullscreen: boolean; fullscreenBehavior: "show" | "hide"; fontScale: number; textColor: string; highlightColor: string }) => void) {
        listener(this.state());
        return () => undefined;
      },
      dispose() {},
    },
    session: {
      restore: vi.fn(async () => ({ kind: "success" as const, current: true, value: null })),
      serverConfig: vi.fn(() => ({ protocol: "http", host: "music.test", port: "3000" })),
      sessionOwnerKey: (server: { protocol: string; host: string; port: string }, userId: string) => `${server.protocol}://${server.host}:${server.port}|${userId}`,
    },
    desktop: {
      async onMediaAction() { return () => undefined; },
      async updateMediaMetadata() { return undefined; },
      async updateMediaPlayback() { return undefined; },
      async clearMediaSession() { return undefined; },
    },
    desktopWindowController,
    diagnostics: {
      info() {},
      warn() {},
      error() {},
    },
    notifier: { async notify() {} },
    uiPreferences: {
      readTheme: () => "system",
      writeTheme() {},
      readLyrics: () => ({
        fontScale: 1,
        secondaryLyricsMode: "translation",
        colors: {
          dark: { textColor: "#8e98a3", highlightColor: "#d7e6f3" },
          light: { textColor: "#626a74", highlightColor: "#1b4269" },
        },
      }),
      writeLyricsFontScale() {},
      writeLyricsSecondaryMode() {},
      writeLyricsTextColor() {},
      writeLyricsHighlightColor() {},
    },
    lyricsCache: new LyricsCacheService(createCancellation, { getLyrics: vi.fn(async () => null) }),
  } as unknown as ApplicationServices;
}

function createTrack(): Track {
  return {
    id: "track-1",
    title: "Track",
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    albumId: "album-1",
    coverUrl: "",
    duration: 180,
    liked: false,
    publishedAt: "2026-07-17T00:00:00.000Z",
  };
}
