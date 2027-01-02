import type { CancellationSignal } from "@/shared/application/cancellation";
import { adminApi } from "@/api/admin";
import { isRecord } from "@/api/http-core";
import type {
  SourceAdminGateway,
  SourceScanSubscription,
} from "@/features/sources/application/source-admin-gateway";
import type {
  DirectoryListing,
  FailedSourceFilePage,
  ScanFailurePage,
  LibrarySource,
  LibrarySourceInput,
  SourceScan,
  SourceScanPage,
  SourcePage,
  SourcePageQuery,
  StartSourceScanInput,
} from "@/features/sources/domain/models";

const SCAN_STATUSES = new Set<string>(["PENDING", "RUNNING", "COMPLETED", "FAILED", "CANCELLED"]);

function isSourceScan(value: unknown): value is SourceScan {
  return isRecord(value)
    && typeof value.id === "string"
    && typeof value.rootId === "string"
    && typeof value.status === "string"
    && SCAN_STATUSES.has(value.status)
    && typeof value.discoveredFiles === "number"
    && typeof value.processedFiles === "number"
    && typeof value.failedFiles === "number" && Number.isSafeInteger(value.failedFiles) && value.failedFiles >= 0
    && (value.lastError == null || typeof value.lastError === "string")
    && (value.lastErrorCode == null || typeof value.lastErrorCode === "string")
    && typeof value.cancelRequested === "boolean"
    && typeof value.createdAt === "string"
    && typeof value.updatedAt === "string";
}

export class HttpSourceAdminGateway implements SourceAdminGateway {
  list(query: SourcePageQuery, signal?: CancellationSignal): Promise<SourcePage> {
    return adminApi.sources(query, signal);
  }

  create(input: LibrarySourceInput): Promise<LibrarySource> {
    return adminApi.createSource(input);
  }

  update(sourceId: string, input: LibrarySourceInput & { expectedVersion: number }): Promise<LibrarySource> {
    return adminApi.updateSource(sourceId, input);
  }

  async delete(sourceId: string, expectedVersion: number): Promise<void> {
    await adminApi.deleteSource(sourceId, expectedVersion);
  }

  browse(path: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<DirectoryListing> {
    return adminApi.browseSourceDirectories(path, query, signal);
  }

  startScan(sourceId: string, input?: StartSourceScanInput): Promise<SourceScan> {
    return adminApi.scanSource(sourceId, input);
  }

  listScans(sourceId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<SourceScanPage> {
    return adminApi.scans(sourceId, query, signal);
  }

  listScanFailures(sourceId: string, scanId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<ScanFailurePage> {
    return adminApi.scanFailures(sourceId, scanId, query, signal);
  }

  listFailedFiles(sourceId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<FailedSourceFilePage> {
    return adminApi.failedSourceFiles(sourceId, query, signal);
  }

  async cancelScan(sourceId: string, scanId: string): Promise<void> {
    await adminApi.cancelScan(sourceId, scanId);
  }

  watchScan(
    sourceId: string,
    scanId: string,
    onProgress: (scan: SourceScan) => void,
    onError: () => void,
  ): SourceScanSubscription {
    const events = adminApi.scanEvents(sourceId, scanId);
    const progress = (event: Event) => {
      if (!(event instanceof MessageEvent) || typeof event.data !== "string") {
        onError();
        return;
      }
      let payload: unknown;
      try {
        payload = JSON.parse(event.data);
      } catch {
        onError();
        return;
      }
      if (!isSourceScan(payload) || payload.id !== scanId || payload.rootId !== sourceId) {
        onError();
        return;
      }
      onProgress(payload);
    };
    events.addEventListener("progress", progress);
    events.onerror = onError;
    return {
      close(): void {
        events.removeEventListener("progress", progress);
        events.onerror = null;
        events.close();
      },
    };
  }
}
