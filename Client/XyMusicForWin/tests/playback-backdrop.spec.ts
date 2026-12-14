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
import { usePlaybackBackdropStore } from "../src/presentation/stores/playbackBackdropStore";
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

      playbackSession.update({ currentIndex: 2 });
      await nextTick();

      expect(wrapper.get(".lyrics-view").classes()).not.toContain("has-album-backdrop");
    } finally {
      wrapper.unmount();
    }
  });

  it("keeps the docked bar plain, reuses the gradient on playback page reopen and preserves mini player tint", async () => {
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
        minimize: vi.fn(async () => undefined),
        close: vi.fn(async () => undefined),
        toggleMaximize: vi.fn(async () => undefined),
      },
    } as unknown as ApplicationServices;

    const barWrapper = mount(PlayerBar, {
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
      const expectPlainBar = () => {
        const bar = barWrapper.get(".player-bar");
        expect(bar.classes()).not.toContain("has-album-backdrop");
        expect(bar.attributes("style") ?? "").not.toMatch(/--lyrics-(backdrop|orb)/u);
      };
      expectPlainBar();
      expect(lyricsWrapper.find(".lyrics-view").exists()).toBe(false);
      expect(miniWrapper.get(".mini-player").classes()).toContain("has-album-tint");
      expect(miniWrapper.get(".mini-player").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(CRIMSON_PALETTE, "light")}`,
      );

      // Selecting a different cover outside the playback page must not tint the docked bar.
      playbackSession.update({ currentIndex: 1 });
      await flushPromises();
      await nextTick();

      expect(abortedUrls).toEqual([]);
      expect(extract).toHaveBeenCalledTimes(2);
      expectPlainBar();
      await barWrapper.get(".now-playing").trigger("click");
      await flushPromises();

      expect(extract).toHaveBeenCalledTimes(2);
      const page = lyricsWrapper.get(".lyrics-view");
      expect(page.classes()).toContain("has-album-backdrop");
      const pageStyle = page.attributes("style") ?? "";
      const angle = extractAngle(pageStyle);
      expect(angle).toBeTruthy();
      expect(pageStyle).toContain(`--lyrics-backdrop-start: ${resolvePlaybackBackdropTheme(tealPalette, "light").start}`);
      expect(pageStyle).toContain("--lyrics-orb-1-x:");
      expect(pageStyle).toContain("--lyrics-orb-2-x:");

      await lyricsWrapper.get(".lyrics-now-playing").trigger("click");
      expect(lyricsWrapper.find(".lyrics-view").exists()).toBe(false);
      expectPlainBar();
      await barWrapper.get(".now-playing").trigger("click");
      await flushPromises();
      expect(lyricsWrapper.get(".lyrics-view").attributes("style")).toBe(pageStyle);

      // Another track on the same album reuses its palette but gets a new gradient direction.
      playbackSession.update({ currentIndex: 2 });
      await flushPromises();
      await nextTick();

      expect(extract).toHaveBeenCalledTimes(2);
      const sameAlbumAngle = extractAngle(lyricsWrapper.get(".lyrics-view").attributes("style") ?? "");
      expect(sameAlbumAngle).toBeTruthy();
      expect(sameAlbumAngle).not.toBe(angle);

      // Monochrome artwork still gives the playback page a backdrop and the mini player a tint.
      playbackSession.update({ currentIndex: 3 });
      await flushPromises();
      await nextTick();
      expect(lyricsWrapper.get(".lyrics-view").classes()).toContain("has-album-backdrop");
      expect(miniWrapper.get(".mini-player").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(monoPalette, "light")}`,
      );

      // Coverless track clears backdrop on all surfaces.
      playbackSession.update({ currentIndex: 4 });
      await flushPromises();
      await nextTick();
      expectPlainBar();
      expect(lyricsWrapper.get(".lyrics-view").classes()).not.toContain("has-album-backdrop");
      expect(miniWrapper.get(".mini-player").classes()).not.toContain("has-album-tint");

      // Disposing the backdrop store cleans up safely.
      usePlaybackBackdropStore(pinia).$dispose();
    } finally {
      barWrapper.unmount();
      lyricsWrapper.unmount();
      miniWrapper.unmount();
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
    readLyricsOffset: () => 0,
    writeLyricsOffset() {},
    clearLyricsOffsets() {},
  };
}
