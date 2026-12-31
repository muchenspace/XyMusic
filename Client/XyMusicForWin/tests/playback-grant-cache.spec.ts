import { afterEach, describe, expect, it, vi } from "vitest";
import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import type { PlaybackGrant } from "../src/domain/music";
import type { CancellationSignal } from "../src/application/ports/Cancellation";
import { PlaybackGrantCache } from "../src/application/services/PlaybackGrantCache";

describe("playback grant cache resume freshness", () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it("reuses a grant with enough lifetime and refreshes one near expiry", async () => {
    vi.useFakeTimers();
    const now = new Date("2026-08-02T12:00:00.000Z");
    vi.setSystemTime(now);
    const playback = {
      grant: vi.fn()
        .mockResolvedValueOnce({
          streamUrl: "https://example.test/valid.mp3",
          expiresAt: new Date(now.getTime() + 60_000).toISOString(),
        })
        .mockResolvedValueOnce({
          streamUrl: "https://example.test/refreshed.mp3",
          expiresAt: new Date(now.getTime() + 300_000).toISOString(),
        }),
    };
    const cache = new PlaybackGrantCache(playback, Date.now, createCancellation);

    await cache.get("track-1");
    const valid = await cache.getForResume("track-1");

    expect(valid).toMatchObject({ refreshed: false, grant: { streamUrl: "https://example.test/valid.mp3" } });
    expect(playback.grant).toHaveBeenCalledOnce();

    vi.setSystemTime(new Date(now.getTime() + 35_000));
    const refreshed = await cache.getForResume("track-1");

    expect(refreshed).toMatchObject({ refreshed: true, grant: { streamUrl: "https://example.test/refreshed.mp3" } });
    expect(playback.grant).toHaveBeenCalledTimes(2);
  });
});

function deferredGrant() {
  let resolve!: (grant: PlaybackGrant) => void;
  const response = new Promise<PlaybackGrant>(done => { resolve = done; });
  return { response, resolve };
}

describe("grant request ownership", () => {
  const firstGrant = { streamUrl: "old", expiresAt: "" };
  const latestGrant = { streamUrl: "fresh", expiresAt: "" };

  it("shares overlapping lookups and leaves the active consumer alive", async () => {
    const pending = deferredGrant();
    const grant = vi.fn((_id: string, _signal?: CancellationSignal) => pending.response);
    const cache = new PlaybackGrantCache({ grant }, Date.now, createCancellation);
    const controller = new AbortController();
    const first = cache.get("one", controller.signal);
    const second = cache.getForResume("one");
    controller.abort();
    await expect(first).rejects.toMatchObject({ name: "AbortError" });
    expect(grant).toHaveBeenCalledOnce();
    expect(grant.mock.calls[0]![1]?.aborted).toBe(false);
    pending.resolve(latestGrant);
    await expect(second).resolves.toEqual({ refreshed: true, grant: latestGrant });
    await expect(cache.getForResume("one")).resolves.toEqual({ refreshed: false, grant: latestGrant });
  });

  it("distributes a transport failure and releases every listener before retry", async () => {
    const failure = new Error("network unavailable");
    const grant = vi.fn().mockRejectedValueOnce(failure).mockResolvedValueOnce(latestGrant);
    const cache = new PlaybackGrantCache({ grant }, Date.now, createCancellation);
    const controller = new AbortController();
    const remove = vi.spyOn(controller.signal, "removeEventListener");
    const outcomes = await Promise.allSettled([
      cache.get("one", controller.signal),
      cache.getForResume("one", controller.signal),
    ]);
    expect(outcomes).toEqual(Array(2).fill({ status: "rejected", reason: failure }));
    expect(remove).toHaveBeenCalledTimes(2);
    await expect(cache.get("one")).resolves.toEqual(latestGrant);
    expect(grant).toHaveBeenCalledTimes(2);
  });

  it.each(["force", "invalidate", "clear", "last consumer"])("prevents stale cache writes after %s", async (action) => {
    const pending = deferredGrant();
    const grant = vi.fn((_id: string, _signal?: CancellationSignal) => Promise.resolve(latestGrant))
      .mockReturnValueOnce(pending.response);
    const cache = new PlaybackGrantCache({ grant }, Date.now, createCancellation);
    const controller = new AbortController();
    const obsolete = cache.get("one", controller.signal);
    const rejected = expect(obsolete).rejects.toMatchObject({ name: "AbortError" });
    if (action === "clear") cache.clear();
    if (action === "invalidate") cache.invalidate("one");
    if (action === "last consumer") controller.abort();
    // A replacement can start synchronously inside the same input event.
    const current = cache.get("one", undefined, action === "force");
    await rejected;
    expect(grant.mock.calls[0]![1]?.aborted).toBe(true);
    await expect(current).resolves.toEqual(latestGrant);
    pending.resolve(firstGrant);
    await pending.response;
    await expect(cache.get("one")).resolves.toEqual(latestGrant);
    expect(grant).toHaveBeenCalledTimes(2);
  });
});
