import type { ScanFileFailure, SourceScan } from "@/features/sources/domain/models";

export const SCAN_QUEUE_WARNING_MS = 30_000;

export const scanStageLabel: Record<ScanFileFailure["stage"], string> = {
  DISCOVERY: "目录遍历",
  READ: "文件读取",
  PROBE: "音频解析",
  LYRICS: "歌词读取",
  ARTWORK: "封面处理",
  RELOCATION: "路径核对",
  CATALOG: "曲库读写",
};

export interface ScanNotice {
  kind: "error" | "warning" | "success";
  title: string;
  detail: string;
}

export function scanNotice(scan: SourceScan): ScanNotice | null {
  if (scan.status === "FAILED") {
    const allFailed = scan.lastErrorCode === "LIBRARY_SCAN_ALL_FILES_FAILED";
    return {
      kind: "error",
      title: allFailed ? "全部文件扫描失败" : "扫描失败",
      detail: allFailed
        ? `本次扫描的 ${scan.failedFiles} 个文件全部失败，请查看失败明细。`
        : scan.lastError ?? "扫描任务中断，请使用扫描 ID 查阅服务端日志。",
    };
  }
  if (scan.status !== "COMPLETED") return null;
  if (scan.failedFiles > 0) {
    const allFailed = scan.failedFiles === scan.processedFiles;
    return {
      kind: allFailed ? "error" : "warning",
      title: allFailed ? "全部文件扫描失败" : "部分文件扫描失败",
      detail: `已处理 ${scan.processedFiles} 个文件，其中 ${scan.failedFiles} 个失败。可在扫描记录中查看失败明细。`,
    };
  }
  return { kind: "success", title: "扫描完成", detail: `已处理 ${scan.processedFiles} 个文件。` };
}

export interface ScanQueuePresentation {
  status: string;
  label: string | null;
  warning: string | null;
}

/** Refresh policy for scan history: poll quickly unless an SSE subscription owns this source. */
export function sourceScanRefetchInterval(
  subscribedSourceId: string | undefined,
  viewedSourceId: string,
  scans: readonly SourceScan[] | undefined,
): number | false {
  if (subscribedSourceId === viewedSourceId) return false;
  return scans?.some((scan) => scan.status === "PENDING" || scan.status === "RUNNING") ? 5_000 : 60_000;
}

export function scanQueuePresentation(
  scan: SourceScan,
  workerAvailable: boolean | null,
  now = Date.now(),
): ScanQueuePresentation {
  const notice = scanNotice(scan);
  if (notice && notice.kind !== "success") {
    return {
      status: notice.kind === "warning" ? "DEGRADED" : "FAILED",
      label: notice.title,
      warning: scan.status === "FAILED" ? notice.detail : null,
    };
  }
  if (scan.status !== "PENDING") return { status: scan.status, label: null, warning: null };
  if (workerAvailable === false) {
    return {
      status: "ERROR",
      label: "Worker 离线",
      warning: "后台任务 Worker 当前不可用，此扫描尚未开始。Worker 恢复后任务会自动继续；长时间未恢复可取消后重试。",
    };
  }
  const createdAt = Date.parse(scan.createdAt);
  const queuedMilliseconds = Number.isFinite(createdAt) ? Math.max(0, now - createdAt) : 0;
  if (queuedMilliseconds >= SCAN_QUEUE_WARNING_MS) {
    return {
      status: "ERROR",
      label: "排队超时",
      warning: `扫描已排队 ${formatQueueDuration(queuedMilliseconds)}，Worker 可能繁忙或不可用。`,
    };
  }
  return { status: scan.status, label: null, warning: null };
}

function formatQueueDuration(milliseconds: number): string {
  const seconds = Math.max(1, Math.floor(milliseconds / 1_000));
  if (seconds < 60) return `${seconds} 秒`;
  const minutes = Math.floor(seconds / 60);
  return `${minutes} 分钟`;
}
