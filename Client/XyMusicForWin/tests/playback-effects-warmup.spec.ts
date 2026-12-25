import { mount } from "@vue/test-utils";
import { nextTick, reactive } from "vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import PlaybackEffectsWarmup from "../src/presentation/components/PlaybackEffectsWarmup.vue";

const fixture = vi.hoisted(() => ({ lyricsOpen: false, currentTrack: { title: "Track", coverUrl: "" } }));
vi.mock("../src/presentation/stores/playerStore", () => ({ usePlayerStore: () => reactive(fixture) }));

const frames = new Map<number, () => void>();
let nextHandle = 0;

function enqueueFrame(task: () => void): number {
  frames.set(++nextHandle, task);
  return nextHandle;
}

async function advanceFrames(count: number): Promise<void> {
  for (let i = 0; i < count; i++) {
    expect(frames.size).toBe(1);
    const [handle, task] = [...frames][0]!;
    frames.delete(handle);
    task();
    await nextTick();
  }
}

beforeEach(() => {
  vi.resetModules();
  fixture.lyricsOpen = false;
  vi.stubGlobal("matchMedia", () => ({ matches: false }));
  vi.stubGlobal("requestAnimationFrame", enqueueFrame);
  vi.stubGlobal("cancelAnimationFrame", (handle: number) => frames.delete(handle));
});

afterEach(() => {
  vi.unstubAllGlobals();
  frames.clear();
});

describe("playback effects warmup", () => {
  it("waits for visibility and the first paint, then releases a suspended sample", async () => {
    const hidden = vi.spyOn(document, "hidden", "get").mockReturnValue(true);
    const visibility = (value: boolean) => {
      hidden.mockReturnValue(value);
      document.dispatchEvent(new Event("visibilitychange"));
    };
    const wrapper = mount(PlaybackEffectsWarmup);
    try {
      expect(frames.size).toBe(0);
      visibility(false);
      visibility(false);
      await advanceFrames(1);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(false);
      await advanceFrames(1);
      expect(wrapper.get(".album-backdrop-layer").attributes("aria-hidden")).toBe("true");
      expect(wrapper.find(".playback-effects-panel .lyrics-scroll-frame").exists()).toBe(true);
      expect(wrapper.find(".lyrics-view, .lyrics-scroll, .lyric-line").exists()).toBe(false);
      await advanceFrames(1);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(true);
      visibility(true);
      await nextTick();
      expect(frames.size).toBe(0);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(false);
      expect(wrapper.emitted("prepared")).toBeUndefined();
      visibility(false);
      expect(frames.size).toBe(1);
    } finally {
      wrapper.unmount();
      visibility(false);
      hidden.mockRestore();
    }
    expect(frames.size).toBe(0);
  });

  it.each([0, 1, 2, 3])("cancels preparation on unmount after %i frames", async (elapsed) => {
    const wrapper = mount(PlaybackEffectsWarmup);
    await advanceFrames(elapsed);
    expect(frames.size).toBe(1);
    wrapper.unmount();
    expect(frames.size).toBe(0);
    expect(wrapper.emitted("prepared")).toBeUndefined();
  });

  it("leaves handoff frames alone and resumes once a cancelled handoff returns to the dock", async () => {
    const { default: PlaybackLayer } = await import("../src/presentation/components/PlaybackLayer.vue");
    const wrapper = mount(PlaybackLayer, {
      props: { theme: "dark", fullscreen: false, handoffOpening: true, colors: null },
      global: { stubs: { PlayerBar: true, LyricsView: true } },
    });
    try {
      expect(frames.size).toBe(0);
      await wrapper.setProps({ handoffOpening: false });
      await advanceFrames(2);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(true);
      await wrapper.setProps({ handoffOpening: true });
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(false);
      expect(frames.size).toBe(0);
    } finally {
      wrapper.unmount();
    }
  });

  it("does not schedule another paint after an early open already displayed the album backdrop", async () => {
    const { default: PlaybackLayer } = await import("../src/presentation/components/PlaybackLayer.vue");
    const player = reactive(fixture);
    const wrapper = mount(PlaybackLayer, {
      props: {
        theme: "dark", fullscreen: false, handoffOpening: false,
        colors: { base: "#123", start: "#456", center: "#234", end: "#345", highlight: "#567", glow: "#abc" },
      },
      global: { stubs: { PlayerBar: true, LyricsView: true } },
    });
    try {
      await advanceFrames(2);
      player.lyricsOpen = true;
      await nextTick();
      expect(frames.size).toBe(0);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(false);
      wrapper.getComponent({ name: "LyricsView" }).vm.$emit("update:opaque", true);
      player.lyricsOpen = false;
      await nextTick();
      expect(wrapper.emitted("update:opaque")).toEqual([[true]]);
      expect(frames.size).toBe(0);
    } finally {
      wrapper.unmount();
    }
  });

  it("starts before the dock entrance ends, yields to early opens and warms only once across remounts", async () => {
    const { default: PlaybackLayer } = await import("../src/presentation/components/PlaybackLayer.vue");
    const player = reactive(fixture);
    const mountLayer = () => mount(PlaybackLayer, {
      props: { theme: "light", colors: null, fullscreen: false, handoffOpening: false },
      global: { stubs: { PlayerBar: true, LyricsView: true } },
    });
    const wrapper = mountLayer();
    try {
      expect(frames.size).toBe(1);
      player.lyricsOpen = true;
      await nextTick();
      expect(frames.size).toBe(0);
      expect(wrapper.get(".playback-layer").classes()).toContain("expanded");
      player.lyricsOpen = false;
      await nextTick();
      await advanceFrames(3);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(true);
      await advanceFrames(1);
      await wrapper.get(".player-dock").trigger("animationend");
      expect(wrapper.findComponent({ name: "PlaybackEffectsWarmup" }).exists()).toBe(false);
      expect(frames.size).toBe(0);
    } finally {
      wrapper.unmount();
    }
    const restored = mountLayer();
    try {
      await restored.get(".player-dock").trigger("animationend");
      expect(frames.size).toBe(0);
    } finally {
      restored.unmount();
    }
  });
});
