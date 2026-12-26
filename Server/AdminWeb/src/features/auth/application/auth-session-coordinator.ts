import type { AuthGateway } from "@/features/auth/application/auth-gateway";
import type { AdminSession } from "@/features/auth/domain/models";
import { ServiceFailure } from "@/shared/application/failure";

export interface SessionCoordinationPort {
  activateSession(session: AdminSession | null): void;
  clearQueryCache(): Promise<void>;
}

export interface AuthSessionStatePort {
  getSession(): AdminSession | null;
  setSession(session: AdminSession | null): void;
  getChecked(): boolean;
  setChecked(checked: boolean): void;
  beginLoading(): void;
  endLoading(): void;
}

export class AuthSessionCoordinator {
  private pending: Promise<AdminSession | null> | undefined;
  private sessionEpoch = 0;

  constructor(
    private readonly gateway: AuthGateway,
    private readonly coordination: SessionCoordinationPort,
    private readonly state: AuthSessionStatePort,
  ) {}

  ensureSession(force = false): Promise<AdminSession | null> {
    if (this.state.getChecked() && !force) return Promise.resolve(this.state.getSession());
    if (!force && this.pending) return this.pending;
    if (force) this.sessionEpoch += 1;
    const requestEpoch = this.sessionEpoch;
    this.state.beginLoading();
    const request = this.gateway.session()
      .then(async (value) => {
        if (requestEpoch !== this.sessionEpoch) return this.state.getSession();
        const current = this.state.getSession();
        if (current?.user.id && current.user.id !== value.user.id) {
          await this.coordination.clearQueryCache();
        }
        this.state.setSession(value);
        this.coordination.activateSession(value);
        this.state.setChecked(true);
        return value;
      })
      .catch(async (error: unknown) => {
        if (requestEpoch !== this.sessionEpoch) return this.state.getSession();
        if (error instanceof ServiceFailure && error.reason === "unauthenticated") {
          const hadSession = Boolean(this.state.getSession());
          this.state.setChecked(true);
          this.state.setSession(null);
          this.coordination.activateSession(null);
          if (hadSession) await this.coordination.clearQueryCache();
          return null;
        }
        throw error;
      })
      .finally(() => {
        this.state.endLoading();
        if (this.pending === request) this.pending = undefined;
      });
    this.pending = request;
    return request;
  }

  async login(username: string, password: string): Promise<void> {
    this.state.beginLoading();
    try {
      const nextSession = await this.gateway.login(username, password);
      this.sessionEpoch += 1;
      if (this.state.getSession()?.user.id !== nextSession.user.id) {
        await this.coordination.clearQueryCache();
      }
      this.state.setSession(nextSession);
      this.coordination.activateSession(nextSession);
      this.state.setChecked(true);
    } finally {
      this.state.endLoading();
    }
  }

  async logout(): Promise<void> {
    this.sessionEpoch += 1;
    let failure: unknown;
    try {
      await this.gateway.logout();
    } catch (error) {
      failure = error;
    } finally {
      this.state.setSession(null);
      this.coordination.activateSession(null);
      this.state.setChecked(true);
      await this.coordination.clearQueryCache();
    }
    if (failure) throw failure;
  }

  async clear(): Promise<void> {
    this.sessionEpoch += 1;
    this.state.setSession(null);
    this.coordination.activateSession(null);
    this.state.setChecked(true);
    await this.coordination.clearQueryCache();
  }
}
