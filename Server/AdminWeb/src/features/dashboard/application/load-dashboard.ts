import type { CancellationSignal } from "@/shared/application/cancellation";
import type { DashboardGateway } from "@/features/dashboard/application/dashboard-gateway";
import type { DashboardData } from "@/features/dashboard/domain/models";

export class LoadDashboard {
  constructor(private readonly gateway: DashboardGateway) {}

  execute(signal?: CancellationSignal): Promise<DashboardData> {
    return this.gateway.load(signal);
  }
}
