import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { describe, expect, it, vi } from "vitest";
import type { ArtworkCancellation, ArtworkPaletteExtractor } from "../src/application/ports/ArtworkPaletteExtractor";
import { ArtworkPaletteService } from "../src/application/services/ArtworkPaletteService";
import type { ArtworkPalette } from "../src/domain/artworkPalette";

const RED_PALETTE: ArtworkPalette = [{ color: { r: 192, g: 48, b: 56 }, weight: 1 }];
const BLUE_PALETTE: ArtworkPalette = [{ color: { r: 42, g: 98, b: 184 }, weight: 1 }];
const GREEN_PALETTE: ArtworkPalette = [{ color: { r: 40, g: 146, b: 68 }, weight: 1 }];

describe("artwork palette service", () => {
  it("promotes a running preview to the active cover without restarting the extraction", async () => {
    const resolvers: Array<(value: ArtworkPalette) => void> = [];
    const extract = vi.fn(() => new Promise<ArtworkPalette>(resolve => resolvers.push(resolve)));
    const service = new ArtworkPaletteService(createCancellation, { extract, dispose: vi.fn() });
    const preview = service.prefetch("https://music.test/cover.jpg", "same");
    const active = service.load("https://music.test/cover.jpg", "same");
    expect(extract).toHaveBeenCalledOnce();
    const other = service.prefetch("https://music.test/new.jpg", "other");
    resolvers[0]!(RED_PALETTE);
    resolvers[1]!(BLUE_PALETTE);
    await Promise.all([preview, other]);
    await expect(active).resolves.toEqual({ kind: "resolved", palette: RED_PALETTE });
    expect(service.peek("https://music.test/new.jpg", "other")).toBe(BLUE_PALETTE);
  });

  it("caches palettes by stable cacheKey and evicts the least recently used entry", async () => {
    const extract = vi.fn(async (url: string) => {
      if (url.includes("a")) return RED_PALETTE;
      if (url.includes("b")) return BLUE_PALETTE;
      return GREEN_PALETTE;
    });
    const service = new ArtworkPaletteService(createCancellation, { extract, dispose: vi.fn() }, 2);

    expect(await service.load("https://music.test/a.jpg", "asset-a:1")).toEqual({ kind: "resolved", palette: RED_PALETTE });
    expect(await service.load("https://music.test/a-rehosted.jpg", "asset-a:1")).toEqual({ kind: "resolved", palette: RED_PALETTE });
    expect(extract).toHaveBeenCalledTimes(1);

    await service.load("https://music.test/b.jpg", "asset-b:1");
    expect(service.peek("https://music.test/a.jpg", "asset-a:1")).toEqual(RED_PALETTE);

    await service.load("https://music.test/c.jpg", "asset-c:1");
    expect(service.peek("https://music.test/b.jpg", "asset-b:1")).toBeUndefined();
    expect(service.peek("https://music.test/a.jpg", "asset-a:1")).toEqual(RED_PALETTE);
    expect(service.peek("https://music.test/c.jpg", "asset-c:1")).toEqual(GREEN_PALETTE);
  });

  it("deduplicates concurrent loads for the same artwork identity", async () => {
    let resolvePending!: (palette: ArtworkPalette | null) => void;
    const extract = vi.fn(() => new Promise<ArtworkPalette | null>((resolve) => {
      resolvePending = resolve;
    }));
    const service = new ArtworkPaletteService(createCancellation, { extract, dispose: vi.fn() });

    const first = service.load("https://music.test/cover.jpg", "asset-1:v1");
    const second = service.load("https://music.test/cover.jpg", "asset-1:v1");
    expect(extract).toHaveBeenCalledTimes(1);

    resolvePending(BLUE_PALETTE);
    expect(await Promise.all([first, second])).toEqual([
      { kind: "resolved", palette: BLUE_PALETTE },
      { kind: "resolved", palette: BLUE_PALETTE },
    ]);
  });

  it("aborts superseded requests and marks them stale during rapid track skipping", async () => {
    const signals: ArtworkCancellation[] = [];
    const resolvers: Array<(palette: ArtworkPalette | null) => void> = [];
    const extractor: ArtworkPaletteExtractor = {
      dispose: vi.fn(),
      extract: vi.fn((_url, signal) => {
        signals.push(signal);
        return new Promise<ArtworkPalette | null>((resolve) => {
          resolvers.push(resolve);
        });
      }),
    };
    const service = new ArtworkPaletteService(createCancellation, extractor);

    const first = service.load("https://music.test/first.jpg", "k1");
    const second = service.load("https://music.test/second.jpg", "k2");

    expect(signals[0]?.aborted).toBe(true);
    expect(signals[1]?.aborted).toBe(false);

    resolvers[0]!(RED_PALETTE);
    resolvers[1]!(BLUE_PALETTE);

    expect(await first).toEqual({ kind: "cancelled" });
    expect(await second).toEqual({ kind: "resolved", palette: BLUE_PALETTE });
    expect(service.peek("https://music.test/first.jpg", "k1")).toBeUndefined();
  });

  it("does not permanently cache transient extraction failures and clears cache on server switch", async () => {
    let attempts = 0;
    const extract = vi.fn(async () => {
      attempts += 1;
      if (attempts === 1) throw new Error("network hiccup");
      return RED_PALETTE;
    });
    const service = new ArtworkPaletteService(createCancellation, { extract, dispose: vi.fn() });

    expect(await service.load("https://music.test/cover.jpg", "k1")).toMatchObject({ kind: "failed" });
    expect(await service.load("https://music.test/cover.jpg", "k1")).toEqual({ kind: "resolved", palette: RED_PALETTE });
    expect(extract).toHaveBeenCalledTimes(2);

    service.clear();
    expect(service.peek("https://music.test/cover.jpg", "k1")).toBeUndefined();
  });

  it("caches resolved null extractions in a bounded negative cache cleared by clear()", async () => {
    const extract = vi.fn(async () => null);
    const service = new ArtworkPaletteService(createCancellation, { extract, dispose: vi.fn() }, 2);

    expect(await service.load("https://music.test/missing-a.jpg", "miss-a")).toEqual({ kind: "empty" });
    expect(await service.load("https://music.test/missing-a.jpg", "miss-a")).toEqual({ kind: "empty" });
    expect(extract).toHaveBeenCalledTimes(1);

    await service.prefetch("https://music.test/missing-a.jpg", "miss-a");
    expect(extract).toHaveBeenCalledTimes(1);

    await service.load("https://music.test/missing-b.jpg", "miss-b");
    await service.load("https://music.test/missing-c.jpg", "miss-c");
    expect(extract).toHaveBeenCalledTimes(3);

    // miss-a was evicted when miss-c filled the bounded cache.
    await service.load("https://music.test/missing-a.jpg", "miss-a");
    expect(extract).toHaveBeenCalledTimes(4);

    service.clear();
    await service.load("https://music.test/missing-a.jpg", "miss-a");
    expect(extract).toHaveBeenCalledTimes(5);
  });

  it("prefetches palettes into cache without cancelling an active load and aborts prefetch on clear", async () => {
    const signals: ArtworkCancellation[] = [];
    const resolvers: Array<(palette: ArtworkPalette | null) => void> = [];
    const extractor: ArtworkPaletteExtractor = {
      dispose: vi.fn(),
      extract: vi.fn((_url, signal) => {
        signals.push(signal);
        return new Promise<ArtworkPalette | null>((resolve) => {
          resolvers.push(resolve);
        });
      }),
    };
    const service = new ArtworkPaletteService(createCancellation, extractor);

    const active = service.load("https://music.test/active.jpg", "active");
    const warmed = service.prefetch("https://music.test/handoff.jpg", "handoff");

    expect(signals[0]?.aborted).toBe(false);
    expect(signals[1]?.aborted).toBe(false);

    resolvers[1]!(BLUE_PALETTE);
    await warmed;
    expect(service.peek("https://music.test/handoff.jpg", "handoff")).toEqual(BLUE_PALETTE);

    resolvers[0]!(RED_PALETTE);
    expect(await active).toEqual({ kind: "resolved", palette: RED_PALETTE });

    const cancelled = service.prefetch("https://music.test/next.jpg", "next");
    service.clear();
    expect(signals[2]?.aborted).toBe(true);
    resolvers[2]!(GREEN_PALETTE);
    await cancelled;
    expect(service.peek("https://music.test/next.jpg", "next")).toBeUndefined();
  });

  it("ignores a late success after clearing and disposes the worker exactly once", async () => {
    let finish!: (value: ArtworkPalette) => void;
    const dispose = vi.fn();
    const extract = vi.fn(() => new Promise<ArtworkPalette>(resolve => { finish = resolve; }));
    const service = new ArtworkPaletteService(createCancellation, { extract, dispose });
    const active = service.load("one", "id");
    service.clear();
    finish(RED_PALETTE);
    await expect(active).resolves.toEqual({ kind: "cancelled" });
    expect(service.peek("two", "id")).toBeUndefined();
    service.dispose();
    service.dispose();
    await expect(service.load("two")).resolves.toEqual({ kind: "cancelled" });
    expect(dispose).toHaveBeenCalledTimes(1);
    expect(extract).toHaveBeenCalledTimes(1);
  });
});
