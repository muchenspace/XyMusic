import { flushPromises, mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { nextTick } from "vue";
import { describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import type { Track } from "../src/domain/music";
import LyricsPlayerControls from "../src/presentation/components/LyricsPlayerControls.vue";
import MiniPlayer from "../src/presentation/components/MiniPlayer.vue";
import PlayerBar from "../src/presentation/components/PlayerBar.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useDesktopWindowStore } from "../src/presentation/stores/desktopWindowStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";

describe("playback progress rendering", () => {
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
    wrapper.unmount();
  });

  it("projects mini mode from the window controller and closes overlays only after entry succeeds", async () => {
    const playbackSession = session();
    let finishEntry!: () => void;
    const entering = new Promise<void>((resolve) => { finishEntry = resolve; });
    const wrapper = mount(PlayerBar, { global: mountOptions(playbackSession, PlayerBar, vi.fn(), entering) });
    const player = usePlayerStore();
    const windowControls = useDesktopWindowStore();
    player.queueOpen = true;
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

  it("keeps lyric-page transport controls outside progress ticks", async () => {
    const playbackSession = session();
    const lyricControlUpdates = vi.fn();
    const wrapper = mount(LyricsPlayerControls, {
      global: mountOptions(playbackSession, LyricsPlayerControls, lyricControlUpdates),
    });

    playbackSession.update({ currentTime: 54, progress: 30 });
    await nextTick();

    expect(wrapper.get(".lyrics-progress-row input").element.value).toBe("30");
    expect(lyricControlUpdates).not.toHaveBeenCalled();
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
