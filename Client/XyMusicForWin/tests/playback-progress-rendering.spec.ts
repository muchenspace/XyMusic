import { flushPromises, mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { defineComponent, h, nextTick } from "vue";
import { describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import type { Track } from "../src/domain/music";
import MiniPlayer from "../src/presentation/components/MiniPlayer.vue";
import PlayerBar from "../src/presentation/components/PlayerBar.vue";
import PlaybackProgress from "../src/presentation/components/PlaybackProgress.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useDesktopWindowStore } from "../src/presentation/stores/desktopWindowStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";

describe("playback progress rendering", () => {
  it("leaves hidden controls untouched and restores the latest sample on return", async () => {
    const hidden = vi.spyOn(document, "hidden", "get").mockReturnValue(false);
    const playbackSession = session();
    playbackSession.update({ currentTime: 18, progress: 10 });
    const wrapper = mount(PlaybackProgress, { global: mountOptions(playbackSession, PlaybackProgress, vi.fn()) });
    try {
      const input = wrapper.get<HTMLInputElement>("input");
      hidden.mockReturnValue(true);
      document.dispatchEvent(new Event("visibilitychange"));
      await nextTick();
      playbackSession.update({ currentTime: 90, progress: 50 });
      await nextTick();
      expect(input.element.value).toBe("10");
      hidden.mockReturnValue(false);
      document.dispatchEvent(new Event("visibilitychange"));
      await nextTick();
      expect(input.element.value).toBe("50");
    } finally {
      wrapper.unmount();
      hidden.mockRestore();
    }
  });

  it.each([true, false])("aligns visual motion with playback and releases both animations, showTimes=%s", async (showTimes) => {
    const playbackSession = session();
    playbackSession.update({ isPlaying: true, currentTime: 18, progress: 10 });
    const animations: Array<{ currentTime: number; cancel: ReturnType<typeof vi.fn> }> = [];
    const original = Object.getOwnPropertyDescriptor(HTMLElement.prototype, "animate");
    const animate = vi.fn(() => {
      const animation = { currentTime: 0, cancel: vi.fn() };
      animations.push(animation);
      return animation;
    });
    Object.defineProperty(HTMLElement.prototype, "animate", { configurable: true, value: animate });
    vi.useFakeTimers();
    const wrapper = mount(PlaybackProgress, {
      props: { showTimes },
      global: mountOptions(playbackSession, PlayerBar, vi.fn()),
    });
    try {
      const input = wrapper.get<HTMLInputElement>("input");
      expect(animate).toHaveBeenCalledTimes(2);
      expect(animations.map((animation) => animation.currentTime)).toEqual([18_000, 18_000]);
      expect(input.attributes("aria-valuetext")).toBe("0:18 / 3:00");

      playbackSession.update({ currentTime: 18.06, progress: 18.06 / 180 * 100 });
      await nextTick();
      expect(animate).toHaveBeenCalledTimes(2);
      expect(animations[0]!.currentTime).toBe(18_000);
      playbackSession.update({ currentTime: 20, progress: 20 / 180 * 100 });
      await nextTick();
      expect(animations[0]!.currentTime).toBeCloseTo(20_000);
      expect(animations[1]!.currentTime).toBeCloseTo(20_000);

      input.element.value = "75";
      await input.trigger("input");
      expect(animations.slice(0, 2).every((animation) => animation.cancel.mock.calls.length === 1)).toBe(true);
      expect(wrapper.get(".seek-fill").attributes("style")).toContain("scaleX(0.75)");
      expect(wrapper.get(".seek-thumb").attributes("style")).toContain("translateX(75%)");
      expect(playbackSession.state().currentTime).toBe(20);
      await input.trigger("change");
      expect(playbackSession.state().currentTime).toBe(135);
      expect(animations[2]!.currentTime).toBe(135_000);

      playbackSession.update({ isPlaying: false });
      await nextTick();
      expect(animations[2]!.cancel).toHaveBeenCalledOnce();
      expect(animations[3]!.cancel).toHaveBeenCalledOnce();
      playbackSession.update({ isPlaying: true });
      await nextTick();
      expect(animate).toHaveBeenCalledTimes(6);
      vi.advanceTimersByTime(300);
      expect(animations[4]!.cancel).toHaveBeenCalledOnce();
      expect(animations[5]!.cancel).toHaveBeenCalledOnce();
      playbackSession.update({ currentTime: 144, progress: 80 });
      await nextTick();
      expect(animate).toHaveBeenCalledTimes(8);
      wrapper.unmount();
      expect(animations.every((animation) => animation.cancel.mock.calls.length === 1)).toBe(true);
    } finally {
      if (wrapper.exists()) wrapper.unmount();
      vi.useRealTimers();
      if (original) Object.defineProperty(HTMLElement.prototype, "animate", original);
      else Reflect.deleteProperty(HTMLElement.prototype, "animate");
    }
  });

  it("clears a drag preview at a track boundary and ignores its late commit", async () => {
    const playbackSession = session();
    const wrapper = mount(PlaybackProgress, {
      global: mountOptions(playbackSession, PlayerBar, vi.fn()),
    });
    try {
      const input = wrapper.get<HTMLInputElement>("input");
      input.element.value = "70";
      await input.trigger("input");
      playbackSession.update({
        queue: [{ ...track(), id: "replacement" }],
        positionDiscontinuityVersion: 1,
        currentTime: 9,
        progress: 5,
      });
      await nextTick();
      expect(input.element.value).toBe("5");
      expect(wrapper.get(".seek-thumb").attributes("style")).toContain("translateX(5%)");
      await input.trigger("change");
      expect(playbackSession.state().positionDiscontinuityVersion).toBe(1);
    } finally {
      wrapper.unmount();
    }
  });

  it("updates the native range without rerendering between elapsed seconds", async () => {
    const playbackSession = session();
    playbackSession.update({ currentTime: 18, progress: 10 });
    const updates = vi.fn();
    const wrapper = mount(defineComponent({ setup: () => () => h(PlaybackProgress) }), {
      global: mountOptions(playbackSession, PlaybackProgress, updates),
    });
    try {
      const input = wrapper.get<HTMLInputElement>("input");
      playbackSession.update({ currentTime: 18.36, progress: 10.2 });
      await nextTick();
      expect(input.element.value).toBe("10.2");
      expect(input.element.style.getPropertyValue("--range-progress")).toBe("");
      expect(updates).not.toHaveBeenCalled();

      playbackSession.update({ currentTime: 19.8, progress: 11 });
      await nextTick();
      expect(input.attributes("aria-valuetext")).toBe("0:19 / 3:00");
      expect(updates).toHaveBeenCalledOnce();
    } finally {
      wrapper.unmount();
    }
  });

  it("updates the progress control without rerendering the full player bar", async () => {
    const playbackSession = session();
    const playerBarUpdates = vi.fn();
    const wrapper = mount(PlayerBar, {
      global: mountOptions(playbackSession, PlayerBar, playerBarUpdates),
    });

    playbackSession.update({ currentTime: 90, progress: 50 });
    await nextTick();

    expect(wrapper.get(".progress-row input").element.value).toBe("50");
    expect(playerBarUpdates).not.toHaveBeenCalled();

    await wrapper.get(".progress-row input").setValue("75");
    expect(playbackSession.state().currentTime).toBe(135);
    expect(wrapper.get(".now-playing").find(".progress-row").exists()).toBe(false);
    expect(usePlayerStore().lyricsOpen).toBe(false);
    await wrapper.get(".now-playing").trigger("click");
    expect(usePlayerStore().lyricsOpen).toBe(true);
    await wrapper.get(".now-playing").trigger("click");
    expect(usePlayerStore().lyricsOpen).toBe(false);
    wrapper.unmount();
  });

  it("selects a mode directly and returns keyboard focus to its trigger", async () => {
    const playbackSession = session();
    const wrapper = mount(PlayerBar, {
      attachTo: document.body,
      global: mountOptions(playbackSession, PlayerBar, vi.fn()),
    });
    try {
      const trigger = wrapper.get(".mode-menu > button");
      expect(wrapper.find('[role="menu"]').exists()).toBe(false);
      await trigger.trigger("click");
      await nextTick();
      const options = wrapper.findAll('[role="menuitemradio"]');
      expect(options.map(item => item.text())).toEqual(["列表循环", "单曲循环", "随机播放"]);
      expect(document.activeElement).toBe(options[0]!.element);
      await options[0]!.trigger("keydown", { key: "End" });
      expect(document.activeElement).toBe(options[2]!.element);
      await options[2]!.trigger("click");
      expect(usePlayerStore().playMode).toBe("shuffle");
      expect(trigger.attributes("aria-expanded")).toBe("false");
      expect(document.activeElement).toBe(trigger.element);
      await trigger.trigger("click");
      await nextTick();
      expect(wrapper.get('[role="menuitemradio"][aria-checked="true"]').text()).toBe("随机播放");
      await wrapper.get('[role="menu"]').trigger("keydown", { key: "Escape" });
      expect(trigger.attributes("aria-expanded")).toBe("false");
      expect(usePlayerStore().playMode).toBe("shuffle");
    } finally {
      wrapper.unmount();
    }
  });

  it("opens volume on hover or keyboard focus and restores the last audible level", async () => {
    const playbackSession = session();
    const wrapper = mount(PlayerBar, {
      attachTo: document.body,
      global: mountOptions(playbackSession, PlayerBar, vi.fn()),
    });
    try {
      const volume = wrapper.get(".player-volume");
      const button = volume.get<HTMLButtonElement>("button");
      expect(volume.find("input").exists()).toBe(false);
      await volume.trigger("pointerenter");
      await volume.get("input").setValue("34");
      await button.trigger("click");
      expect(playbackSession.state().volume).toBe(0);
      await button.trigger("click");
      expect(playbackSession.state().volume).toBe(34);
      await volume.trigger("pointerleave");
      expect(volume.find("input").exists()).toBe(false);
      button.element.focus();
      await nextTick();
      await volume.get("input").trigger("keydown", { key: "Escape" });
      expect(volume.find("input").exists()).toBe(false);
      expect(document.activeElement).toBe(button.element);
    } finally {
      wrapper.unmount();
    }
  });

  it("projects mini mode from the window controller and closes overlays only after entry succeeds", async () => {
    const playbackSession = session();
    let finishEntry!: () => void;
    const entering = new Promise<void>((resolve) => { finishEntry = resolve; });
    const wrapper = mount(PlayerBar, { global: mountOptions(playbackSession, PlayerBar, vi.fn(), entering) });
    const player = usePlayerStore();
    const windowControls = useDesktopWindowStore();
    player.queueOpen = true;
    await wrapper.get(".extras-menu > button").trigger("click");
    const miniButton = wrapper.get('button[aria-label="迷你播放器"]');

    await miniButton.trigger("click");
    expect(windowControls.miniMode).toBe(false);
    expect(player.queueOpen).toBe(true);
    finishEntry();
    await flushPromises();

    expect(windowControls.miniMode).toBe(true);
    expect(player.queueOpen).toBe(false);
    wrapper.unmount();
  });

  it("updates the compact progress control without rerendering the mini player", async () => {
    const playbackSession = session();
    const miniPlayerUpdates = vi.fn();
    const wrapper = mount(MiniPlayer, {
      global: mountOptions(playbackSession, MiniPlayer, miniPlayerUpdates),
    });

    playbackSession.update({ currentTime: 36, progress: 20 });
    await nextTick();

    expect(wrapper.get(".mini-track-copy input").element.value).toBe("20");
    expect(miniPlayerUpdates).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it("keeps the same transport controls on the lyrics page and isolates progress ticks", async () => {
    const playbackSession = session();
    const lyricControlUpdates = vi.fn();
    const wrapper = mount(PlayerBar, {
      global: mountOptions(playbackSession, PlayerBar, lyricControlUpdates),
    });

    const playButton = wrapper.get(".play-button").element;
    const seek = wrapper.get(".progress-row input").element;
    await wrapper.get(".now-playing").trigger("click");
    expect(usePlayerStore().lyricsOpen).toBe(true);
    lyricControlUpdates.mockClear();
    playbackSession.update({ currentTime: 54, progress: 30 });
    await nextTick();

    expect(wrapper.get(".progress-row input").element.value).toBe("30");
    expect(lyricControlUpdates).not.toHaveBeenCalled();
    expect(wrapper.get(".play-button").element).toBe(playButton);
    expect(wrapper.get(".progress-row input").element).toBe(seek);
    expect(wrapper.get(".transport-buttons").findAll("button")).toHaveLength(3);
    wrapper.unmount();
  });
});

function session(): FakePlaybackSession {
  return new FakePlaybackSession({
    state: {
      queue: [track()],
      currentIndex: 0,
      duration: 180,
    },
  });
}

function mountOptions(
  playbackSession: FakePlaybackSession,
  component: unknown,
  updated: ReturnType<typeof vi.fn>,
  miniModeTransition: Promise<void> = Promise.resolve(),
) {
  return {
    plugins: [createPinia()],
    provide: {
      [applicationServicesKey as symbol]: services(playbackSession, miniModeTransition),
    },
    stubs: {
      GlassSurface: true,
      ArtworkImage: { template: "<div class=\"artwork-image\" />" },
    },
    mixins: [{
      updated() {
        if ((this as unknown as { $: { type: unknown } }).$.type === component) updated();
      },
    }],
  };
}

function services(playbackSession: FakePlaybackSession, miniModeTransition: Promise<void>): ApplicationServices {
  const desktopLyricsState = {
    visible: false,
    actuallyVisible: false,
    locked: false,
    hiddenForFullscreen: false,
    fullscreenBehavior: "show" as const,
    fontScale: 1,
    textColor: "#ffffff",
    highlightColor: "#ffffff",
  };
  let desktopWindowState = { maximized: false, fullscreen: false, miniMode: false };
  const windowListeners = new Set<(state: typeof desktopWindowState) => void>();
  return {
    playbackSession,
    desktopLyricsController: {
      state: () => desktopLyricsState,
      subscribe: (listener: (state: typeof desktopLyricsState) => void) => {
        listener(desktopLyricsState);
        return () => undefined;
      },
      dispose: () => undefined,
      toggleVisible: () => undefined,
    },
    desktopWindowController: {
      state: () => desktopWindowState,
      subscribe: (listener: (state: typeof desktopWindowState) => void) => {
        windowListeners.add(listener);
        listener(desktopWindowState);
        return () => windowListeners.delete(listener);
      },
      setMiniMode: async (enabled: boolean, canEnable?: () => boolean) => {
        await miniModeTransition;
        if (enabled && canEnable && !canEnable()) return;
        desktopWindowState = { ...desktopWindowState, miniMode: enabled };
        for (const listener of windowListeners) listener(desktopWindowState);
      },
      minimize: async () => undefined,
      toggleMaximize: async () => undefined,
      toggleFullscreen: async () => undefined,
      close: async () => undefined,
    },
  } as unknown as ApplicationServices;
}

function track(): Track {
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
    publishedAt: "2026-08-02T00:00:00.000Z",
  };
}
