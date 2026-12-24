import type { PlaybackProgressCheckpoint, PersistedPlaybackState } from "../../domain/playbackState";
import type { Diagnostics } from "../ports/Diagnostics";
import { isQuotaExceededError } from "../ports/PlaybackStateRepository";
import type { TaskScheduler } from "../ports/TaskScheduler";
import type { PlaybackStateUseCases } from "../use-cases/PlaybackStateUseCases";

export type PlaybackStateSnapshotInput = Omit<PersistedPlaybackState, "savedAt">;
export type PlaybackProgressCheckpointInput = Omit<PlaybackProgressCheckpoint, "savedAt" | "snapshotSavedAt">;

/**
 * Coordinates deferred playback snapshots and lightweight checkpoints without
 * leaking browser timer or idle APIs into presentation state.
 */
export class PlaybackStatePersistence {
  private activeOwnerKey = "";
  private snapshotDirty = false;
  private snapshotPriority: "normal" | "background" | undefined;
  private saved: PersistedPlaybackState | null = null;
  private lastPersistedPosition = -1;
  private cancelSnapshotDelay: (() => void) | undefined;
  private cancelSnapshotIdle: (() => void) | undefined;
  private cancelCheckpointDelay: (() => void) | undefined;
  private cancelCheckpointIdle: (() => void) | undefined;
  private createPendingSnapshot: (() => PlaybackStateSnapshotInput | null) | undefined;
  private createPendingCheckpoint: (() => PlaybackProgressCheckpointInput | null) | undefined;

  constructor(
    private readonly playbackState: PlaybackStateUseCases,
    private readonly diagnostics: Diagnostics,
    private readonly scheduler: TaskScheduler,
    private readonly now: () => number,
  ) {}

  get persistedPosition(): number {
    return this.lastPersistedPosition;
  }

  get ownerKey(): string {
    return this.activeOwnerKey;
  }

  get hasSnapshot(): boolean {
    return this.saved !== null;
  }

  restore(ownerKey: string): PersistedPlaybackState | null {
    this.cancelScheduledWork();
    this.activeOwnerKey = ownerKey;
    this.snapshotDirty = false;
    this.saved = null;
    this.lastPersistedPosition = -1;
    return this.playbackState.restore(ownerKey);
  }

  setRestoredSnapshot(state: PersistedPlaybackState): void {
    if (state.ownerKey !== this.activeOwnerKey) return;
    this.saved = state;
    this.lastPersistedPosition = state.position;
  }

  detach(): void {
    this.cancelScheduledWork();
    this.activeOwnerKey = "";
    this.snapshotDirty = false;
    this.saved = null;
    this.lastPersistedPosition = -1;
  }

  clear(): void {
    this.cancelScheduledWork();
    if (this.activeOwnerKey) this.playbackState.clear(this.activeOwnerKey);
    this.snapshotDirty = false;
    this.saved = null;
    this.lastPersistedPosition = -1;
  }

  scheduleSnapshot(createSnapshot: () => PlaybackStateSnapshotInput | null, priority: "normal" | "background" = "normal"): void {
    if (!this.activeOwnerKey) return;
    this.createPendingSnapshot = createSnapshot;
    this.snapshotDirty = true;
    this.cancelScheduledCheckpoint();
    if (this.snapshotPriority === "normal" || this.snapshotPriority === priority) return;
    this.cancelScheduledSnapshot();
    this.snapshotPriority = priority;
    this.cancelSnapshotDelay = this.scheduler.delay(() => {
      this.cancelSnapshotDelay = undefined;
      this.cancelSnapshotIdle = this.scheduler.whenIdle(() => {
        this.cancelSnapshotIdle = undefined;
        this.snapshotPriority = undefined;
        const snapshot = this.createPendingSnapshot?.();
        this.createPendingSnapshot = undefined;
        if (snapshot) this.persistSnapshot(snapshot);
      }, PERSIST_IDLE_TIMEOUT_MS);
    }, priority === "background" ? BACKGROUND_SNAPSHOT_DELAY_MS : PERSIST_DEBOUNCE_MS);
  }

  prioritizePendingSnapshot(): void {
    if (this.snapshotPriority === "background" && this.createPendingSnapshot) {
      this.scheduleSnapshot(this.createPendingSnapshot);
    }
  }

  scheduleCheckpoint(createCheckpoint: () => PlaybackProgressCheckpointInput | null): void {
    if (!this.activeOwnerKey || this.snapshotDirty || !this.saved) return;
    this.createPendingCheckpoint = createCheckpoint;
    const checkpoint = createCheckpoint();
    if (!checkpoint) return;
    this.lastPersistedPosition = checkpoint.position;
    if (this.cancelCheckpointDelay || this.cancelCheckpointIdle) return;
    this.cancelCheckpointDelay = this.scheduler.delay(() => {
      this.cancelCheckpointDelay = undefined;
      this.cancelCheckpointIdle = this.scheduler.whenIdle(() => {
        this.cancelCheckpointIdle = undefined;
        const latestCheckpoint = this.createPendingCheckpoint?.();
        this.createPendingCheckpoint = undefined;
        if (latestCheckpoint) this.persistCheckpoint(latestCheckpoint);
      }, PERSIST_IDLE_TIMEOUT_MS);
    }, PERSIST_DEBOUNCE_MS);
  }

  flush(
    createSnapshot: () => PlaybackStateSnapshotInput | null,
    createCheckpoint: () => PlaybackProgressCheckpointInput | null,
  ): void {
    this.cancelScheduledWork();
    this.createPendingSnapshot = undefined;
    this.createPendingCheckpoint = undefined;
    if (this.snapshotDirty) {
      const snapshot = createSnapshot();
      if (snapshot) this.persistSnapshot(snapshot);
      return;
    }
    const checkpoint = createCheckpoint();
    if (checkpoint) this.persistCheckpoint(checkpoint);
  }

  dispose(): void {
    this.detach();
  }

  private persistSnapshot(snapshot: PlaybackStateSnapshotInput): void {
    if (!this.activeOwnerKey || snapshot.ownerKey !== this.activeOwnerKey) return;
    const previous = this.saved;
    const currentTrack = snapshot.queue[snapshot.currentIndex];
    // Queue and source are immutable. A track change within that queue only
    // needs an occurrence index and a position, even for duplicate track IDs.
    if (previous && currentTrack && previous.queue === snapshot.queue
      && previous.source === snapshot.source && previous.shuffled === snapshot.shuffled
      && previous.repeatMode === snapshot.repeatMode && this.writeProgress(previous, {
        ownerKey: snapshot.ownerKey, currentIndex: snapshot.currentIndex,
        trackId: currentTrack.id, position: snapshot.position,
      })) {
      this.snapshotDirty = false;
      return;
    }
    const savedAt = new Date(this.now()).toISOString();
    const persisted = { ...snapshot, savedAt };
    try {
      this.playbackState.save(persisted);
      this.snapshotDirty = false;
      this.saved = persisted;
      this.lastPersistedPosition = snapshot.position;
    } catch (cause) {
      if (currentTrack && isQuotaExceededError(cause)) {
        try {
          const compact = { ...persisted, queue: [currentTrack], currentIndex: 0 };
          this.playbackState.save(compact);
          this.snapshotDirty = false;
          this.saved = compact;
          this.lastPersistedPosition = snapshot.position;
          this.diagnostics.warn("playback-state", "Playback queue exceeded local storage quota; saved the current track only");
          return;
        } catch {
          // Report the original quota failure below.
        }
      }
      this.diagnostics.warn("playback-state", `Could not persist playback state: ${describeError(cause)}`);
    }
  }

  private persistCheckpoint(checkpoint: PlaybackProgressCheckpointInput): void {
    const saved = this.saved;
    if (!saved || this.snapshotDirty || checkpoint.ownerKey !== saved.ownerKey
      || checkpoint.currentIndex !== saved.currentIndex || saved.queue[saved.currentIndex]?.id !== checkpoint.trackId) return;
    this.writeProgress(saved, checkpoint);
  }

  private writeProgress(saved: PersistedPlaybackState, checkpoint: PlaybackProgressCheckpointInput): boolean {
    if (checkpoint.currentIndex === saved.currentIndex && checkpoint.position === saved.position) {
      this.lastPersistedPosition = saved.position;
      return true;
    }
    try {
      this.playbackState.checkpoint({
        ...checkpoint,
        savedAt: new Date(this.now()).toISOString(),
        snapshotSavedAt: saved.savedAt,
      });
      this.saved = { ...saved, currentIndex: checkpoint.currentIndex, position: checkpoint.position };
      this.lastPersistedPosition = checkpoint.position;
      return true;
    } catch (cause) {
      this.diagnostics.warn("playback-state", `Could not persist playback progress: ${describeError(cause)}`);
      return false;
    }
  }

  private cancelScheduledWork(): void {
    this.cancelScheduledSnapshot();
    this.createPendingSnapshot = undefined;
    this.cancelScheduledCheckpoint();
  }

  private cancelScheduledSnapshot(): void {
    this.cancelSnapshotDelay?.();
    this.cancelSnapshotDelay = undefined;
    this.cancelSnapshotIdle?.();
    this.cancelSnapshotIdle = undefined;
    this.snapshotPriority = undefined;
  }

  private cancelScheduledCheckpoint(): void {
    this.cancelCheckpointDelay?.();
    this.cancelCheckpointDelay = undefined;
    this.cancelCheckpointIdle?.();
    this.cancelCheckpointIdle = undefined;
    this.createPendingCheckpoint = undefined;
  }
}

function describeError(cause: unknown): string {
  return cause instanceof Error ? cause.message : String(cause);
}

const PERSIST_DEBOUNCE_MS = 500;
// Periodically save the loaded prefix during a long collection request without rewriting it for each page.
const BACKGROUND_SNAPSHOT_DELAY_MS = 5_000;
const PERSIST_IDLE_TIMEOUT_MS = 1_000;
