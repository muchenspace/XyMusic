import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { flushPromises, mount } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";
import type { PlaybackSnapshot, PlaybackSnapshotRepository } from "../src/application/ports/PlaybackSnapshotRepository";
import { PlaybackHandoff } from "../src/application/services/PlaybackHandoff";
import { LocalPlaybackStateRepository } from "../src/infrastructure/playback/LocalPlaybackStateRepository";
import PlaybackHandoffCapsule from "../src/presentation/components/PlaybackHandoffCapsule.vue";
import { FakePlaybackSession } from "./support/FakePlaybackSession";

const occurredAt = "2026-12-16T09:00:00.000Z";
function snapshot(revision = 1): PlaybackSnapshot {
  const track = {
    id: "a", title: "晴天", artist: "歌手", artistIds: [], album: "专辑",
    coverUrl: "", duration: 210, liked: false, publishedAt: "",
  };
  return {
    revision, sourcePlatform: "ANDROID", queueId: "remote", occurredAt, state: "PAUSED", pauseId: `pause-${revision}`,
    tracks: [track, { ...track, id: "b" }, track], currentIndex: 2, positionMs: 155_250,
  };
}

function harness() {
  const values = new Map<string, string>();
  const local = new LocalPlaybackStateRepository({
    getItem: (key) => values.get(key) ?? null,
    setItem: (key, value) => { values.set(key, value); },
    removeItem: (key) => { values.delete(key); },
  });
  const readSnapshot = vi.fn<PlaybackSnapshotRepository["readSnapshot"]>().mockResolvedValue(snapshot());
  const writeSnapshot = vi.fn<PlaybackSnapshotRepository["writeSnapshot"]>().mockResolvedValue("saved");
  const confirmPlayback = vi.fn<PlaybackSnapshotRepository["confirmPlayback"]>().mockResolvedValue(true);
  const player = new FakePlaybackSession();
  const present = vi.fn();
  const delay = vi.fn((_callback: () => void, _ms: number) => vi.fn());
  let id = 0;
  const handoff = new PlaybackHandoff(
    createCancellation,
    player, { readSnapshot, writeSnapshot, confirmPlayback }, local, { next: () => `queue-${++id}` },
    () => occurredAt, { delay, whenIdle: vi.fn() }, { info: vi.fn(), warn: vi.fn(), error: vi.fn() },
  );
  const owner = "https://music.test|one";
  handoff.attach(owner, present);
  return { owner, handoff, player, readSnapshot, writeSnapshot, confirmPlayback, local, present, delay };
}

describe("cross-device playback", () => {
  it("leaves the local queue alone until accepted and remembers expired prompts per owner", async () => {
    const { handoff, player, readSnapshot, present, delay, owner } = harness();
    expect(handoff.preference).toBe("capsule");
    await handoff.check();
    expect(player.state().queue).toHaveLength(0);
    expect(present).toHaveBeenLastCalledWith(snapshot());
    const shown = present.mock.calls[0]![0];
    expect(delay).not.toHaveBeenCalledWith(expect.any(Function), 8_000);
    handoff.markPresented(shown);
    handoff.markPresented(shown);
    const expiry = delay.mock.calls.filter(([, ms]) => ms === 8_000);
    expect(expiry).toHaveLength(1);
    expiry[0]![0]();
    expect(present).toHaveBeenLastCalledWith(null);
    expect(await handoff.accept()).toBe(false);
    handoff.attach(owner, present);
    await handoff.check();
    expect(present).toHaveBeenCalledTimes(2);
    readSnapshot.mockResolvedValueOnce(snapshot(2));
    await handoff.check();
    await expect(handoff.accept()).resolves.toBe(true);
    expect(player.state()).toMatchObject({ isPlaying: true, currentIndex: 2, currentTime: 155.25 });
    expect(await handoff.accept()).toBe(false);
    player.update({ isPlaying: false });
    handoff.attach("https://other.test|one", present);
    await handoff.check();
    expect(present).toHaveBeenLastCalledWith(snapshot());
    handoff.detach();
  });

  it("offers an interrupted entrance again and rejects late acknowledgements for another entry or account", async () => {
    const { handoff, present, readSnapshot, local, owner } = harness();
    const first = snapshot();
    readSnapshot.mockResolvedValueOnce(first);
    await handoff.check();
    handoff.dismiss();
    handoff.markPresented(first);
    expect(local.readHandoffProgress(owner).handledRevision).toBe(0);
    const second = snapshot();
    readSnapshot.mockResolvedValueOnce(second);
    await handoff.check();
    expect(present.mock.lastCall![0]).toBe(second);
    handoff.markPresented(first);
    expect(local.readHandoffProgress(owner).handledRevision).toBe(0);
    handoff.attach("other", present);
    await handoff.check();
    handoff.markPresented(second);
    expect(local.readHandoffProgress("other").handledRevision).toBe(0);
    handoff.detach();
  });

  it("remembers an explicit dismissal even during entrance, without claiming the pause", async () => {
    const { handoff, present, local, owner, confirmPlayback } = harness();
    await handoff.check();
    handoff.ignore();
    expect(local.readHandoffProgress(owner)).toMatchObject({ handledRevision: 1, handledPauseId: "pause-1" });
    expect(present).toHaveBeenLastCalledWith(null);
    expect(confirmPlayback).not.toHaveBeenCalled();
    present.mockClear();
    await handoff.check();
    expect(present).not.toHaveBeenCalled();
    handoff.detach();
  });

  it("never interrupts local playback or accepts a resumed or previously offered pause", async () => {
    const { player, handoff, present, confirmPlayback, readSnapshot } = harness();
    player.update({ isPlaying: true });
    await handoff.check();
    expect(readSnapshot).not.toHaveBeenCalled();
    player.update({ isPlaying: false });
    await handoff.check();
    confirmPlayback.mockResolvedValueOnce(false);
    expect(await handoff.accept()).toBe(false);
    expect(confirmPlayback).toHaveBeenCalledWith(snapshot(), true, expect.anything());
    expect(player.state().queue).toHaveLength(0);
    present.mockClear();
    readSnapshot.mockResolvedValueOnce({ ...snapshot(), revision: 2, positionMs: 7_000 });
    await handoff.check();
    expect(present).not.toHaveBeenCalled();
    handoff.detach();
  });

  it("withdraws a stale prompt without discovering another queue or claiming the pause", async () => {
    const { handoff, confirmPlayback, delay, present, readSnapshot } = harness();
    await handoff.check();
    confirmPlayback.mockResolvedValueOnce(false);
    const recheck = delay.mock.calls.find(([, ms]) => ms === 1_000)!;
    await recheck[0]();
    expect(confirmPlayback).toHaveBeenCalledWith(snapshot(), false, expect.anything());
    expect(present).toHaveBeenLastCalledWith(null);
    expect(readSnapshot).toHaveBeenCalledOnce();
    expect(await handoff.accept()).toBe(false);
    handoff.detach();
  });

  it("keeps local playback that started while a claim was in flight", async () => {
    const { handoff, player, confirmPlayback, local, owner } = harness();
    await handoff.check();
    const claiming = handoff.accept();
    expect(local.readHandoffProgress(owner).handledPauseId).toBe("pause-1");
    player.update({ isPlaying: true });
    expect(await claiming).toBe(false);
    expect(confirmPlayback.mock.calls[0]![2].aborted).toBe(true);
    expect(player.state().queue).toHaveLength(0);
    handoff.detach();
  });

  it("applies silent mode only when idle and never echoes a passive restore", async () => {
    const { handoff, local, player, present, readSnapshot, writeSnapshot, owner } = harness();
    handoff.setMode("silent");
    expect(local.readHandoffMode()).toBe("silent");
    player.update({ isPlaying: true });
    await handoff.check();
    expect(readSnapshot).not.toHaveBeenCalled();
    player.update({ isPlaying: false });
    await handoff.check();
    expect(player.state()).toMatchObject({ isPlaying: false, currentIndex: 2, currentTime: 155.25 });
    expect(local.readHandoffProgress(owner).handledPauseId).toBe("pause-1");
    expect(writeSnapshot).not.toHaveBeenCalled();
    expect(present).not.toHaveBeenCalled();
    handoff.detach();
  });

  it("drops late responses after a manual change, a background transition or an account change", async () => {
    const { handoff, player, present, readSnapshot } = harness();
    const first = handoff.check();
    player.update({ playbackIntentVersion: 2 });
    await first;
    const second = handoff.check();
    handoff.dismiss();
    await second;
    const third = handoff.check();
    handoff.attach("other", present);
    await third;
    expect(readSnapshot.mock.calls.every(([signal]) => signal.aborted)).toBe(true);
    expect(present).not.toHaveBeenCalled();
    handoff.detach();
  });

  it("publishes a full queue once, retries a conflicting delta and rejects older playback", async () => {
    const { handoff, player, writeSnapshot, present, owner, local } = harness();
    const first = snapshot();
    player.emitCheckpoint(first);
    await flushPromises();
    expect(writeSnapshot.mock.calls[0]![0]).toEqual({
      queueId: "queue-1", trackIds: ["a", "b", "a"], currentIndex: 2, positionMs: 155_250, state: "PAUSED", pauseId: first.pauseId, occurredAt,
    });
    writeSnapshot.mockResolvedValueOnce("queue-conflict");
    player.emitCheckpoint({ ...first, positionMs: 160_000 });
    await flushPromises();
    expect(writeSnapshot.mock.calls[1]![0]).not.toHaveProperty("trackIds");
    expect(writeSnapshot.mock.calls[2]![0]).toMatchObject({
      queueId: "queue-1", trackIds: ["a", "b", "a"], positionMs: 160_000, occurredAt: "2026-12-16T09:00:00.001Z",
    });
    player.emitCheckpoint({ ...first, tracks: [...first.tracks].reverse().slice(1), currentIndex: 1 });
    await flushPromises();
    expect(writeSnapshot.mock.calls[3]![0]).toMatchObject({ queueId: "queue-2", trackIds: ["b", "a"] });
    expect(local.readHandoffProgress(owner).lastLocalEventMs).toBe(Date.parse(occurredAt) + 2);
    await handoff.check();
    expect(present).not.toHaveBeenCalled();
    handoff.detach();
  });

  it("coalesces queued progress, retries the newest full queue and cancels on detach", async () => {
    const { handoff, player, writeSnapshot } = harness();
    const first = snapshot();
    player.emitCheckpoint(first);
    await flushPromises();
    writeSnapshot.mockResolvedValueOnce("queue-conflict");
    player.emitCheckpoint({ ...first, positionMs: 160_000 });
    player.emitCheckpoint({ ...first, positionMs: 161_000 });
    player.emitCheckpoint({ ...first, positionMs: 162_000 });
    await flushPromises();
    expect(writeSnapshot).toHaveBeenCalledTimes(3);
    expect(writeSnapshot.mock.calls[2]![0]).toMatchObject({ trackIds: ["a", "b", "a"], positionMs: 162_000 });
    handoff.detach();
    player.emitCheckpoint(first);
    expect(writeSnapshot.mock.calls[2]![1].aborted).toBe(true);
    expect(writeSnapshot).toHaveBeenCalledTimes(3);
  });

  it("shows the other device, song and position, with independent resume and dismiss actions", async () => {
    const wrapper = mount(PlaybackHandoffCapsule, { props: { snapshot: snapshot(), busy: false, opening: false } });
    expect(wrapper.text()).toContain("手机端");
    expect(wrapper.text()).toContain("晴天");
    expect(wrapper.text()).toContain("02:35");
    await wrapper.get(".handoff-close").trigger("click");
    expect(wrapper.emitted("dismiss")).toEqual([[]]);
    expect(wrapper.emitted("accept")).toBeUndefined();
    await wrapper.get(".handoff-resume").trigger("click");
    expect(wrapper.emitted("accept")).toHaveLength(1);
    wrapper.unmount();
  });
});
