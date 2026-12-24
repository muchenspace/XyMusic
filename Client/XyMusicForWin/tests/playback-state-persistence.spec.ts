import { describe, expect, it, vi } from "vitest";
import type { Diagnostics } from "../src/application/ports/Diagnostics";
import { QuotaExceededError } from "../src/application/ports/PlaybackStateRepository";
import type { TaskScheduler } from "../src/application/ports/TaskScheduler";
import type { PlaybackStateUseCases } from "../src/application/use-cases/PlaybackStateUseCases";
import { PlaybackStatePersistence } from "../src/application/services/PlaybackStatePersistence";

describe("playback state persistence", () => {
  it("saves only a checkpoint for a new occurrence in the same immutable queue", () => {
    const scheduler = new ManualTaskScheduler();
    const state = createPlaybackState();
    const persistence = new PlaybackStatePersistence(state.useCases, diagnostics(), scheduler, Date.now);
    persistence.restore("owner-1");
    const first = { ...snapshot(35), queue: [track("same"), track("other"), track("same")] };
    const next = { ...first, currentIndex: 2, position: 1 };
    for (const value of [first, next, next]) {
      persistence.scheduleSnapshot(() => value);
      scheduler.runDelayed();
      scheduler.runIdle();
    }
    expect(state.save).toHaveBeenCalledOnce();
    expect(state.checkpoint).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({
      currentIndex: 2, trackId: "same", position: 1, snapshotSavedAt: state.save.mock.calls[0]![0].savedAt,
    }));
    persistence.scheduleSnapshot(() => ({ ...next, repeatMode: "one" }));
    scheduler.runDelayed();
    scheduler.runIdle();
    expect(state.save).toHaveBeenCalledTimes(2);
    persistence.scheduleSnapshot(() => ({ ...next, repeatMode: "one", queue: [...next.queue, track("more")] }));
    scheduler.runDelayed();
    scheduler.runIdle();
    expect(state.save).toHaveBeenCalledTimes(3);
  });

  it("falls back to a full save if a selection checkpoint cannot be written", () => {
    const scheduler = new ManualTaskScheduler();
    const state = createPlaybackState();
    const persistence = new PlaybackStatePersistence(state.useCases, diagnostics(), scheduler, Date.now);
    persistence.restore("owner-1");
    const previous = { ...snapshot(5), queue: [track("first"), track("next")], savedAt: "2026-08-01T00:00:00Z" };
    persistence.setRestoredSnapshot(previous);
    state.checkpoint.mockImplementationOnce(() => { throw new Error("unavailable"); });
    const next = { ...previous, currentIndex: 1, position: 2 };
    persistence.scheduleSnapshot(() => next);
    persistence.flush(() => next, () => null);
    expect(state.checkpoint).toHaveBeenCalledOnce();
    expect(state.save).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ currentIndex: 1, position: 2 }));
  });

  it("coalesces snapshot work and persists the latest state only after idle time", () => {
    const scheduler = new ManualTaskScheduler();
    const state = createPlaybackState();
    const persistence = new PlaybackStatePersistence(state.useCases, diagnostics(), scheduler, Date.now);
    persistence.restore("owner-1");
    const first = snapshot(12);
    const latest = snapshot(48);

    persistence.scheduleSnapshot(() => first);
    persistence.scheduleSnapshot(() => latest);
    expect(state.save).not.toHaveBeenCalled();

    scheduler.runDelayed();
    expect(state.save).not.toHaveBeenCalled();
    scheduler.runIdle();

    expect(state.save).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({
      ownerKey: "owner-1",
      position: 48,
    }));
    expect(persistence.persistedPosition).toBe(48);
  });

  it("batches background appends with a bounded wait and promotes the final snapshot", () => {
    const scheduler = new ManualTaskScheduler();
    const state = createPlaybackState();
    const persistence = new PlaybackStatePersistence(state.useCases, diagnostics(), scheduler, Date.now);
    persistence.restore("owner-1");

    persistence.scheduleSnapshot(() => snapshot(12), "background");
    persistence.scheduleSnapshot(() => ({ ...snapshot(18), queue: [track("track-1"), track("track-2")] }), "background");
    expect(scheduler.delay).toHaveBeenCalledExactlyOnceWith(expect.any(Function), 5_000);
    scheduler.runDelayed();
    scheduler.runIdle();
    expect(state.save).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ position: 18, queue: [track("track-1"), track("track-2")] }));

    persistence.scheduleSnapshot(() => snapshot(30), "background");
    scheduler.runDelayed();
    persistence.prioritizePendingSnapshot();
    expect(scheduler.delay).toHaveBeenLastCalledWith(expect.any(Function), 500);
    scheduler.runIdle();
    expect(state.save).toHaveBeenCalledOnce();
    scheduler.runDelayed();
    scheduler.runIdle();
    expect(state.save).toHaveBeenCalledTimes(2);
    expect(state.save).toHaveBeenLastCalledWith(expect.objectContaining({ position: 30 }));
  });

  it("flushes a pending background queue immediately and cancels the scheduled write", () => {
    const scheduler = new ManualTaskScheduler();
    const state = createPlaybackState();
    const persistence = new PlaybackStatePersistence(state.useCases, diagnostics(), scheduler, Date.now);
    persistence.restore("owner-1");
    persistence.scheduleSnapshot(() => snapshot(15), "background");

    persistence.flush(() => snapshot(16), () => null);
    scheduler.runDelayed();
    scheduler.runIdle();

    expect(state.save).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ position: 16 }));
  });

  it("writes a checkpoint after a persisted snapshot and flushes pending state synchronously", () => {
    const scheduler = new ManualTaskScheduler();
    const state = createPlaybackState();
    const persistence = new PlaybackStatePersistence(state.useCases, diagnostics(), scheduler, Date.now);
    persistence.restore("owner-1");

    persistence.scheduleSnapshot(() => snapshot(10));
    scheduler.runDelayed();
    scheduler.runIdle();
    persistence.scheduleCheckpoint(() => ({ ownerKey: "owner-1", currentIndex: 0, trackId: "track-1", position: 28 }));
    scheduler.runDelayed();
    scheduler.runIdle();

    expect(state.checkpoint).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({
      position: 28,
      snapshotSavedAt: expect.any(String),
    }));

    persistence.scheduleSnapshot(() => snapshot(63));
    persistence.flush(() => snapshot(64), () => null);
    expect(state.save).toHaveBeenLastCalledWith(expect.objectContaining({ position: 64 }));
    scheduler.runDelayed();
    scheduler.runIdle();
    expect(state.save).toHaveBeenCalledTimes(2);
  });

  it("falls back to the current track when a quota error prevents saving a full queue", () => {
    const scheduler = new ManualTaskScheduler();
    const state = createPlaybackState();
    state.save.mockImplementationOnce(() => { throw new QuotaExceededError("full"); });
    const warn = vi.fn();
    const persistence = new PlaybackStatePersistence(state.useCases, diagnostics(warn), scheduler, Date.now);
    persistence.restore("owner-1");

    persistence.scheduleSnapshot(() => ({ ...snapshot(16), queue: [track("track-0"), track("track-1")], currentIndex: 1 }));
    scheduler.runDelayed();
    scheduler.runIdle();

    expect(state.save).toHaveBeenCalledTimes(2);
    expect(state.save).toHaveBeenLastCalledWith(expect.objectContaining({
      queue: [expect.objectContaining({ id: "track-1" })],
      currentIndex: 0,
    }));
    expect(warn).toHaveBeenCalledWith("playback-state", "Playback queue exceeded local storage quota; saved the current track only");
  });
});

function createPlaybackState() {
  const save = vi.fn();
  const checkpoint = vi.fn();
  return {
    save,
    checkpoint,
    useCases: {
      restore: vi.fn(() => null),
      save,
      checkpoint,
      clear: vi.fn(),
    } as unknown as PlaybackStateUseCases,
  };
}

function diagnostics(warn = vi.fn()): Diagnostics {
  return { info() {}, warn, error() {} };
}

function snapshot(position: number) {
  return {
    ownerKey: "owner-1",
    queue: [track("track-1")],
    currentIndex: 0,
    position,
    shuffled: false,
    repeatMode: "all" as const,
    source: null,
  };
}

function track(id: string) {
  return {
    id,
    title: id,
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    albumId: "album-1",
    coverUrl: "",
    duration: 180,
    liked: false,
    publishedAt: "2026-08-01T00:00:00.000Z",
  };
}

class ManualTaskScheduler implements TaskScheduler {
  private readonly delayed = new Set<() => void>();
  private readonly idle = new Set<() => void>();

  readonly delay = vi.fn((callback: () => void, _milliseconds: number): (() => void) => {
    this.delayed.add(callback);
    return () => this.delayed.delete(callback);
  });

  whenIdle(callback: () => void): () => void {
    this.idle.add(callback);
    return () => this.idle.delete(callback);
  }

  runDelayed(): void {
    const callbacks = [...this.delayed];
    this.delayed.clear();
    for (const callback of callbacks) callback();
  }

  runIdle(): void {
    const callbacks = [...this.idle];
    this.idle.clear();
    for (const callback of callbacks) callback();
  }
}
