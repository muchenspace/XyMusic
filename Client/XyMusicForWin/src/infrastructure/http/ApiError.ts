import { RequestFailure, type FailureKind } from "../../application/errors/RequestFailure";

function failureKind(status: number): FailureKind {
  switch (status) {
    case 400: return "invalidInput";
    case 401: return "unauthenticated";
    case 403: return "forbidden";
    case 404: return "notFound";
    case 409: return "conflict";
    case 413: return "tooLarge";
    case 429: return "throttled";
    default: return status >= 500 ? "server" : "unknown";
  }
}

export class ApiError extends RequestFailure {
  constructor(message: string, readonly status: number, code?: string, cause?: unknown, traceId?: string) {
    const connectionFailed = code === "NETWORK_ERROR" || code === "REQUEST_TIMEOUT";
    const retryable = connectionFailed || [408, 500, 502, 503, 504].includes(status);
    super(message, failureKind(status), retryable, connectionFailed, code, cause, traceId);
    this.name = "ApiError";
  }
}
