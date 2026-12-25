import { mount } from "@vue/test-utils";
import { nextTick, reactive } from "vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import PlaybackEffectsWarmup from "../src/presentation/components/PlaybackEffectsWarmup.vue";

const fixture = vi.hoisted(() => ({ lyricsOpen: false, currentTrack: { title: "Track", coverUrl: "" } }));
vi.mock("../src/presentation/stores/playerStore", () => ({ usePlayerStore: () => reactive(fixture) }));

const idle = new Map<number, () => void>();
const frames = new Map<number, () => void>();
let nextHandle = 0;

function enqueue(queue: Map<number, () => void>, task: () => void): number {
  queue.set(++nextHandle, task);
  return nextHandle;
}

async function advance(queue: Map<number, () => void>): Promise<void> {
  expect(queue.size).toBe(1);
  const [handle, task] = [...queue][0]!;
  queue.delete(handle);
  task();
  await nextTick();
}

beforeEach(() => {
  vi.resetModules();
  fixture.lyricsOpen = false;
  vi.stubGlobal("matchMedia", () => ({ matches: false }));
  vi.stubGlobal("requestIdleCallback", (task: () => void) => enqueue(idle, task));
  vi.stubGlobal("cancelIdleCallback", (handle: number) => idle.delete(handle));
  vi.stubGlobal("requestAnimationFrame", (task: () => void) => enqueue(frames, task));
  vi.stubGlobal("cancelAnimationFrame", (handle: number) => frames.delete(handle));
});

afterEach(() => {
  vi.unstubAllGlobals();
  idle.clear();
  frames.clear();
});

describe("playback effects warmup", () => {
  it("waits for the visible document, deduplicates idle work and releases a suspended sample", async () => {
    const hidden = vi.spyOn(document, "hidden", "get").mockReturnValue(true);
    const visibility = (value: boolean) => {
      hidden.mockReturnValue(value);
      document.dispatchEvent(new Event("visibilitychange"));
    };
    const wrapper = mount(PlaybackEffectsWarmup);
    try {
      expect(idle.size).toBe(0);
      visibility(false);
      visibility(false);
      await advance(idle);
      expect(wrapper.get(".album-backdrop-layer").attributes("aria-hidden")).toBe("true");
      await advance(frames);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(true);
      visibility(true);
      await nextTick();
      expect(frames.size).toBe(0);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(false);
      expect(wrapper.emitted("prepared")).toBeUndefined();
      visibility(false);
      expect(idle.size).toBe(1);
    } finally {
      wrapper.unmount();
    }
    visibility(false);
    hidden.mockRestore();
    expect(idle.size).toBe(0);
  });

  it("cancels a paint in progress when unmounted", async () => {
    const wrapper = mount(PlaybackEffectsWarmup);
    await advance(idle);
    expect(frames.size).toBe(1);
    wrapper.unmount();
    expect(frames.size).toBe(0);
    expect(wrapper.emitted("prepared")).toBeUndefined();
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
      player.lyricsOpen = true;
      await wrapper.get(".player-dock").trigger("animationend");
      expect(idle.size).toBe(0);
      wrapper.getComponent({ name: "LyricsView" }).vm.$emit("update:opaque", true);
      player.lyricsOpen = false;
      await nextTick();
      expect(wrapper.emitted("update:opaque")).toEqual([[true]]);
      expect(idle.size).toBe(0);
    } finally {
      wrapper.unmount();
    }
  });

  it("waits for the dock, yields to early opens and warms only once across remounts", async () => {
    const { default: PlaybackLayer } = await import("../src/presentation/components/PlaybackLayer.vue");
    const player = reactive(fixture);
    const mountLayer = () => mount(PlaybackLayer, {
      props: { theme: "light", colors: null, fullscreen: false, handoffOpening: false },
      global: { stubs: { PlayerBar: true, LyricsView: true } },
    });
    const wrapper = mountLayer();
    try {
      expect(idle.size).toBe(0);
      await wrapper.get(".player-dock").trigger("animationend");
      expect(idle.size).toBe(1);
      player.lyricsOpen = true;
      await nextTick();
      expect(idle.size).toBe(0);
      expect(wrapper.get(".playback-layer").classes()).toContain("expanded");
      player.lyricsOpen = false;
      await nextTick();
      await advance(idle);
      await advance(frames);
      expect(wrapper.find(".playback-effects-warmup").exists()).toBe(true);
      await advance(frames);
      expect(wrapper.findComponent({ name: "PlaybackEffectsWarmup" }).exists()).toBe(false);
      expect(frames.size).toBe(0);
    } finally {
      wrapper.unmount();
    }
    const restored = mountLayer();
    try {
      await restored.get(".player-dock").trigger("animationend");
      expect(idle.size).toBe(0);
    } finally {
      restored.unmount();
    }
  });
});
