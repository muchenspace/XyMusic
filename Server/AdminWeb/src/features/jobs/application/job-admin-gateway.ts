import type { CancellationSignal } from "@/shared/application/cancellation";
import type {
  JobDetail,
  JobListQuery,
  JobPage,
  JobSummary,
  MetadataWritebackJob,
  WritebackListQuery,
} from "@/features/jobs/domain/models";

export interface JobEventSubscription {
  close(): void;
}

export interface JobAdminGateway {
  list(query: JobListQuery, signal?: CancellationSignal): Promise<JobPage<JobSummary>>;
  detail(jobId: string, signal?: CancellationSignal): Promise<JobDetail>;
  retry(jobId: string): Promise<JobSummary>;
  cancel(jobId: string): Promise<void>;
  listWritebacks(query: WritebackListQuery, signal?: CancellationSignal): Promise<JobPage<MetadataWritebackJob>>;
  retryWriteback(jobId: string, expectedVersion: number, reason?: string): Promise<MetadataWritebackJob>;
  cancelWriteback(jobId: string, expectedVersion: number, reason?: string): Promise<MetadataWritebackJob>;
  watch(onOpen: () => void, onUpdate: () => void, onError: () => void): JobEventSubscription;
}
