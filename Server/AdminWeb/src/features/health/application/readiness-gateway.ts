import type { CancellationSignal } from "@/shared/application/cancellation";
import type { ServiceReadiness } from "@/features/health/domain/models";

export interface ReadinessGateway {
  readiness(signal?: CancellationSignal): Promise<ServiceReadiness>;
}
