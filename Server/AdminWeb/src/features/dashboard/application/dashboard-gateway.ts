import type { CancellationSignal } from "@/shared/application/cancellation";
import type { DashboardData } from "@/features/dashboard/domain/models";

export interface DashboardGateway {
  load(signal?: CancellationSignal): Promise<DashboardData>;
}
