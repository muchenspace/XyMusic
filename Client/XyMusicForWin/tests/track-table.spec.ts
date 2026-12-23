import { mount } from "@vue/test-utils";
import { nextTick, toRaw } from "vue";
import { describe, expect, it, vi } from "vitest";
import type { PlaylistEntry, Track } from "../src/domain/music";
import TrackTable from "../src/presentation/components/TrackTable.vue";

describe("track table", () => {
  it("bounds regular history rows from the first page and skips the playlist move transition", async () => {
    const tracks = Array.from({ length: 100 }, (_, index) => track(`track-${index}`, false));
    const wrapper = mount(TrackTable, { props: { tracks: tracks.slice(0, 50) } });
    try {
      expect(wrapper.find("transition-group-stub").exists()).toBe(false);
      expect(wrapper.findAll(".track-row-group .track-row").length).toBeLessThan(50);
      await wrapper.setProps({ tracks });
      await nextTick();
      expect(wrapper.get(".track-table").attributes("aria-rowcount")).toBe("101");
      expect(wrapper.findAll(".track-row-group .track-row").length).toBeLessThan(50);
    } finally {
      wrapper.unmount();
    }
  });

  it("keeps memoized rows responsive to current-track and favorite changes", async () => {
    const tracks = [track("track-1", false), track("track-2", false)];
    const wrapper = mount(TrackTable, { props: { tracks } });

    await wrapper.setProps({ currentId: "track-2" });
    const rows = wrapper.findAll(".track-row:not(.track-header)");
    expect(rows[0]?.classes()).not.toContain("current");
    expect(rows[1]?.classes()).toContain("current");
    expect(rows[1]!.get(".track-indicator").classes()).not.toContain("playing");
    await wrapper.setProps({ isPlaying: true });
    expect(rows[1]!.get(".track-indicator").classes()).toContain("playing");
    expect(rows[1]!.get(".track-copy small").text()).toBe("Artist");
    expect(rows[1]!.get(".track-album").text()).toBe("Album");

    tracks[0]!.liked = true;
    await wrapper.setProps({ tracks: [...tracks] });
    expect(wrapper.get('button[aria-pressed="true"]').exists()).toBe(true);

    const replacement = { ...tracks[0]! };
    await wrapper.setProps({ tracks: [replacement, tracks[1]!] });
    await wrapper.findAll(".track-row:not(.track-header)")[0]!.trigger("click");
    expect(toRaw(wrapper.emitted("play")?.at(-1)?.[0] as Track)).toBe(replacement);

    wrapper.unmount();
  });

  it("marks only one repeated track and distinguishes a playlist entry from playback elsewhere", async () => {
    const tracks = [track("song", false), track("song", false)];
    const entries = tracks.map((item, index) => playlistEntry(`entry-${index}`, index, item));
    const wrapper = mount(TrackTable, { props: { tracks, entries, currentId: "song", isPlaying: true } });
    const marked = () => wrapper.get('[aria-current="true"]');
    expect(wrapper.findAll(".track-indicator.playing")).toHaveLength(1);
    expect(marked().attributes("data-entry-id")).toBe("entry-0");
    await marked().trigger("click");
    expect(wrapper.emitted("play")?.[0]?.[1]).toBe(0);
    expect(wrapper.emitted("toggle")).toBeUndefined();

    await wrapper.setProps({ currentEntryId: "entry-1" });
    expect(wrapper.findAll(".track-indicator.playing")).toHaveLength(1);
    expect(marked().attributes("data-entry-id")).toBe("entry-1");
    await marked().trigger("keydown.enter");
    expect(wrapper.emitted("toggle")).toHaveLength(1);
    await wrapper.setProps({ currentId: undefined, currentEntryId: undefined, isPlaying: false });
    expect(wrapper.find(".track-indicator").exists()).toBe(false);
    wrapper.unmount();
  });

  it("coalesces rapid offset writes and commits the last sample even before the frame fires", async () => {
    const tracks = Array.from({ length: 1000 }, (_, index) => track(`t-${index}`, false));
    const entries = tracks.map((item, index) => playlistEntry(`e-${index}`, index, item));
    const wrapper = mount(TrackTable, { props: { tracks, entries } });
    await nextTick();
    const frames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => frames.push(callback));
    const cancel = vi.fn();
    vi.stubGlobal("cancelAnimationFrame", cancel);
    try {
      const handle = wrapper.findAll(".drag-handle")[0]!;
      const row = wrapper.get('[data-entry-id="e-0"]');
      const pointer = { pointerType: "mouse", button: 0, pointerId: 41 };
      await handle.trigger("pointerdown", { ...pointer, clientY: 0 });
      for (let i = 1; i <= 25; i++) await handle.trigger("pointermove", { ...pointer, clientY: i });
      expect(frames).toHaveLength(1);
      expect(row.attributes("style")).toContain("--track-drag-offset-y: 0px");
      frames[0]!(8);
      expect(row.attributes("style")).toContain("--track-drag-offset-y: 25px");
      await handle.trigger("pointermove", { ...pointer, clientY: 70 });
      await handle.trigger("pointerup", { ...pointer, clientY: 133 });
      expect(cancel).toHaveBeenCalledWith(2);
      expect(row.attributes("style")).toContain("--track-drag-offset-y: 5px");
      const order = wrapper.emitted("reorder")?.[0]?.[0] as string[];
      expect(order).toHaveLength(1000);
      expect(order.slice(0, 5)).toEqual(["e-1", "e-2", "e-0", "e-3", "e-4"]);
      expect(order[999]).toBe("e-999");
      frames[2]!(16);
      frames[1]!(24);
      expect(row.attributes("style")).toContain("--track-drag-offset-y: 0px");
    } finally {
      wrapper.unmount();
      vi.unstubAllGlobals();
    }
  });

  it("cancels a reversed drag and discards its pending frame on unmount", async () => {
    const tracks = [track("A", false), track("B", false), track("C", false)];
    const entries = tracks.map((item, index) => playlistEntry(item.id, index, item));
    const wrapper = mount(TrackTable, { props: { tracks, entries } });
    const frames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => frames.push(callback));
    const cancel = vi.fn();
    vi.stubGlobal("cancelAnimationFrame", cancel);
    try {
      const handle = wrapper.findAll(".drag-handle")[2]!;
      const pointer = { pointerType: "mouse", button: 0, pointerId: 21 };
      await handle.trigger("pointerdown", { ...pointer, clientY: 140 });
      await handle.trigger("pointermove", { ...pointer, clientY: 0 });
      await handle.trigger("pointermove", { ...pointer, clientY: 78 });
      expect(frames).toHaveLength(1);
      expect(wrapper.findAll(".track-main-title").map((title) => title.text())).toEqual(["A", "B", "C"]);
      frames[0]!(16);
      await nextTick();
      expect(wrapper.findAll(".track-main-title").map((title) => title.text())).toEqual(["A", "C", "B"]);
      await handle.trigger("pointermove", { ...pointer, clientY: 64 });
      await handle.trigger("pointercancel", pointer);
      expect(wrapper.emitted("reorder")).toBeUndefined();
      expect(wrapper.findAll(".track-main-title").map((title) => title.text())).toEqual(["A", "B", "C"]);
      wrapper.unmount();
      expect(cancel).toHaveBeenCalledWith(2);
      expect(cancel).toHaveBeenCalledWith(3);
      for (const frame of frames) frame(16);
      expect(document.documentElement.classList.contains("track-reordering")).toBe(false);
    } finally {
      if (wrapper.exists()) wrapper.unmount();
      vi.unstubAllGlobals();
    }
  });

  it("resets all pointer drag state before a second reorder", async () => {
    const tracks = [track("track-1", false), track("track-2", false), track("track-3", false)];
    const entries = tracks.map((item, index) => playlistEntry(`entry-${index + 1}`, index, item));
    const wrapper = mount(TrackTable, { props: { tracks, entries } });

    const firstHandle = wrapper.findAll(".drag-handle")[0]!;
    await firstHandle.trigger("pointerdown", { pointerType: "mouse", button: 0, pointerId: 1, clientY: 0 });
    await firstHandle.trigger("pointermove", { pointerType: "mouse", pointerId: 1, clientY: 140 });
    await firstHandle.trigger("pointerup", { pointerType: "mouse", pointerId: 1, clientY: 140 });
    await new Promise((resolve) => setTimeout(resolve, 220));

    const secondHandle = wrapper.findAll(".drag-handle")[0]!;
    await secondHandle.trigger("pointerdown", { pointerType: "mouse", button: 0, pointerId: 2, clientY: 140 });
    await secondHandle.trigger("pointermove", { pointerType: "mouse", pointerId: 2, clientY: 0 });
    await secondHandle.trigger("pointerup", { pointerType: "mouse", pointerId: 2, clientY: 0 });
    await new Promise((resolve) => setTimeout(resolve, 220));

    expect(wrapper.findAll(".track-row:not(.track-header)").every((row) => !row.classes("dragging"))).toBe(true);
    expect(wrapper.findAll(".track-row:not(.track-header)")[0]?.attributes("style") ?? "").not.toContain("--track-drag-offset-y");
    expect(wrapper.emitted("reorder")).toHaveLength(2);

    wrapper.unmount();
  });
  it("moves the original row with pointer capture and commits the animated visible order", async () => {
    const tracks = [track("track-1", false), track("track-2", false), track("track-3", false)];
    const entries = tracks.map((item, index) => playlistEntry(`entry-${index + 1}`, index, item));
    const wrapper = mount(TrackTable, { props: { tracks, entries } });
    const animate = vi.fn(() => ({ cancel: vi.fn(), effect: null }));
    const rects = vi.spyOn(HTMLElement.prototype, "getBoundingClientRect");
    const descriptor = Object.getOwnPropertyDescriptor(HTMLElement.prototype, "animate");
    Object.defineProperty(HTMLElement.prototype, "animate", { configurable: true, value: animate });
    const handle = wrapper.findAll(".drag-handle")[0]!;

    try {
      await wrapper.setProps({ currentEntryId: entries[0]!.id });
      expect(animate).not.toHaveBeenCalled();
      expect(rects).not.toHaveBeenCalled();
      await handle.trigger("pointerdown", { pointerType: "mouse", button: 0, pointerId: 1, clientY: 0 });
      await handle.trigger("pointermove", { pointerType: "mouse", pointerId: 1, clientY: 140 });
      await new Promise(requestAnimationFrame);
      await nextTick();

      expect(wrapper.findAll(".track-main-title").map((title) => title.text()))
        .toEqual(["track-2", "track-3", "track-1"]);
      expect(wrapper.findAll(".track-row:not(.track-header)")[2]!.classes()).toContain("dragging");
      expect(wrapper.findAll(".track-row:not(.track-header)")[2]!.attributes("style"))
        .toContain("--track-drag-offset-y");
      expect(animate).toHaveBeenCalledTimes(2);
      expect(animate).toHaveBeenCalledWith(
        { transform: ["translateY(64px)", "translateY(0)"] },
        { duration: 150, easing: "cubic-bezier(0.2, 0, 0, 1)" },
      );

      await handle.trigger("pointerup", { pointerType: "mouse", pointerId: 1, clientY: 140 });
      await new Promise((resolve) => setTimeout(resolve, 220));

      expect(wrapper.findAll(".track-row:not(.track-header)")[2]!.classes()).not.toContain("dragging");
      expect(wrapper.findAll(".track-row:not(.track-header)")[2]!.attributes("style") ?? "")
        .not.toContain("--track-drag-offset-y");
      expect(wrapper.emitted("reorder")).toEqual([[["entry-2", "entry-3", "entry-1"]]]);
      expect(wrapper.findAll(".track-main-title").map((title) => title.text()))
        .toEqual(["track-2", "track-3", "track-1"]);
    } finally {
      wrapper.unmount();
      rects.mockRestore();
      if (descriptor) Object.defineProperty(HTMLElement.prototype, "animate", descriptor);
      else Reflect.deleteProperty(HTMLElement.prototype, "animate");
    }
  });
});

function playlistEntry(id: string, position: number, item: Track): PlaylistEntry {
  return { id, position, track: item };
}

function track(id: string, liked: boolean): Track {
  return {
    id,
    title: id,
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    coverUrl: "",
    duration: 180,
    liked,
    publishedAt: "2024-01-01T00:00:00.000Z",
  };
}
