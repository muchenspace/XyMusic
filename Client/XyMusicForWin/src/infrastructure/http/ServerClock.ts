/**
 * Tracks the clock offset between the client and the server using HTTP `Date`
 * response headers so recorded playback timestamps stay accurate even if the
 * user's local system clock is skewed.
 */
export class ServerClock {
  private offsetMs = 0;

  observeDateHeader(dateHeader: string | null | undefined, receivedAtMs = Date.now()): void {
    if (!dateHeader) return;
    const serverMs = Date.parse(dateHeader);
    if (!Number.isFinite(serverMs)) return;
    this.offsetMs = serverMs - receivedAtMs;
  }

  nowIsoString(localNowMs = Date.now()): string {
    return new Date(localNowMs + this.offsetMs).toISOString();
  }
}
