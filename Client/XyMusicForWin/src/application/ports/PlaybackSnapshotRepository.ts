import type { ReadonlyTrack } from "../../domain/music";

export type PlaybackHandoffMode = "capsule" | "silent";

export interface PlaybackCheckpoint {
  readonly tracks: readonly ReadonlyTrack[];
  readonly currentIndex: number;
  readonly positionMs: number;
  readonly completed: boolean;
}

export interface PlaybackSnapshot extends PlaybackCheckpoint {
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
  readonly completed: boolean;
}

export interface PlaybackSnapshotRepository {
  readSnapshot(signal: AbortSignal): Promise<PlaybackSnapshot | null>;
  writeSnapshot(snapshot: PlaybackSnapshotWrite, signal: AbortSignal): Promise<"saved" | "queue-conflict">;
}

export interface HandoffProgress {
  readonly handledRevision: number;
  readonly lastLocalEventMs: number;
}

export interface PlaybackHandoffPreferences {
  readHandoffMode(): PlaybackHandoffMode;
  writeHandoffMode(mode: PlaybackHandoffMode): void;
  readHandoffProgress(ownerKey: string): HandoffProgress;
  writeHandoffProgress(ownerKey: string, progress: HandoffProgress): void;
}
