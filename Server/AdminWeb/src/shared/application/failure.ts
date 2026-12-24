export type FailureReason = "unauthenticated" | "forbidden" | "conflict" | "throttled" | "unavailable" | "rejected" | "unexpected";

export interface FailureDetails {
  readonly detail?: string;
  readonly traceId?: string;
  readonly fieldErrors?: Record<string, string[]>;
  readonly decisionResource?: string;
  readonly setupStage?: string;
}

export class ServiceFailure extends Error {
  constructor(
    message: string,
    readonly reason: FailureReason,
    readonly details: FailureDetails,
  ) {
    super(message);
  }
}

export type ConnectionFailureKind = "network" | "timeout" | "aborted";

export class ConnectionFailure extends Error {
  constructor(message: string, readonly kind: ConnectionFailureKind, readonly cause: unknown) {
    super(message);
  }
}
