import type { Page, PageQuery } from "@/shared/domain/pagination";

export interface LibrarySourceInput {
  name: string;
  path: string;
  mode: "READ_ONLY" | "READ_WRITE";
  enabled: boolean;
  scanOnStartup: boolean;
  scanIntervalMinutes: number | null;
  includePatterns: string[];
  excludePatterns: string[];
}

export interface SourceScan {
  id: string;
  rootId: string;
  status: "PENDING" | "RUNNING" | "COMPLETED" | "FAILED" | "CANCELLED";
  discoveredFiles: number;
  processedFiles: number;
  failedFiles: number;
  cancelRequested: boolean;
  startedAt?: string | null;
  completedAt?: string | null;
  lastError?: string | null;
  lastErrorCode?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface StartSourceScanInput {
  confirmEmptyCleanupRunId: string;
}

export interface LibrarySource {
  id: string;
  name: string;
  path: string;
  mode: "READ_ONLY" | "READ_WRITE";
  enabled: boolean;
  status: "UNKNOWN" | "READY" | "ERROR" | "SCANNING" | "DISABLED";
  scanOnStartup: boolean;
  scanIntervalMinutes: number | null;
  includePatterns: string[];
  excludePatterns: string[];
  fileCount: number;
  failedFileCount: number;
  trackCount: number;
  lastScanAt?: string | null;
  lastError?: string | null;
  latestRun?: SourceScan | null;
  version: number;
  createdAt: string;
  updatedAt: string;
}

export type SourcePageQuery = PageQuery & {
  page: number;
  pageSize: number;
};

export type SourceScanPage = Page<SourceScan>;

export interface ScanFileFailure {
  path: string;
  stage: "DISCOVERY" | "READ" | "PROBE" | "LYRICS" | "ARTWORK" | "RELOCATION" | "CATALOG";
  code: string;
  message: string;
}

export interface FailedSourceFile {
  id: string;
  path: string;
  status: "FAILED";
  lastError: string | null;
}

export type ScanFailurePage = Page<ScanFileFailure>;
export type FailedSourceFilePage = Page<FailedSourceFile>;

export type SourcePage = Page<LibrarySource>;

export interface DirectoryListing {
  path: string;
  directories: Array<{ name: string; path: string }>;
  page: number;
  pageSize: number;
  total: number;
  totalPages: number;
  nextCursor?: string;
}
