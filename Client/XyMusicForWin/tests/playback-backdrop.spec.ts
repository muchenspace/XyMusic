import { flushPromises, mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { nextTick } from "vue";
import { describe, expect, it, vi } from "vitest";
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
import PlayerBar from "../src/presentation/components/PlayerBar.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useLyricsStore } from "../src/presentation/stores/lyricsStore";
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

describe("playback page album backdrop integration", () => {
  it("stays idle while closed, adapts to light and dark themes without re-extracting, and avoids flicker during track switches", async () => {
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
        currentTrack: firstTrack,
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
      lyricsCache: new LyricsCacheService({
        getLyrics: vi.fn(async () => ({
          trackId: "track-1",
          source: "EMBEDDED",
          synchronized: true,
          timing: "LINE",
          lines: [{ time: 0, text: "第一句歌词" }],
        })),
      }),
      artworkPalette: new ArtworkPaletteService({ extract }),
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
        stubs: {
          ArtworkImage: { template: "<div />" },
          LyricsPlayerControls: { template: "<footer class='lyrics-player-controls' />" },
        },
      },
    });

    try {
      expect(extract).not.toHaveBeenCalled();

      const player = usePlayerStore(pinia);
      const lyrics = useLyricsStore(pinia);
      await lyrics.load(firstTrack.id);
      player.lyricsOpen = true;
      await flushPromises();
      await nextTick();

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
      expect(section.attributes("style")).toContain(`--lyrics-backdrop-start: ${expectedLight.start}`);
      expect(section.attributes("style")).toContain(`--lyrics-backdrop-controls: ${resolvePlaybackSurfaceTint(SLATE_PALETTE, "light")}`);
      expect(relativeLuminance(hexToRgb(expectedLight.start)!)).toBeGreaterThan(0.54);

      await wrapper.setProps({ theme: "dark" });
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(1);
      const expectedDark = resolvePlaybackBackdropTheme(SLATE_PALETTE, "dark");
      expect(wrapper.get(".lyrics-view").attributes("style")).toContain(`--lyrics-backdrop-start: ${expectedDark.start}`);
      expect(relativeLuminance(hexToRgb(expectedDark.start)!)).toBeLessThan(0.08);

      playbackSession.update({ currentTrack: secondTrack, currentIndex: 1 });
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(2);
      // Keeps previous backdrop visible while the next cover decodes.
      expect(wrapper.get(".lyrics-view").attributes("style")).toContain(`--lyrics-backdrop-start: ${expectedDark.start}`);

      resolveSecond(CRIMSON_PALETTE);
      await flushPromises();
      await nextTick();

      const expectedCrimsonDark = resolvePlaybackBackdropTheme(CRIMSON_PALETTE, "dark");
      expect(wrapper.get(".lyrics-view").attributes("style")).toContain(`--lyrics-backdrop-start: ${expectedCrimsonDark.start}`);

      playbackSession.update({ currentTrack: coverlessTrack, currentIndex: 2 });
      await nextTick();

      expect(wrapper.get(".lyrics-view").classes()).not.toContain("has-album-backdrop");
    } finally {
      wrapper.unmount();
    }
  });

  it("tints PlayerBar and MiniPlayer uniformly from shared palette cache including neutral monochrome covers and clears tint when coverless", async () => {
    const monoPalette: ArtworkPalette = {
      primary: { r: 22, g: 22, b: 24 },
      secondary: { r: 22, g: 22, b: 24 },
      highlight: { r: 22, g: 22, b: 24 },
    };
    const extract = vi.fn(async (url: string) => (url.includes("mono") ? monoPalette : CRIMSON_PALETTE));
    const chromaticTrack = createTrack("track-1", "https://music.test/crimson.jpg", "asset-crimson:v1");
    const monoTrack = createTrack("track-2", "https://music.test/mono.jpg", "asset-mono:v1");
    const coverlessTrack = createTrack("track-3", "", undefined);
    const playbackSession = new FakePlaybackSession({
      state: {
        queue: [chromaticTrack, monoTrack, coverlessTrack],
        currentIndex: 0,
        duration: 240,
      },
    });
    const pinia = createPinia();
    const artworkPalette = new ArtworkPaletteService({ extract });
    const services = {
      playbackSession,
      artworkPalette,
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
        dispose: () => undefined,
        toggleVisible: () => undefined,
      },
      desktopWindowController: {
        state: () => ({ maximized: false, fullscreen: false, miniMode: false }),
        subscribe: () => () => undefined,
        setMiniMode: vi.fn(async () => undefined),
        minimize: vi.fn(async () => undefined),
        close: vi.fn(async () => undefined),
      },
    } as unknown as ApplicationServices;

    const barWrapper = mount(PlayerBar, {
      props: { theme: "dark" },
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services },
        stubs: { ArtworkImage: { template: "<div />" } },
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
      expect(barWrapper.get(".player-bar").classes()).toContain("has-album-tint");
      expect(barWrapper.get(".player-bar").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(CRIMSON_PALETTE, "dark")}`,
      );
      expect(miniWrapper.get(".mini-player").classes()).toContain("has-album-tint");
      expect(miniWrapper.get(".mini-player").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(CRIMSON_PALETTE, "light")}`,
      );

      playbackSession.update({ currentIndex: 1 });
      await flushPromises();
      await nextTick();

      expect(barWrapper.get(".player-bar").classes()).toContain("has-album-tint");
      expect(barWrapper.get(".player-bar").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(monoPalette, "dark")}`,
      );
      expect(miniWrapper.get(".mini-player").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(monoPalette, "light")}`,
      );

      playbackSession.update({ currentIndex: 2 });
      await flushPromises();
      await nextTick();

      expect(barWrapper.get(".player-bar").classes()).not.toContain("has-album-tint");
      expect(miniWrapper.get(".mini-player").classes()).not.toContain("has-album-tint");
    } finally {
      barWrapper.unmount();
      miniWrapper.unmount();
    }
  });

  it("never lets a closed LyricsView cancel PlayerBar track-switch palette extraction and emits randomized backdrop path vars", async () => {
    const tealPalette: ArtworkPalette = {
      primary: { r: 38, g: 168, b: 152 },
      secondary: { r: 24, g: 120, b: 132 },
      highlight: { r: 108, g: 214, b: 204 },
    };
    const abortedUrls: string[] = [];
    const extract = vi.fn((url: string, signal?: AbortSignal) => new Promise<ArtworkPalette | null>((resolve) => {
      signal?.addEventListener("abort", () => {
        abortedUrls.push(url);
        resolve(null);
      }, { once: true });
      queueMicrotask(() => {
        if (signal?.aborted) return;
        resolve(url.includes("teal") ? tealPalette : CRIMSON_PALETTE);
      });
    }));

    const firstTrack = createTrack("track-1", "https://music.test/crimson.jpg", "asset-crimson:v1");
    const secondTrack = createTrack("track-2", "https://music.test/teal.jpg", "asset-teal:v1");
    const sameAlbumTrack = createTrack("track-3", "https://music.test/teal.jpg", "asset-teal:v1");
    const playbackSession = new FakePlaybackSession({
      state: {
        queue: [firstTrack, secondTrack, sameAlbumTrack],
        currentIndex: 0,
        duration: 240,
      },
    });
    const pinia = createPinia();
    const uiPreferences = createUiPreferences();
    const artworkPalette = new ArtworkPaletteService({ extract });
    const services = {
      playbackSession,
      uiPreferences,
      lyricsPreferencePersistence: createTestLyricsPreferencePersistence(uiPreferences),
      lyricsCache: new LyricsCacheService({ getLyrics: vi.fn(async () => null) }),
      artworkPalette,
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
        dispose: () => undefined,
        toggleVisible: () => undefined,
      },
      desktopWindowController: {
        state: () => ({ maximized: false, fullscreen: false, miniMode: false }),
        subscribe: () => () => undefined,
        setMiniMode: vi.fn(async () => undefined),
        toggleMaximize: vi.fn(async () => undefined),
      },
    } as unknown as ApplicationServices;

    const barWrapper = mount(PlayerBar, {
      props: { theme: "light" },
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services },
        stubs: { ArtworkImage: { template: "<div />" } },
      },
    });
    const lyricsWrapper = mount(LyricsView, {
      props: { theme: "light" },
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services },
        stubs: {
          ArtworkImage: { template: "<div />" },
          LyricsPlayerControls: { template: "<footer class='lyrics-player-controls' />" },
        },
      },
    });

    try {
      await flushPromises();
      await nextTick();
      expect(barWrapper.get(".player-bar").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(CRIMSON_PALETTE, "light")}`,
      );

      // Switch track on Home while LyricsView remains closed; PlayerBar must update cleanly.
      playbackSession.update({ currentIndex: 1 });
      await flushPromises();
      await nextTick();

      expect(abortedUrls).toEqual([]);
      expect(barWrapper.get(".player-bar").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(tealPalette, "light")}`,
      );

      // Opening LyricsView hits cache and outputs randomized angle + 2 start-side orb anchors.
      const player = usePlayerStore(pinia);
      player.lyricsOpen = true;
      await flushPromises();
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(2);
      const firstOpenStyle = lyricsWrapper.get(".lyrics-view").attributes("style") ?? "";
      const firstAngle = /--lyrics-backdrop-angle:\s*(\d+)deg/u.exec(firstOpenStyle)?.[1];
      expect(firstAngle).toBeTruthy();
      expect(firstOpenStyle).toContain("--lyrics-orb-1-x:");
      expect(firstOpenStyle).toContain("--lyrics-orb-2-x:");

      // Closing and reopening on the exact same song must re-randomize the gradient direction.
      player.lyricsOpen = false;
      await nextTick();
      player.lyricsOpen = true;
      await flushPromises();
      await nextTick();

      const reopenStyle = lyricsWrapper.get(".lyrics-view").attributes("style") ?? "";
      const reopenAngle = /--lyrics-backdrop-angle:\s*(\d+)deg/u.exec(reopenStyle)?.[1];
      expect(reopenAngle).toBeTruthy();
      expect(reopenAngle).not.toBe(firstAngle);

      // Switching to another track from the same album (identical cover URL/key) also re-randomizes.
      playbackSession.update({ currentIndex: 2 });
      await flushPromises();
      await nextTick();

      const sameAlbumStyle = lyricsWrapper.get(".lyrics-view").attributes("style") ?? "";
      const sameAlbumAngle = /--lyrics-backdrop-angle:\s*(\d+)deg/u.exec(sameAlbumStyle)?.[1];
      expect(sameAlbumAngle).toBeTruthy();
      expect(sameAlbumAngle).not.toBe(reopenAngle);
    } finally {
      barWrapper.unmount();
      lyricsWrapper.unmount();
    }
  });
});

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
    readLyrics: () => ({
      fontScale: 1,
      showTranslation: true,
      colors: {
        dark: { ...DEFAULT_PLAYBACK_LYRICS_COLORS.dark },
        light: { ...DEFAULT_PLAYBACK_LYRICS_COLORS.light },
      },
    }),
    writeLyricsFontScale() {},
    writeLyricsTranslation() {},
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
    readLyricsOffset: () => 0,
    writeLyricsOffset() {},
    clearLyricsOffsets() {},
  };
}
