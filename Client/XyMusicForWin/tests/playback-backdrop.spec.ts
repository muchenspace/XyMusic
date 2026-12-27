import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { flushPromises, mount } from "@vue/test-utils";
import { createPinia, disposePinia } from "pinia";
import { defineComponent, h, nextTick, ref } from "vue";
import { describe, expect, it, vi } from "vitest";
import App from "../src/App.vue";
import {
  DEFAULT_PLAYBACK_LYRICS_COLORS,
  type UserInterfacePreferences,
} from "../src/application/ports/UserInterfacePreferences";
import type { ApplicationServices } from "../src/application/services";
import type { ArtworkCancellation } from "../src/application/ports/ArtworkPaletteExtractor";
import { ArtworkPaletteService } from "../src/application/services/ArtworkPaletteService";
import { LyricsCacheService } from "../src/application/services/LyricsCacheService";
import {
  AMBIENT_FLOW_CYCLE_SECONDS,
  computeFlowCoverCrop,
  resolveAmbientFlowPalette,
  sampleAmbientFlowRgb,
} from "../src/presentation/utils/ambientFlow";
import type { ArtworkPalette } from "../src/domain/artworkPalette";
import { contrastRatio, relativeLuminance } from "../src/domain/perceptualColor";
import { hexToRgb, resolvePlaybackBackdropTheme, resolvePlaybackSurfaceTint } from "../src/presentation/utils/playbackBackdropTheme";
import type { Track } from "../src/domain/music";
import LyricsView from "../src/presentation/components/LyricsView.vue";
import MiniPlayer from "../src/presentation/components/MiniPlayer.vue";
import { usePlaybackBackdrop } from "../src/presentation/composables/usePlaybackBackdrop";
import { applicationServicesKey } from "../src/presentation/services";
import { useLyricsStore } from "../src/presentation/stores/lyricsStore";
import { useNavigationStore } from "../src/presentation/stores/navigationStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { useThemeStore } from "../src/presentation/stores/themeStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";
import { createTestLyricsPreferencePersistence } from "./support/lyricsPreferencePersistence";

const SLATE_PALETTE: ArtworkPalette = [
      { color: { r: 64, g: 84, b: 92 }, weight: 0.4 },
      { color: { r: 42, g: 58, b: 64 }, weight: 0.32 },
      { color: { r: 122, g: 148, b: 156 }, weight: 0.28 },
    ];

const CRIMSON_PALETTE: ArtworkPalette = [
      { color: { r: 196, g: 46, b: 58 }, weight: 0.4 },
      { color: { r: 118, g: 28, b: 42 }, weight: 0.32 },
      { color: { r: 236, g: 112, b: 92 }, weight: 0.28 },
    ];

describe("album backdrop integration", () => {
  it.each(["light", "dark"] as const)("moves vivid %s light orbs visibly every second, keeps strong color span, and loops seamlessly", (scheme) => {
    const cover: ArtworkPalette = [
      { color: { r: 26, g: 60, b: 196 }, weight: 0.4 },
      { color: { r: 255, g: 102, b: 178 }, weight: 0.32 },
      { color: { r: 108, g: 224, b: 140 }, weight: 0.28 },
    ];
    const linear = resolveAmbientFlowPalette(resolvePlaybackBackdropTheme(cover, scheme));
    const ink = hexToRgb(scheme === "light" ? "#0f172a" : "#f3f3f1")!;
    const grid = 18;
    const render = (seconds: number) => {
      const pixels = new Uint8Array(grid * grid * 3);
      let idx = 0;
      for (let row = 0; row < grid; row++) {
        for (let col = 0; col < grid; col++) {
          const rgb = sampleAmbientFlowRgb(linear, (col + 0.5) / grid, (row + 0.5) / grid, 1280, 800, 1.13, seconds);
          expect(contrastRatio(rgb, ink)).toBeGreaterThanOrEqual(4.5);
          pixels[idx++] = rgb.r;
          pixels[idx++] = rgb.g;
          pixels[idx++] = rgb.b;
        }
      }
      return pixels;
    };

    const initial = render(0);
    let maxSpan = 0;
    for (let ch = 0; ch < 3; ch++) {
      let min = 255;
      let max = 0;
      for (let i = ch; i < initial.length; i += 3) {
        if (initial[i]! < min) min = initial[i]!;
        if (initial[i]! > max) max = initial[i]!;
      }
      maxSpan = Math.max(maxSpan, max - min);
    }
    expect(maxSpan).toBeGreaterThan(80);

    let previous = initial;
    for (let sec = 1; sec <= 10; sec++) {
      const next = render(sec);
      let totalDelta = 0;
      for (let i = 0; i < grid * grid; i++) {
        const o = i * 3;
        totalDelta += Math.max(
          Math.abs(previous[o]! - next[o]!),
          Math.abs(previous[o + 1]! - next[o + 1]!),
          Math.abs(previous[o + 2]! - next[o + 2]!),
        );
      }
      expect(totalDelta / (grid * grid)).toBeGreaterThan(18);
      previous = next;
    }

    const looped = render(AMBIENT_FLOW_CYCLE_SECONDS);
    expect(looped.every((channel, i) => Math.abs(channel - initial[i]!) <= 1)).toBe(true);
  });

  it("crops wide, portrait, and capsule panels isotropically from the square GPU flow texture", () => {
    const wide = computeFlowCoverCrop(320, 1280, 800);
    expect(wide.sw / wide.sh).toBeCloseTo(1280 / 800, 3);
    const portrait = computeFlowCoverCrop(320, 372, 700);
    expect(portrait.sw / portrait.sh).toBeCloseTo(372 / 700, 3);
    const capsule = computeFlowCoverCrop(320, 864, 76);
    expect(capsule.sw).toBe(320);
    expect(capsule.sw / capsule.sh).toBeCloseTo(864 / 76, 2);
  });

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
      artworkPalette: new ArtworkPaletteService(createCancellation, { extract, dispose: vi.fn() }),
      desktopWindowController: {
        state: () => ({ maximized: false, fullscreen: false, miniMode: false }),
        subscribe: () => () => undefined,
        toggleMaximize: vi.fn(async () => undefined),
      },
    } as unknown as ApplicationServices;

    const theme = ref<"light" | "dark">("light");
    const wrapper = mount(defineComponent({
      setup() {
        const backdrop = usePlaybackBackdrop({ theme: () => theme.value, mode: () => "static" });
        return () => h(LyricsView, { backdrop: backdrop.player.value });
      },
    }), {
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

      theme.value = "dark";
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
    const tealPalette: ArtworkPalette = [
      { color: { r: 38, g: 168, b: 152 }, weight: 0.4 },
      { color: { r: 24, g: 120, b: 132 }, weight: 0.32 },
      { color: { r: 108, g: 214, b: 204 }, weight: 0.28 },
    ];
    const monoPalette: ArtworkPalette = [{ color: { r: 22, g: 22, b: 24 }, weight: 1 }];
    const abortedUrls: string[] = [];
    const extract = vi.fn((url: string, signal: ArtworkCancellation) => new Promise<ArtworkPalette | null>((resolve) => {
      const unsubscribe = signal.onAbort(() => {
        abortedUrls.push(url);
        resolve(null);
      });
      queueMicrotask(() => {
        unsubscribe();
        if (signal.aborted) return;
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
    const artworkPalette = new ArtworkPaletteService(createCancellation, { extract, dispose: vi.fn() });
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
    const originalAnimate = Object.getOwnPropertyDescriptor(HTMLElement.prototype, "animate");
    Object.defineProperty(HTMLElement.prototype, "animate", {
      configurable: true,
      value: () => ({ currentTime: 0, cancel: vi.fn() }),
    });
    const hidden = vi.spyOn(document, "hidden", "get").mockReturnValue(false);
    const drawImage = vi.fn();
    const webgl = createFakeWebGlContext();
    let webglContexts = 0;
    const context = vi.spyOn(HTMLCanvasElement.prototype, "getContext")
      .mockImplementation((kind: string) => {
        if (kind === "webgl") {
          webglContexts += 1;
          return webgl as unknown as WebGLRenderingContext;
        }
        return Object.assign(Object.create(null), { drawImage }) as unknown as CanvasRenderingContext2D;
      });
    const app = mount(App, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services },
        stubs: {
          ArtworkImage: true,
          DiscoverView: true,
          PlaylistDialog: true,
          AddToPlaylistDialog: true,
        },
      },
    });
    const miniWrapper = mount(defineComponent({
      setup() {
        const settings = useThemeStore();
        const background = usePlaybackBackdrop({ theme: () => "light", mode: () => settings.playerBackdropMode });
        return () => h(MiniPlayer, { theme: "light", backdrop: background.player.value });
      },
    }), {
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
      expect(app.find(".player-glass .album-backdrop-layers").exists()).toBe(false);
      expect(app.find("canvas.album-flow").exists()).toBe(false);
      expect(miniWrapper.get(".mini-player-content .album-flow").exists()).toBe(true);
      const theme = useThemeStore(pinia);
      const barLayer = () => app.get(".player-glass .album-backdrop-layer:last-child");
      const shellLayer = () => app.get(".window-shell > .album-backdrop-layers .album-backdrop-layer:last-child");
      expect(theme.playerBarBackdropEnabled).toBe(false);
      theme.setPlayerBarBackdropEnabled(true);
      await nextTick();
      expectPlainWindow();
      expect(barLayer().attributes("style")).toContain(
        `--lyrics-backdrop-start: ${resolvePlaybackBackdropTheme(CRIMSON_PALETTE, "light").start}`,
      );
      expect(barLayer().attributes("data-drift")).toBe("running");
      expect(barLayer().get("canvas.album-flow").exists()).toBe(true);
      // While main window backdrop is off, switching modes never activates the window backdrop.
      theme.setPlayerBackdropMode("static");
      await nextTick();
      expectPlainWindow();
      expect(barLayer().attributes("data-drift")).toBeUndefined();
      theme.setPlayerBackdropMode("dynamic");
      await nextTick();
      expectPlainWindow();
      // One shared WebGL host for App and one for the separate MiniPlayer test mount.
      expect(webglContexts).toBe(2);
      expect(drawImage).toHaveBeenCalled();
      expect(app.find(".player-glass .glass-surface").exists()).toBe(false);
      expect(app.find(".lyrics-view").exists()).toBe(false);
      expect(miniWrapper.get(".mini-player").classes()).toContain("has-album-tint");
      expect(miniWrapper.get(".mini-player").attributes("style")).toContain(
        `--player-surface-tint: ${resolvePlaybackSurfaceTint(CRIMSON_PALETTE, "light")}`,
      );

      // Both settings use the same scene but remain independent.
      useNavigationStore(pinia).push({ kind: "library", view: "settings" });
      await nextTick();
      await vi.dynamicImportSettled();
      await app.get("#settings-category-system").trigger("click");
      const toggle = app.get('#window-backdrop');
      const barSwitch = app.get('#player-bar-backdrop');
      await barSwitch.setValue(false);
      expect(app.find(".player-glass .album-backdrop-layers").exists()).toBe(false);
      expect(app.find("canvas.album-flow").exists()).toBe(false);
      await toggle.setValue(true);
      expect(shell.classes()).toContain("has-album-backdrop");
      expect(shell.attributes("style")).toContain(resolvePlaybackBackdropTheme(CRIMSON_PALETTE, "light").start);
      expect(shellLayer().attributes("data-drift")).toBe("running");
      expect(shellLayer().get("canvas.album-flow").exists()).toBe(true);
      expect(app.find(".player-glass .album-backdrop-layers").exists()).toBe(false);
      await app.get(".mode-menu > button").trigger("click");
      expect(app.get(".mode-menu .album-backdrop-layer").attributes("style")).toBe(shellLayer().attributes("style"));
      await app.get(".mode-menu > button").trigger("click");
      await barSwitch.setValue(true);
      expect(barLayer().attributes("style")).toBe(shellLayer().attributes("style"));
      expect(miniWrapper.get(".mini-player-content .album-flow").exists()).toBe(true);
      expect(extract).toHaveBeenCalledTimes(1);

      // When main window backdrop is enabled, the mode switch drives the window, bar, dialogs, and queue together.
      await app.get(".mode-menu > button").trigger("click");
      expect(app.get(".mode-menu .album-backdrop-layer").attributes("style")).toBe(barLayer().attributes("style"));
      theme.setPlayerBackdropMode("theme");
      await nextTick();
      expectPlainWindow();
      expect(app.find(".player-bar .album-backdrop-layer").exists()).toBe(false);
      expect(miniWrapper.find(".album-backdrop-layer").exists()).toBe(false);
      expect(miniWrapper.get(".mini-player").classes()).not.toContain("has-album-tint");
      await app.get(".mode-menu > button").trigger("click");
      await app.get('button[aria-label="播放队列"]').trigger("click");
      await vi.dynamicImportSettled();
      expect(app.get(".queue-backdrop").classes()).not.toContain("has-album-backdrop");
      expect(app.find(".queue-backdrop .queue-panel .glass-surface").exists()).toBe(false);
      theme.setPlayerBackdropMode("static");
      await nextTick();
      expect(shell.classes()).toContain("has-album-backdrop");
      expect(shellLayer().attributes("data-drift")).toBeUndefined();
      expect(shellLayer().attributes("style")).toBe(barLayer().attributes("style"));
      expect(app.get(".queue-colors .album-backdrop-layer").attributes("style")).toBe(barLayer().attributes("style"));
      expect(barLayer().attributes("data-drift")).toBeUndefined();
      theme.setPlayerBackdropMode("dynamic");
      await nextTick();
      expect(shellLayer().attributes("data-drift")).toBe("running");
      expect(app.get(".queue-colors .album-backdrop-layer").attributes("data-drift")).toBe("running");
      expect(app.find(".queue-colors canvas.album-flow").exists()).toBe(true);
      await app.get('button[aria-label="关闭队列"]').trigger("click");
      await app.get(".player-volume").trigger("pointerenter");
      expect(app.get(".volume-popup .album-backdrop-layer").attributes("style")).toBe(barLayer().attributes("style"));
      await app.get(".player-volume").trigger("pointerleave");

      playbackSession.update({ currentIndex: 1 });
      await flushPromises();
      await nextTick();

      expect(abortedUrls).toEqual([]);
      expect(extract).toHaveBeenCalledTimes(2);
      const windowStyle = shell.attributes("style");
      expect(windowStyle).toContain(resolvePlaybackBackdropTheme(tealPalette, "light").start);
      await toggle.setValue(false);
      expectPlainWindow();
      expect(barLayer().attributes("style")).toBe(windowStyle);
      expect(miniWrapper.get(".mini-player-content .album-flow").exists()).toBe(true);
      const bar = app.get(".player-bar").element;
      const collapsedLayer = barLayer().element;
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

      const currentLayer = () => page.get(".album-backdrop-layer:last-child");
      expect(barLayer().element).toBe(collapsedLayer);
      await barSwitch.setValue(false);
      expect(theme.playerBarBackdropEnabled).toBe(false);
      expect(barLayer().element).toBe(collapsedLayer);
      expect(barLayer().attributes("style")).toBe(pageStyle);
      expect(currentLayer().attributes("data-drift")).toBe("running");
      playbackSession.update({ isPlaying: true });
      await nextTick();
      expect(currentLayer().attributes("data-drift")).toBe("running");
      await app.get(".extras-menu > button").trigger("click");
      const popup = app.get(".extras-menu .album-backdrop-layer");
      expect(popup.attributes("style")).toBe(pageStyle);
      expect(popup.attributes("data-drift")).toBe("running");
      hidden.mockReturnValue(true);
      document.dispatchEvent(new Event("visibilitychange"));
      await nextTick();
      expect(currentLayer().attributes("data-drift")).toBe("paused");
      expect(popup.attributes("data-drift")).toBe("paused");
      expect(barLayer().attributes("data-drift")).toBe("paused");
      hidden.mockReturnValue(false);
      document.dispatchEvent(new Event("visibilitychange"));
      await nextTick();
      expect(popup.attributes("data-drift")).toBe("running");
      theme.setPlayerBackdropMode("static");
      await nextTick();
      expect(page.attributes("style")).toBe(pageStyle);
      expect(currentLayer().attributes("data-drift")).toBeUndefined();
      expect(popup.attributes("data-drift")).toBeUndefined();
      expect(barLayer().attributes("data-drift")).toBeUndefined();
      expect(app.find("canvas.album-flow").exists()).toBe(false);
      theme.setPlayerBackdropMode("theme");
      await nextTick();
      expect(page.classes()).not.toContain("has-album-backdrop");
      expect(page.attributes("style") ?? "").not.toContain("--lyrics-backdrop");
      expect(app.find(".extras-menu .album-backdrop-layer").exists()).toBe(false);
      expect(app.find(".player-glass .album-backdrop-layer").exists()).toBe(false);
      await app.get(".extras-menu > button").trigger("click");
      await currentLayer().trigger("transitionend");
      expect(page.find(".album-backdrop-layer").exists()).toBe(false);
      theme.setPlayerBackdropMode("dynamic");
      playbackSession.update({ isPlaying: false });
      await nextTick();
      expect(page.attributes("style")).toBe(pageStyle);
      expect(currentLayer().attributes("data-drift")).toBe("running");
      expect(barLayer().attributes("data-drift")).toBe("running");
      expect(extract).toHaveBeenCalledTimes(2);
      expectPlainWindow();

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
      expect(app.find(".player-glass .album-backdrop-layers").exists()).toBe(false);
      await toggle.setValue(true);
      expect(app.find(".player-glass .album-backdrop-layers").exists()).toBe(false);
      useNavigationStore(pinia).back();
      await nextTick();
      expect(shell.attributes("style")).toBe(windowStyle);
      await app.get(".now-playing").trigger("click");
      await flushPromises();
      expect(app.get(".lyrics-view").attributes("style")).toBe(pageStyle);

      playbackSession.update({ queue: playbackSession.state().queue.map(track => ({ ...track, liked: !track.liked })) });
      await nextTick();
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
      expect(app.find(".player-glass .album-backdrop-layer").exists()).toBe(false);
    } finally {
      app.unmount();
      miniWrapper.unmount();
      disposePinia(pinia);
      hidden.mockRestore();
      context.mockRestore();
      vi.unstubAllGlobals();
      if (originalAnimate) Object.defineProperty(HTMLElement.prototype, "animate", originalAnimate);
      else Reflect.deleteProperty(HTMLElement.prototype, "animate");
      if (initialTheme === undefined) delete document.documentElement.dataset.theme;
      else document.documentElement.dataset.theme = initialTheme;
      document.documentElement.style.colorScheme = initialColorScheme;
    }
  });
});

function extractAngle(style: string): string | undefined {
  return /--lyrics-backdrop-angle:\s*(\d+)deg/u.exec(style)?.[1];
}

function createFakeWebGlContext() {
  const noop = () => undefined;
  return {
    VERTEX_SHADER: 0x8b31,
    FRAGMENT_SHADER: 0x8b30,
    COMPILE_STATUS: 0x8b81,
    LINK_STATUS: 0x8b82,
    ARRAY_BUFFER: 0x8892,
    STATIC_DRAW: 0x88e4,
    FLOAT: 0x1406,
    TRIANGLE_STRIP: 0x0005,
    createShader: () => ({}),
    shaderSource: noop,
    compileShader: noop,
    getShaderParameter: () => true,
    deleteShader: noop,
    createProgram: () => ({}),
    attachShader: noop,
    linkProgram: noop,
    getProgramParameter: () => true,
    deleteProgram: noop,
    createBuffer: () => ({}),
    deleteBuffer: noop,
    bindBuffer: noop,
    bufferData: noop,
    getAttribLocation: () => 0,
    enableVertexAttribArray: noop,
    vertexAttribPointer: noop,
    getUniformLocation: () => ({}),
    useProgram: noop,
    viewport: noop,
    uniform1f: noop,
    uniform2f: noop,
    uniform3f: noop,
    uniform4f: noop,
    drawArrays: noop,
  };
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
    readPlayerBarBackdropEnabled: () => false,
    writePlayerBarBackdropEnabled() {},
    readPlayerBackdropMode: () => "dynamic",
    writePlayerBackdropMode() {},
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
