import type { CancellationSignal } from "./Cancellation";
import type { PlaybackGrant } from "../../domain/music";

export type PlaybackEvent = "STARTED" | "PROGRESS" | "PAUSED" | "COMPLETED";

export interface PlaybackRepository {
  getPlaybackGrant(
    trackId: string,
    signal?: CancellationSignal,
  ): Promise<PlaybackGrant>;
  recordPlayback(trackId: string, sessionId: string, positionMs: number, event: PlaybackEvent, listenedMs: number): Promise<void>;
}
