import { flushPromises, mount } from "@vue/test-utils";
import { createPinia, disposePinia } from "pinia";
import { nextTick } from "vue";
import { describe, expect, it, vi } from "vitest";
import { HttpMemoriesRepository } from "../src/infrastructure/repositories/HttpMemoriesRepository";
import type { ApiClient } from "../src/infrastructure/http/ApiClient";
import { calendarMonth, durationLabel, timestamp } from "../src/presentation/utils/memories";
import { MemoriesUseCases } from "../src/application/use-cases/MemoriesUseCases";
import type { Track } from "../src/domain/music";
import JournalDialog from "../src/presentation/components/JournalDialog.vue";
import MemoriesView from "../src/presentation/views/MemoriesView.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useJournalStore } from "../src/presentation/stores/journalStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";

function setup(request = vi.fn()) {
  const player = { state: vi.fn(), play: vi.fn(), seekTo: vi.fn(), toggle: vi.fn() };
  const repository = new HttpMemoriesRepository({ request } as unknown as ApiClient);
  return { player, memories: new MemoriesUseCases(repository, player, { next: () => "test-id" }) };
}

describe("private listening memories", () => {
  it("preserves leap days and local calendar boundaries", () => {
    const days = calendarMonth("2024-02-10");
    expect(days).toHaveLength(29);
    expect(days[0]).toMatchObject({ column: 4, date: "2024-02-01" });
    expect(days[28]?.date).toBe("2024-02-29");
    expect(durationLabel(3_720_000)).toEqual("1 小时 2 分");
    expect(durationLabel(0)).toBe("0 秒");
    expect(durationLabel(500)).toBe("不足 1 秒");
    expect(durationLabel(1000, true)).toBe("1 秒");
    expect(durationLabel(3_722_400, true)).toBe("1 小时 2 分 2 秒");
    expect(timestamp(72_100)).toEqual("1:12");
  });

  it("saves the selected timestamp and revision, and searches without losing unavailable songs", async () => {
    const request = vi.fn().mockResolvedValueOnce({ id: "note", body: "私密", version: 2 })
      .mockResolvedValueOnce({ items: [{ track: null, trackTitle: "Archived", body: "私密" }], nextCursor: "more" });
    const { memories } = setup(request);
    const draft = { id: "note", trackId: "song", body: "  私密 ", positionMs: 9000, version: 1 };
    await expect(memories.save(draft)).resolves.toMatchObject({ body: "私密", version: 2 });
    expect(request.mock.calls[0][0]).toBe("api/v1/library/journal/note");
    expect(JSON.parse(request.mock.calls[0][1].body)).toEqual({ trackId: "song", body: "私密", positionMs: 9000, version: 1 });
    const result = await memories.notes("日记", "a/b", new AbortController().signal);
    expect(request.mock.calls[1][0]).toContain("cursor=a%2Fb");
    expect(result.items[0]?.track).toBeNull();
    await expect(memories.save({ ...draft, body: "  " })).rejects.toThrow();
    await memories.remove(draft);
    expect(request.mock.calls[2][0]).toBe("api/v1/library/journal/note?version=1");
  });

  it("captures the opening time and seeks without reloading a paused selection", () => {
    const { memories, player } = setup();
    const track = { id: "t", title: "冬日" } as Track;
    const note = memories.newNote(track, 42.125);
    expect(note).toMatchObject({ id: "test-id", trackId: "t", positionMs: 42125 });
    player.state.mockReturnValue({ queue: [track], currentIndex: 0, isPlaying: false, loading: false });
    memories.replay(note.track, note.positionMs);
    expect(player.seekTo).toHaveBeenCalledWith(42.125);
    expect(player.toggle).toHaveBeenCalledOnce();
    expect(player.play).not.toHaveBeenCalled();
  });

  it("shares each song across report sections without sharing their listening totals", async () => {
    const song = { id: "song", title: "冬日", artists: [], durationMs: 1000 };
    const entry = { track: song, plays: 2, listenedMs: 2000 };
    const summary = { tracks: [entry], albums: [], artists: [] };
    const { memories } = setup(vi.fn().mockResolvedValue({
      days: [], month: summary, year: summary, allTime: summary, onThisDay: [entry],
      timeline: [{ ...entry, track: { ...song }, plays: 1, listenedMs: 1000 }],
    }));
    const get = () => memories.report("2026-12-01", "UTC", new AbortController().signal);
    const report = await get();
    expect(report.timeline[0].track).toBe(report.month.tracks[0].track);
    expect(report.timeline[0].track).toBe(report.onThisDay[0].track);
    expect(report.timeline[0]).toMatchObject({ plays: 1, listenedMs: 1000 });
    expect(report.onThisDay[0]).toMatchObject({ plays: 2, listenedMs: 2000 });
    expect((await get()).timeline[0].track).not.toBe(report.timeline[0].track);
  });

  it("shows one replayable row with the latest time, count and total for each timeline", async () => {
    const track = { id: "song", title: "冬日", artists: [], durationMs: 240_000 };
    const entry = { track, plays: 3, listenedMs: 520_000, at: "2026-12-28T10:58:24Z" };
    const summary = { tracks: [], albums: [], artists: [], plays: 3, trackCount: 1, listenedMs: 520_000 };
    const { memories, player } = setup(vi.fn().mockResolvedValue({
      days: [], month: summary, year: summary, allTime: summary, timeline: [entry],
      onThisDay: [{ ...entry, plays: 1, listenedMs: 1000, at: "2025-12-28T10:58:24Z" }],
    }));
    player.state.mockReturnValue({ queue: [], currentIndex: -1 });
    const pinia = createPinia();
    const view = mount(MemoriesView, {
      props: { view: "memories" },
      global: { plugins: [pinia], provide: { [applicationServicesKey as symbol]: {
        memories, playbackSession: new FakePlaybackSession(),
      } } },
    });
    try {
      await flushPromises();
      const rows = view.findAll(".timeline .song");
      expect(rows).toHaveLength(2);
      expect(rows[0].text()).toContain("1 次 · 共 1 秒");
      expect(rows[1].text()).toContain("最近播放");
      expect(rows[1].text()).toContain("3 次 · 共 8 分 40 秒");
      await rows[1].trigger("click");
      expect(player.play).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ id: "song" }));
    } finally {
      view.unmount();
      disposePinia(pinia);
    }
  });

  it("opens both editors without a request or a glass filter and saves just the current draft", async () => {
    const request = vi.fn().mockResolvedValue({ id: "test-id", trackId: "track", version: 1, body: "晚风" });
    const { memories } = setup(request);
    const pinia = createPinia();
    const editor = mount(JournalDialog, {
      attachTo: document.body,
      props: { backdrop: { style: { "--lyrics-backdrop-start": "#124578" }, drift: "running" } },
      global: { plugins: [pinia], provide: { [applicationServicesKey as symbol]: { memories } } },
    });
    const journal = useJournalStore(pinia);
    const saved = vi.fn();
    const unsubscribe = journal.onSaved(saved);
    const track = { id: "track", title: "夜行" } as Track;
    try {
      expect(editor.find("textarea").exists()).toBe(false);
      journal.write(track, 42, "player");
      await nextTick();
      expect(editor.get(".album-backdrop-layer").attributes("style")).toContain("#124578");
      expect(editor.get(".album-backdrop-layer").attributes("data-drift")).toBe("running");
      await editor.setProps({ backdrop: { style: { "--lyrics-backdrop-start": "#124578" }, drift: undefined } });
      expect(editor.get(".album-backdrop-layer").attributes("data-drift")).toBeUndefined();
      await editor.setProps({ backdrop: undefined });
      expect(editor.find(".album-backdrop-layer").exists()).toBe(false);
      expect(editor.get(".journal-surface").exists()).toBe(true);
      expect(editor.find(".glass-surface").exists()).toBe(false);
      await editor.get("textarea").trigger("keydown", { key: "Escape" });
      expect(journal.draft).toBeNull();
      await editor.setProps({ backdrop: { style: { "--lyrics-backdrop-start": "#124578" }, drift: "running" } });
      journal.write(track, 32);
      await nextTick();
      expect(editor.find(".album-backdrop-layer").exists()).toBe(false);
      expect(editor.find(".glass-surface").exists()).toBe(false);
      expect(editor.get("textarea").element.value).toBe("");
      await editor.get("textarea").setValue("晚风");
      expect(request).not.toHaveBeenCalled();
      await Promise.all([journal.save(), journal.save()]);
      expect(request).toHaveBeenCalledOnce();
      expect(saved).toHaveBeenCalledWith(expect.objectContaining({ track, body: "晚风", version: 1 }));
      expect(journal.draft).toBeNull();
    } finally {
      unsubscribe();
      editor.unmount();
      disposePinia(pinia);
    }
  });
});
