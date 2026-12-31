import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { nextTick } from "vue";
import { describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import type { Track } from "../src/domain/music";
import QueuePanel from "../src/presentation/components/QueuePanel.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";

describe("queue panel", () => {
  it("updates retained rows when removing a preceding queue entry", async () => {
    const first = track("first");
    const second = track("second");
    const third = track("third");
    const playbackSession = new FakePlaybackSession({ state: { queue: [first, second, third] } });
    const pinia = createPinia();
    const wrapper = mount(QueuePanel, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: { playbackSession } as unknown as ApplicationServices },
      },
    });
    const player = usePlayerStore();

    player.queueOpen = true;
    await settle();
    const survivingRow = wrapper.findAll(".queue-item")[1]?.element;
    playbackSession.update({ queue: [second, third], queueVersion: 1 });
    await settle();

    const rows = wrapper.findAll(".queue-item");
    expect(rows[0]?.element).toBe(survivingRow);
    expect(rows[0]?.attributes("aria-posinset")).toBe("1");
    expect(rows[0]?.attributes("aria-setsize")).toBe("2");

    await rows[0]!.get(".queue-item-main").trigger("click");
    await settle();
    expect(playbackSession.state().currentIndex).toBe(0);

    wrapper.unmount();
  });

  it("keeps keyboard navigation on the correct queue position outside the initial window", async () => {
    const queue = Array.from({ length: 180 }, (_, index) => track(String(index)));
    const playbackSession = new FakePlaybackSession({ state: { queue, currentIndex: 0 } });
    const pinia = createPinia();
    const wrapper = mount(QueuePanel, {
      attachTo: document.body,
      global: { plugins: [pinia], provide: { [applicationServicesKey as symbol]: { playbackSession } } },
    });
    try {
      usePlayerStore(pinia).queueOpen = true;
      await settle();
      const item = (index: number) => wrapper.get(`[aria-posinset="${index + 1}"] .queue-item-main`);
      await item(0).trigger("keydown", { key: "End" });
      await nextTick();
      expect(document.activeElement).toBe(item(179).element);
      expect(playbackSession.state().currentIndex).toBe(0);
      await item(179).trigger("click");
      await settle();
      expect(playbackSession.state().currentIndex).toBe(179);
    } finally {
      wrapper.unmount();
    }
  });

  it("animates only surviving queue rows and cancels motion when closing", async () => {
    const first = track("first");
    const second = track("second");
    const third = track("third");
    const playbackSession = new FakePlaybackSession({ state: { queue: [first, second, third] } });
    const pinia = createPinia();
    const wrapper = mount(QueuePanel, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: { playbackSession } },
      },
    });
    try {
      const player = usePlayerStore(pinia);
      player.queueOpen = true;
      await settle();
      const cancel = vi.fn();
      const animate = vi.fn(() => ({ cancel }));
      for (const row of wrapper.findAll(".queue-item")) {
        Object.defineProperty(row.element, "animate", { value: animate });
      }
      playbackSession.update({ queue: [first, third], queueVersion: 1 });
      await settle();
      expect(animate).toHaveBeenCalledExactlyOnceWith(
        { transform: ["translateY(62px)", "translateY(0)"] },
        expect.objectContaining({ duration: 150 }),
      );
      player.queueOpen = false;
      await settle();
      expect(cancel).toHaveBeenCalledOnce();
    } finally {
      wrapper.unmount();
    }
  });

  it("keeps repeated entries independently playable after a preceding entry is removed", async () => {
    const first = track("first");
    const repeated = track("repeated");
    const repeatedAgain = track("repeated");
    const last = track("last");
    const playbackSession = new FakePlaybackSession({ state: { queue: [first, repeated, repeatedAgain, last] } });
    const pinia = createPinia();
    const wrapper = mount(QueuePanel, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: { playbackSession } as unknown as ApplicationServices },
      },
    });
    const player = usePlayerStore();

    player.queueOpen = true;
    await settle();
    playbackSession.update({ queue: [repeated, repeatedAgain, last], queueVersion: 1 });
    await settle();

    const rows = wrapper.findAll(".queue-item");
    await rows[1]!.get(".queue-item-main").trigger("click");
    await settle();

    expect(playbackSession.state().currentIndex).toBe(1);
    wrapper.unmount();
  });

  it("does not rerender the queue shell for audio progress snapshots", async () => {
    const playbackSession = new FakePlaybackSession({ state: { queue: [track("first")], currentIndex: 0, duration: 180 } });
    const pinia = createPinia();
    const updates = vi.fn();
    const wrapper = mount(QueuePanel, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: { playbackSession } as unknown as ApplicationServices },
        mixins: [{
          updated() {
            if ((this as unknown as { $: { type: unknown } }).$.type === QueuePanel) updates();
          },
        }],
      },
    });
    const player = usePlayerStore();

    player.queueOpen = true;
    await settle();
    updates.mockClear();
    playbackSession.update({ currentTime: 60, progress: 100 / 3 });
    await settle();

    expect(updates).not.toHaveBeenCalled();
    expect(wrapper.get('.queue-item[aria-current="true"] .track-indicator').attributes("aria-label")).toBe("当前歌曲");
    playbackSession.update({ isPlaying: true });
    await settle();
    expect(wrapper.get(".track-indicator.playing").attributes("aria-label")).toBe("正在播放");
    expect(wrapper.find(".queue-remove").exists()).toBe(false);
    wrapper.unmount();
  });

  it("keeps only the current track without clearing active playback when clicking '仅保留当前歌曲'", async () => {
    const first = track("first");
    const second = track("second");
    const third = track("third");
    const playbackSession = new FakePlaybackSession({
      state: { queue: [first, second, third], currentIndex: 1, isPlaying: true, currentTime: 48, duration: 180 },
    });
    const keepCurrentTrack = vi.spyOn(playbackSession, "keepCurrentTrack");
    const clearQueue = vi.spyOn(playbackSession, "clearQueue");
    const pinia = createPinia();
    const wrapper = mount(QueuePanel, {
      global: {
        plugins: [pinia],
        provide: { [applicationServicesKey as symbol]: { playbackSession } as unknown as ApplicationServices },
      },
    });
    const player = usePlayerStore();

    player.queueOpen = true;
    await settle();

    const keepButton = wrapper.get('button[aria-label="仅保留当前歌曲"]');
    expect(keepButton.attributes("disabled")).toBeUndefined();

    await keepButton.trigger("click");
    await settle();

    expect(keepCurrentTrack).toHaveBeenCalledOnce();
    expect(clearQueue).not.toHaveBeenCalled();
    expect(playbackSession.state()).toMatchObject({
      currentIndex: 0,
      isPlaying: true,
      currentTime: 48,
    });
    expect(playbackSession.state().queue.map((item) => item.id)).toEqual(["second"]);
    expect(wrapper.findAll(".queue-item")).toHaveLength(1);
    expect(keepButton.attributes("disabled")).toBeDefined();

    wrapper.unmount();
  });
});

async function settle(): Promise<void> {
  await nextTick();
  await nextTick();
  await nextTick();
}

function track(id: string): Track {
  return {
    id,
    title: id,
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    coverUrl: "",
    duration: 180,
    liked: false,
    publishedAt: "2024-01-01T00:00:00.000Z",
  };
}
