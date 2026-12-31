/** A read-only cancellation capability. The caller owns the request lifetime. */
export interface CancellationSignal {
  readonly aborted: boolean;
  readonly reason: unknown;
  addEventListener(type: "abort", listener: () => void, options?: { once: boolean }): void;
  removeEventListener(type: "abort", listener: () => void): void;
}

export interface CancellationToken {
  readonly signal: CancellationSignal;
  readonly aborted: boolean;
  abort(reason?: unknown): void;
  onAbort(listener: () => void): () => void;
}

export type CancellationFactory = () => CancellationToken;

export function cancellationReason(token: CancellationToken): unknown {
  return token.signal.reason ?? createAbortError("Request cancelled");
}

export function createAbortError(message: string): Error {
  const error = new Error(message);
  error.name = "AbortError";
  return error;
}
