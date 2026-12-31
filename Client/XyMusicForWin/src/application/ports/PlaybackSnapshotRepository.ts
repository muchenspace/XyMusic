import type { CancellationSignal } from "./Cancellation";
import type { ReadonlyTrack } from "../../domain/music";

export type PlaybackHandoffMode = "capsule" | "silent";
export type SnapshotState = "PLAYING" | "PAUSED" | "COMPLETED" | "INACTIVE";

export interface PlaybackCheckpoint {
  readonly tracks: readonly ReadonlyTrack[];
  readonly currentIndex: number;
  readonly positionMs: number;
  readonly state: SnapshotState;
  readonly pauseId?: string;
}

export interface PlaybackSnapshot extends PlaybackCheckpoint {
  readonly state: "PAUSED";
  readonly pauseId: string;
  readonly revision: number;
  readonly sourcePlatform: "ANDROID" | "WINDOWS" | "WEB";
  readonly queueId: string;
  readonly occurredAt: string;
}

export interface PlaybackSnapshotWrite {
  readonly queueId: string;
  readonly trackIds?: readonly string[];
  readonly currentIndex: number;
  readonly positionMs: number;
  readonly occurredAt: string;
  readonly state: SnapshotState;
  readonly pauseId?: string;
}

export interface PlaybackSnapshotRepository {
  readSnapshot(signal: CancellationSignal, progress: HandoffProgress): Promise<PlaybackSnapshot | null>;
  confirmPlayback(snapshot: PlaybackSnapshot, claim: boolean, signal: CancellationSignal): Promise<boolean>;
  writeSnapshot(snapshot: PlaybackSnapshotWrite, signal: CancellationSignal): Promise<"saved" | "queue-conflict">;
}

export interface HandoffProgress {
  readonly handledRevision: number;
  readonly handledPauseId: string;
  readonly lastLocalEventMs: number;
}

export interface PlaybackHandoffPreferences {
  readHandoffMode(): PlaybackHandoffMode;
  writeHandoffMode(mode: PlaybackHandoffMode): void;
  readHandoffProgress(ownerKey: string): HandoffProgress;
  writeHandoffProgress(ownerKey: string, progress: HandoffProgress): void;
}
