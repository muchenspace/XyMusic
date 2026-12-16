import type {
  PlaybackSession,
  PlaybackSessionState,
  PlaybackTerminalEvent,
  QueueStart,
} from "../../src/application/ports/PlaybackSession";
import type { Track } from "../../src/domain/music";
import type { PlaybackCheckpoint } from "../../src/application/ports/PlaybackSnapshotRepository";
import type { PlaybackSource } from "../../src/domain/playbackState";
import { keepCurrentTrack as retainCurrentTrack } from "../../src/domain/playbackQueue";
import type { PlayMode } from "../../src/application/playbackMode";
import { splitPlayMode } from "../../src/application/playbackMode";

interface FakePlaybackSessionOptions {
  state?: Partial<PlaybackSessionState>;
  restore?: (ownerKey: string) => Partial<PlaybackSessionState> | null;
  onSetVolume?: (value: number) => number;
  onFlushPlayerPreferences?: () => void;
  onClearGrants?: () => void;
}

export class FakePlaybackSession implements PlaybackSession {
  private readonly listeners = new Set<(state: PlaybackSessionState) => void>();
  private readonly checkpointListeners = new Set<(checkpoint: PlaybackCheckpoint) => void>();
  private readonly restoreHandler: ((ownerKey: string) => Partial<PlaybackSessionState> | null) | undefined;
  private readonly onSetVolume: ((value: number) => number) | undefined;
  private readonly onFlushPlayerPreferences: (() => void) | undefined;
  private readonly onClearGrants: (() => void) | undefined;
  private stateValue: PlaybackSessionState;

  constructor(options: FakePlaybackSessionOptions = {}) {
    this.restoreHandler = options.restore;
    this.onSetVolume = options.onSetVolume;
    this.onFlushPlayerPreferences = options.onFlushPlayerPreferences;
    this.onClearGrants = options.onClearGrants;
    this.stateValue = {
      queue: [],
      queueVersion: 0,
      source: null,
      playbackIntentVersion: 0,
      positionDiscontinuityVersion: 0,
      currentIndex: -1,
      isPlaying: false,
      loading: false,
      progress: 0,
      currentTime: 0,
      duration: 0,
      volume: 72,
      shuffled: false,
      repeatMode: "off",
      crossfadeSeconds: 0,
      notificationsEnabled: false,
      error: "",
      ...options.state,
    };
  }

  state(): PlaybackSessionState {
    return this.stateValue;
  }

  subscribe(listener: (state: PlaybackSessionState) => void): () => void {
    this.listeners.add(listener);
    listener(this.stateValue);
    return () => this.listeners.delete(listener);
  }

  onCheckpoint(listener: (checkpoint: PlaybackCheckpoint) => void): () => void {
    this.checkpointListeners.add(listener);
    return () => this.checkpointListeners.delete(listener);
  }

  emitCheckpoint(checkpoint: PlaybackCheckpoint): void {
    for (const listener of this.checkpointListeners) listener(checkpoint);
  }

  canApplyHandoff(): boolean {
    return !this.stateValue.loading && !this.stateValue.isPlaying;
  }

  async applyHandoff(checkpoint: PlaybackCheckpoint, play: boolean): Promise<boolean> {
    if (!this.canApplyHandoff() || checkpoint.state !== "PAUSED" || !checkpoint.pauseId) return false;
    this.update({
      queue: checkpoint.tracks,
      currentIndex: checkpoint.currentIndex,
      currentTime: checkpoint.positionMs / 1_000,
      queueVersion: this.stateValue.queueVersion + 1,
      isPlaying: play,
    });
    return true;
  }

  seed(tracks: Track[]): void {
    if (this.stateValue.queue.length || !tracks.length) return;
    this.update({ queue: [...tracks], queueVersion: this.stateValue.queueVersion + 1 });
  }

  restoreState(ownerKey: string): boolean {
    const restored = this.restoreHandler?.(ownerKey);
    if (!restored) return false;
    this.update(restored);
    return true;
  }

  clearPersistedState(): void {}
  clearGrants(): void { this.onClearGrants?.(); }
  flushPlayerPreferences(): void { this.onFlushPlayerPreferences?.(); }

  async play(track: Track, tracks: Track[] = this.stateValue.queue): Promise<void> {
    const index = tracks.findIndex((candidate) => candidate.id === track.id);
    await this.startQueue(tracks, index >= 0 ? index : 0)?.playback;
  }

  async playAt(index: number): Promise<void> {
    if (index < 0 || index >= this.stateValue.queue.length) return;
    this.update({
      currentIndex: index,
      positionDiscontinuityVersion: this.stateValue.positionDiscontinuityVersion + 1,
    });
  }

  async playFromIndex(
    tracks: Track[],
    index: number,
    terminalEvent?: PlaybackTerminalEvent | null,
    source: PlaybackSource | null = null,
  ): Promise<void> {
    await this.startQueue(tracks, index, terminalEvent, source)?.playback;
  }

  startQueue(
    tracks: Track[],
    index: number,
    _terminalEvent?: PlaybackTerminalEvent | null,
    source: PlaybackSource | null = null,
  ): QueueStart | null {
    if (index < 0 || index >= tracks.length) return null;
    const revision = this.stateValue.queueVersion + 1;
    this.update({
      queue: [...tracks],
      queueVersion: revision,
      source,
      currentIndex: index,
      positionDiscontinuityVersion: this.stateValue.positionDiscontinuityVersion + 1,
    });
    return { revision, playback: Promise.resolve(true) };
  }

  appendToQueue(revision: number, tracks: Track[]): boolean {
    if (revision !== this.stateValue.queueVersion) return false;
    this.update({ queue: [...this.stateValue.queue, ...tracks] });
    return true;
  }

  setQueueExtending(): void {}
  async toggle(): Promise<void> { this.update({ isPlaying: !this.stateValue.isPlaying }); }
  async next(): Promise<void> { await this.playAt(this.stateValue.currentIndex + 1); }
  async previous(): Promise<void> { await this.playAt(Math.max(0, this.stateValue.currentIndex - 1)); }
  seek(percent: number): void { this.seekTo(this.stateValue.duration * percent / 100); }
  seekTo(seconds: number): void {
    const currentTime = Math.max(0, Math.min(this.stateValue.duration, seconds));
    this.update({
      currentTime,
      progress: this.stateValue.duration > 0 ? currentTime / this.stateValue.duration * 100 : 0,
      positionDiscontinuityVersion: this.stateValue.positionDiscontinuityVersion + 1,
    });
  }

  removeFromQueue(trackId: string): void {
    this.update({ queue: this.stateValue.queue.filter((track) => track.id !== trackId) });
  }

  removeFromQueueAt(index: number): void {
    this.update({ queue: this.stateValue.queue.filter((_, candidate) => candidate !== index) });
  }

  keepCurrentTrack(): void {
    if (this.stateValue.currentIndex < 0 || this.stateValue.queue.length <= 1) return;
    const selection = retainCurrentTrack(this.stateValue.queue, this.stateValue.currentIndex);
    if (!selection.tracks.length) return;
    this.update({
      queue: [...selection.tracks],
      queueVersion: this.stateValue.queueVersion + 1,
      source: null,
      currentIndex: selection.currentIndex,
    });
  }

  clearQueue(): void {
    this.update({ queue: [], queueVersion: this.stateValue.queueVersion + 1, source: null, currentIndex: -1 });
    this.stopPlayback();
  }

  stopPlayback(): void { this.update({ isPlaying: false, currentTime: 0, progress: 0 }); }

  reset(): void {
    this.update({
      queue: [],
      queueVersion: this.stateValue.queueVersion + 1,
      source: null,
      positionDiscontinuityVersion: this.stateValue.positionDiscontinuityVersion + 1,
      currentIndex: -1,
      isPlaying: false,
      currentTime: 0,
      progress: 0,
      duration: 0,
    });
  }

  setPlayMode(mode: PlayMode): void {
    const { repeatMode, shuffled } = splitPlayMode(mode);
    this.update({ repeatMode, shuffled });
  }

  cyclePlayMode(): void {}

  setVolume(value: number): void {
    const normalized = this.onSetVolume?.(value) ?? Math.max(0, Math.min(100, value));
    this.update({ volume: normalized });
  }

  setCrossfadeSeconds(value: number): void { this.update({ crossfadeSeconds: value }); }
  setNotificationsEnabled(value: boolean): void { this.update({ notificationsEnabled: value }); }
  dispose(): void { this.listeners.clear(); this.checkpointListeners.clear(); }

  update(patch: Partial<PlaybackSessionState>): void {
    this.stateValue = { ...this.stateValue, ...patch };
    for (const listener of this.listeners) listener(this.stateValue);
  }
}
