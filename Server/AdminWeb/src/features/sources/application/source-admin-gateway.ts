import type { CancellationSignal } from "@/shared/application/cancellation";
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

export interface SourceScanSubscription {
  close(): void;
}

export interface SourceAdminGateway {
  list(query: SourcePageQuery, signal?: CancellationSignal): Promise<SourcePage>;
  create(input: LibrarySourceInput): Promise<LibrarySource>;
  update(sourceId: string, input: LibrarySourceInput & { expectedVersion: number }): Promise<LibrarySource>;
  delete(sourceId: string, expectedVersion: number): Promise<void>;
  browse(path: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<DirectoryListing>;
  startScan(sourceId: string, input?: StartSourceScanInput): Promise<SourceScan>;
  listScans(sourceId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<SourceScanPage>;
  listScanFailures(sourceId: string, scanId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<ScanFailurePage>;
  listFailedFiles(sourceId: string, query: SourcePageQuery, signal?: CancellationSignal): Promise<FailedSourceFilePage>;
  cancelScan(sourceId: string, scanId: string): Promise<void>;
  watchScan(
    sourceId: string,
    scanId: string,
    onProgress: (scan: SourceScan) => void,
    onError: () => void,
  ): SourceScanSubscription;
}
