import { describe, expect, it } from "vitest";
import { LocalUserInterfacePreferences } from "../src/infrastructure/preferences/LocalUserInterfacePreferences";

describe("local user interface preferences", () => {
  it("persists each player mode separately from the window background", () => {
    const storage = new MemoryStorage();
    const preferences = new LocalUserInterfacePreferences(storage);
    expect(preferences.readPlayerBackdropMode()).toBe("dynamic");
    preferences.writeWindowBackdropEnabled(true);
    for (const mode of ["theme", "static", "dynamic"] as const) {
      preferences.writePlayerBackdropMode(mode);
      const restored = new LocalUserInterfacePreferences(storage);
      expect(restored.readPlayerBackdropMode()).toBe(mode);
      expect(restored.readWindowBackdropEnabled()).toBe(true);
    }
  });

  it("enables the window backdrop only after an explicit opt-in and remembers both choices", () => {
    const storage = new MemoryStorage();
    const preferences = new LocalUserInterfacePreferences(storage);
    expect(preferences.readWindowBackdropEnabled()).toBe(false);
    preferences.writeWindowBackdropEnabled(true);
    expect(new LocalUserInterfacePreferences(storage).readWindowBackdropEnabled()).toBe(true);
    preferences.writeWindowBackdropEnabled(false);
    expect(new LocalUserInterfacePreferences(storage).readWindowBackdropEnabled()).toBe(false);
  });

  it("keeps the bar opt-in across restarts, independent of window and mode", () => {
    const storage = new MemoryStorage();
    const preferences = new LocalUserInterfacePreferences(storage);
    preferences.writeWindowBackdropEnabled(true);
    expect(preferences.readPlayerBarBackdropEnabled()).toBe(false);
    preferences.writePlayerBarBackdropEnabled(true);
    preferences.writeWindowBackdropEnabled(false);
    for (const mode of ["theme", "static", "dynamic"] as const) {
      preferences.writePlayerBackdropMode(mode);
      const restored = new LocalUserInterfacePreferences(storage);
      expect(restored.readPlayerBarBackdropEnabled()).toBe(true);
      expect(restored.readWindowBackdropEnabled()).toBe(false);
      expect(restored.readPlayerBackdropMode()).toBe(mode);
    }
    preferences.writePlayerBarBackdropEnabled(false);
    expect(new LocalUserInterfacePreferences(storage).readPlayerBarBackdropEnabled()).toBe(false);
  });

  it("normalizes malformed theme and lyrics values", () => {
    const storage = new MemoryStorage({
      "xy-music-theme": "sepia",
      "xymusic.appearance.window-backdrop": "sometimes",
      "xymusic.appearance.player-bar-backdrop": "sometimes",
      "xymusic.appearance.player-backdrop": "unknown",
      "xymusic.desktop.lyrics.font-scale": "8",
      "xymusic.desktop.lyrics.secondary-mode": "sometimes",
      "xymusic.playback-lyrics.dark.text-color": "white",
      "xymusic.playback-lyrics.dark.highlight-color": "#xyzxyz",
      "xymusic.playback-lyrics.light.text-color": "#12345",
      "xymusic.playback-lyrics.light.highlight-color": "blue",
      "xymusic.desktop-lyrics.visible": "sometimes",
      "xymusic.desktop-lyrics.locked": "sometimes",
      "xymusic.desktop-lyrics.fullscreen-behavior": "auto",
      "xymusic.desktop-lyrics.font-scale": "9",
      "xymusic.desktop-lyrics.text-color": "white",
      "xymusic.desktop-lyrics.highlight-color": "#xyzxyz",
    });
    const preferences = new LocalUserInterfacePreferences(storage);

    expect(preferences.readTheme()).toBe("system");
    expect(preferences.readPlayerBackdropMode()).toBe("dynamic");
    expect(preferences.readWindowBackdropEnabled()).toBe(false);
    expect(preferences.readPlayerBarBackdropEnabled()).toBe(false);
    expect(preferences.readLyrics()).toEqual({
      fontScale: 1,
      secondaryLyricsMode: "translation",
      colors: {
        dark: { textColor: "#8e98a3", highlightColor: "#d7e6f3" },
        light: { textColor: "#626a74", highlightColor: "#1b4269" },
      },
    });
    expect(preferences.readDesktopLyrics()).toEqual({
      visible: false,
      locked: false,
      fullscreenBehavior: "show",
      fontScale: 1,
      textColor: "#f4f5f7",
      highlightColor: "#cf9437",
    });
  });

  it("writes normalized preference values", () => {
    const storage = new MemoryStorage();
    const preferences = new LocalUserInterfacePreferences(storage);
    preferences.writeTheme("light");
    preferences.writeLyricsFontScale(1.2);
    preferences.writeLyricsSecondaryMode("romanization");
    preferences.writeLyricsTextColor("dark", "#ABCDEF");
    preferences.writeLyricsHighlightColor("dark", "#FEDCBA");
    preferences.writeLyricsTextColor("light", "#123ABC");
    preferences.writeLyricsHighlightColor("light", "#654DEF");
    preferences.writeDesktopLyricsVisible(true);
    preferences.writeDesktopLyricsLocked(true);
    preferences.writeDesktopLyricsFullscreenBehavior("hide");
    preferences.writeDesktopLyricsFontScale(1.35);
    preferences.writeDesktopLyricsTextColor("#ABCDEF");
    preferences.writeDesktopLyricsHighlightColor("#123456");

    expect(storage.values).toMatchObject({
      "xy-music-theme": "light",
      "xymusic.desktop.lyrics.font-scale": "1.2",
      "xymusic.desktop.lyrics.secondary-mode": "romanization",
      "xymusic.playback-lyrics.dark.text-color": "#abcdef",
      "xymusic.playback-lyrics.dark.highlight-color": "#fedcba",
      "xymusic.playback-lyrics.light.text-color": "#123abc",
      "xymusic.playback-lyrics.light.highlight-color": "#654def",
      "xymusic.desktop-lyrics.visible": "true",
      "xymusic.desktop-lyrics.locked": "true",
      "xymusic.desktop-lyrics.fullscreen-behavior": "hide",
      "xymusic.desktop-lyrics.font-scale": "1.35",
      "xymusic.desktop-lyrics.text-color": "#abcdef",
      "xymusic.desktop-lyrics.highlight-color": "#123456",
    });
  });

  it("tolerates unavailable storage for every operation", () => {
    const preferences = new LocalUserInterfacePreferences({
      getItem: () => { throw new DOMException("denied"); },
      setItem: () => { throw new DOMException("denied"); },
      removeItem: () => { throw new DOMException("denied"); },
    });

    preferences.writeWindowBackdropEnabled(true);
    preferences.writePlayerBarBackdropEnabled(true);
    expect(preferences.readPlayerBarBackdropEnabled()).toBe(false);
    expect(preferences.readWindowBackdropEnabled()).toBe(false);
    expect(preferences.readTheme()).toBe("system");
    expect(preferences.readLyrics()).toEqual({
      fontScale: 1,
      secondaryLyricsMode: "translation",
      colors: {
        dark: { textColor: "#8e98a3", highlightColor: "#d7e6f3" },
        light: { textColor: "#626a74", highlightColor: "#1b4269" },
      },
    });
    expect(preferences.readDesktopLyrics()).toEqual({
      visible: false,
      locked: false,
      fullscreenBehavior: "show",
      fontScale: 1,
      textColor: "#f4f5f7",
      highlightColor: "#cf9437",
    });
    expect(() => {
      preferences.writeTheme("dark");
      preferences.writeLyricsFontScale(1);
      preferences.writeLyricsSecondaryMode("off");
      preferences.writeLyricsTextColor("dark", "#8e98a3");
      preferences.writeLyricsHighlightColor("dark", "#d7e6f3");
      preferences.writeLyricsTextColor("light", "#626a74");
      preferences.writeLyricsHighlightColor("light", "#1b4269");
      preferences.writeDesktopLyricsVisible(true);
      preferences.writeDesktopLyricsLocked(true);
      preferences.writeDesktopLyricsFullscreenBehavior("hide");
      preferences.writeDesktopLyricsFontScale(1.1);
      preferences.writeDesktopLyricsTextColor("#ffffff");
      preferences.writeDesktopLyricsHighlightColor("#cf9437");
    }).not.toThrow();
  });

  it("reads stored desktop lyrics colors or defaults", () => {
    const storage = new MemoryStorage({
      "xymusic.desktop-lyrics.text-color": "#112233",
      "xymusic.desktop-lyrics.highlight-color": "#445566",
    });
    const preferences = new LocalUserInterfacePreferences(storage);

    expect(preferences.readDesktopLyrics()).toMatchObject({
      textColor: "#112233",
      highlightColor: "#445566",
    });

    preferences.writeDesktopLyricsHighlightColor("#8eb1d2");
    expect(preferences.readDesktopLyrics().highlightColor).toBe("#8eb1d2");
  });
});

class MemoryStorage {
  readonly values: Record<string, string>;

  constructor(initial: Record<string, string> = {}) {
    this.values = { ...initial };
  }

  getItem(key: string): string | null {
    return this.values[key] ?? null;
  }

  setItem(key: string, value: string): void {
    this.values[key] = value;
  }

  removeItem(key: string): void {
    delete this.values[key];
  }
}
