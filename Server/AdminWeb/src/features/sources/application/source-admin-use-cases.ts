import type { CancellationSignal } from "@/shared/application/cancellation";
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

export class SourceAdminUseCases {
  constructor(private readonly gateway: SourceAdminGateway) {}

  list(query: SourcePageQuery, signal?: CancellationSignal): Promise<SourcePage> {
    return this.gateway.list(query, signal);
  }

  save(sourceId: string | null, input: LibrarySourceInput, expectedVersion?: number): Promise<LibrarySource> {
    if (!sourceId) return this.gateway.create(input);
    if (!Number.isSafeInteger(expectedVersion) || (expectedVersion ?? 0) < 1) {
      throw new Error("音源版本无效，请刷新后重试");
    }
    return this.gateway.update(sourceId, { ...input, expectedVersion: expectedVersion! });
  }

  delete(sourceId: string, expectedVersion: number): Promise<void> {
    return this.gateway.delete(sourceId, expectedVersion);
  }

  browse(path: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<DirectoryListing> {
    return this.gateway.browse(path, query, signal);
  }

  startScan(sourceId: string, input?: StartSourceScanInput): Promise<SourceScan> {
    return this.gateway.startScan(sourceId, input);
  }

  listScans(sourceId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<SourceScanPage> {
    return this.gateway.listScans(sourceId, query, signal);
  }

  listScanFailures(sourceId: string, scanId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<ScanFailurePage> {
    return this.gateway.listScanFailures(sourceId, scanId, query, signal);
  }

  listFailedFiles(sourceId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<FailedSourceFilePage> {
    return this.gateway.listFailedFiles(sourceId, query, signal);
  }

  cancelScan(sourceId: string, scanId: string): Promise<void> {
    return this.gateway.cancelScan(sourceId, scanId);
  }

  watchScan(
    sourceId: string,
    scanId: string,
    onProgress: (scan: SourceScan) => void,
    onError: () => void,
  ): SourceScanSubscription {
    return this.gateway.watchScan(sourceId, scanId, onProgress, onError);
  }
}
