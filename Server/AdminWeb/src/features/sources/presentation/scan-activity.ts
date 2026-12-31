import { ref, type Ref } from "vue";
import type { SourceAdminGateway, SourceScanSubscription } from "@/features/sources/application/source-admin-gateway";
import type { ScanCachePort } from "@/features/sources/application/scan-cache-port";
import { canAdvanceScan, isTerminalScanStatus, submittedScanUpdate } from "@/features/sources/application/scan-queue-health";
import type { LibrarySource, SourceScan } from "@/features/sources/domain/models";

export type ScanSubmissionPhase = "SUBMITTING" | "QUEUED" | "FAILED";

export interface ScanSubmission {
  sourceId: string;
  sourceName: string;
  requestedAt: string;
  phase: ScanSubmissionPhase;
  scan?: SourceScan;
  error?: string;
}

interface ScanConnection {
  sourceId: string;
  scanId: string;
  subscription?: SourceScanSubscription;
  last?: SourceScan;
}

export interface ScanActivityOptions {
  gateway: Pick<SourceAdminGateway, "watchScan">;
  cache: ScanCachePort;
  /** Invoked once for a terminal transition observed over the stream or by polling. */
  onTerminal?: (sourceId: string, scan: SourceScan) => void;
}

/**
 * Scan activity for SourcesPage. It owns the SSE
 * subscription lifecycle, the optimistic submission snapshot and completion
 * bookkeeping, while the page keeps its own queries, notifications and dialogs.
 */
export interface ScanActivity {
  submission: Ref<ScanSubmission | undefined>;
  /** The source currently subscribed over SSE, used by the refetch policy. */
  subscribedSourceId: () => string | undefined;
  beginSubmission: (source: LibrarySource) => void;
  markQueued: (source: LibrarySource, scan: SourceScan) => void;
  markFailed: (source: LibrarySource, message: string) => void;
  connect: (sourceId: string, scanId: string) => void;
  close: () => void;
  /** Applies a scan-list refresh to the pending submission and completion tracking. */
  syncScanList: (sourceId: string, scans: readonly SourceScan[] | undefined) => void;
}

export function createScanActivity(options: ScanActivityOptions): ScanActivity {
  const submission = ref<ScanSubmission>();
  let connection: ScanConnection | undefined;
  const eventSourceId = ref<string>();
  // Track only active rows on the current page. Loading history is not a completion event.
  let activeSourceId = "";
  let activeIds = new Set<string>();

  function close(): void {
    const previous = connection;
    connection = undefined;
    eventSourceId.value = undefined;
    previous?.subscription?.close();
  }

  function beginSubmission(source: LibrarySource): void {
    submission.value = {
      sourceId: source.id,
      sourceName: source.name,
      requestedAt: new Date().toISOString(),
      phase: "SUBMITTING",
    };
  }

  function markQueued(source: LibrarySource, scan: SourceScan): void {
    submission.value = {
      sourceId: source.id,
      sourceName: source.name,
      requestedAt: scan.createdAt,
      phase: "QUEUED",
      scan,
    };
  }

  function markFailed(source: LibrarySource, message: string): void {
    submission.value = {
      sourceId: source.id,
      sourceName: source.name,
      requestedAt: new Date().toISOString(),
      phase: "FAILED",
      error: message,
    };
  }

  function finish(sourceId: string, scan: SourceScan): void {
    if (activeSourceId === sourceId) activeIds.delete(scan.id);
    if (submission.value?.scan?.id === scan.id) submission.value = undefined;
    if (connection?.sourceId === sourceId && connection.scanId === scan.id) close();
    options.onTerminal?.(sourceId, scan);
  }

  function connect(sourceId: string, scanId: string): void {
    if (connection?.sourceId === sourceId && connection.scanId === scanId) return;
    close();
    const current: ScanConnection = { sourceId, scanId };
    connection = current;
    eventSourceId.value = sourceId;
    const subscription = options.gateway.watchScan(sourceId, scanId, (scan) => {
      if (connection !== current || scan.id !== scanId || scan.rootId !== sourceId) return;
      if (current.last && !canAdvanceScan(current.last, scan)) return;
      current.last = scan;
      options.cache.upsertScan(sourceId, scan);
      if (isTerminalScanStatus(scan.status)) {
        finish(sourceId, scan);
        void options.cache.refreshCatalog();
      } else if (submission.value?.scan?.id === scanId) {
        submission.value = { ...submission.value, phase: "QUEUED", scan };
      }
    }, () => {
      if (connection !== current) return;
      close();
      if (submission.value?.scan?.id === scanId) submission.value = undefined;
      void options.cache.refresh();
    });
    if (current === connection) current.subscription = subscription;
    else subscription.close();
  }

  function syncScanList(sourceId: string, scans: readonly SourceScan[] | undefined): void {
    if (!sourceId || !scans) return;
    const current = submission.value;
    if (current?.sourceId === sourceId) {
      const update = submittedScanUpdate(current.scan?.id, scans);
      if (update.found) {
        submission.value = update.scan
          ? { ...current, phase: "QUEUED", scan: update.scan }
          : undefined;
      }
    }
    const nextActive = new Set<string>();
    let completed = false;
    for (const scan of scans) {
      if (scan.rootId !== sourceId) continue;
      if (!isTerminalScanStatus(scan.status)) {
        nextActive.add(scan.id);
      } else if ((sourceId === activeSourceId && activeIds.has(scan.id))
        || (connection?.sourceId === sourceId && connection.scanId === scan.id)
        || (current?.sourceId === sourceId && current.scan?.id === scan.id)) {
        finish(sourceId, scan);
        completed = true;
      }
    }
    activeSourceId = sourceId;
    activeIds = nextActive;
    if (completed) void options.cache.refreshCatalog();
  }

  return {
    submission,
    subscribedSourceId: () => eventSourceId.value,
    beginSubmission,
    markQueued,
    markFailed,
    connect,
    close,
    syncScanList,
  };
}
