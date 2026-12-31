import { afterEach, describe, expect, it, vi } from "vitest";
import { QueryObserver } from "@tanstack/vue-query";
import { scanCachePort, applyTrackMetadataVersion, invalidateAdminMusicQueries, queryClient, shouldNotifyQueryError } from "@/app/query-client";

afterEach(() => {
  vi.restoreAllMocks();
  queryClient.clear();
});

describe("query error notifications", () => {
  it("keeps initial page errors in the page instead of duplicating them as toasts", () => {
    expect(shouldNotifyQueryError(undefined)).toBe(false);
  });

  it("notifies when a background refresh fails over cached data", () => {
    expect(shouldNotifyQueryError({ items: [] })).toBe(true);
    expect(shouldNotifyQueryError(null)).toBe(true);
  });

  it("refreshes only visible catalog lists while keeping inactive pages stale", async () => {
    const invalidate = vi.spyOn(queryClient, "invalidateQueries")
      .mockImplementation(async () => undefined);

    await invalidateAdminMusicQueries();

    const calls = invalidate.mock.calls.map(([filters]) => {
      const resolved = typeof filters === "function" ? filters() : filters;
      return [resolved?.queryKey, resolved?.refetchType];
    });
    expect(calls).toEqual(expect.arrayContaining([
      [["admin", "tracks"], "active"],
      [["admin", "albums"], "active"],
      [["admin", "artists"], "active"],
      [["admin", "track"], "active"],
      [["admin", "album"], "active"],
      [["admin", "dashboard"], "active"],
    ]));
    expect(calls).toHaveLength(6);
  });

  it("refetches the visible album once and marks the removed album stale", async () => {
    const removed = ["admin", "album", "removed", { page: 1 }];
    const survivor = ["admin", "album", "survivor", { page: 1 }];
    const removedFetch = vi.fn(async () => "removed");
    const survivorFetch = vi.fn(async () => "survivor");
    queryClient.setQueryData(removed, "removed");
    queryClient.setQueryData(survivor, "survivor");
    const unsubscribeRemoved = new QueryObserver(queryClient, { queryKey: removed, queryFn: removedFetch }).subscribe(() => {});
    const unsubscribeSurvivor = new QueryObserver(queryClient, { queryKey: survivor, queryFn: survivorFetch }).subscribe(() => {});
    try {
      await invalidateAdminMusicQueries({ removedAlbumId: "removed" });
      expect(survivorFetch).toHaveBeenCalledTimes(1);
      expect(removedFetch).not.toHaveBeenCalled();
      expect(queryClient.getQueryState(removed)?.isInvalidated).toBe(true);
    } finally {
      unsubscribeRemoved();
      unsubscribeSurvivor();
    }
  });

  it("advances a metadata version without rewriting unrelated cached pages", () => {
    const pageOne = ["admin", "tracks", { page: 1 }];
    const pageTwo = ["admin", "tracks", { page: 2 }];
    queryClient.setQueryData(pageOne, { items: [{ id: "track-1", metadataVersion: 2 }] });
    queryClient.setQueryData(pageTwo, { items: [{ id: "track-2", metadataVersion: 4 }] });
    const setQueryData = vi.spyOn(queryClient, "setQueryData");
    applyTrackMetadataVersion("track-1", 3);
    expect(queryClient.getQueryData(pageOne)).toEqual({ items: [{ id: "track-1", metadataVersion: 3 }] });
    expect(setQueryData).not.toHaveBeenCalledWith(pageTwo, expect.anything());
  });
});

it("invalidates album details and the dashboard once after a source scan", async () => {
  const invalidate = vi.spyOn(queryClient, "invalidateQueries").mockResolvedValue();
  await scanCachePort.refreshCatalog();
  const keys = invalidate.mock.calls.map(([filter]) => (typeof filter === "function" ? filter() : filter)?.queryKey);
  expect(keys).toContainEqual(["admin", "album"]);
  expect(keys.filter((key) => key?.[1] === "dashboard")).toHaveLength(1);
});
