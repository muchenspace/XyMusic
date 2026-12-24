import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { nextTick } from "vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  DEFAULT_PLAYBACK_LYRICS_COLORS,
  type UserInterfacePreferences,
} from "../src/application/ports/UserInterfacePreferences";
import type { ApplicationServices } from "../src/application/services";
import { LyricsCacheService } from "../src/application/services/LyricsCacheService";
import type { Lyrics, Track } from "../src/domain/music";
import { installBrowserContextMenuGuard } from "../src/infrastructure/windows/browserContextMenuGuard";
import LyricsView from "../src/presentation/components/LyricsView.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useLyricsStore } from "../src/presentation/stores/lyricsStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";
import { createTestLyricsPreferencePersistence } from "./support/lyricsPreferencePersistence";

describe("browser context menu guard", () => {
  const cleanups: Array<() => void> = [];

  afterEach(() => {
    while (cleanups.length > 0) cleanups.pop()?.();
    document.body.innerHTML = "";
  });

  function installGuard(): () => void {
    const release = installBrowserContextMenuGuard(window);
    cleanups.push(release);
    return release;
  }

  function dispatchContextMenu(target: Node): MouseEvent {
    const event = new MouseEvent("contextmenu", { bubbles: true, cancelable: true, clientX: 120, clientY: 160 });
    target.dispatchEvent(event);
    return event;
  }

  it("blocks the default browser context menu on regular app content and non-text inputs", () => {
    installGuard();
    const container = document.createElement("div");
    const button = document.createElement("button");
    const image = document.createElement("img");
    const range = document.createElement("input");
    range.type = "range";
    const checkbox = document.createElement("input");
    checkbox.type = "checkbox";
    const color = document.createElement("input");
    color.type = "color";
    container.append(button, image, range, checkbox, color);
    document.body.append(container);

    for (const element of [container, button, image, range, checkbox, color]) {
      expect(dispatchContextMenu(element).defaultPrevented).toBe(true);
    }
  });

  it("preserves the native edit context menu inside enabled text inputs, textareas, and contenteditable", () => {
    installGuard();
    const defaultInput = document.createElement("input");
    const searchInput = document.createElement("input");
    searchInput.type = "search";
    const passwordInput = document.createElement("input");
    passwordInput.type = "password";
    const textarea = document.createElement("textarea");
    const editable = document.createElement("div");
    editable.setAttribute("contenteditable", "true");
    const textNode = document.createTextNode("editable");
    editable.append(textNode);
    document.body.append(defaultInput, searchInput, passwordInput, textarea, editable);

    for (const target of [defaultInput, searchInput, passwordInput, textarea, editable, textNode]) {
      expect(dispatchContextMenu(target).defaultPrevented).toBe(false);
    }
  });

  it("blocks the browser context menu on disabled text inputs and disabled textareas", () => {
    installGuard();
    const disabledInput = document.createElement("input");
    disabledInput.type = "text";
    disabledInput.disabled = true;
    const disabledTextarea = document.createElement("textarea");
    disabledTextarea.disabled = true;
    document.body.append(disabledInput, disabledTextarea);

    expect(dispatchContextMenu(disabledInput).defaultPrevented).toBe(true);
    expect(dispatchContextMenu(disabledTextarea).defaultPrevented).toBe(true);
  });

  it("preserves the playback LyricsView custom lyrics menu while suppressing non-lyrics areas", async () => {
    installGuard();
    const pinia = createPinia();
    const track: Track = {
      id: "track-1",
      title: "曲终人散",
      artist: "张宇",
      artistIds: ["artist-1"],
      album: "消息",
      coverUrl: "",
      duration: 270,
      liked: false,
      publishedAt: "",
    };
    const lyrics: Lyrics = {
      trackId: track.id,
      source: "EMBEDDED",
      synchronized: true,
      timing: "LINE",
      lines: [
        { time: 0, text: "原来这就是曲终人散的寂寞" },
        { time: 4, text: "我还想等你什么" },
      ],
    };
    const playbackSession = new FakePlaybackSession({
      state: {
        currentTrack: track,
        queue: [track],
        currentIndex: 0,
        duration: track.duration,
      },
    });
    const uiPreferences = {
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
    } as unknown as UserInterfacePreferences;
    const services = {
      playbackSession,
      uiPreferences,
      lyricsPreferencePersistence: createTestLyricsPreferencePersistence(uiPreferences),
      lyricsCache: new LyricsCacheService(createCancellation, {
        getLyrics: vi.fn(async () => lyrics),
      }),
      desktopWindowController: {
        state: () => ({ maximized: false, fullscreen: false, miniMode: false }),
        subscribe: () => () => undefined,
        toggleMaximize: vi.fn(async () => undefined),
      },
    } as unknown as ApplicationServices;

    const wrapper = mount(LyricsView, {
      attachTo: document.body,
      global: {
        plugins: [pinia],
        provide: {
          [applicationServicesKey as symbol]: services,
        },
      },
    });
    cleanups.push(() => wrapper.unmount());

    const player = usePlayerStore(pinia);
    const lyricsStore = useLyricsStore(pinia);
    await lyricsStore.load(track.id);
    player.lyricsOpen = true;
    await nextTick();
    await nextTick();

    const line = wrapper.get(".lyric-line").element;
    const lyricsMenuEvent = dispatchContextMenu(line);
    await nextTick();

    expect(lyricsMenuEvent.defaultPrevented).toBe(true);
    expect(wrapper.find(".lyrics-context-menu").exists()).toBe(true);

    const albumArea = wrapper.get(".lyrics-album").element;
    const albumEvent = dispatchContextMenu(albumArea);
    expect(albumEvent.defaultPrevented).toBe(true);
  });

  it("removes the listener when disposed", () => {
    const release = installGuard();
    const node = document.createElement("div");
    document.body.append(node);

    expect(dispatchContextMenu(node).defaultPrevented).toBe(true);
    release();
    expect(dispatchContextMenu(node).defaultPrevented).toBe(false);
  });
});
