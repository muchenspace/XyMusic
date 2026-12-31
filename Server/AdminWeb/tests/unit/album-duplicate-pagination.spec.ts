import { effectScope } from "vue";
import { useAlbumMerge } from "@/features/music/presentation/use-album-merge";
import { HttpMusicAdminGateway } from "@/features/music/infrastructure/http-music-admin-gateway";
import { describe, expect, it, vi } from "vitest";
import type { MusicAdminGateway } from "@/features/music/application/music-admin-gateway";
import { MusicAdminUseCases } from "@/features/music/application/music-admin-use-cases";
import type { AlbumDuplicateGroup, AlbumDuplicateSummary, AlbumSummary } from "@/features/music/domain/models";

function album(id: string): AlbumSummary {
  return { id } as AlbumSummary;
}

function response(albumPage: number, albums: AlbumSummary[], albumTotal = 3, albumTotalPages = 2, albumNextCursor?: string): AlbumDuplicateSummary {
  const group: AlbumDuplicateGroup = {
    key: "same",
    title: "Same",
    primaryArtists: [],
    albums,
    albumPage,
    albumPageSize: 100,
    albumTotal,
    albumTotalPages,
    albumNextCursor,
  };
  return { groupCount: 1, duplicateAlbumCount: 2, groups: [group], page: 1, pageSize: 1, total: 1, totalPages: 1 };
}

describe("album duplicate member pagination", () => {
  it("loads every bounded member page before returning merge candidates", async () => {
    const getAlbumDuplicates = vi.fn()
      .mockResolvedValueOnce(response(1, [album("album-2"), album("album-3")], 3, 2, "album-cursor-2"))
      .mockResolvedValueOnce(response(2, [album("album-1")], 3, 2));
    const useCases = new MusicAdminUseCases({ getAlbumDuplicates } as unknown as MusicAdminGateway);

    const group = await useCases.getCompleteAlbumDuplicateGroup("album-1");

    expect(group?.albums.map((item) => item.id)).toEqual(["album-2", "album-3", "album-1"]);
    expect(getAlbumDuplicates).toHaveBeenNthCalledWith(1, {
      page: 1, pageSize: 1, albumId: "album-1", albumPage: 1, albumPageSize: 100,
    }, undefined);
    expect(getAlbumDuplicates).toHaveBeenNthCalledWith(2, {
      page: 1, pageSize: 1, albumId: "album-1", albumPage: 2, albumPageSize: 100,
      albumCursor: "album-cursor-2",
    }, undefined);
  });

  it("fails instead of silently returning an incomplete capped group", async () => {
    const getAlbumDuplicates = vi.fn().mockResolvedValue(response(1, [album("album-1")], 3, 1));
    const useCases = new MusicAdminUseCases({ getAlbumDuplicates } as unknown as MusicAdminGateway);

    await expect(useCases.getCompleteAlbumDuplicateGroup("album-1")).rejects.toThrow("cursor pagination stopped");
  });
});

it("stops pagination when cancelled between member pages", async () => {
  const controller = new AbortController();
  const gateway = new HttpMusicAdminGateway();
  const fetch = vi.spyOn(gateway, "getAlbumDuplicates").mockImplementation(async () => {
    controller.abort(new Error("cancelled"));
    return response(1, [album("first")], 3, 2, "next");
  });
  await expect(new MusicAdminUseCases(gateway).getCompleteAlbumDuplicateGroup("first", controller.signal))
    .rejects.toThrow("cancelled");
  expect(fetch).toHaveBeenCalledOnce();
});

it("rejects inconsistent data across cursor pages", async () => {
  const gateway = new HttpMusicAdminGateway();
  vi.spyOn(gateway, "getAlbumDuplicates")
    .mockResolvedValueOnce(response(1, [album("first")], 3, 2, "next"))
    .mockResolvedValueOnce(response(2, [album("second")], 2, 2));
  await expect(new MusicAdminUseCases(gateway).getCompleteAlbumDuplicateGroup("first")).rejects.toThrow("已变化");
});

it("keeps only the latest album request and releases it when the owner closes", async () => {
  const scope = effectScope();
  const signals: { readonly aborted: boolean }[] = [];
  const pending: Array<(value: AlbumDuplicateGroup) => void> = [];
  const notify = vi.fn();
  const merger = scope.run(() => useAlbumMerge({
    getCompleteAlbumDuplicateGroup: (_id, signal) => {
      if (!signal) throw new Error("expected cancellation");
      signals.push(signal);
      return new Promise<AlbumDuplicateGroup>((resolve) => pending.push(resolve));
    },
  }, notify))!;
  const first = merger.loadMerge("a", { kind: "album" });
  const second = merger.loadMerge("b", { kind: "group", key: "same" });
  expect(signals[0]?.aborted).toBe(true);
  pending[0]!(response(1, [album("a")]).groups[0]!);
  await first;
  expect(merger.mergeOpen.value).toBe(false);
  expect(merger.groupMergeLoadingKey.value).toBe("same");
  pending[1]!(response(1, [album("b")]).groups[0]!);
  await second;
  expect(merger.mergePreferredId.value).toBe("b");
  const last = merger.loadMerge("c", { kind: "album" });
  scope.stop();
  expect(signals[2]?.aborted).toBe(true);
  pending[2]!(response(1, [album("c")]).groups[0]!);
  await last;
  expect(merger.mergeOpen.value).toBe(false);
  expect(notify).not.toHaveBeenCalled();
});
