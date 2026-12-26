const DEFAULT_FALLBACK_FRAME_INTERVAL_MS = 16;

export function monotonicNow(): number {
  const timestamp = typeof performance !== "undefined" ? performance.now() : Date.now();
  return Number.isFinite(timestamp) ? timestamp : Date.now();
}

export function requestAnimationOrTimeoutFrame(
  callback: FrameRequestCallback,
  fallbackIntervalMs = DEFAULT_FALLBACK_FRAME_INTERVAL_MS,
): number {
  return typeof window.requestAnimationFrame === "function"
    ? window.requestAnimationFrame(callback)
    : window.setTimeout(() => callback(monotonicNow()), fallbackIntervalMs);
}

export function cancelAnimationOrTimeoutFrame(handle: number): void {
  if (typeof window.cancelAnimationFrame === "function") window.cancelAnimationFrame(handle);
  else window.clearTimeout(handle);
}
