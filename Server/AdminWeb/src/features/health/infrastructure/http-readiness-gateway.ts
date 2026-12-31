import type { CancellationSignal } from "@/shared/application/cancellation";
import { serviceReadiness } from "@/api/readiness";
import type { ReadinessGateway } from "@/features/health/application/readiness-gateway";
import type { ServiceReadiness } from "@/features/health/domain/models";

export class HttpReadinessGateway implements ReadinessGateway {
  readiness(signal?: CancellationSignal): Promise<ServiceReadiness> {
    return serviceReadiness(signal);
  }
}
