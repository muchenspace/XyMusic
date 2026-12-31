import { createScanActivity } from "@/features/sources/presentation/scan-activity";
import { describe, expect, it, vi } from "vitest";
import { sourceScanProgress, submittedScanUpdate } from "@/features/sources/application/scan-queue-health";
import type { SourceScan } from "@/features/sources/domain/models";

describe("source scan presentation", () => {
  it("shows an empty completed scan as complete", () => {
    expect(sourceScanProgress(scan({ status: "COMPLETED", discoveredFiles: 0, processedFiles: 0 }))).toBe(100);
  });

  it("clamps malformed progress values", () => {
    expect(sourceScanProgress(scan({ discoveredFiles: 5, processedFiles: 8 }))).toBe(100);
    expect(sourceScanProgress(scan({ discoveredFiles: 5, processedFiles: -2 }))).toBe(0);
  });

  it("updates an active submission from polling and clears terminal submissions", () => {
    const running = scan({ id: "scan-1", status: "RUNNING", processedFiles: 3 });
    expect(submittedScanUpdate("scan-1", [running])).toEqual({ found: true, scan: running });
    expect(submittedScanUpdate("scan-1", [scan({ id: "scan-1", status: "FAILED" })])).toEqual({ found: true, scan: null });
    expect(submittedScanUpdate("scan-1", [scan({ id: "scan-2" })])).toEqual({ found: false, scan: null });
  });
});

function scan(overrides: Partial<SourceScan> = {}): SourceScan {
  return {
    id: "scan-1",
    rootId: "source-1",
    status: "PENDING",
    discoveredFiles: 10,
    processedFiles: 0,
    failedFiles: 0,
    cancelRequested: false,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:00:00Z",
    ...overrides,
  };
}

function observeScans() {
  const connections: Array<{ progress: (scan: SourceScan) => void; error: () => void; close: () => void }> = [];
  const cache = { upsertScan: vi.fn(), refresh: vi.fn(), refreshCatalog: vi.fn() };
  const onTerminal = vi.fn();
  const activity = createScanActivity({
    gateway: {
      watchScan(_sourceId, _scanId, progress, error) {
        const connection = { progress, error, close: vi.fn() };
        connections.push(connection);
        return connection;
      },
    },
    cache,
    onTerminal,
  });
  return { activity, connections, cache, onTerminal };
}

describe("scan lifetime", () => {
  it("ignores obsolete stream callbacks even after reconnecting to the same run", () => {
    const { activity, connections, cache, onTerminal } = observeScans();
    activity.connect("source-1", "scan-1");
    activity.connect("source-1", "scan-1");
    expect(connections).toHaveLength(1);
    activity.close();
    activity.connect("source-1", "scan-1");
    connections[0]!.error();
    connections[0]!.progress(scan({ status: "COMPLETED" }));
    expect(connections[1]!.close).not.toHaveBeenCalled();
    expect(cache.refresh).not.toHaveBeenCalled();
    expect(cache.upsertScan).not.toHaveBeenCalled();
    const next = connections[1]!;
    next.progress(scan({ status: "RUNNING" }));
    next.progress(scan({ status: "PENDING" }));
    next.progress(scan({ status: "FAILED", rootId: "other" }));
    const done = scan({ status: "COMPLETED" });
    next.progress(done);
    next.error();
    activity.syncScanList("source-1", [done]);
    expect(cache.upsertScan).toHaveBeenCalledTimes(2);
    expect(cache.refreshCatalog).toHaveBeenCalledTimes(1);
    expect(cache.refresh).not.toHaveBeenCalled();
    expect(onTerminal).toHaveBeenCalledTimes(1);
    expect(next.close).toHaveBeenCalledTimes(1);
    expect(activity.subscribedSourceId()).toBeUndefined();
  });

  it("only refreshes the catalog for observed transitions, never for paging through history", () => {
    const { activity, connections, cache, onTerminal } = observeScans();
    activity.syncScanList("source-1", undefined);
    activity.syncScanList("source-1", [scan({ id: "old", status: "COMPLETED" })]);
    activity.syncScanList("source-1", [scan({ id: "older", status: "FAILED" })]);
    expect(cache.refreshCatalog).not.toHaveBeenCalled();
    activity.syncScanList("source-1", [scan({ status: "RUNNING" })]);
    activity.connect("source-1", "scan-1");
    connections[0]!.error();
    expect(cache.refresh).toHaveBeenCalledTimes(1);
    activity.syncScanList("source-1", [scan({ status: "COMPLETED" })]);
    activity.syncScanList("source-1", [scan({ status: "COMPLETED" })]);
    expect(cache.refreshCatalog).toHaveBeenCalledTimes(1);
    expect(onTerminal).toHaveBeenCalledTimes(1);
  });

  it("releases a subscription even if it terminates before registration returns", () => {
    const close = vi.fn();
    const activity = createScanActivity({
      gateway: { watchScan: (_source, _id, _progress, error) => { error(); return { close }; } },
      cache: { upsertScan: vi.fn(), refresh: vi.fn(), refreshCatalog: vi.fn() },
    });
    activity.connect("source-1", "scan-1");
    expect(close).toHaveBeenCalledOnce();
    expect(activity.subscribedSourceId()).toBeUndefined();
  });
});
