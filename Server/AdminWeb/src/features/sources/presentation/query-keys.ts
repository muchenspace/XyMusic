import type { SourceScan } from "@/features/sources/domain/models";

export interface SourceListQueryKeyParams {
  page: number;
  pageSize: number;
  cursor: string;
}

export interface SourceScansQueryKeyParams {
  page: number;
  pageSize: number;
  cursor: string;
}

export interface SourceBrowseQueryKeyParams {
  page: number;
  pageSize: number;
  cursor: string;
}

export const sourceQueryKeys = {
  list: (params: SourceListQueryKeyParams) => ["admin", "sources", "list", params] as const,
  sourcesPrefix: ["admin", "sources"] as const,
  scans: (sourceId: string, params: SourceScansQueryKeyParams) => ["admin", "sources", sourceId, "scans", params] as const,
  scansPrefix: (sourceId: string) => ["admin", "sources", sourceId, "scans"] as const,
  // A retry can reuse a run ID. A terminal snapshot must not inherit the
  // partial page cached during a running or earlier attempt.
  failures: (sourceId: string, scan: SourceScan | undefined, params: SourceScansQueryKeyParams) =>
    ["admin", "sources", sourceId, "failures", scan?.id ?? "", params, scan?.completedAt ?? scan?.startedAt] as const,
  failedFiles: (sourceId: string, params: SourceScansQueryKeyParams) =>
    ["admin", "sources", sourceId, "failed-files", null, params] as const,
  browse: (path: string, params: SourceBrowseQueryKeyParams) => ["admin", "sources", "browse", path, params] as const,
};
