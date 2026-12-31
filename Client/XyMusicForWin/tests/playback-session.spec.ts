import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { presentFailure } from "../src/presentation/utils/errorMessage";
import { describe, expect, it, vi } from "vitest";
import type { AudioPlayer, AudioSnapshot } from "../src/application/ports/AudioPlayer";
import type { Diagnostics } from "../src/application/ports/Diagnostics";
import type { Notifier } from "../src/application/ports/Notifier";
import type { PageLifecycle } from "../src/application/ports/PageLifecycle";
import type { SessionIdGenerator } from "../src/application/ports/SessionIdGenerator";
import type { TaskScheduler } from "../src/application/ports/TaskScheduler";
import type { PlaybackGrant, Track } from "../src/domain/music";
import type { PersistedPlaybackState } from "../src/domain/playbackState";
import { derivePlayMode } from "../src/application/playbackMode";
import type { CatalogUseCases } from "../src/application/use-cases/CatalogUseCases";
import type { PlaylistUseCases } from "../src/application/use-cases/PlaylistUseCases";
import { PlaybackUseCases } from "../src/application/use-cases/PlaybackUseCases";
import type { PlaybackRepository } from "../src/application/ports/PlaybackRepository";
import { QueueLoadingUseCases } from "../src/application/use-cases/QueueLoadingUseCases";
import type { PlaybackGrantCache } from "../src/application/services/PlaybackGrantCache";
import type { PlaybackDesktopIntegration } from "../src/application/services/PlaybackDesktopIntegration";
import type { PlaybackPreferences } from "../src/application/services/PlaybackPreferences";
import type { PlaybackStatePersistence } from "../src/application/services/PlaybackStatePersistence";
import { PlaybackSession } from "../src/application/services/PlaybackSession";
import { ApiError } from "../src/infrastructure/http/ApiError";

describe("playback session", () => {
  it("records the active song before clearing its queue, even before the first periodic update", async () => {
    const { session, audio, record } = createHarness();
    await session.play(track("one"));
    audio.listenedMs = 5200;
    audio.setPlaybackPosition(5.2);
    session.clearQueue();
    session.dispose();
    expect(record.mock.calls).toEqual([
      ["one", "session-2", 0, "STARTED", 0],
      ["one", "session-2", 5200, "PAUSED", 5200],
    ]);
  });

  it("waits for pending history and flushes the last sample once on exit", async () => {
    const { session, audio, record, lifecycle } = createHarness();
    const pending = deferred<void>();
    record.mockReturnValueOnce(pending.promise);
    await session.play(track("one"));
    audio.listenedMs = 2600;
    audio.setPlaybackPosition(2.6);
    const done = vi.fn();
    const exit = lifecycle.emitPageHide().then(done);
    await vi.waitFor(() => expect(audio.pause).toHaveBeenCalledOnce());
    await new Promise<void>(resolve => setTimeout(resolve, 0));
    expect(done).not.toHaveBeenCalled();
    expect(record).toHaveBeenLastCalledWith("one", "session-2", 2600, "PAUSED", 2600);
    pending.resolve();
    await exit;
    session.dispose();
    expect(done).toHaveBeenCalledOnce();
    expect(record).toHaveBeenCalledTimes(2);
  });

  it("cancels a pending load on exit without recording a song that never played", async () => {
    const { session, audio, record, lifecycle } = createHarness();
    const loading = deferred<void>();
    audio.setLoadResult(loading.promise);
    const start = session.play(track("one"));
    await waitForLoad(audio);
    await lifecycle.emitPageHide();
    loading.resolve();
    await start;
    expect(session.state()).toMatchObject({ isPlaying: false, loading: false });
    expect(audio.play).not.toHaveBeenCalled();
    expect(record).not.toHaveBeenCalled();
    session.dispose();
  });

  it("keeps preloaded track durations separate and does not write a second pause on exit", async () => {
    const audio = new PrefetchAudioPlayer();
    const { session, record, lifecycle } = createHarness({ audio });
    await session.playFromIndex([track("one"), track("two")], 0);
    await vi.waitFor(() => expect(audio.preparedUrl).toContain("two.mp3"));
    audio.listenedMs = 5500;
    audio.setPlaybackPosition(5.5);
    await session.next();
    expect(audio.activatePreloaded).toHaveBeenCalledOnce();
    audio.listenedMs = 7100;
    audio.setPlaybackPosition(1.6);
    await session.toggle();
    await lifecycle.emitPageHide();
    session.dispose();
    expect(record.mock.calls.map(([id, , , event, ms]) => [id, event, ms])).toEqual([
      ["one", "STARTED", 0], ["one", "PAUSED", 5500],
      ["two", "STARTED", 0], ["two", "PAUSED", 1600],
    ]);
  });

  it("reports play time independently of seeks, pauses and repeat sessions", async () => {
    const { session, audio, record } = createHarness();
    await session.play(track("one"));
    audio.listenedMs = 500;
    session.seekTo(120);
    audio.listenedMs = 1500;
    await session.toggle();
    await session.toggle();
    audio.listenedMs = 3100;
    await session.playAt(0);
    audio.listenedMs = 3500;
    session.dispose();
    const events = record.mock.calls;
    expect(events.map(([, , , event, ms]) => [event, ms])).toEqual([
      ["STARTED", 0], ["PROGRESS", 500], ["PAUSED", 1500], ["STARTED", 1500],
      ["PAUSED", 3100], ["STARTED", 0], ["PAUSED", 400],
    ]);
    expect(new Set(events.slice(0, 5).map(([, id]) => id)).size).toBe(1);
    expect(events[5][1]).not.toBe(events[0][1]);
  });

  it("reports failed history writes without interrupting playback", async () => {
    const { session, record, log } = createHarness();
    record.mockRejectedValueOnce(new Error("历史记录写入失败"));
    await session.play(track("one"));
    expect(log.warn).toHaveBeenCalledWith("playback-history", expect.stringContaining("历史记录写入失败"));
    expect(session.state().isPlaying).toBe(true);
    session.dispose();
  });

  it.each([403, 404, 429])("does not repeatedly request a rejected grant (%i)", async (status) => {
    const { session, audio, grants } = createHarness();
    grants.get.mockRejectedValue(new ApiError("不可用", status));
    await session.play(track("unavailable"));
    expect(grants.get).toHaveBeenCalledOnce();
    expect(audio.load).not.toHaveBeenCalled();
    expect(session.state()).toMatchObject({ loading: false, isPlaying: false, error: "不可用" });
    session.dispose();
  });

  it("recovers from a transient grant failure", async () => {
    const { session, audio, grants } = createHarness();
    grants.get.mockRejectedValueOnce(new ApiError("稍后重试", 503));
    await session.play(track("available"));
    expect(audio.play).toHaveBeenCalledOnce();
    expect(session.state()).toMatchObject({ isPlaying: true, error: "" });
    session.dispose();
  });

  it("does not rewrite the queue for preference updates that leave its contents unchanged", () => {
    const { session, persistence } = createHarness();
    session.setCrossfadeSeconds(3);
    session.setPlayMode("repeat-all");
    expect(persistence.scheduleSnapshot).not.toHaveBeenCalled();
    session.dispose();
  });
  it("restores a remote occurrence silently without loading audio or publishing the restoration", async () => {
    const { session, audio, persistence } = createHarness();
    const checkpoint = vi.fn();
    session.onCheckpoint(checkpoint);
    const tracks = [track("first"), track("other"), track("first")];
    const snapshot = { tracks, currentIndex: 2, positionMs: 84_333, state: "PAUSED" as const, pauseId: "remote" };
    await expect(session.applyHandoff(snapshot, false)).resolves.toBe(true);
    expect(session.state()).toMatchObject({ queue: tracks, currentIndex: 2, currentTime: 84.333, isPlaying: false });
    expect(session.state().queue[0]).not.toBe(session.state().queue[2]);
    expect(persistence.flush).toHaveBeenCalledOnce();
    expect(checkpoint).not.toHaveBeenCalled();
    expect(audio.load).not.toHaveBeenCalled();
    expect(audio.play).not.toHaveBeenCalled();
    await session.toggle();
    expect(audio.seek).toHaveBeenCalledWith(84.333);
    expect(audio.seek.mock.invocationCallOrder[0]).toBeLessThan(audio.play.mock.invocationCallOrder[0]!);
    expect(checkpoint).toHaveBeenCalledOnce();
    expect(checkpoint).toHaveBeenLastCalledWith({ ...snapshot, state: "PLAYING", pauseId: undefined });
    await expect(session.applyHandoff({ ...snapshot, currentIndex: 1 }, false)).resolves.toBe(false);
    await expect(session.applyHandoff({ ...snapshot, currentIndex: 1 }, true)).resolves.toBe(false);
    expect(session.state().currentIndex).toBe(2);
    session.dispose();
  });

  it("starts the accepted handoff at its millisecond position and publishes real changes only", async () => {
    const { session, audio } = createHarness();
    const checkpoint = vi.fn();
    const unsubscribe = session.onCheckpoint(checkpoint);
    const snapshot = { tracks: [track("first"), track("next")], currentIndex: 0, positionMs: 31_500, state: "PLAYING" as const };
    await expect(session.applyHandoff(snapshot, true)).resolves.toBe(false);
    await expect(session.applyHandoff({ ...snapshot, state: "PAUSED", pauseId: "remote" }, true)).resolves.toBe(true);
    expect(audio.seek).toHaveBeenCalledWith(31.5);
    expect(session.state()).toMatchObject({ currentTime: 31.5, isPlaying: true });
    expect(checkpoint).toHaveBeenLastCalledWith(snapshot);
    audio.setPlaybackPosition(51);
    expect(checkpoint).toHaveBeenLastCalledWith({ ...snapshot, positionMs: 51_000 });
    checkpoint.mockClear();
    session.seekTo(120.5);
    expect(checkpoint).toHaveBeenCalledOnce();
    expect(checkpoint).toHaveBeenCalledWith({ ...snapshot, positionMs: 120_500 });
    session.seekTo(9.25);
    expect(checkpoint).toHaveBeenLastCalledWith({ ...snapshot, positionMs: 9_250 });
    checkpoint.mockClear();
    await session.toggle();
    expect(checkpoint).toHaveBeenCalledOnce();
    const pauseId = checkpoint.mock.calls[0]![0].pauseId;
    expect(pauseId).toBeTruthy();
    const paused = { ...snapshot, positionMs: 9_250, state: "PAUSED", pauseId };
    expect(checkpoint).toHaveBeenCalledWith(paused);
    session.keepCurrentTrack();
    expect(checkpoint).toHaveBeenLastCalledWith({ ...paused, tracks: [track("first")] });
    unsubscribe();
    checkpoint.mockClear();
    session.seekTo(12);
    expect(checkpoint).not.toHaveBeenCalled();
    session.dispose();
  });

  it("restores the persisted playback mode even without a resumable queue", () => {
    const harness = createHarness({
      restore: () => ({
        ownerKey: "owner-1",
        queue: [],
        currentIndex: -1,
        position: 0,
        shuffled: true,
        repeatMode: "one" as const,
        source: null,
        savedAt: new Date(0).toISOString(),
      }),
    });

    expect(harness.session.restoreState("owner-1")).toBe(false);
    expect(harness.session.state()).toMatchObject({
      shuffled: true,
      repeatMode: "one",
      queue: [],
      currentIndex: -1,
    });

    harness.session.dispose();
  });

  it("publishes a queue revision synchronously before asynchronous playback begins", async () => {
    const harness = createHarness();
    const tracks = [track("one"), track("two")];

    const started = harness.session.startQueue(tracks, 0);

    expect(started?.revision).toBe(1);
    expect(harness.session.state()).toMatchObject({
      queue: tracks,
      queueVersion: 1,
      currentIndex: 0,
      loading: true,
    });
    expect(harness.session.appendToQueue(0, [track("stale")])).toBe(false);

    await started?.playback;

    expect(harness.audio.load).toHaveBeenCalledWith("https://example.test/one.mp3", expect.any(AbortSignal));
    expect(harness.audio.play).toHaveBeenCalledOnce();
    expect(harness.session.state().isPlaying).toBe(true);
    expect(harness.session.appendToQueue(1, [track("three")])).toBe(true);
    expect(harness.session.state().queue.map((item) => item.id)).toEqual(["one", "two", "three"]);

    harness.session.dispose();
  });

  it("autoplays the next page when the current track finishes during pagination", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("first")], 0)!;
    harness.session.setQueueExtending(started.revision, true);
    await started.playback;
    const first = harness.session.state().queue[0];

    harness.audio.emitEnded();
    expect(harness.session.state()).toMatchObject({ isPlaying: false, currentIndex: 0, progress: 100 });
    expect(harness.audio.play).toHaveBeenCalledOnce();
    expect(harness.session.appendToQueue(started.revision, [track("next")])).toBe(true);
    harness.session.setQueueExtending(started.revision, false);

    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ isPlaying: true, currentIndex: 1, loading: false }));
    expect(harness.session.state().queue[0]).toBe(first);
    expect(harness.audio.load).toHaveBeenLastCalledWith("https://example.test/next.mp3", expect.any(AbortSignal));
    expect(harness.audio.play).toHaveBeenCalledTimes(2);
    expect(harness.persistence.scheduleSnapshot).toHaveBeenCalledWith(expect.any(Function), "background");
    expect(harness.persistence.prioritizePendingSnapshot).toHaveBeenCalledOnce();
    harness.session.dispose();
  });

  it.each(["fresh", "restored", "explicit"] as const)("loops a complete queue in list-repeat mode (%s)", async (mode) => {
    const tracks = [track("first"), track("last")];
    const snapshot = restoredPlayback(tracks, 1);
    const harness = createHarness({ restore: () => mode === "restored" ? snapshot : null });

    if (mode === "restored") {
      expect(harness.session.restoreState(snapshot.ownerKey)).toBe(true);
      expect(harness.session.state()).toMatchObject({ currentIndex: 1, currentTime: 40 });
      expect(snapshot.repeatMode).toBe("all");
      await harness.session.toggle();
    } else {
      if (mode === "explicit") {
        harness.session.cyclePlayMode();
        harness.session.cyclePlayMode();
        harness.session.cyclePlayMode();
      }
      await harness.session.startQueue(tracks, 1)?.playback;
    }
    const { repeatMode, shuffled } = harness.session.state();
    expect(derivePlayMode(repeatMode, shuffled)).toBe("repeat-all");
    expect(repeatMode).toBe("all");

    harness.audio.emitEnded();
    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ currentIndex: 0, isPlaying: true, loading: false }));
    expect(harness.audio.load).toHaveBeenLastCalledWith("https://example.test/first.mp3", expect.any(AbortSignal));
    harness.session.dispose();
  });

  it.each([
    ["next", "before"],
    ["next", "after"],
    ["ended", "before"],
    ["ended", "after"],
  ] as const)("advances to the next page with %s %s the append", async (action, timing) => {
    const audio = new PrefetchAudioPlayer();
    const harness = createHarness({ audio });
    harness.session.setPlayMode("repeat-all");
    const lastOfFirstPage = 99;
    const page = deferred<{ entries: { track: Track }[]; nextCursor: null }>();
    const first = Array.from({ length: lastOfFirstPage + 1 }, (_, index) => ({ track: track(`song-${index + 1}`) }));
    const getPage = vi.fn(async (_playlistId: string, cursor?: string) => cursor
      ? page.promise
      : { entries: first, nextCursor: "page-2" });
    const queues = new QueueLoadingUseCases(createCancellation, harness.session, {} as CatalogUseCases, { getPage } as unknown as PlaylistUseCases);
    const collection = queues.playPlaylist("playlist");
    await vi.waitFor(() => expect(getPage).toHaveBeenCalledTimes(2));
    const revision = harness.session.state().queueVersion;

    // Queue-panel selection keeps the collection's in-flight request valid.
    await harness.session.playAt(lastOfFirstPage);
    expect(queues.handlePlaybackIntentChange(harness.session.state().playbackIntentVersion)).toBe(false);
    expect(harness.session.state().queueVersion).toBe(revision);
    expect(audio.preload.mock.calls.map(([url]) => url)).not.toContain("https://example.test/song-1.mp3");
    const advance = async () => {
      if (action === "next") await harness.session.next();
      else audio.emitEnded();
    };

    if (timing === "before") {
      await advance();
      expect(harness.session.state().currentIndex).toBe(lastOfFirstPage);
      expect(audio.play).toHaveBeenCalledTimes(2);
    }
    page.resolve({ entries: [{ track: track("song-101") }], nextCursor: null });
    expect(await collection).toEqual({ kind: "completed", current: true });
    if (timing === "after") {
      await vi.waitFor(() => expect(audio.preparedUrl).toBe("https://example.test/song-101.mp3"));
      await advance();
      expect(audio.activatePreloaded).toHaveBeenCalledOnce();
    }
    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ currentIndex: 100, isPlaying: true, loading: false }));
    expect(harness.session.state().queue[100]?.id).toBe("song-101");
    harness.session.dispose();
  });

  it.each(["pending", "cached"] as const)("replaces a %s wraparound preload when the same queue grows", async (status) => {
    const audio = new PrefetchAudioPlayer();
    const harness = createHarness({ audio });
    const oldPreload = deferred<void>();
    if (status === "pending") audio.preloadResult = oldPreload.promise;
    const started = harness.session.startQueue([track("first"), track("last")], 1)!;
    await started.playback;
    await vi.waitFor(() => expect(audio.preload).toHaveBeenCalledWith("https://example.test/first.mp3", expect.any(AbortSignal)));
    const oldSignal = audio.preload.mock.calls[0]![1]!;
    expect(audio.preparedUrl).toBe(status === "cached" ? "https://example.test/first.mp3" : "");

    audio.preloadResult = Promise.resolve();
    expect(harness.session.appendToQueue(started.revision, [track("appended")])).toBe(true);
    if (status === "pending") expect(oldSignal.aborted).toBe(true);
    await vi.waitFor(() => expect(audio.preparedUrl).toBe("https://example.test/appended.mp3"));
    oldPreload.resolve();
    await Promise.resolve();
    await harness.session.next();

    expect(harness.session.state()).toMatchObject({ currentIndex: 2, queueVersion: started.revision });
    expect(audio.activatedUrl).toBe("https://example.test/appended.mp3");
    harness.session.dispose();
  });

  it("never loads obsolete audio or replaces the active grant after a fast track switch", async () => {
    const harness = createHarness();
    const obsolete = deferred<PlaybackGrant>();
    harness.grants.get.mockReturnValueOnce(obsolete.promise);
    const first = harness.session.play(track("first"));
    await harness.session.play(track("second"));
    obsolete.resolve({ streamUrl: "obsolete", expiresAt: "" });
    await first;
    expect(harness.audio.load).toHaveBeenCalledOnce();
    expect(harness.session.getActiveGrant()?.streamUrl).toBe("https://example.test/second.mp3");
    harness.session.dispose();
  });

  it("does not hand a superseded grant lookup to the audio preloader", async () => {
    const audio = new PrefetchAudioPlayer();
    const harness = createHarness({ audio });
    const obsolete = deferred<PlaybackGrant>();
    harness.grants.get.mockImplementation(async (trackId) => trackId === "first"
      ? obsolete.promise
      : { streamUrl: `https://example.test/${trackId}.mp3`, expiresAt: "" });
    const started = harness.session.startQueue([track("first"), track("last")], 1)!;
    await started.playback;
    await vi.waitFor(() => expect(harness.grants.get).toHaveBeenCalledWith("first", expect.any(AbortSignal)));

    expect(harness.session.appendToQueue(started.revision, [track("appended")])).toBe(true);
    await vi.waitFor(() => expect(audio.preparedUrl).toBe("https://example.test/appended.mp3"));
    obsolete.resolve({ streamUrl: "https://example.test/first.mp3", expiresAt: "" });
    await Promise.resolve();
    await Promise.resolve();

    expect(audio.preload).toHaveBeenCalledExactlyOnceWith("https://example.test/appended.mp3", expect.any(AbortSignal));
    await harness.session.next();
    expect(audio.activatedUrl).toBe("https://example.test/appended.mp3");
    harness.session.dispose();
  });

  it("wraps once pagination ends with no further tracks", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("first"), track("last")], 1)!;
    harness.session.setQueueExtending(started.revision, true);
    await started.playback;
    harness.audio.emitEnded();
    expect(harness.session.state()).toMatchObject({ currentIndex: 1, isPlaying: false });
    expect(harness.session.appendToQueue(started.revision, [])).toBe(true);
    expect(harness.audio.play).toHaveBeenCalledOnce();

    harness.session.setQueueExtending(started.revision, false);

    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ currentIndex: 0, isPlaying: true, loading: false }));
    harness.session.dispose();
  });

  it("stays stopped when a page arrives after stopping at the temporary tail", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("first")], 0)!;
    harness.session.setQueueExtending(started.revision, true);
    await started.playback;
    harness.audio.emitEnded();
    harness.session.stopPlayback(null);

    expect(harness.session.appendToQueue(started.revision, [track("next")])).toBe(true);
    harness.session.setQueueExtending(started.revision, false);

    expect(harness.session.state()).toMatchObject({ currentIndex: 0, isPlaying: false, loading: false });
    expect(harness.audio.play).toHaveBeenCalledOnce();
    harness.session.dispose();
  });

  it("applies the latest seek made while the selected track is loading", async () => {
    let resolveLoad!: () => void;
    const pendingLoad = new Promise<void>((resolve) => { resolveLoad = resolve; });
    const harness = createHarness();
    harness.audio.setLoadResult(pendingLoad);
    const started = harness.session.startQueue([track("slow")], 0);

    await waitForLoad(harness.audio);
    harness.session.seekTo(75);
    harness.session.seekTo(179);

    expect(harness.audio.seek).not.toHaveBeenCalled();
    expect(harness.session.state()).toMatchObject({
      loading: true,
      currentTime: 179,
      progress: 179 / 180 * 100,
    });

    resolveLoad();
    await started?.playback;

    expect(harness.audio.seek).toHaveBeenCalledOnce();
    expect(harness.audio.seek).toHaveBeenCalledWith(179);
    expect(harness.audio.play).toHaveBeenCalledOnce();
    harness.session.dispose();
  });

  it("refreshes an expired grant before resuming and preserves the playback position", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("one")], 0);
    await started?.playback;

    harness.audio.setPlaybackPosition(42);
    await harness.session.toggle();
    harness.grants.getForResume.mockResolvedValueOnce({
      grant: { streamUrl: "https://example.test/one-refreshed.mp3", expiresAt: "" },
      refreshed: true,
    });

    await harness.session.toggle();

    expect(harness.grants.getForResume).toHaveBeenCalledWith("one", expect.any(AbortSignal));
    expect(harness.audio.load).toHaveBeenNthCalledWith(2, "https://example.test/one-refreshed.mp3", expect.any(AbortSignal));
    expect(harness.audio.seek).toHaveBeenLastCalledWith(42);
    expect(harness.audio.play).toHaveBeenCalledTimes(2);
    expect(harness.session.state()).toMatchObject({ currentTime: 42, isPlaying: true, loading: false });

    harness.session.dispose();
  });

  it("invalidates the grant and reloads after a resume play failure", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("one")], 0);
    await started?.playback;

    harness.audio.setPlaybackPosition(42);
    await harness.session.toggle();
    harness.grants.getForResume.mockResolvedValueOnce({
      grant: { streamUrl: "https://example.test/one.mp3", expiresAt: "" },
      refreshed: false,
    });
    harness.grants.get.mockResolvedValueOnce({
      streamUrl: "https://example.test/one-recovered.mp3",
      expiresAt: "",
    });
    harness.audio.play.mockRejectedValueOnce(new Error("expired media URL"));

    await harness.session.toggle();

    expect(harness.grants.invalidate).toHaveBeenCalledWith("one");
    expect(harness.audio.load).toHaveBeenNthCalledWith(2, "https://example.test/one-recovered.mp3", expect.any(AbortSignal));
    expect(harness.audio.seek).toHaveBeenLastCalledWith(42);
    expect(harness.audio.play).toHaveBeenCalledTimes(3);
    expect(harness.session.state()).toMatchObject({ currentTime: 42, isPlaying: true, loading: false, error: "" });

    harness.session.dispose();
  });

  it("recovers an active track after a media error without auto-playing a paused track", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("one")], 0);
    await started?.playback;
    harness.audio.setPlaybackPosition(42);
    harness.grants.get.mockResolvedValueOnce({
      streamUrl: "https://example.test/one-recovered.mp3",
      expiresAt: "",
    });

    harness.audio.emitError("expired media URL");
    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ currentTime: 42, isPlaying: true, loading: false }));

    expect(harness.audio.load).toHaveBeenNthCalledWith(2, "https://example.test/one-recovered.mp3", expect.any(AbortSignal));
    expect(harness.audio.play).toHaveBeenCalledTimes(2);

    await harness.session.toggle();
    const playCallsBeforePausedError = harness.audio.play.mock.calls.length;
    harness.audio.emitError("ignored while paused");
    await Promise.resolve();

    expect(harness.audio.play).toHaveBeenCalledTimes(playCallsBeforePausedError);
    harness.session.dispose();
  });

  it("recovers a resume request when the browser reports an expired URL after play was requested", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("one")], 0);
    await started?.playback;

    harness.audio.setPlaybackPosition(42);
    await harness.session.toggle();
    harness.grants.get.mockResolvedValueOnce({
      streamUrl: "https://example.test/one-recovered-after-pause.mp3",
      expiresAt: "",
    });
    // The native play promise resolves before the browser emits its media
    // error. No non-paused snapshot is delivered, so recovery must use the
    // explicit resume intent rather than stateValue.isPlaying.
    harness.audio.play.mockImplementationOnce(async () => undefined);

    await harness.session.toggle();
    harness.audio.emitError("expired media URL after pause");

    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ currentTime: 42, isPlaying: true, loading: false }));
    expect(harness.grants.invalidate).toHaveBeenCalledWith("one");
    expect(harness.audio.load).toHaveBeenNthCalledWith(2, "https://example.test/one-recovered-after-pause.mp3", expect.any(AbortSignal));
    expect(harness.audio.play).toHaveBeenCalledTimes(3);

    harness.session.dispose();
  });

  it("owns immutable snapshots for seeded, started, and appended queues", async () => {
    const harness = createHarness();
    const seeded = [track("seed")];

    harness.session.seed(seeded);
    expectOwnedQueue(harness.session.state().queue, seeded);
    seeded[0]!.title = "changed outside playback";
    seeded[0]!.artistIds.push("outside");
    expect(harness.session.state().queue[0]).toMatchObject({ title: "seed", artistIds: ["artist-1"] });

    harness.session.reset();
    const startedTracks = [track("one")];
    const started = harness.session.startQueue(startedTracks, 0);
    expect(started).not.toBeNull();
    expectOwnedQueue(harness.session.state().queue, startedTracks);
    await started?.playback;

    const previous = harness.session.state();
    const appended = [startedTracks[0]!, track("two")];
    Object.freeze(appended[1]);
    expect(harness.session.appendToQueue(started!.revision, appended)).toBe(true);
    const grown = harness.session.state();
    expect(Object.isFrozen(grown.queue)).toBe(true);
    expect(grown.queue[0]).toBe(previous.queue[0]);
    expect(grown.queue[1]).not.toBe(grown.queue[0]);
    expectOwnedTrack(grown.queue[1], appended[0]);
    expectOwnedTrack(grown.queue[2], appended[1]);
    appended[1]!.artistIds.push("outside");
    expect(grown.queue[2]?.artistIds).toEqual(["artist-1"]);
    expect(previous.queue).toHaveLength(1);
    harness.session.dispose();
  });

  it("preserves a pending resume across queue append and removal before the current track", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("before"), track("current"), track("after")], 1);
    await started?.playback;
    harness.audio.setPlaybackPosition(42);
    await harness.session.toggle();
    let resolveResume!: (value: { grant: PlaybackGrant; refreshed: boolean }) => void;
    harness.grants.getForResume.mockReturnValueOnce(new Promise((resolve) => { resolveResume = resolve; }));

    const resuming = harness.session.toggle();
    harness.session.seekTo(61);
    const previous = harness.session.state();
    expect(harness.session.appendToQueue(started!.revision, [track("added")])).toBe(true);
    harness.session.removeFromQueueAt(0);
    expect(harness.session.state().queue[0]).toBe(previous.queue[1]);
    expect(harness.session.state().queue[1]).toBe(previous.queue[2]);
    expect(previous.currentIndex).toBe(1);
    expect(harness.session.state().currentIndex).toBe(0);
    resolveResume({ grant: { streamUrl: "https://example.test/current-fresh.mp3", expiresAt: "" }, refreshed: true });
    await resuming;

    expect(harness.audio.load).toHaveBeenLastCalledWith("https://example.test/current-fresh.mp3", expect.any(AbortSignal));
    expect(harness.audio.seek).toHaveBeenLastCalledWith(61);
    expect(harness.session.state()).toMatchObject({ currentTime: 61, isPlaying: true, loading: false });
    expect(harness.session.getActiveGrant()?.streamUrl).toBe("https://example.test/current-fresh.mp3");
    harness.session.dispose();
  });

  it("plays the selected occurrence when a song appears several times in the same source", async () => {
    const harness = createHarness();
    const chosen = track("repeated");
    const source = [track("repeated"), track("middle"), chosen];
    await harness.session.play(chosen, source);
    expect(harness.session.state().currentIndex).toBe(2);
    const selected = harness.session.state().queue[2]!;
    await harness.session.playAt(0);
    await harness.session.play(selected);
    expect(harness.session.state().currentIndex).toBe(2);
    harness.session.removeFromQueueAt(0);
    expect(harness.session.state().currentIndex).toBe(1);
    expect(harness.session.state().queue[1]).toBe(selected);
    await harness.session.next();
    expect(harness.session.state().currentIndex).toBe(0);
  });

  it("removes a repeated ID by queue position and keeps the selected occurrence", async () => {
    const harness = createHarness();
    const repeated = track("repeated");
    await harness.session.startQueue([repeated, track("middle"), repeated], 0)?.playback;
    const previous = harness.session.state();

    harness.session.removeFromQueueAt(0);
    expect(harness.session.state()).toBe(previous);
    harness.session.removeFromQueueAt(2);
    expect(harness.session.state().queue.map((track) => track.id)).toEqual(["repeated", "middle"]);
    expect(harness.session.state().queue[0]).toBe(previous.queue[0]);
    expect(harness.session.state().queue[1]).toBe(previous.queue[1]);
    expect(previous.queue[0]).not.toBe(previous.queue[2]);
    expect(harness.session.state().isPlaying).toBe(true);
    harness.session.dispose();
  });

  it("reuses the internal queue when replaying a track without an external queue", async () => {
    const harness = createHarness();
    const chosen = track("chosen");
    await harness.session.startQueue([track("first"), chosen], 0)?.playback;
    const initial = harness.session.state();

    await harness.session.play(chosen);
    const replayed = harness.session.state();
    expect(replayed.queue).toBe(initial.queue);
    expect(replayed.queueVersion).toBe(initial.queueVersion + 1);
    expect(replayed.currentIndex).toBe(1);

    const external = track("new");
    await harness.session.play(external);
    expectOwnedTrack(harness.session.state().queue[0], external);
    expect(harness.session.state().queue[1]).toBe(initial.queue[0]);
    expect(harness.session.state().queue[2]).toBe(initial.queue[1]);
    harness.session.dispose();
  });

  it("owns an immutable copy of a restored queue", () => {
    const restoredTrack = track("restored");
    const harness = createHarness({
      restore: () => ({
        ownerKey: "server|user",
        queue: [restoredTrack],
        currentIndex: 0,
        position: 0,
        shuffled: false,
        repeatMode: "all",
        source: null,
        savedAt: "2026-08-01T00:00:00.000Z",
      }),
    });

    expect(harness.session.restoreState("server|user")).toBe(true);
    expectOwnedQueue(harness.session.state().queue, [restoredTrack]);
    restoredTrack.liked = true;
    expect(harness.session.state().queue[0]?.liked).toBe(false);
    harness.session.dispose();
  });

  it("restores a resumable queue without loading or autoplaying its track", () => {
    const restoredTrack = track("restored");
    const harness = createHarness({
      restore: () => ({
        ownerKey: "server|user",
        queue: [restoredTrack],
        currentIndex: 0,
        position: 42,
        shuffled: false,
        repeatMode: "all",
        source: null,
        savedAt: "2026-08-01T00:00:00.000Z",
      }),
    });

    expect(harness.session.restoreState("server|user")).toBe(true);
    expect(harness.audio.load).not.toHaveBeenCalled();
    expect(harness.audio.play).not.toHaveBeenCalled();
    expect(harness.session.state()).toMatchObject({
      queue: [restoredTrack],
      currentIndex: 0,
      currentTime: 42,
      isPlaying: false,
    });

    harness.session.dispose();
  });

  it("keeps the latest seek made against an unloaded restored track for first playback", async () => {
    const restoredTrack = track("restored");
    const harness = createHarness({
      restore: () => ({
        ownerKey: "server|user",
        queue: [restoredTrack],
        currentIndex: 0,
        position: 42,
        shuffled: false,
        repeatMode: "all",
        source: null,
        savedAt: "2026-08-01T00:00:00.000Z",
      }),
    });

    expect(harness.session.restoreState("server|user")).toBe(true);
    harness.audio.setPlaybackDuration(0);
    const initialVersion = harness.session.state().positionDiscontinuityVersion;

    harness.session.seekTo(75);
    expect(harness.session.state()).toMatchObject({
      currentTime: 75,
      progress: 75 / 180 * 100,
      positionDiscontinuityVersion: initialVersion + 1,
    });
    harness.session.seekTo(179);
    expect(harness.session.state()).toMatchObject({
      currentTime: 179,
      progress: 179 / 180 * 100,
      positionDiscontinuityVersion: initialVersion + 2,
    });
    expect(harness.audio.seek).not.toHaveBeenCalled();

    harness.audio.setPlaybackPosition(0);
    expect(harness.session.state()).toMatchObject({
      currentTime: 179,
      progress: 179 / 180 * 100,
      positionDiscontinuityVersion: initialVersion + 2,
    });

    const resumed = harness.session.toggle();
    harness.audio.setPlaybackDuration(180);
    await resumed;

    expect(harness.audio.load).toHaveBeenCalledWith(
      "https://example.test/restored.mp3",
      expect.any(AbortSignal),
    );
    expect(harness.audio.seek).toHaveBeenCalledOnce();
    expect(harness.audio.seek).toHaveBeenCalledWith(179);
    expect(harness.audio.play).toHaveBeenCalledOnce();
    expect(harness.session.state()).toMatchObject({ currentTime: 179, isPlaying: true, loading: false });

    harness.session.dispose();
  });

  it.each([90, 0, 179])("applies the last explicit seek (%i seconds) during the restored track's first load", async (target) => {
    const snapshot = restoredPlayback([track("restored")], 0);
    const harness = createHarness({ restore: () => snapshot });
    const load = deferred<void>();
    harness.audio.setLoadResult(load.promise);
    harness.session.restoreState(snapshot.ownerKey);

    const playing = harness.session.toggle();
    await waitForLoad(harness.audio);
    harness.session.seekTo(75);
    harness.session.seekTo(target);
    expect(harness.session.state()).toMatchObject({ currentTime: target, loading: true });
    expect(harness.audio.seek).not.toHaveBeenCalled();
    expect(harness.audio.play).not.toHaveBeenCalled();
    const seekVersion = harness.session.state().positionDiscontinuityVersion;
    load.resolve();
    await playing;

    expect(harness.audio.seek).toHaveBeenCalledExactlyOnceWith(target);
    expect(harness.audio.snapshot().currentTime).toBe(target);
    expect(harness.session.state()).toMatchObject({
      currentTime: target,
      isPlaying: true,
      loading: false,
      positionDiscontinuityVersion: seekVersion,
    });
    harness.session.dispose();
  });

  it("applies a restored first-load seek while the native play promise is still pending", async () => {
    const snapshot = restoredPlayback([track("restored")], 0);
    const harness = createHarness({ restore: () => snapshot });
    const start = deferred<void>();
    harness.audio.play.mockImplementationOnce(async () => {
      await start.promise;
      await harness.audio.play();
    });
    harness.session.restoreState(snapshot.ownerKey);
    const playing = harness.session.toggle();
    await vi.waitFor(() => expect(harness.audio.play).toHaveBeenCalledOnce());
    expect(harness.audio.seek).toHaveBeenLastCalledWith(snapshot.position);
    harness.session.seekTo(0);
    start.resolve();
    await playing;

    expect(harness.audio.seek).toHaveBeenLastCalledWith(0);
    expect(harness.audio.snapshot().currentTime).toBe(0);
    expect(harness.session.state()).toMatchObject({ currentTime: 0, isPlaying: true, loading: false });
    harness.session.dispose();
  });

  it("clears an unloaded restored seek when playback is stopped", async () => {
    const restoredTrack = track("restored");
    const harness = createHarness({
      restore: () => ({
        ownerKey: "server|user",
        queue: [restoredTrack],
        currentIndex: 0,
        position: 42,
        shuffled: false,
        repeatMode: "all",
        source: null,
        savedAt: "2026-08-01T00:00:00.000Z",
      }),
    });

    expect(harness.session.restoreState("server|user")).toBe(true);
    harness.audio.setPlaybackDuration(0);
    harness.session.seekTo(75);
    const seekVersion = harness.session.state().positionDiscontinuityVersion;

    harness.session.stopPlayback(null);
    expect(harness.session.state()).toMatchObject({
      currentTime: 0,
      progress: 0,
      positionDiscontinuityVersion: seekVersion + 1,
    });

    const restarted = harness.session.toggle();
    harness.audio.setPlaybackDuration(180);
    await restarted;
    expect(harness.audio.seek).not.toHaveBeenCalled();
    expect(harness.session.state()).toMatchObject({ currentTime: 0, isPlaying: true, loading: false });

    harness.session.dispose();
  });

  it("does not checkpoint the stopped old track while replacing it", async () => {
    const harness = createHarness();
    const tracks = [track("one"), track("two")];
    await harness.session.startQueue(tracks, 0)?.playback;
    harness.audio.setPlaybackPosition(42);
    harness.persistence.scheduleCheckpoint.mockClear();

    const replacement = harness.session.playAt(1);

    expect(harness.persistence.scheduleCheckpoint).not.toHaveBeenCalled();
    await replacement;
    harness.session.dispose();
  });

  it("cancels an older load before restoring a different playback owner", async () => {
    let resolveLoad!: () => void;
    const deferredLoad = new Promise<void>((resolve) => { resolveLoad = resolve; });
    const restoredTrack = track("restored");
    const harness = createHarness({
      restore: () => ({
        ownerKey: "server|new-user",
        queue: [restoredTrack],
        currentIndex: 0,
        position: 24,
        shuffled: false,
        repeatMode: "all",
        source: null,
        savedAt: "2026-08-01T00:00:00.000Z",
      }),
    });
    harness.audio.setLoadResult(deferredLoad);
    const loading = harness.session.startQueue([track("old")], 0);
    await waitForLoad(harness.audio);

    expect(harness.session.restoreState("server|new-user")).toBe(true);
    resolveLoad();
    await loading?.playback;

    expect(harness.audio.play).not.toHaveBeenCalled();
    expect(harness.session.state()).toMatchObject({
      queue: [restoredTrack],
      currentIndex: 0,
      currentTime: 24,
      isPlaying: false,
    });

    harness.session.dispose();
  });

  it("clears an older queue when the next owner has no restorable playback state", async () => {
    const harness = createHarness({ restore: () => null });
    await harness.session.startQueue([track("old")], 0)?.playback;

    expect(harness.session.restoreState("server|new-user")).toBe(false);
    expect(harness.session.state()).toMatchObject({
      queue: [],
      currentIndex: -1,
      currentTime: 0,
      duration: 0,
      loading: false,
    });

    harness.session.dispose();
  });

  it("clears loading when playback is stopped during a deferred load", async () => {
    let resolveLoad!: () => void;
    const deferredLoad = new Promise<void>((resolve) => { resolveLoad = resolve; });
    const harness = createHarness();
    harness.audio.setLoadResult(deferredLoad);
    const loading = harness.session.startQueue([track("slow")], 0);
    await waitForLoad(harness.audio);

    harness.session.stopPlayback();

    expect(harness.session.state().loading).toBe(false);
    resolveLoad();
    await loading?.playback;
    expect(harness.audio.play).not.toHaveBeenCalled();

    harness.session.dispose();
  });

  it("advances the position discontinuity only when a seek changes the millisecond position", async () => {
    const harness = createHarness();
    await harness.session.startQueue([track("one")], 0)?.playback;
    const initialVersion = harness.session.state().positionDiscontinuityVersion;

    harness.session.seekTo(0);
    expect(harness.session.state().positionDiscontinuityVersion).toBe(initialVersion);

    harness.session.seekTo(0.0004);
    expect(harness.session.state().positionDiscontinuityVersion).toBe(initialVersion);

    harness.session.seekTo(2.5);
    expect(harness.session.state().positionDiscontinuityVersion).toBe(initialVersion + 1);
    harness.session.dispose();
  });

  it("publishes a position discontinuity when stop resets a paused track", async () => {
    const harness = createHarness();
    await harness.session.startQueue([track("one")], 0)?.playback;
    harness.audio.setPlaybackPosition(42);
    await harness.session.toggle();
    const pausedVersion = harness.session.state().positionDiscontinuityVersion;

    harness.session.stopPlayback();

    expect(harness.session.state()).toMatchObject({
      currentTime: 0,
      isPlaying: false,
      positionDiscontinuityVersion: pausedVersion + 1,
    });
    harness.session.dispose();
  });

  it("owns page-hide flushing and removes the lifecycle listener on disposal", () => {
    const harness = createHarness();

    harness.session.setVolume(35);
    harness.lifecycle.emitPageHide();

    expect(harness.preferences.flush).toHaveBeenCalledOnce();
    expect(harness.persistence.flush).toHaveBeenCalledOnce();

    harness.session.dispose();
    harness.lifecycle.emitPageHide();

    expect(harness.preferences.flush).toHaveBeenCalledTimes(2);
    expect(harness.persistence.flush).toHaveBeenCalledTimes(2);
  });

  it("keeps only the active track at index 0 without interrupting playback or losing persistence", async () => {
    const harness = createHarness();
    (harness.persistence as { ownerKey: string }).ownerKey = "owner-1";
    const tracks = [track("first"), track("second"), track("third")];
    const started = harness.session.startQueue(tracks, 1);
    await started?.playback;
    const selected = harness.session.state().queue[1];

    harness.audio.setPlaybackPosition(42);
    harness.session.setPlayMode("shuffle");
    harness.persistence.scheduleSnapshot.mockClear();
    harness.audio.stop.mockClear();
    harness.audio.pause.mockClear();
    const discontinuityBefore = harness.session.state().positionDiscontinuityVersion;

    harness.session.keepCurrentTrack();

    expect(harness.audio.stop).not.toHaveBeenCalled();
    expect(harness.audio.pause).not.toHaveBeenCalled();
    expect(harness.session.state()).toMatchObject({
      currentIndex: 0,
      isPlaying: true,
      currentTime: 42,
      shuffled: true,
      queueVersion: started!.revision + 1,
      positionDiscontinuityVersion: discontinuityBefore,
    });
    expect(harness.session.state().queue.map((item) => item.id)).toEqual(["second"]);
    expectOwnedQueue(harness.session.state().queue, [tracks[1]!]);
    const snapshotQueue = harness.session.state().queue;
    expect(snapshotQueue[0]).toBe(selected);
    expect(harness.session.appendToQueue(started!.revision, [track("stale")])).toBe(false);

    expect(harness.persistence.scheduleSnapshot).toHaveBeenCalledOnce();
    const createSnapshot = harness.persistence.scheduleSnapshot.mock.calls[0]?.[0] as (() => { queue: unknown }) | undefined;
    const persisted = createSnapshot?.();
    expect(persisted?.queue).toBe(snapshotQueue);
    expect(persisted).toMatchObject({
      ownerKey: "owner-1",
      currentIndex: 0,
      position: 42,
      shuffled: true,
      queue: [expect.objectContaining({ id: "second" })],
    });

    await harness.session.next();
    expect(harness.session.state().currentIndex).toBe(0);
    expect(harness.session.state().queue.map((item) => item.id)).toEqual(["second"]);

    harness.session.dispose();
  });

  it("treats keepCurrentTrack as a safe no-op when no track is selected or the queue has at most one item", async () => {
    const harness = createHarness();

    harness.session.seed([track("seeded-1"), track("seeded-2")]);
    const seededState = harness.session.state();
    harness.session.keepCurrentTrack();
    expect(harness.session.state()).toBe(seededState);

    harness.session.reset();
    await harness.session.startQueue([track("solo")], 0)?.playback;
    harness.persistence.scheduleSnapshot.mockClear();
    const soloState = harness.session.state();

    harness.session.keepCurrentTrack();
    expect(harness.session.state()).toBe(soloState);
    expect(harness.persistence.scheduleSnapshot).not.toHaveBeenCalled();

    harness.session.dispose();
  });

  it("applies a seek made while audio.play() is pending during resume and retry reload", async () => {
    const harness = createHarness();
    const defaultPlay = harness.audio.play.getMockImplementation()!;
    await harness.session.startQueue([track("one")], 0)?.playback;
    harness.audio.setPlaybackPosition(25);
    await harness.session.toggle();

    const pendingResumePlay = deferred<void>();
    harness.audio.play.mockImplementationOnce(async () => {
      await pendingResumePlay.promise;
      return defaultPlay();
    });
    const resuming = harness.session.toggle();
    await vi.waitFor(() => expect(harness.audio.play).toHaveBeenCalledTimes(2));
    harness.session.seekTo(110);
    expect(harness.audio.seek).not.toHaveBeenCalled();

    pendingResumePlay.resolve();
    await resuming;
    expect(harness.audio.seek).toHaveBeenLastCalledWith(110);
    expect(harness.session.state()).toMatchObject({ currentTime: 110, isPlaying: true });

    await harness.session.toggle();
    harness.audio.seek.mockClear();
    const pendingRetryPlay = deferred<void>();
    harness.audio.play
      .mockRejectedValueOnce(new Error("expired stream"))
      .mockImplementationOnce(async () => {
        await pendingRetryPlay.promise;
        return defaultPlay();
      });
    const retrying = harness.session.toggle();
    await vi.waitFor(() => expect(harness.audio.play).toHaveBeenCalledTimes(4));
    harness.session.seekTo(145);
    pendingRetryPlay.resolve();
    await retrying;

    expect(harness.audio.seek).toHaveBeenLastCalledWith(145);
    expect(harness.session.state()).toMatchObject({ currentTime: 145, isPlaying: true });
    harness.session.dispose();
  });

  it("replays the completed track immediately when switching from repeat-all tail wait to repeat-one", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("first"), track("tail")], 1)!;
    harness.session.setQueueExtending(started.revision, true);
    await started.playback;

    harness.audio.emitEnded();
    expect(harness.session.state()).toMatchObject({ currentIndex: 1, isPlaying: false });

    harness.session.setPlayMode("repeat-one");
    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ currentIndex: 1, isPlaying: true }));

    expect(harness.session.appendToQueue(started.revision, [track("page-2")])).toBe(true);
    harness.session.setQueueExtending(started.revision, false);
    await Promise.resolve();

    expect(harness.session.state().currentIndex).toBe(1);
    expect(harness.session.state().queue[harness.session.state().currentIndex]?.id).toBe("tail");
    harness.session.dispose();
  });

  it("cancels a pending next() tail wait when switching to repeat-one so later pages do not skip", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("first"), track("tail")], 1)!;
    harness.session.setQueueExtending(started.revision, true);
    await started.playback;

    await harness.session.next();
    harness.session.setPlayMode("repeat-one");
    expect(harness.session.appendToQueue(started.revision, [track("page-2")])).toBe(true);
    harness.session.setQueueExtending(started.revision, false);
    await Promise.resolve();

    expect(harness.session.state().currentIndex).toBe(1);
    expect(harness.audio.play).toHaveBeenCalledOnce();
    harness.session.dispose();
  });

  it("settles a pending tail wait immediately under the new mode when switching to shuffle", async () => {
    const harness = createHarness();
    const started = harness.session.startQueue([track("first"), track("tail")], 1)!;
    harness.session.setQueueExtending(started.revision, true);
    await started.playback;

    harness.audio.emitEnded();
    harness.session.setPlayMode("shuffle");

    await vi.waitFor(() => expect(harness.session.state()).toMatchObject({ currentIndex: 0, isPlaying: true, shuffled: true }));
    expect(harness.session.appendToQueue(started.revision, [track("page-2")])).toBe(true);
    harness.session.setQueueExtending(started.revision, false);
    await Promise.resolve();

    expect(harness.session.state().currentIndex).toBe(0);
    expect(harness.audio.play).toHaveBeenCalledTimes(2);
    harness.session.dispose();
  });

  it("tracks playback source across queue replacement, intra-queue navigation, restore, and clearing", async () => {
    const restoredTrack = track("restored");
    const harness = createHarness({
      restore: () => ({
        ownerKey: "owner-1",
        queue: [restoredTrack],
        currentIndex: 0,
        position: 18,
        shuffled: false,
        repeatMode: "all",
        source: { kind: "album", id: "album-restored" },
        savedAt: "2026-12-08T15:00:00.000Z",
      }),
    });

    expect(harness.session.restoreState("owner-1")).toBe(true);
    expect(harness.session.state().source).toEqual({ kind: "album", id: "album-restored" });

    const started = harness.session.startQueue(
      [track("album-1-t1"), track("album-1-t2")],
      0,
      "PAUSED",
      { kind: "album", id: "album-1" },
    )!;
    await started.playback;
    expect(harness.session.state().source).toEqual({ kind: "album", id: "album-1" });

    await harness.session.next();
    expect(harness.session.state().source).toEqual({ kind: "album", id: "album-1" });

    harness.session.keepCurrentTrack();
    expect(harness.session.state().source).toBeNull();

    await harness.session.playFromIndex(
      [track("pl-1"), track("pl-2")],
      1,
      "PAUSED",
      { kind: "playlist", id: "playlist-1" },
    );
    expect(harness.session.state().source).toEqual({ kind: "playlist", id: "playlist-1" });

    await harness.session.play(track("standalone"), [track("standalone")]);
    expect(harness.session.state().source).toBeNull();

    await harness.session.startQueue([track("solo")], 0, "PAUSED", { kind: "album", id: "album-2" })?.playback;
    expect(harness.session.state().source).toEqual({ kind: "album", id: "album-2" });
    harness.session.clearQueue();
    expect(harness.session.state().source).toBeNull();

    await harness.session.startQueue([track("solo-2")], 0, "PAUSED", { kind: "album", id: "album-3" })?.playback;
    expect(harness.session.state().source).toEqual({ kind: "album", id: "album-3" });
    harness.session.reset();
    expect(harness.session.state().source).toBeNull();

    harness.session.dispose();
  });
});

function createHarness(options: {
  audio?: FakeAudioPlayer;
  restore?: () => PersistedPlaybackState | null;
} = {}) {
  const audio = options.audio ?? new FakeAudioPlayer();
  const lifecycle = new FakePageLifecycle();
  const preferences = {
    read: vi.fn(() => ({ volume: 72, crossfadeSeconds: 0, notificationsEnabled: false })),
    initializeVolume: vi.fn((value: number) => value),
    setVolume: vi.fn((value: number) => value),
    setCrossfadeSeconds: vi.fn((value: number) => value),
    setNotificationsEnabled: vi.fn(),
    flush: vi.fn(),
    dispose: vi.fn(),
  } as unknown as PlaybackPreferences & { flush: ReturnType<typeof vi.fn> };
  const persistence = {
    persistedPosition: -1,
    ownerKey: "",
    restore: vi.fn(options.restore ?? (() => null)),
    setRestoredSnapshot: vi.fn(),
    detach: vi.fn(),
    clear: vi.fn(),
    prioritizePendingSnapshot: vi.fn(),
    scheduleSnapshot: vi.fn(),
    scheduleCheckpoint: vi.fn(),
    flush: vi.fn(),
    dispose: vi.fn(),
  } as unknown as PlaybackStatePersistence & {
    flush: ReturnType<typeof vi.fn>;
    scheduleSnapshot: ReturnType<typeof vi.fn>;
    scheduleCheckpoint: ReturnType<typeof vi.fn>;
  };
  const grants = {
    get: vi.fn(async (trackId: string) => ({
      streamUrl: `https://example.test/${trackId}.mp3`,
      expiresAt: "",
    })),
    getForResume: vi.fn(async (trackId: string) => ({
      grant: { streamUrl: `https://example.test/${trackId}.mp3`, expiresAt: "" },
      refreshed: false,
    })),
    invalidate: vi.fn(),
    clear: vi.fn(),
  };
  const grantCache = grants as unknown as PlaybackGrantCache;
  const desktop = {
    connect: vi.fn(),
    setTrack: vi.fn(),
    setPlayback: vi.fn(),
    clear: vi.fn(),
    dispose: vi.fn(),
  } as unknown as PlaybackDesktopIntegration;
  let identifier = 0;
  const record = vi.fn<PlaybackRepository["recordPlayback"]>(async () => undefined);
  const log = { ...diagnostics(), warn: vi.fn() };
  const session = new PlaybackSession(
    createCancellation,
    audio,
    new PlaybackUseCases({ recordPlayback: record, getPlaybackGrant: grants.get }),
    grantCache,
    persistence,
    preferences,
    desktop,
    log,
    { notify: vi.fn(async () => undefined) } as unknown as Notifier,
    scheduler(),
    lifecycle,
    { next: () => `session-${++identifier}` } as SessionIdGenerator,
    presentFailure,
    () => 0.5,
  );
  return { session, audio, lifecycle, preferences, persistence, grants, desktop, record, log };
}

class FakeAudioPlayer implements AudioPlayer {
  listenedMs = 0;
  listeningTimeMs(): number { return this.listenedMs; }
  private snapshotValue: AudioSnapshot = { currentTime: 0, duration: 180, paused: true };
  private loadResult: Promise<void> = Promise.resolve();
  private readonly updateListeners = new Set<(snapshot: AudioSnapshot) => void>();
  private readonly endedListeners = new Set<() => void>();
  private readonly errorListeners = new Set<(message: string) => void>();
  readonly load = vi.fn(async () => this.loadResult);
  readonly play = vi.fn(async () => {
    this.snapshotValue = { ...this.snapshotValue, paused: false };
    this.emitUpdate();
  });
  readonly pause = vi.fn(() => {
    this.snapshotValue = { ...this.snapshotValue, paused: true };
    this.emitUpdate();
  });
  readonly stop = vi.fn(() => {
    this.snapshotValue = { ...this.snapshotValue, currentTime: 0, paused: true };
    this.emitUpdate();
  });
  readonly seek = vi.fn((seconds: number) => {
    this.snapshotValue = { ...this.snapshotValue, currentTime: seconds };
    this.emitUpdate();
  });
  readonly setVolume = vi.fn();

  snapshot(): AudioSnapshot { return this.snapshotValue; }
  onUpdate(listener: (snapshot: AudioSnapshot) => void): () => void {
    this.updateListeners.add(listener);
    return () => this.updateListeners.delete(listener);
  }
  onEnded(listener: () => void): () => void {
    this.endedListeners.add(listener);
    return () => this.endedListeners.delete(listener);
  }
  onError(listener: (message: string) => void): () => void {
    this.errorListeners.add(listener);
    return () => this.errorListeners.delete(listener);
  }

  setPlaybackPosition(currentTime: number): void {
    this.snapshotValue = { ...this.snapshotValue, currentTime };
    this.emitUpdate();
  }

  setPlaybackDuration(duration: number): void {
    this.snapshotValue = { ...this.snapshotValue, duration };
  }

  setLoadResult(result: Promise<void>): void {
    this.loadResult = result;
  }

  emitEnded(): void {
    this.snapshotValue = { ...this.snapshotValue, currentTime: this.snapshotValue.duration, paused: true };
    for (const listener of this.endedListeners) listener();
  }

  emitError(message: string): void {
    for (const listener of this.errorListeners) listener(message);
  }

  private emitUpdate(): void {
    for (const listener of this.updateListeners) listener(this.snapshotValue);
  }
}

class PrefetchAudioPlayer extends FakeAudioPlayer {
  preloadResult = Promise.resolve();
  preparedUrl = "";
  activatedUrl = "";

  readonly preload = vi.fn(async (url: string, signal?: AbortSignal) => {
    await this.preloadResult;
    signal?.throwIfAborted();
    this.preparedUrl = url;
  });

  readonly clearPreloaded = vi.fn(() => { this.preparedUrl = ""; });

  readonly activatePreloaded = vi.fn(async (_fadeSeconds: number, onActivated?: () => void) => {
    if (!this.preparedUrl) return false;
    this.activatedUrl = this.preparedUrl;
    this.preparedUrl = "";
    this.setPlaybackPosition(0);
    await this.play();
    onActivated?.();
    return true;
  });
}

class FakePageLifecycle implements PageLifecycle {
  private listener: (() => void | Promise<void>) | undefined;

  onPageHide(listener: () => void | Promise<void>): () => void {
    this.listener = listener;
    return () => {
      if (this.listener === listener) this.listener = undefined;
    };
  }

  async emitPageHide(): Promise<void> {
    await this.listener?.();
  }
}

function diagnostics(): Diagnostics {
  return { info() {}, warn() {}, error() {} };
}

function scheduler(): TaskScheduler {
  return {
    delay: (callback) => {
      const handle = window.setTimeout(callback, 0);
      return () => window.clearTimeout(handle);
    },
    whenIdle: (callback) => {
      const handle = window.setTimeout(callback, 0);
      return () => window.clearTimeout(handle);
    },
  };
}

async function waitForLoad(audio: FakeAudioPlayer): Promise<void> {
  for (let attempt = 0; attempt < 5; attempt += 1) {
    if (audio.load.mock.calls.length) return;
    await Promise.resolve();
  }
  throw new Error("Expected the audio load to begin");
}

function restoredPlayback(queue: Track[], currentIndex: number): PersistedPlaybackState {
  return {
    ownerKey: "server|user",
    queue,
    currentIndex,
    position: 40,
    shuffled: false,
    repeatMode: "all",
    source: null,
    savedAt: "2026-08-01T00:00:00.000Z",
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

function track(id: string): Track {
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

function expectOwnedQueue(snapshot: readonly unknown[], source: Track[]): void {
  expect(snapshot).not.toBe(source);
  expect(Object.isFrozen(snapshot)).toBe(true);
  expectOwnedTrack(snapshot[0], source[0]);
}

function expectOwnedTrack(snapshot: unknown, source: Track | undefined): void {
  expect(snapshot).not.toBe(source);
  expect(Object.isFrozen(snapshot)).toBe(true);
  expect(Object.isFrozen((snapshot as Track).artistIds)).toBe(true);
  expect(Reflect.set(snapshot as object, "liked", true)).toBe(false);
}
