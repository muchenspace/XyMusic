import type { CancellationSignal } from "@/shared/application/cancellation";
import { adminApi } from "@/api/admin";
import type { DashboardGateway } from "@/features/dashboard/application/dashboard-gateway";
import type { DashboardData } from "@/features/dashboard/domain/models";

export class HttpDashboardGateway implements DashboardGateway {
  load(signal?: CancellationSignal): Promise<DashboardData> {
    return adminApi.dashboard(signal);
  }
}
