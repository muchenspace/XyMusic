export interface CancellationToken {
  readonly signal: AbortSignal;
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
