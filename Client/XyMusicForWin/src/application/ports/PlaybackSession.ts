import type { ReadonlyTrack } from "../../domain/music";
import type { PlaybackSource, RepeatMode } from "../../domain/playbackState";
import type { PlayMode } from "../playbackMode";
import type { PlaybackCheckpoint } from "./PlaybackSnapshotRepository";

export type PlaybackTerminalEvent = "PAUSED" | "COMPLETED";
/** Each occurrence owns a distinct immutable track, shared by snapshots that retain it. */
export type PlaybackQueue = readonly ReadonlyTrack[];

export interface PlaybackSessionState {
  readonly queue: PlaybackQueue;
  /** Changes on replacement and removal. A different queue at the same version is an append. */
  readonly queueVersion: number;
  readonly source: PlaybackSource | null;
  readonly playbackIntentVersion: number;
  /** Changes on explicit seeks and playback-item discontinuities. */
  readonly positionDiscontinuityVersion: number;
  readonly currentIndex: number;
  readonly isPlaying: boolean;
  readonly loading: boolean;
  readonly progress: number;
  readonly currentTime: number;
  readonly duration: number;
  readonly volume: number;
  readonly shuffled: boolean;
  readonly repeatMode: RepeatMode;
  readonly crossfadeSeconds: number;
  readonly notificationsEnabled: boolean;
  readonly error: string;
}

export interface QueueStart {
  revision: number;
  playback: Promise<boolean>;
}

/**
 * Application-facing playback boundary. Presentation observes state snapshots
 * and invokes commands without coordinating audio or persistence.
 */
export interface PlaybackSession {
  state(): PlaybackSessionState;
  subscribe(listener: (state: PlaybackSessionState) => void): () => void;
  onCheckpoint(listener: (checkpoint: PlaybackCheckpoint) => void): () => void;
  canApplyHandoff(): boolean;
  applyHandoff(checkpoint: PlaybackCheckpoint, play: boolean): Promise<boolean>;
  seed(tracks: readonly ReadonlyTrack[]): void;
  restoreState(ownerKey: string): boolean;
  clearPersistedState(): void;
  clearGrants(): void;
  flushPlayerPreferences(): void;
  play(track: ReadonlyTrack, tracks?: readonly ReadonlyTrack[]): Promise<void>;
  playAt(index: number): Promise<void>;
  playFromIndex(
    tracks: readonly ReadonlyTrack[],
    index: number,
    terminalEvent?: PlaybackTerminalEvent | null,
    source?: PlaybackSource | null,
  ): Promise<void>;
  startQueue(
    tracks: readonly ReadonlyTrack[],
    index: number,
    terminalEvent?: PlaybackTerminalEvent | null,
    source?: PlaybackSource | null,
  ): QueueStart | null;
  appendToQueue(revision: number, tracks: readonly ReadonlyTrack[]): boolean;
  setQueueExtending(revision: number, extending: boolean): void;
  toggle(): Promise<void>;
  next(): Promise<void>;
  previous(): Promise<void>;
  seek(percent: number): void;
  seekTo(seconds: number): void;
  removeFromQueue(trackId: string): void;
  removeFromQueueAt(index: number): void;
  keepCurrentTrack(): void;
  clearQueue(): void;
  stopPlayback(terminalEvent?: PlaybackTerminalEvent | null): void;
  reset(): void;
  setPlayMode(mode: PlayMode): void;
  cyclePlayMode(): void;
  setVolume(value: number): void;
  setCrossfadeSeconds(value: number): void;
  setNotificationsEnabled(value: boolean): void;
  dispose(): void;
}
