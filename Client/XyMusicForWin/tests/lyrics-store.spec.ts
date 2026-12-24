import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { createApp, defineComponent, h } from "vue";
import { createPinia } from "pinia";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import { LyricsCacheService } from "../src/application/services/LyricsCacheService";
import { ApiError } from "../src/infrastructure/http/ApiError";
import { buildLyrics } from "../src/infrastructure/lyrics/LyricsParser";
import type { Lyrics } from "../src/domain/music";
import { applicationServicesKey } from "../src/presentation/services";
import { useLyricsStore } from "../src/presentation/stores/lyricsStore";
import { createTestLyricsPreferencePersistence } from "./support/lyricsPreferencePersistence";

describe("lyrics store", () => {
  const mountedApps: Array<ReturnType<typeof createApp>> = [];

  afterEach(() => {
    mountedApps.splice(0).forEach((app) => app.unmount());
    vi.useRealTimers();
  });

  function mountStore(getLyrics: (trackId: string, signal?: AbortSignal) => Promise<Lyrics | null>) {
    const app = createApp({ render: () => h("div") });
    const pinia = createPinia();
    app.use(pinia);
    app.provide(applicationServicesKey, createServices(getLyrics));
    app.mount(document.createElement("div"));
    mountedApps.push(app);
    return useLyricsStore(pinia);
  }

  it("shares pending and completed requests across surfaces, but reloads after a track change", async () => {
    const getLyrics = vi.fn(async () => lyrics("WORD"));
    const store = mountStore(getLyrics);
    await Promise.all([store.ensureLoaded("track-1"), store.ensureLoaded("track-1")]);
    const original = store.lyrics;
    await store.ensureLoaded("track-1");
    expect(getLyrics).toHaveBeenCalledOnce();
    store.reset();
    await store.ensureLoaded("track-1");
    expect(getLyrics).toHaveBeenCalledTimes(2);
    expect(store.lyrics).toBe(original);

    const updated = lyrics("WORD");
    updated.lines[0]!.words![0]!.endTime = 1.5;
    getLyrics.mockResolvedValueOnce(updated);
    await store.load("track-1");
    expect(store.lyrics).toBe(updated);
  });

  it("retries a failed request but reuses a confirmed missing lyric", async () => {
    const getLyrics = vi.fn().mockRejectedValueOnce(new Error("offline")).mockResolvedValue(null);
    const store = mountStore(getLyrics);
    await store.ensureLoaded("track-1");
    expect(store.error).not.toBe("");
    await store.ensureLoaded("track-1");
    await store.ensureLoaded("track-1");
    expect(getLyrics).toHaveBeenCalledTimes(2);
    expect(store.error).toBe("");
    expect(store.lyrics).toBeNull();
  });

  it("requests the latest lyrics when the same track is explicitly loaded again", async () => {
    const catalogLyrics = vi.fn()
      .mockResolvedValueOnce(lyrics("LINE"))
      .mockResolvedValueOnce(lyrics("WORD"));
    const store = mountStore(catalogLyrics);

    await store.load("track-1");
    expect(store.lyrics?.timing).toBe("LINE");

    await store.load("track-1");

    expect(catalogLyrics).toHaveBeenCalledTimes(2);
    expect(store.lyrics?.timing).toBe("WORD");
  });

  it("refreshes cached lines and words when only the server offset changes", async () => {
    let offsetTenths = 5008;
    const store = mountStore(async (id) => buildLyrics(id, {
      content: "[00:01.234]<00:01.234>A<00:01.567>", language: "und", format: "LRC", timing: "WORD", offsetTenths,
    }));
    await store.load("track-1");
    expect(store.lyrics?.lines[0]?.time).toBeCloseTo(502.034, 6);
    offsetTenths = -1;
    await store.load("track-1");
    const line = store.lyrics?.lines[0];
    expect(line?.time).toBeCloseTo(1.134, 6);
    expect(line?.words?.[0]?.endTime).toBeCloseTo(1.467, 6);
  });

  it("keeps a cached timeline during an outage and refreshes only the active track on reconnect", async () => {
    const getLyrics = vi.fn()
      .mockResolvedValueOnce(lyrics("LINE"))
      .mockRejectedValueOnce(new ApiError("离线", 0, "NETWORK_ERROR"))
      .mockResolvedValueOnce(lyrics("WORD"));
    const store = mountStore(getLyrics);
    await store.load("track-1");
    const original = store.lyrics;
    await store.load("track-1");
    expect(store.lyrics).toBe(original);
    store.recoverConnection("other");
    expect(getLyrics).toHaveBeenCalledTimes(2);
    store.recoverConnection("track-1");
    store.recoverConnection("track-1");
    await vi.waitFor(() => expect(store.lyrics?.timing).toBe("WORD"));
    expect(getLyrics).toHaveBeenCalledTimes(3);
    expect(store.error).toBe("");
  });

  it("clears cached lyrics and exposes an error when refreshing the same track fails", async () => {
    const catalogLyrics = vi.fn()
      .mockResolvedValueOnce(lyrics("LINE"))
      .mockRejectedValueOnce(new Error("refresh failed"));
    const store = mountStore(catalogLyrics);

    await store.load("track-1");
    expect(store.lyrics?.timing).toBe("LINE");

    await store.load("track-1");

    expect(store.lyrics).toBeNull();
    expect(store.error).not.toBe("");
  });

  it("flushes pending lyric display preferences before the page exits", () => {
    vi.useFakeTimers();
    const writeLyricsFontScale = vi.fn();
    const services = createServices(vi.fn(async () => null));
    services.uiPreferences.writeLyricsFontScale = writeLyricsFontScale;
    let store!: ReturnType<typeof useLyricsStore>;
    const app = createApp(defineComponent({
      setup() {
        store = useLyricsStore();
        return () => h("div");
      },
    }));
    app.use(createPinia());
    app.provide(applicationServicesKey, services);
    app.mount(document.createElement("div"));
    mountedApps.push(app);

    store.setFontScale(1.1);
    store.setFontScale(1.2);

    expect(store.fontScale).toBe(1.2);
    expect(writeLyricsFontScale).not.toHaveBeenCalled();

    window.dispatchEvent(new Event("pagehide"));

    expect(writeLyricsFontScale).toHaveBeenCalledExactlyOnceWith(1.2);
    vi.advanceTimersByTime(1_000);
    expect(writeLyricsFontScale).toHaveBeenCalledTimes(1);
    store.$dispose();
  });
});

function lyrics(timing: "LINE" | "WORD"): Lyrics {
  return {
    trackId: "track-1",
    source: "und",
    synchronized: true,
    timing,
    lines: timing === "WORD"
      ? [{ time: 1, text: "word lyric", words: [{ time: 1, text: "word lyric" }] }]
      : [{ time: 1, text: "line lyric" }],
  };
}

function createServices(catalogLyrics: (trackId: string, signal?: AbortSignal) => Promise<Lyrics | null>): ApplicationServices {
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
    catalog: { lyrics: catalogLyrics },
    lyricsCache: new LyricsCacheService(createCancellation, { getLyrics: catalogLyrics }),
    uiPreferences,
    lyricsPreferencePersistence: createTestLyricsPreferencePersistence(uiPreferences),
  } as unknown as ApplicationServices;
}
