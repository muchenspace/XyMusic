import type { CancellationSignal } from "@/shared/application/cancellation";
import type { AdminSession } from "@/features/auth/domain/models";

export interface AuthGateway {
  session(signal?: CancellationSignal): Promise<AdminSession>;
  login(username: string, password: string): Promise<AdminSession>;
  logout(): Promise<void>;
}
