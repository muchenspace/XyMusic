import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { nextTick } from "vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import type { Track } from "../src/domain/music";
import LyricsView from "../src/presentation/components/LyricsView.vue";
import WordByWordLyricText from "../src/ui/WordByWordLyricText.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useLyricsStore } from "../src/presentation/stores/lyricsStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { LyricsCacheService } from "../src/application/services/LyricsCacheService";
import { FakePlaybackSession } from "./support/FakePlaybackSession";
import { createTestLyricsPreferencePersistence } from "./support/lyricsPreferencePersistence";

const renderList = vi.hoisted(() => vi.fn());
const originalScrollIntoView = Object.getOwnPropertyDescriptor(HTMLElement.prototype, "scrollIntoView");

vi.mock("vue", async (importOriginal) => {
  const vue = await importOriginal<typeof import("vue")>();
  return {
    ...vue,
    renderList: (...args: unknown[]) => {
      renderList();
      return (vue.renderList as (...parameters: unknown[]) => unknown)(...args);
    },
  };
});

describe("word-timed lyric rendering", () => {
  const animationFrames: FrameRequestCallback[] = [];

  beforeEach(() => {
    animationFrames.splice(0);
    renderList.mockReset();
    Object.defineProperty(HTMLElement.prototype, "scrollIntoView", {
      configurable: true,
      value: vi.fn(),
    });
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      return animationFrames.length;
    });
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    if (originalScrollIntoView) Object.defineProperty(HTMLElement.prototype, "scrollIntoView", originalScrollIntoView);
    else Reflect.deleteProperty(HTMLElement.prototype, "scrollIntoView");
  });

  it("reuses the source text and keeps inactive lines free of highlight components", async () => {
    const pinia = createPinia();
    const playbackSession = new FakePlaybackSession({
      state: {
        queue: [track()],
        currentIndex: 0,
        duration: 180,
        isPlaying: true,
      },
    });
    const wrapper = mount(LyricsView, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services(playbackSession) },
      },
    });
    const player = usePlayerStore(pinia);
    const lyrics = useLyricsStore(pinia);
    player.lyricsOpen = true;
    lyrics.lyrics = {
      trackId: "track-1",
      source: "lrc",
      synchronized: true,
      timing: "WORD",
      lines: [
        {
          time: 0,
          text: "first second",
          words: [{ time: 0, endTime: 1, text: "first" }, { time: 1, endTime: 2, text: " second" }],
        },
        {
          time: 3,
          text: "third fourth",
          words: [{ time: 3, endTime: 4, text: "third" }, { time: 4, endTime: 5, text: " fourth" }],
        },
      ],
    };
    await nextTick();
    await nextTick();

    try {
      expect(animationFrames).not.toHaveLength(0);
      renderList.mockClear();

      animationFrames.shift()?.(performance.now() + 100);
      await nextTick();

      expect(wrapper.findAllComponents(WordByWordLyricText)).toHaveLength(1);
      expect(wrapper.getComponent(WordByWordLyricText).props("getProgresses")()[0]).toBeGreaterThan(0);
      expect(wrapper.findAll(".lyric-line")[1]!.text()).toBe("third fourth");
      expect(renderList).not.toHaveBeenCalled();
    } finally {
      wrapper.unmount();
    }
  });

  it("advances short syllables on consecutive display frames during a surface reveal", async () => {
    const pinia = createPinia();
    const playbackSession = new FakePlaybackSession({
      state: { queue: [track()], currentIndex: 0, currentTime: 0, duration: 180, isPlaying: true },
    });
    const wrapper = mount(LyricsView, {
      global: { plugins: [pinia], provide: { [applicationServicesKey as symbol]: services(playbackSession) } },
    });
    try {
      usePlayerStore(pinia).lyricsOpen = true;
      useLyricsStore(pinia).lyrics = {
        trackId: "track-1", source: "lrc", synchronized: true, timing: "WORD",
        lines: [0, 0.15].map(time => ({
          time, text: "short", words: [{ text: "short", time, endTime: time + 0.15 }],
        })),
      };
      await nextTick();
      await nextTick();
      const start = performance.now();
      const progress = () => wrapper.getComponent(WordByWordLyricText).props("getProgresses")()[0]!;
      animationFrames.shift()!(start + 8);
      await nextTick();
      const first = progress();
      animationFrames.shift()!(start + 16);
      await nextTick();
      expect(progress()).toBeGreaterThan(first);
    } finally {
      wrapper.unmount();
    }
  });

  it("highlights the active line word-by-word immediately when opened mid-playback", async () => {
    const pinia = createPinia();
    const playbackSession = new FakePlaybackSession({
      state: {
        queue: [track()],
        currentIndex: 0,
        currentTime: 3.5,
        duration: 180,
        isPlaying: true,
      },
    });

    const wrapper = mount(LyricsView, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: services(playbackSession) },
      },
    });

    const player = usePlayerStore(pinia);
    const lyrics = useLyricsStore(pinia);
    lyrics.lyrics = {
      trackId: "track-1",
      source: "lrc",
      synchronized: true,
      timing: "WORD",
      lines: [
        {
          time: 0,
          text: "first second",
          words: [{ time: 0, endTime: 1, text: "first" }, { time: 1, endTime: 2, text: " second" }],
        },
        {
          time: 3,
          text: "third fourth",
          words: [{ time: 3, endTime: 4, text: "third" }, { time: 4, endTime: 5, text: " fourth" }],
        },
      ],
    };

    try {
      player.lyricsOpen = true;
      await nextTick();
      await nextTick();

      const lines = wrapper.findAll(".lyric-line");
      expect(lines[1]?.classes()).toContain("active");
      const thirdWord = wrapper.findAll(".lyric-word").find((element) => element.text().includes("third"));
      expect(thirdWord).toBeDefined();
      expect(wrapper.getComponent(WordByWordLyricText).props("getProgresses")()).toEqual([0.5, 0]);
    } finally {
      wrapper.unmount();
    }
  });
});

function services(playbackSession: FakePlaybackSession): ApplicationServices {
  const uiPreferences = {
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
  };
  return {
    catalog: { lyrics: vi.fn(async () => null) },
    lyricsCache: new LyricsCacheService(createCancellation, { getLyrics: vi.fn(async () => null) }),
    playbackSession,
    desktopWindowController: {
      state: () => ({ maximized: false, fullscreen: false }),
      subscribe: () => () => undefined,
      toggleMaximize: vi.fn(async () => undefined),
    },
    uiPreferences,
    lyricsPreferencePersistence: createTestLyricsPreferencePersistence(uiPreferences),
  } as unknown as ApplicationServices;
}

function track(): Track {
  return {
    id: "track-1",
    title: "Track",
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    coverUrl: "",
    duration: 180,
    liked: false,
    publishedAt: "2026-07-18T00:00:00.000Z",
  };
}
