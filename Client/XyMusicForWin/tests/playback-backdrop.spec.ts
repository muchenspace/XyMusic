import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { flushPromises, mount } from "@vue/test-utils";
import { createPinia, disposePinia } from "pinia";
import { nextTick } from "vue";
import { describe, expect, it, vi } from "vitest";
import App from "../src/App.vue";
import {
  DEFAULT_PLAYBACK_LYRICS_COLORS,
  type UserInterfacePreferences,
} from "../src/application/ports/UserInterfacePreferences";
import type { ApplicationServices } from "../src/application/services";
import { ArtworkPaletteService } from "../src/application/services/ArtworkPaletteService";
import { LyricsCacheService } from "../src/application/services/LyricsCacheService";
import {
  hexToRgb,
  relativeLuminance,
  resolvePlaybackBackdropTheme,
  resolvePlaybackSurfaceTint,
  type ArtworkPalette,
} from "../src/domain/artworkPalette";
import type { Track } from "../src/domain/music";
import LyricsView from "../src/presentation/components/LyricsView.vue";
import MiniPlayer from "../src/presentation/components/MiniPlayer.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useLyricsStore } from "../src/presentation/stores/lyricsStore";
import { useNavigationStore } from "../src/presentation/stores/navigationStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";
import { createTestLyricsPreferencePersistence } from "./support/lyricsPreferencePersistence";

const SLATE_PALETTE: ArtworkPalette = {
  primary: { r: 64, g: 84, b: 92 },
  secondary: { r: 42, g: 58, b: 64 },
  highlight: { r: 122, g: 148, b: 156 },
};

const CRIMSON_PALETTE: ArtworkPalette = {
  primary: { r: 196, g: 46, b: 58 },
  secondary: { r: 118, g: 28, b: 42 },
  highlight: { r: 236, g: 112, b: 92 },
};

describe("album backdrop integration", () => {

  it("computes backdrop once on track selection, adapts themes without re-extracting, and holds previous gradient during decode", async () => {
    let resolveSecond!: (palette: ArtworkPalette | null) => void;
    const extract = vi.fn((url: string) => {
      if (url.includes("track-1")) return Promise.resolve(SLATE_PALETTE);
      return new Promise<ArtworkPalette | null>((resolve) => {
        resolveSecond = resolve;
      });
    });

    const firstTrack = createTrack("track-1", "https://music.test/track-1.jpg", "asset-1:v1");
    const secondTrack = createTrack("track-2", "https://music.test/track-2.jpg", "asset-2:v1");
    const coverlessTrack = createTrack("track-3", "", undefined);

    const playbackSession = new FakePlaybackSession({
      state: {
        queue: [firstTrack, secondTrack, coverlessTrack],
        currentIndex: 0,
        duration: 240,
      },
    });
    const pinia = createPinia();
    const uiPreferences = createUiPreferences();
    const services = {
      playbackSession,
      uiPreferences,
      lyricsPreferencePersistence: createTestLyricsPreferencePersistence(uiPreferences),
      lyricsCache: new LyricsCacheService(createCancellation, {
        getLyrics: vi.fn(async () => ({
          trackId: "track-1",
          source: "EMBEDDED",
          synchronized: true,
          timing: "LINE",
          lines: [{ time: 0, text: "第一句歌词" }],
        })),
      }),
      artworkPalette: new ArtworkPaletteService(createCancellation, { extract }),
      desktopWindowController: {
        state: () => ({ maximized: false, fullscreen: false, miniMode: false }),
        subscribe: () => () => undefined,
        toggleMaximize: vi.fn(async () => undefined),
      },
    } as unknown as ApplicationServices;

    const wrapper = mount(LyricsView, {
      props: { theme: "light" },
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services },
      },
    });

    try {
      // Palette extraction already starts for the selected track even while LyricsView is closed.
      await flushPromises();
      expect(extract).toHaveBeenCalledTimes(1);

      const player = usePlayerStore(pinia);
      const lyrics = useLyricsStore(pinia);
      await lyrics.load(firstTrack.id);
      player.lyricsOpen = true;
      await flushPromises();
      await nextTick();

      // Opening LyricsView reuses the already-computed backdrop without re-extracting.
      expect(extract).toHaveBeenCalledTimes(1);
      const section = wrapper.get(".lyrics-view");
      expect(section.classes()).toContain("has-album-backdrop");
      expect(wrapper.get(".lyrics-scroll").classes()).toContain("uses-default-dark-text");
      expect(wrapper.get(".lyrics-scroll").classes()).toContain("uses-default-light-text");

      lyrics.setTextColor("dark", "#ffaa44");
      await nextTick();
      expect(wrapper.get(".lyrics-scroll").classes()).not.toContain("uses-default-dark-text");
      expect(wrapper.get(".lyrics-scroll").classes()).toContain("uses-default-light-text");

      const expectedLight = resolvePlaybackBackdropTheme(SLATE_PALETTE, "light");
      const lightStyle = section.attributes("style") ?? "";
      const firstAngle = extractAngle(lightStyle);
      expect(firstAngle).toBeTruthy();
      expect(lightStyle).toContain(`--lyrics-backdrop-start: ${expectedLight.start}`);
      expect(lightStyle).not.toContain("--lyrics-backdrop-controls");
      expect(relativeLuminance(hexToRgb(expectedLight.start)!)).toBeGreaterThan(0.54);

      await wrapper.setProps({ theme: "dark" });
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(1);
      const expectedDark = resolvePlaybackBackdropTheme(SLATE_PALETTE, "dark");
      const darkStyle = wrapper.get(".lyrics-view").attributes("style") ?? "";
      expect(darkStyle).toContain(`--lyrics-backdrop-start: ${expectedDark.start}`);
      expect(extractAngle(darkStyle)).toBe(firstAngle);
      expect(relativeLuminance(hexToRgb(expectedDark.start)!)).toBeLessThan(0.08);

      playbackSession.update({ currentIndex: 1 });
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(2);
      // Holds previous backdrop colors AND angle until the next cover resolves so color and path switch atomically.
      const pendingStyle = wrapper.get(".lyrics-view").attributes("style") ?? "";
      expect(pendingStyle).toContain(`--lyrics-backdrop-start: ${expectedDark.start}`);
      expect(extractAngle(pendingStyle)).toBe(firstAngle);

      resolveSecond(CRIMSON_PALETTE);
      await flushPromises();
      await nextTick();

      const expectedCrimsonDark = resolvePlaybackBackdropTheme(CRIMSON_PALETTE, "dark");
      const secondStyle = wrapper.get(".lyrics-view").attributes("style") ?? "";
      expect(secondStyle).toContain(`--lyrics-backdrop-start: ${expectedCrimsonDark.start}`);
      expect(extractAngle(secondStyle)).not.toBe(firstAngle);
      const layersDuringCrossfade = wrapper.findAll(".lyrics-view > .album-backdrop-layers .album-backdrop-layer");
      expect(layersDuringCrossfade).toHaveLength(2);
      expect(layersDuringCrossfade[1]!.classes()).toContain("is-entering");
      await layersDuringCrossfade[1]!.trigger("transitionend");
      expect(wrapper.findAll(".lyrics-view > .album-backdrop-layers .album-backdrop-layer")).toHaveLength(1);

      playbackSession.update({ currentIndex: 2 });
      await nextTick();

      expect(wrapper.get(".lyrics-view").classes()).not.toContain("has-album-backdrop");
      const exitingLayer = wrapper.get(".lyrics-view > .album-backdrop-layers .album-backdrop-layer");
      expect(exitingLayer.classes()).toContain("is-exiting");
      await exitingLayer.trigger("transitionend");
      expect(wrapper.find(".lyrics-view > .album-backdrop-layers").exists()).toBe(false);
    } finally {
      wrapper.unmount();
    }
  });

  it("shares the playback gradient with the window only when enabled and preserves mini player tint", async () => {
    const tealPalette: ArtworkPalette = {
      primary: { r: 38, g: 168, b: 152 },
      secondary: { r: 24, g: 120, b: 132 },
      highlight: { r: 108, g: 214, b: 204 },
    };
    const monoPalette: ArtworkPalette = {
      primary: { r: 22, g: 22, b: 24 },
      secondary: { r: 22, g: 22, b: 24 },
      highlight: { r: 22, g: 22, b: 24 },
    };
    const abortedUrls: string[] = [];
    const extract = vi.fn((url: string, signal?: AbortSignal) => new Promise<ArtworkPalette | null>((resolve) => {
      signal?.addEventListener("abort", () => {
        abortedUrls.push(url);
        resolve(null);
      }, { once: true });
      queueMicrotask(() => {
        if (signal?.aborted) return;
        if (url.includes("teal")) resolve(tealPalette);
        else if (url.includes("mono")) resolve(monoPalette);
        else resolve(CRIMSON_PALETTE);
      });
    }));

    const firstTrack = createTrack("track-1", "https://music.test/crimson.jpg", "asset-crimson:v1");
    const secondTrack = createTrack("track-2", "https://music.test/teal.jpg", "asset-teal:v1");
    const sameAlbumTrack = createTrack("track-3", "https://music.test/teal.jpg", "asset-teal:v1");
    const monoTrack = createTrack("track-4", "https://music.test/mono.jpg", "asset-mono:v1");
    const coverlessTrack = createTrack("track-5", "", undefined);
    const playbackSession = new FakePlaybackSession({
      state: {
        queue: [firstTrack, secondTrack, sameAlbumTrack, monoTrack, coverlessTrack],
        currentIndex: 0,
        duration: 240,
      },
    });
    const pinia = createPinia();
    const uiPreferences = createUiPreferences();
    const artworkPalette = new ArtworkPaletteService(createCancellation, { extract });
    const services = {
      playbackSession,
      uiPreferences,
      lyricsPreferencePersistence: createTestLyricsPreferencePersistence(uiPreferences),
      lyricsCache: new LyricsCacheService(createCancellation, { getLyrics: vi.fn(async () => null) }),
      artworkPalette,
      session: {
        serverConfig: () => ({ protocol: "https", host: "music.test", port: "443" }),
        sessionOwnerKey: () => "listener",
        restore: async () => ({
          kind: "success", current: true,
          value: { user: { id: "listener", username: "listener", displayName: "Listener", role: "USER" } },
        }),
      },
      playbackHandoff: {
        preference: "capsule",
        attach: vi.fn(),
        check: vi.fn(),
        dismiss: vi.fn(),
        detach: vi.fn(),
      },
      homeFeed: {
        loadPlaylists: async () => ({ kind: "success", value: [] }),
        loadRandomAlbums: async () => ({ kind: "success", value: [] }),
        loadRandomTracks: async () => ({ kind: "success", value: [] }),
        cancelPending() {},
      },
      libraryBrowser: { invalidateList() {}, cancelRequest() {} },
      desktopLyricsController: {
        state: () => ({
          visible: false,
          actuallyVisible: false,
          locked: false,
          hiddenForFullscreen: false,
          fullscreenBehavior: "show" as const,
          fontScale: 1,
          textColor: "#ffffff",
          highlightColor: "#ffffff",
        }),
        subscribe: () => () => undefined,
        subscribePlaybackRequests: () => () => undefined,
        initialize: async () => undefined,
        requestSnapshot() {},
        cancelPendingSends() {},
        dispose: () => undefined,
        toggleVisible: () => undefined,
      },
      desktopWindowController: {
        state: () => ({ maximized: false, fullscreen: false, miniMode: false }),
        subscribe: () => () => undefined,
        setTheme: vi.fn(async () => undefined),
        setMiniMode: vi.fn(async () => undefined),
        minimize: vi.fn(async () => undefined),
        close: vi.fn(async () => undefined),
        toggleMaximize: vi.fn(async () => undefined),
      },
    } as unknown as ApplicationServices;

    const initialTheme = document.documentElement.dataset.theme;
    const initialColorScheme = document.documentElement.style.colorScheme;
    const app = mount(App, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services },
        stubs: {
          ArtworkImage: true,
          DiscoverView: true,
          QueuePanel: true,
          PlaylistDialog: true,
          AddToPlaylistDialog: true,
        },
      },
    });
    const miniWrapper = mount(MiniPlayer, {
      props: { theme: "light" },
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services },
        stubs: { ArtworkImage: { template: "<div />" } },
      },
    });

    try {
      await flushPromises();
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(1);
      const shell = app.get(".window-shell");
      const expectPlainWindow = () => {
        expect(shell.classes()).not.toContain("has-album-backdrop");
        expect(shell.attributes("style") ?? "").not.toMatch(/--lyrics-(backdrop|orb)/u);
      };
      expectPlainWindow();
      expect(app.get(".player-bar").attributes("style") ?? "").not.toMatch(/--lyrics-(backdrop|orb)/u);
      expect(app.get(".player-glass").attributes("style")).toContain(
        `--glass-start: ${resolvePlaybackBackdropTheme(CRIMSON_PALETTE, "light").start}`,
      );
      expect(app.find(".lyrics-view").exists()).toBe(false);
      expect(miniWrapper.get(".mini-player").classes()).toContain("has-album-tint");
      expect(miniWrapper.get(".mini-player").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(CRIMSON_PALETTE, "light")}`,
      );

      // Enabling the setting applies the selected track immediately, without a second extraction.
      useNavigationStore(pinia).push({ kind: "library", view: "settings" });
      await nextTick();
      await vi.dynamicImportSettled();
      await app.get("#settings-category-system").trigger("click");
      const toggle = app.get('input[role="switch"]');
      await toggle.setValue(true);
      expect(shell.classes()).toContain("has-album-backdrop");
      expect(shell.attributes("style")).toContain(resolvePlaybackBackdropTheme(CRIMSON_PALETTE, "light").start);
      expect(extract).toHaveBeenCalledTimes(1);

      playbackSession.update({ currentIndex: 1 });
      await flushPromises();
      await nextTick();

      expect(abortedUrls).toEqual([]);
      expect(extract).toHaveBeenCalledTimes(2);
      const windowStyle = shell.attributes("style");
      expect(windowStyle).toContain(resolvePlaybackBackdropTheme(tealPalette, "light").start);
      await toggle.setValue(false);
      expectPlainWindow();
      const bar = app.get(".player-bar").element;
      const cover = app.get<HTMLButtonElement>(".player-bar .player-track .player-art").element;
      expect(app.findAll(".player-art")).toHaveLength(1);
      expect(app.get(".player-art-origin").element.nextElementSibling).toBe(app.get(".now-playing").element);
      await app.get(".player-art").trigger("click");
      await flushPromises();

      expect(extract).toHaveBeenCalledTimes(2);
      const page = app.get(".lyrics-view");
      expect(app.findAll(".player-art")).toHaveLength(1);
      expect(app.get('[role="dialog"]').element.contains(bar)).toBe(true);
      expect(app.get(".player-art").element).toBe(cover);
      expect(app.findAll(".player-bar")).toHaveLength(1);
      expect(app.get(".player-bar").element).toBe(bar);
      expect(app.get(".player-bar").attributes("inert")).toBeUndefined();
      expect(page.classes()).toContain("has-album-backdrop");
      const pageStyle = page.attributes("style") ?? "";
      expect(pageStyle).toBe(windowStyle);
      const angle = extractAngle(pageStyle);
      expect(angle).toBeTruthy();
      expect(pageStyle).toContain(`--lyrics-backdrop-start: ${resolvePlaybackBackdropTheme(tealPalette, "light").start}`);
      expect(pageStyle).toContain("--lyrics-orb-1-x:");
      expect(pageStyle).toContain("--lyrics-orb-2-x:");

      const surface = app.get(".lyrics-surface");
      await surface.trigger("transitionstart");
      expect(shell.classes()).not.toContain("lyrics-opaque");
      await surface.trigger("transitionend");
      expect(shell.classes()).toContain("lyrics-opaque");
      await app.get(".lyrics-collapse").trigger("click");
      // A rapid reversal must preserve the original page and cover.
      expect(shell.classes()).not.toContain("lyrics-opaque");
      expect(surface.attributes("inert")).toBeDefined();
      await app.get(".now-playing").trigger("click");
      expect(app.get(".lyrics-view").element).toBe(page.element);
      expect(app.get(".player-art").element).toBe(cover);
      expect(surface.attributes("inert")).toBeUndefined();
      await app.get(".lyrics-collapse").trigger("click");
      await surface.trigger("transitionend");
      expect(shell.classes()).not.toContain("lyrics-opaque");
      expect(app.find(".lyrics-view").exists()).toBe(false);
      expect(app.get(".player-bar .player-art").element).toBe(cover);
      expect(cover.style.transform).toBe("");
      expect(app.get(".player-bar").element).toBe(bar);
      expectPlainWindow();
      await toggle.setValue(true);
      useNavigationStore(pinia).back();
      await nextTick();
      expect(shell.attributes("style")).toBe(windowStyle);
      await app.get(".now-playing").trigger("click");
      await flushPromises();
      expect(app.get(".lyrics-view").attributes("style")).toBe(pageStyle);

      // Another track on the same album reuses its palette but gets a new gradient direction.
      playbackSession.update({ currentIndex: 2 });
      await flushPromises();
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(2);
      const sameAlbumAngle = extractAngle(app.get(".lyrics-view").attributes("style") ?? "");
      expect(sameAlbumAngle).toBeTruthy();
      expect(sameAlbumAngle).not.toBe(angle);
      expect(extractAngle(shell.attributes("style") ?? "")).toBe(sameAlbumAngle);

      // Monochrome artwork still gives the playback page a backdrop and the mini player a tint.
      playbackSession.update({ currentIndex: 3 });
      await flushPromises();
      await nextTick();
      expect(app.get(".lyrics-view").classes()).toContain("has-album-backdrop");
      expect(miniWrapper.get(".mini-player").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(monoPalette, "light")}`,
      );

      // Coverless track clears backdrop on all surfaces.
      playbackSession.update({ currentIndex: 4 });
      await flushPromises();
      await nextTick();
      expectPlainWindow();
      expect(app.get(".lyrics-view").classes()).not.toContain("has-album-backdrop");
      expect(miniWrapper.get(".mini-player").classes()).not.toContain("has-album-tint");
    } finally {
      app.unmount();
      miniWrapper.unmount();
      disposePinia(pinia);
      if (initialTheme === undefined) delete document.documentElement.dataset.theme;
      else document.documentElement.dataset.theme = initialTheme;
      document.documentElement.style.colorScheme = initialColorScheme;
    }
  });
});

function extractAngle(style: string): string | undefined {
  return /--lyrics-backdrop-angle:\s*(\d+)deg/u.exec(style)?.[1];
}

function createTrack(id: string, coverUrl: string, coverCacheKey?: string): Track {
  return {
    id,
    title: id,
    artist: "张宇",
    artistIds: ["artist-1"],
    album: "消息",
    coverUrl,
    ...(coverCacheKey ? { coverCacheKey } : {}),
    duration: 240,
    liked: false,
    publishedAt: "",
  };
}

function createUiPreferences(): UserInterfacePreferences {
  return {
    readTheme: () => "light",
    writeTheme() {},
    readWindowBackdropEnabled: () => false,
    writeWindowBackdropEnabled() {},
    readLyrics: () => ({
      fontScale: 1,
      secondaryLyricsMode: "translation",
      colors: {
        dark: { ...DEFAULT_PLAYBACK_LYRICS_COLORS.dark },
        light: { ...DEFAULT_PLAYBACK_LYRICS_COLORS.light },
      },
    }),
    writeLyricsFontScale() {},
    writeLyricsSecondaryMode() {},
    writeLyricsTextColor() {},
    writeLyricsHighlightColor() {},
    readDesktopLyrics: () => ({
      visible: false,
      locked: false,
      fullscreenBehavior: "show",
      fontScale: 1,
      textColor: "#f4f5f7",
      highlightColor: "#cf9437",
    }),
    writeDesktopLyricsVisible() {},
    writeDesktopLyricsLocked() {},
    writeDesktopLyricsFullscreenBehavior() {},
    writeDesktopLyricsFontScale() {},
    writeDesktopLyricsTextColor() {},
    writeDesktopLyricsHighlightColor() {},
  };
}
