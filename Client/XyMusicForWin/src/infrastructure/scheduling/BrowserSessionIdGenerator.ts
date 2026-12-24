import type { SessionIdGenerator } from "../../application/ports/SessionIdGenerator";

export class BrowserSessionIdGenerator implements SessionIdGenerator {
  next(): string {
    return crypto.randomUUID();
  }
}

export function createDesktopLyricsTransportEpoch(): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  return `desktop-lyrics-${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}
