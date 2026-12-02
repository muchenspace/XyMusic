import { adminApi } from "@/api/admin";
import type {
  SourceAdminGateway,
  SourceScanSubscription,
} from "@/features/sources/application/source-admin-gateway";
import type {
  DirectoryListing,
  LibrarySource,
  LibrarySourceInput,
  SourceProcessingSummary,
  SourceScan,
  SourceScanPage,
  SourcePage,
  SourcePageQuery,
  StartSourceScanInput,
} from "@/features/sources/domain/models";

export class HttpSourceAdminGateway implements SourceAdminGateway {
  list(query: SourcePageQuery, signal?: AbortSignal): Promise<SourcePage> {
    return adminApi.sources(query, signal);
  }

  create(input: LibrarySourceInput): Promise<LibrarySource> {
    return adminApi.createSource(input);
  }

  update(sourceId: string, input: LibrarySourceInput & { expectedVersion: number }): Promise<LibrarySource> {
    return adminApi.updateSource(sourceId, input);
  }

  async delete(sourceId: string, expectedVersion: number, archiveCatalog = false): Promise<void> {
    await adminApi.deleteSource(sourceId, expectedVersion, archiveCatalog);
  }

  browse(path: string, query: SourcePageQuery, signal?: AbortSignal): Promise<DirectoryListing> {
    return adminApi.browseSourceDirectories(path, query, signal);
  }

  startScan(sourceId: string, input?: StartSourceScanInput): Promise<SourceScan> {
    return adminApi.scanSource(sourceId, input);
  }

  processing(sourceId: string, signal?: AbortSignal): Promise<SourceProcessingSummary> {
    return adminApi.sourceProcessing(sourceId, signal);
  }

  listScans(sourceId: string, query: SourcePageQuery, signal?: AbortSignal): Promise<SourceScanPage> {
    return adminApi.scans(sourceId, query, signal);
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
      try {
        onProgress(JSON.parse((event as MessageEvent<string>).data) as SourceScan);
      } catch {
        onError();
      }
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
