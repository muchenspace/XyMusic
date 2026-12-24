export type FailureKind = "invalidInput" | "unauthenticated" | "forbidden" | "notFound" | "conflict"
  | "tooLarge" | "throttled" | "server" | "unknown";

export class RequestFailure extends Error {
  constructor(
    message: string,
    readonly kind: FailureKind,
    readonly retryable: boolean,
    readonly connectionFailed: boolean,
    readonly code?: string,
    readonly cause?: unknown,
    readonly traceId?: string,
  ) {
    super(message);
    this.name = "RequestFailure";
  }
}

export function isConnectionFailure(cause: unknown): boolean {
  return cause instanceof RequestFailure && cause.connectionFailed;
}
