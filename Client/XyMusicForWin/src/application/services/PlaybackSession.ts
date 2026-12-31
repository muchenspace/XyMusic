import type { AudioSnapshot, AudioPlayer } from "../ports/AudioPlayer";
import { cancellationReason, type CancellationSignal, type CancellationFactory, type CancellationToken } from "../ports/Cancellation";
import type { Diagnostics } from "../ports/Diagnostics";
import type { Notifier } from "../ports/Notifier";
import type { PageLifecycle } from "../ports/PageLifecycle";
import type { PlaybackEvent } from "../ports/PlaybackRepository";
import type { PlaybackCheckpoint, SnapshotState } from "../ports/PlaybackSnapshotRepository";
import type {
  PlaybackSession as PlaybackSessionPort,
  PlaybackQueue,
  PlaybackSessionState,
  PlaybackTerminalEvent,
  QueueStart,
} from "../ports/PlaybackSession";
import type { SessionIdGenerator } from "../ports/SessionIdGenerator";
import type { TaskScheduler } from "../ports/TaskScheduler";
import type { PlaybackGrant, ReadonlyTrack } from "../../domain/music";
import {
  cyclePlayMode as nextPlayMode,
  derivePlayMode,
  splitPlayMode,
  type PlayMode,
} from "../playbackMode";
import { normalizeResumePosition, type PlaybackSource } from "../../domain/playbackState";
import {
  keepCurrentTrack as retainCurrentTrack,
  nextTrackIndex,
  previousTrackIndex,
  removeTrackAtIndex,
  selectedTrackIndex,
} from "../../domain/playbackQueue";
import type { FailurePresenter } from "../ports/FailurePresenter";
import { RequestFailure } from "../errors/RequestFailure";
import type { PlaybackUseCases } from "../use-cases/PlaybackUseCases";
import type { PlaybackGrantCache } from "./PlaybackGrantCache";
import type { PlaybackDesktopIntegration, PlaybackDesktopStatus } from "./PlaybackDesktopIntegration";
import type { PlaybackPreferences } from "./PlaybackPreferences";
import type { PlaybackStatePersistence } from "./PlaybackStatePersistence";

interface CapturedPlaybackSession {
  track: ReadonlyTrack;
  sessionId: string;
  position: number;
  duration: number;
  started: boolean;
}

/**
 * Owns playback orchestration and exposes a low-frequency state projection for
 * presentation. Audio updates remain bounded by the AudioPlayer adapter.
 */
export class PlaybackSession implements PlaybackSessionPort {
  private readonly listeners = new Set<(state: PlaybackSessionState) => void>();
  private readonly checkpointListeners = new Set<(checkpoint: PlaybackCheckpoint) => void>();
  private readonly historyWrites = new Set<Promise<void>>();
  private readonly removeAudioUpdate: () => void;
  private readonly removeAudioEnded: () => void;
  private readonly removeAudioError: () => void;
  private readonly removePageHide: () => void;
  private stateValue: PlaybackSessionState;
  private loadRequest = 0;
  private playbackSessionId: string;
  private listeningBaselineMs = 0;
  private lastCheckpoint = 0;
  private pauseId?: string;
  private loadController: CancellationToken | null = null;
  private lastNativePosition = -1;
  private pendingResumeTrackId = "";
  private pendingResumePosition = 0;
  private pendingResumeWasExplicitSeek = false;
  private pendingSeekTrackId = "";
  private pendingSeekSeconds: number | null = null;
  private prefetchController: CancellationToken | null = null;
  private prefetchedIndex = -1;
  private transitioning = false;
  private transitionActivated = false;
  private endedDuringTransition = false;
  private playbackSessionStarted = false;
  private lastNativeStatus: PlaybackDesktopStatus | "" = "";
  private extendingQueueRevision: number | null = null;
  private pendingQueueAdvance: PlaybackTerminalEvent | null = null;
  private disposed = false;
  private mediaErrorRecovery: Promise<void> | null = null;
  private resumeAttemptActive = false;
  private prefetchedGrant: PlaybackGrant | null = null;
  private activeGrant: PlaybackGrant | null = null;

  getActiveGrant(): PlaybackGrant | null {
    return this.activeGrant;
  }

  constructor(
    private readonly createCancellation: CancellationFactory,
    private readonly audio: AudioPlayer,
    private readonly playback: PlaybackUseCases,
    private readonly playbackGrants: PlaybackGrantCache,
    private readonly playbackPersistence: PlaybackStatePersistence,
    private readonly playbackPreferences: PlaybackPreferences,
    private readonly desktopPlayback: PlaybackDesktopIntegration,
    private readonly diagnostics: Diagnostics,
    private readonly notifier: Notifier,
    private readonly scheduler: TaskScheduler,
    pageLifecycle: PageLifecycle,
    private readonly sessionIds: SessionIdGenerator,
    private readonly presentFailure: FailurePresenter,
    private readonly random: () => number,
  ) {
    const preferences = playbackPreferences.read();
    this.stateValue = Object.freeze({
      queue: EMPTY_QUEUE,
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
      volume: playbackPreferences.initializeVolume(preferences.volume),
      shuffled: false,
      repeatMode: "all",
      crossfadeSeconds: preferences.crossfadeSeconds,
      notificationsEnabled: preferences.notificationsEnabled,
      error: "",
    });
    this.playbackSessionId = sessionIds.next();
    this.removeAudioUpdate = audio.onUpdate((snapshot) => this.handleAudioUpdate(snapshot));
    this.removeAudioEnded = audio.onEnded(() => { void this.handleEnded(); });
    this.removeAudioError = audio.onError((message) => this.handleAudioError(message));
    this.desktopPlayback.connect({
      play: () => this.handleDesktopPlay(),
      pause: () => { if (this.stateValue.isPlaying) void this.toggle(); },
      toggle: () => { void this.toggle(); },
      previous: () => { void this.previous(); },
      next: () => { void this.next(); },
      stop: () => { this.advancePlaybackIntent(); this.stopPlayback(); },
      seekTo: (seconds) => this.seekTo(seconds),
    });
    this.removePageHide = pageLifecycle.onPageHide(() => this.flush());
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

  canApplyHandoff(): boolean {
    return !this.disposed && !this.transitioning && !this.stateValue.loading && !this.stateValue.isPlaying
      && !this.resumeAttemptActive && !this.pendingQueueAdvance;
  }

  async applyHandoff(checkpoint: PlaybackCheckpoint, play: boolean): Promise<boolean> {
    const { tracks, currentIndex, positionMs, state, pauseId } = checkpoint;
    if (!this.canApplyHandoff() || state !== "PAUSED" || !pauseId
      || !Number.isSafeInteger(currentIndex) || !tracks[currentIndex]
      || !Number.isSafeInteger(positionMs) || positionMs < 0) return false;
    this.pauseId = undefined;
    const queue = this.ownQueue(tracks);
    const track = queue[currentIndex]!;
    const position = clampPlaybackPosition(positionMs / 1_000, track.duration);
    this.advancePlaybackIntent();
    if (!play) {
      this.playbackSessionStarted = false;
      this.cancelActivePlaybackForRestore();
    }
    this.pendingResumeTrackId = track.id;
    this.pendingResumePosition = position;
    this.pendingResumeWasExplicitSeek = true;
    if (play) return this.playSelection(queue, currentIndex, "PAUSED", true, null);

    this.activeGrant = null;
    this.lastCheckpoint = position;
    this.lastNativePosition = position;
    this.lastNativeStatus = "paused";
    this.updateState({
      queue,
      queueVersion: this.advanceQueueRevision(),
      source: null,
      positionDiscontinuityVersion: this.nextPositionDiscontinuityVersion(),
      currentIndex,
      isPlaying: false,
      loading: false,
      progress: track.duration > 0 ? position / track.duration * 100 : 0,
      currentTime: position,
      duration: track.duration,
      error: "",
    });
    this.desktopPlayback.setTrack(track);
    this.desktopPlayback.setPlayback("paused", position, track.duration);
    this.schedulePersistState();
    this.flushPersistState();
    return true;
  }

  seed(tracks: readonly ReadonlyTrack[]): void {
    if (this.disposed || this.stateValue.queue.length || !tracks.length) return;
    this.updateState({
      queue: this.ownQueue(tracks),
      queueVersion: this.advanceQueueRevision(),
      source: null,
    });
  }

  restoreState(ownerKey: string): boolean {
    if (this.disposed) return false;
    this.pauseId = undefined;
    this.cancelActivePlaybackForRestore();
    this.playbackSessionStarted = false;
    const restored = this.playbackPersistence.restore(ownerKey);
    if (restored) {
      this.updateState({
        shuffled: restored.shuffled,
        repeatMode: restored.repeatMode,
      });
    }
    if (!restored?.queue.length) {
      this.clearPlaybackAfterRestoreFailure();
      return false;
    }
    if (restored.currentIndex < 0 || restored.currentIndex >= restored.queue.length) {
      this.playbackPersistence.clear();
      this.clearPlaybackAfterRestoreFailure();
      return false;
    }
    const queue = this.ownQueue(restored.queue);
    const track = queue[restored.currentIndex]!;
    const restoredPosition = normalizeResumePosition(restored.position, track.duration);
    this.pendingResumeTrackId = track.id;
    this.pendingResumePosition = restoredPosition;
    this.pendingResumeWasExplicitSeek = false;
    this.updateState({
      queue,
      queueVersion: this.advanceQueueRevision(),
      source: this.resolveNextSource(restored.source),
      positionDiscontinuityVersion: this.nextPositionDiscontinuityVersion(),
      currentIndex: restored.currentIndex,
      isPlaying: false,
      loading: false,
      progress: track.duration > 0 ? restoredPosition / track.duration * 100 : 0,
      currentTime: restoredPosition,
      duration: track.duration,
      error: "",
    });
    this.playbackPersistence.setRestoredSnapshot({ ...restored, queue, position: restoredPosition, source: this.stateValue.source });
    return true;
  }

  clearPersistedState(): void {
    this.playbackPersistence.clear();
  }

  clearGrants(): void {
    this.playbackGrants.clear();
  }

  flushPlayerPreferences(): void {
    this.playbackPreferences.flush();
  }

  async play(track: ReadonlyTrack, tracks?: readonly ReadonlyTrack[]): Promise<void> {
    if (this.disposed) return;
    this.advancePlaybackIntent();
    const queue = tracks ?? this.stateValue.queue;
    const index = selectedTrackIndex(track, queue);
    if (tracks) {
      await this.startQueue(index < 0 ? [track, ...tracks] : tracks, Math.max(0, index))?.playback;
      return;
    }
    if (index >= 0) {
      await this.playSelection(queue, index, "PAUSED", true, this.stateValue.source);
    } else {
      await this.playSelection(Object.freeze([ownTrack(track), ...queue]), 0, "PAUSED", true, null);
    }
  }

  async playAt(index: number): Promise<void> {
    if (this.disposed) return;
    this.advancePlaybackIntent();
    await this.playQueueIndex(index);
  }

  async playFromIndex(
    tracks: readonly ReadonlyTrack[],
    index: number,
    terminalEvent: PlaybackTerminalEvent | null = "PAUSED",
    source: PlaybackSource | null = null,
  ): Promise<void> {
    if (this.disposed) return;
    this.advancePlaybackIntent();
    await this.startQueue(tracks, index, terminalEvent, source)?.playback;
  }

  startQueue(
    tracks: readonly ReadonlyTrack[],
    index: number,
    terminalEvent: PlaybackTerminalEvent | null = "PAUSED",
    source: PlaybackSource | null = null,
  ): QueueStart | null {
    if (this.disposed || !Number.isInteger(index) || index < 0 || index >= tracks.length) return null;
    const playback = this.playSelection(this.ownQueue(tracks), index, terminalEvent, true, source);
    return { revision: this.stateValue.queueVersion, playback };
  }

  async toggle(): Promise<void> {
    if (this.disposed) return;
    this.advancePlaybackIntent();
    const track = this.currentTrack;
    if (!track || this.stateValue.loading) return;
    this.pendingQueueAdvance = null;
    if (this.stateValue.isPlaying) {
      const cancelledTransition = this.transitioning;
      if (cancelledTransition) {
        this.loadRequest += 1;
        this.clearPrefetch();
      }
      this.resumeAttemptActive = false;
      this.audio.pause();
      if (cancelledTransition) void this.prepareNext();
      const pausedAt = this.audio.snapshot().currentTime;
      this.pauseId = this.sessionIds.next();
      const pauseRecord = this.recordPlayback(track, this.playbackSessionId, pausedAt, "PAUSED");
      this.playbackSessionStarted = false;
      await pauseRecord;
      this.flushPersistState();
      return;
    }
    this.invalidatePause();
    if (this.pendingResumeTrackId === track.id || this.audio.snapshot().duration <= 0) {
      await this.playQueueIndex(this.stateValue.currentIndex, null);
      return;
    }
    const request = ++this.loadRequest;
    this.loadController?.abort();
    const controller = this.createCancellation();
    this.loadController = controller;
    const sessionId = this.playbackSessionId;
    const resumePosition = this.audio.snapshot().currentTime;
    this.resumeAttemptActive = true;
    this.updateState({ loading: true, error: "" });
    try {
      const resolution = await this.playbackGrants.getForResume(
        track.id,
        controller.signal,
      );
      if (request !== this.loadRequest || controller.aborted || this.currentTrack !== track) return;
      if (resolution.refreshed) {
        this.activeGrant = resolution.grant;
        await this.loadAudioGrant(resolution.grant, controller.signal);
        if (request !== this.loadRequest || controller.aborted || this.currentTrack !== track) return;
      }
      const pendingPosition = this.takePendingSeekPosition(track.id);
      if (resolution.refreshed || pendingPosition !== null) {
        this.restoreResumePosition(track, pendingPosition ?? resumePosition, pendingPosition !== null);
      }
      if (!await this.commitAudioPlayWithPendingSeek(track, request, controller, sessionId)) return;
      this.markPlaybackStarted(track, sessionId);
    } catch (cause) {
      if (this.mediaErrorRecovery) {
        await this.mediaErrorRecovery;
        return;
      }
      if (request === this.loadRequest && !controller.aborted && !isAbortError(cause) && this.currentTrack === track) {
        try {
          if (!isRetryableLoadError(cause)) throw cause;
          await this.reloadAndPlayCurrentTrack(track, sessionId, resumePosition, controller, request);
          return;
        } catch (retryCause) {
          if (request !== this.loadRequest || controller.aborted || isAbortError(retryCause)) return;
          const message = this.presentFailure(retryCause, "playback");
          this.resumeAttemptActive = false;
          this.lastNativeStatus = "stopped";
          this.updateState({ error: message, isPlaying: false });
          this.desktopPlayback.setPlayback("stopped", this.stateValue.currentTime, this.stateValue.duration);
          this.diagnostics.error("playback", `${track.title}: ${message}`);
        }
      }
    } finally {
      if (this.loadController === controller) {
        this.loadController = null;
        this.updateState({ loading: false });
      }
    }
  }

  async next(): Promise<void> {
    if (this.disposed) return;
    this.advancePlaybackIntent();
    if (!this.stateValue.queue.length) return;
    if (this.waitingForQueuePage) {
      this.pendingQueueAdvance ??= "PAUSED";
      return;
    }
    if (this.playMode !== "repeat-one" && this.prefetchedIndex >= 0) {
      await this.activatePrefetched(0, "PAUSED");
      return;
    }
    await this.playQueueIndex(this.nextQueueIndex("PAUSED"));
  }

  async previous(): Promise<void> {
    if (this.disposed) return;
    this.advancePlaybackIntent();
    if (!this.stateValue.queue.length) return;
    if (this.stateValue.currentTime > 5) {
      this.seek(0);
      return;
    }
    const index = previousTrackIndex(this.stateValue.queue.length, this.stateValue.currentIndex);
    await this.playQueueIndex(index);
  }

  seek(percent: number): void {
    if (!this.currentTrack) return;
    const normalized = Math.max(0, Math.min(100, Number(percent)));
    this.seekTo(this.stateValue.duration * normalized / 100);
  }

  seekTo(seconds: number): void {
    if (this.disposed || !this.currentTrack || !Number.isFinite(seconds)) return;
    const cancelledTransition = this.transitioning;
    if (cancelledTransition) {
      this.loadRequest += 1;
      this.clearPrefetch();
    }
    this.pendingQueueAdvance = null;
    const duration = this.stateValue.duration || this.currentTrack.duration;
    const normalized = Math.max(0, Math.min(duration > 0 ? duration : seconds, seconds));
    const track = this.currentTrack;
    const seekingPendingResume = this.pendingResumeTrackId === track.id;
    const seekingWhileLoading = this.stateValue.loading;
    const previousPosition = seekingPendingResume
      ? this.stateValue.currentTime
      : this.audio.snapshot().currentTime;
    const positionChanged = playbackPositionMilliseconds(previousPosition)
      !== playbackPositionMilliseconds(normalized);
    // The audio adapter can synchronously publish a time update while seeking.
    this.lastCheckpoint = normalized;
    if (seekingPendingResume) {
      this.pendingResumePosition = normalized;
      this.pendingResumeWasExplicitSeek = true;
    } else if (seekingWhileLoading) {
      this.pendingSeekTrackId = track.id;
      this.pendingSeekSeconds = normalized;
    } else {
      this.audio.seek(normalized);
    }
    this.lastNativePosition = normalized;
    this.lastNativeStatus = this.stateValue.isPlaying ? "playing" : "paused";
    this.updateState({
      currentTime: normalized,
      progress: this.stateValue.duration > 0 ? normalized / this.stateValue.duration * 100 : 0,
      ...(positionChanged
        ? { positionDiscontinuityVersion: this.nextPositionDiscontinuityVersion() }
        : {}),
    });
    this.desktopPlayback.setPlayback(this.lastNativeStatus, normalized, this.stateValue.duration);
    this.scheduleProgressCheckpoint();
    if (positionChanged && !seekingWhileLoading) {
      if (this.playbackSessionStarted) void this.recordPlayback(track, this.playbackSessionId, normalized, "PROGRESS");
      else this.publishCheckpoint(normalized);
    }
    if (cancelledTransition) void this.prepareNext();
  }

  removeFromQueue(trackId: string): void {
    if (this.disposed) return;
    this.removeFromQueueAt(this.stateValue.queue.findIndex((track) => track.id === trackId));
  }

  removeFromQueueAt(index: number): void {
    if (this.disposed) return;
    const selection = removeTrackAtIndex(this.stateValue.queue, this.stateValue.currentIndex, index);
    if (!selection) return;
    if (!selection.tracks.length) {
      this.clearQueue();
      return;
    }
    if (this.transitioning) this.loadRequest += 1;
    this.updateState({
      queue: Object.freeze(selection.tracks),
      queueVersion: this.advanceQueueRevision(),
      currentIndex: selection.currentIndex,
    });
    this.schedulePersistState();
    this.publishCheckpoint(this.stateValue.currentTime);
    this.refreshPrefetch();
  }

  keepCurrentTrack(): void {
    if (this.disposed || this.stateValue.currentIndex < 0 || this.stateValue.queue.length <= 1) return;
    const selection = retainCurrentTrack(this.stateValue.queue, this.stateValue.currentIndex);
    if (!selection.tracks.length) return;
    if (this.transitioning) {
      this.loadRequest += 1;
    }
    this.updateState({
      queue: Object.freeze(selection.tracks),
      queueVersion: this.advanceQueueRevision(),
      source: null,
      currentIndex: selection.currentIndex,
    });
    this.schedulePersistState();
    this.publishCheckpoint(this.stateValue.currentTime);
    this.refreshPrefetch();
  }

  clearQueue(): void {
    this.stopCurrentPlayback("PAUSED", true);
  }

  stopPlayback(terminalEvent: PlaybackTerminalEvent | null = "PAUSED"): void {
    this.stopCurrentPlayback(terminalEvent, false);
  }

  private stopCurrentPlayback(terminalEvent: PlaybackTerminalEvent | null, clearQueue: boolean): void {
    if (this.disposed) return;
    this.invalidatePause();
    const previousSession = this.capturePlaybackSession();
    this.cancelPlaybackRequests();
    this.finishPlaybackSession(previousSession, terminalEvent);
    const positionChanged = playbackPositionMilliseconds(this.stateValue.currentTime) !== 0;
    this.clearPendingResume();
    this.clearPendingSeek();
    this.audio.stop();
    this.activeGrant = null;
    this.lastNativePosition = -1;
    this.lastNativeStatus = "stopped";
    this.updateState({
      ...(clearQueue ? {
        queue: EMPTY_QUEUE,
        queueVersion: this.advanceQueueRevision(),
        source: null,
        currentIndex: -1,
        duration: 0,
      } : {}),
      isPlaying: false,
      loading: false,
      progress: 0,
      currentTime: 0,
      ...(positionChanged
        ? { positionDiscontinuityVersion: this.nextPositionDiscontinuityVersion() }
        : {}),
    });
    if (clearQueue) {
      this.desktopPlayback.clear();
      this.schedulePersistState();
    } else {
      this.desktopPlayback.setPlayback("stopped", 0, this.stateValue.duration);
    }
    this.flushPersistState();
  }

  reset(): void {
    if (this.disposed) return;
    this.pauseId = undefined;
    this.finishPlaybackSession(this.capturePlaybackSession(), "PAUSED");
    this.cancelPlaybackRequests();
    this.audio.stop();
    this.clearPendingResume();
    this.clearPendingSeek();
    this.lastNativeStatus = "";
    this.lastNativePosition = -1;
    this.playbackSessionStarted = false;
    this.playbackPersistence.detach();
    this.activeGrant = null;
    this.updateState({
      queue: EMPTY_QUEUE,
      queueVersion: this.advanceQueueRevision(),
      source: null,
      currentIndex: -1,
      isPlaying: false,
      loading: false,
      progress: 0,
      currentTime: 0,
      duration: 0,
      error: "",
    });
    this.desktopPlayback.clear();
  }

  setPlayMode(mode: PlayMode): void {
    if (this.disposed || this.playMode === mode) return;
    const { repeatMode, shuffled } = splitPlayMode(mode);
    this.updateState({ repeatMode, shuffled });
    this.schedulePersistState();
    this.refreshPrefetch();
    this.reconcilePendingQueueAdvanceAfterModeChange();
  }

  cyclePlayMode(): void {
    this.setPlayMode(nextPlayMode(derivePlayMode(this.stateValue.repeatMode, this.stateValue.shuffled)));
  }

  setVolume(value: number): void {
    if (this.disposed) return;
    this.updateState({ volume: this.playbackPreferences.setVolume(value) });
  }

  setCrossfadeSeconds(value: number): void {
    if (this.disposed) return;
    this.updateState({ crossfadeSeconds: this.playbackPreferences.setCrossfadeSeconds(value) });
  }

  setNotificationsEnabled(value: boolean): void {
    if (this.disposed) return;
    this.playbackPreferences.setNotificationsEnabled(value);
    this.updateState({ notificationsEnabled: value });
  }

  appendToQueue(revision: number, tracks: readonly ReadonlyTrack[]): boolean {
    if (this.disposed || revision !== this.stateValue.queueVersion) return false;
    if (!tracks.length) return true;
    const previousLength = this.stateValue.queue.length;
    const successorChanged = this.atQueueTail && this.playMode === "repeat-all";
    // An append retains the queue revision, but the old tail no longer wraps to the head.
    if (successorChanged && !this.transitioning && (this.prefetchedIndex >= 0 || this.prefetchController)) {
      this.clearPrefetch();
    }
    // Each queue occurrence owns its track. Growing the snapshot only copies new tracks.
    this.updateState({ queue: Object.freeze([...this.stateValue.queue, ...tracks.map(ownTrack)]) });
    this.schedulePersistState(this.extendingQueueRevision === revision ? "background" : "normal");
    if (!this.stateValue.loading && this.extendingQueueRevision !== revision) this.publishCheckpoint(this.stateValue.currentTime);
    if (this.pendingQueueAdvance && this.stateValue.currentIndex === previousLength - 1) {
      const event = this.pendingQueueAdvance;
      void this.playQueueIndex(this.nextQueueIndex(event), event);
    } else if (successorChanged) {
      this.prepareNextIfReady();
    }
    return true;
  }

  setQueueExtending(revision: number, extending: boolean): void {
    if (this.disposed || revision !== this.stateValue.queueVersion) return;
    const wasExtending = this.extendingQueueRevision === revision;
    this.extendingQueueRevision = extending ? revision : null;
    if (extending) {
      if (this.waitingForQueuePage && !this.transitioning && (this.prefetchedIndex >= 0 || this.prefetchController)) {
        this.clearPrefetch();
      }
      return;
    }
    this.playbackPersistence.prioritizePendingSnapshot();
    if (wasExtending && !this.stateValue.loading && !this.pendingQueueAdvance) this.publishCheckpoint(this.stateValue.currentTime);
    if (this.pendingQueueAdvance) {
      const event = this.pendingQueueAdvance;
      void this.playQueueIndex(this.nextQueueIndex(event), event);
    } else if (wasExtending && this.atQueueTail && this.playMode === "repeat-all") {
      this.prepareNextIfReady();
    }
  }

  dispose(): void {
    if (this.disposed) return;
    void this.flush();
    this.disposed = true;
    this.playbackGrants.clear();
    this.removePageHide();
    this.removeAudioUpdate();
    this.removeAudioEnded();
    this.removeAudioError();
    this.audio.stop();
    this.desktopPlayback.dispose();
    this.playbackPersistence.dispose();
    this.playbackPreferences.dispose();
    this.listeners.clear();
    this.checkpointListeners.clear();
  }

  private get currentTrack(): ReadonlyTrack | undefined {
    const { queue, currentIndex } = this.stateValue;
    return currentIndex >= 0 ? queue[currentIndex] : undefined;
  }

  private get playMode(): PlayMode {
    return derivePlayMode(this.stateValue.repeatMode, this.stateValue.shuffled);
  }

  private get atQueueTail(): boolean {
    const { queue, currentIndex } = this.stateValue;
    return currentIndex >= 0 && currentIndex === queue.length - 1;
  }

  private get waitingForQueuePage(): boolean {
    return this.extendingQueueRevision === this.stateValue.queueVersion
      && this.playMode === "repeat-all"
      && this.atQueueTail;
  }

  private nextQueueIndex(event: PlaybackTerminalEvent): number {
    const { queue, currentIndex } = this.stateValue;
    if (event === "COMPLETED" && this.playMode === "repeat-one") return currentIndex;
    return nextTrackIndex(queue.length, currentIndex, this.playMode === "shuffle", this.random);
  }

  private handleDesktopPlay(): void {
    if (!this.stateValue.isPlaying) void this.toggle();
  }

  private cancelPlaybackRequests(): void {
    this.resumeAttemptActive = false;
    this.pendingQueueAdvance = null;
    this.loadRequest += 1;
    this.loadController?.abort();
    this.loadController = null;
    this.clearPrefetch();
  }

  private cancelActivePlaybackForRestore(): void {
    this.cancelPlaybackRequests();
    this.updateState({ loading: true });
    this.finishPlaybackSession(this.capturePlaybackSession(), "PAUSED");
    this.audio.stop();
    this.desktopPlayback.clear();
    this.clearPendingResume();
    this.clearPendingSeek();
  }

  private clearPlaybackAfterRestoreFailure(): void {
    this.lastCheckpoint = 0;
    this.lastNativeStatus = "";
    this.lastNativePosition = -1;
    this.playbackSessionStarted = false;
    this.updateState({
      queue: EMPTY_QUEUE,
      queueVersion: this.advanceQueueRevision(),
      source: null,
      currentIndex: -1,
      isPlaying: false,
      loading: false,
      progress: 0,
      currentTime: 0,
      duration: 0,
      error: "",
    });
  }

  private handleAudioUpdate(snapshot: AudioSnapshot): void {
    if (this.disposed) return;
    const currentTrack = this.currentTrack;
    if (currentTrack?.id === this.pendingResumeTrackId) return;
    const duration = Number.isFinite(snapshot.duration) && snapshot.duration > 0
      ? snapshot.duration
      : this.stateValue.duration;
    if (!snapshot.paused) this.resumeAttemptActive = false;
    this.updateState({
      currentTime: snapshot.currentTime,
      duration,
      progress: snapshot.duration > 0 ? snapshot.currentTime / snapshot.duration * 100 : 0,
      isPlaying: !snapshot.paused,
    });
    if (!snapshot.paused && this.playbackSessionStarted && currentTrack
      && snapshot.currentTime - this.lastCheckpoint >= HISTORY_CHECKPOINT_INTERVAL_SECONDS) {
      this.lastCheckpoint = snapshot.currentTime;
      void this.recordPlayback(currentTrack, this.playbackSessionId, snapshot.currentTime, "PROGRESS");
    }
    const nativeStatus: PlaybackDesktopStatus = snapshot.paused ? "paused" : "playing";
    if (currentTrack && (nativeStatus !== this.lastNativeStatus || Math.abs(snapshot.currentTime - this.lastNativePosition) >= NATIVE_POSITION_INTERVAL_SECONDS)) {
      this.lastNativePosition = snapshot.currentTime;
      this.lastNativeStatus = nativeStatus;
      this.desktopPlayback.setPlayback(nativeStatus, snapshot.currentTime, snapshot.duration || duration);
    }
    if (!this.stateValue.loading && Math.abs(snapshot.currentTime - this.playbackPersistence.persistedPosition) >= PERSIST_POSITION_INTERVAL_SECONDS) {
      this.scheduleProgressCheckpoint();
    }
    const remaining = snapshot.duration - snapshot.currentTime;
    if (this.stateValue.crossfadeSeconds > 0
      && remaining > 0
      && remaining <= this.stateValue.crossfadeSeconds
      && this.prefetchedIndex >= 0
      && !this.waitingForQueuePage
      && !this.transitioning
      && !snapshot.paused) {
      void this.activatePrefetched(this.stateValue.crossfadeSeconds, "COMPLETED");
    }
  }

  private handleAudioError(message: string): void {
    if (this.disposed) return;
    const wasPlaying = this.stateValue.isPlaying;
    this.lastNativeStatus = "stopped";
    this.updateState({ error: message, isPlaying: false });
    this.desktopPlayback.setPlayback("stopped", this.stateValue.currentTime, this.stateValue.duration);
    this.diagnostics.error("playback", message);
    const track = this.currentTrack;
    if (
      (!wasPlaying && !this.resumeAttemptActive) ||
      !track ||
      (this.stateValue.loading && !this.resumeAttemptActive) ||
      this.mediaErrorRecovery
    ) return;
    const recovery = this.retryCurrentTrackAfterMediaError(track).finally(() => {
      if (this.mediaErrorRecovery === recovery) this.mediaErrorRecovery = null;
    });
    this.mediaErrorRecovery = recovery;
    void recovery;
  }

  private restoreResumePosition(track: ReadonlyTrack, position: number, explicitSeek = false): void {
    const playableDuration = this.audio.snapshot().duration || this.stateValue.duration || track.duration;
    const resumePosition = explicitSeek
      ? clampPlaybackPosition(position, playableDuration)
      : normalizeResumePosition(position, playableDuration);
    if (explicitSeek || resumePosition > 0) this.audio.seek(resumePosition);
    this.updateState({
      currentTime: resumePosition,
      duration: playableDuration,
      progress: playableDuration > 0 ? resumePosition / playableDuration * 100 : 0,
    });
  }

  private takePendingSeekPosition(trackId: string): number | null {
    if (this.pendingSeekTrackId !== trackId || this.pendingSeekSeconds === null) return null;
    const position = this.pendingSeekSeconds;
    this.clearPendingSeek();
    return position;
  }

  private clearPendingResume(): void {
    this.pendingResumeTrackId = "";
    this.pendingResumePosition = 0;
    this.pendingResumeWasExplicitSeek = false;
  }

  private clearPendingSeek(): void {
    this.pendingSeekTrackId = "";
    this.pendingSeekSeconds = null;
  }

  private markPlaybackStarted(track: ReadonlyTrack, sessionId: string): void {
    const shouldRecordStart = !this.playbackSessionStarted;
    this.updateState({ error: "" });
    this.playbackSessionStarted = true;
    if (shouldRecordStart) void this.recordPlayback(track, sessionId, this.audio.snapshot().currentTime, "STARTED");
  }

  private async reloadAndPlayCurrentTrack(
    track: ReadonlyTrack,
    sessionId: string,
    position: number,
    controller: CancellationToken,
    request: number,
  ): Promise<void> {
    this.playbackGrants.invalidate(track.id);
    await this.loadTrackWithRetry(track, controller, request);
    if (request !== this.loadRequest || controller.aborted || this.currentTrack !== track) return;
    const pendingPosition = this.takePendingSeekPosition(track.id);
    this.restoreResumePosition(track, pendingPosition ?? position, pendingPosition !== null);
    if (!await this.commitAudioPlayWithPendingSeek(track, request, controller, sessionId)) return;
    this.markPlaybackStarted(track, sessionId);
  }

  private async commitAudioPlayWithPendingSeek(
    track: ReadonlyTrack,
    request: number,
    controller: CancellationToken,
    sessionId: string,
  ): Promise<boolean> {
    await this.audio.play();
    if (
      request !== this.loadRequest ||
      controller.aborted ||
      this.currentTrack !== track ||
      this.playbackSessionId !== sessionId
    ) {
      return false;
    }
    const seekWhileStarting = this.takePendingSeekPosition(track.id);
    if (seekWhileStarting !== null) {
      this.restoreResumePosition(track, seekWhileStarting, true);
    }
    return true;
  }

  private reconcilePendingQueueAdvanceAfterModeChange(): void {
    if (this.pendingQueueAdvance === null || this.waitingForQueuePage) return;
    const pending = this.pendingQueueAdvance;
    this.pendingQueueAdvance = null;
    if (this.playMode === "repeat-one") {
      if (pending === "COMPLETED") {
        void this.playQueueIndex(this.stateValue.currentIndex, pending);
      }
      return;
    }
    void this.playQueueIndex(this.nextQueueIndex(pending), pending);
  }

  private async retryCurrentTrackAfterMediaError(track: ReadonlyTrack): Promise<void> {
    const request = ++this.loadRequest;
    this.loadController?.abort();
    const controller = this.createCancellation();
    this.loadController = controller;
    const sessionId = this.playbackSessionId;
    const position = this.audio.snapshot().currentTime;
    this.updateState({ loading: true, error: "" });
    try {
      await this.reloadAndPlayCurrentTrack(track, sessionId, position, controller, request);
    } catch (cause) {
      if (request === this.loadRequest && !controller.aborted && !isAbortError(cause) && this.currentTrack === track) {
        const message = this.presentFailure(cause, "playback");
        this.resumeAttemptActive = false;
        this.lastNativeStatus = "stopped";
        this.updateState({ error: message, isPlaying: false });
        this.desktopPlayback.setPlayback("stopped", this.stateValue.currentTime, this.stateValue.duration);
        this.diagnostics.error("playback", `${track.title}: ${message}`);
      }
    } finally {
      if (this.loadController === controller) {
        this.loadController = null;
        this.updateState({ loading: false });
      }
    }
  }

  private async playQueueIndex(index: number, terminalEvent: PlaybackTerminalEvent | null = "PAUSED"): Promise<void> {
    if (!Number.isInteger(index) || index < 0 || index >= this.stateValue.queue.length) return;
    await this.playSelection(this.stateValue.queue, index, terminalEvent, false);
  }

  private async playSelection(
    tracks: PlaybackQueue,
    selectedIndex: number,
    terminalEvent: PlaybackTerminalEvent | null,
    replaceQueue: boolean,
    source: PlaybackSource | null = this.stateValue.source,
  ): Promise<boolean> {
    this.invalidatePause();
    this.pendingQueueAdvance = null;
    this.resumeAttemptActive = false;
    const previousSession = this.capturePlaybackSession();
    const request = ++this.loadRequest;
    this.loadController?.abort();
    this.clearPendingSeek();
    this.clearPrefetch();
    const controller = this.createCancellation();
    this.loadController = controller;
    this.updateState({ loading: true, error: "" });
    this.finishPlaybackSession(previousSession, terminalEvent);
    this.audio.stop();
    this.activeGrant = null;
    const selectedTrack = tracks[selectedIndex]!;
    const resumingPendingTrack = selectedTrack.id === this.pendingResumeTrackId
      && (replaceQueue || selectedTrack === this.currentTrack);
    if (!resumingPendingTrack) this.clearPendingResume();
    const initialPosition = clampPlaybackPosition(this.pendingResumePosition, selectedTrack.duration);
    const queueVersion = replaceQueue ? this.advanceQueueRevision() : this.stateValue.queueVersion;
    const nextSource = replaceQueue ? this.resolveNextSource(source) : this.stateValue.source;
    this.updateState({
      ...(replaceQueue ? { queue: tracks, queueVersion, source: nextSource } : {}),
      positionDiscontinuityVersion: this.nextPositionDiscontinuityVersion(),
      currentIndex: selectedIndex,
      isPlaying: false,
      progress: selectedTrack.duration > 0 ? initialPosition / selectedTrack.duration * 100 : 0,
      currentTime: initialPosition,
      duration: selectedTrack.duration,
    });
    const selectedSessionId = this.sessionIds.next();
    this.playbackSessionId = selectedSessionId;
    this.listeningBaselineMs = this.audio.listeningTimeMs();
    this.playbackSessionStarted = false;
    this.lastCheckpoint = initialPosition;
    this.lastNativePosition = -1;
    this.desktopPlayback.setTrack(selectedTrack);
    this.lastNativeStatus = "paused";
    this.lastNativePosition = initialPosition;
    this.desktopPlayback.setPlayback("paused", initialPosition, selectedTrack.duration);
    try {
      await this.loadTrackWithRetry(selectedTrack, controller, request);
      if (request !== this.loadRequest || controller.aborted) return false;
      const pendingSeekPosition = this.takePendingSeekPosition(selectedTrack.id);
      const targetPosition = pendingSeekPosition ?? this.pendingResumePosition;
      const explicitSeek = pendingSeekPosition !== null || this.pendingResumeWasExplicitSeek;
      if (targetPosition > 0 || explicitSeek) {
        this.restoreResumePosition(selectedTrack, targetPosition, explicitSeek);
      }
      this.clearPendingResume();
      if (request !== this.loadRequest || controller.aborted) return false;
      if (!await this.commitAudioPlayWithPendingSeek(selectedTrack, request, controller, selectedSessionId)) return false;
      const startedAt = this.audio.snapshot().currentTime;
      this.playbackSessionStarted = true;
      this.updateState({ error: "" });
      void this.recordPlayback(selectedTrack, selectedSessionId, startedAt, "STARTED");
      this.announceTrack(selectedTrack);
      this.schedulePersistState();
      void this.prepareNext();
      return true;
    } catch (cause) {
      if (request === this.loadRequest && !controller.aborted && !isAbortError(cause)) {
        const message = this.presentFailure(cause, "track");
        this.updateState({ error: message });
        this.diagnostics.error("playback", `${selectedTrack.title}: ${message}`);
        this.desktopPlayback.setPlayback("stopped", 0, selectedTrack.duration);
      }
      return false;
    } finally {
      if (request === this.loadRequest) {
        this.loadController = null;
        this.updateState({ loading: false });
      }
    }
  }

  private async handleEnded(): Promise<void> {
    if (this.disposed) return;
    if (this.transitioning) {
      if (this.transitionActivated) this.endedDuringTransition = true;
      return;
    }
    if (!this.currentTrack) return;
    if (this.waitingForQueuePage) {
      this.clearPrefetch();
      this.finishPlaybackSession(this.capturePlaybackSession(), "COMPLETED");
      this.pendingQueueAdvance = "COMPLETED";
      this.lastNativeStatus = "paused";
      this.updateState({
        isPlaying: false,
        currentTime: this.stateValue.duration,
        progress: 100,
      });
      this.desktopPlayback.setPlayback("paused", this.stateValue.duration, this.stateValue.duration);
      this.schedulePersistState();
      return;
    }
    if (this.prefetchedIndex >= 0) {
      await this.activatePrefetched(0, "COMPLETED");
      return;
    }
    await this.playQueueIndex(this.nextQueueIndex("COMPLETED"), "COMPLETED");
  }

  private capturePlaybackSession(): CapturedPlaybackSession | null {
    const track = this.currentTrack;
    if (!track) return null;
    return {
      track,
      sessionId: this.playbackSessionId,
      position: this.stateValue.currentTime,
      duration: this.stateValue.duration || track.duration,
      started: this.playbackSessionStarted,
    };
  }

  private finishPlaybackSession(session: CapturedPlaybackSession | null, event: PlaybackTerminalEvent | null): void {
    if (!session) return;
    this.playbackSessionStarted = false;
    if (!session.started || !event) return;
    const position = event === "COMPLETED" ? session.duration : session.position;
    void this.recordPlayback(session.track, session.sessionId, position, event);
  }

  private async recordPlayback(
    track: ReadonlyTrack,
    sessionId: string,
    position: number,
    event: PlaybackEvent,
  ): Promise<void> {
    if (this.currentTrack === track && this.playbackSessionId === sessionId) {
      // History also uses PAUSED when switching tracks. Only an explicit
      // pause command creates a resumable pause ID.
      const state = event === "PAUSED" ? (this.pauseId ? "PAUSED" : "INACTIVE")
        : event === "COMPLETED" ? "COMPLETED" : "PLAYING";
      this.publishCheckpoint(position, state);
    }
    const listenedMs = Math.max(0, this.audio.listeningTimeMs() - this.listeningBaselineMs);
    const write = this.playback.record(track.id, sessionId, position * 1000, event, listenedMs);
    this.historyWrites.add(write);
    try {
      await write;
    } catch (cause) {
      if (!isAbortError(cause)) {
        this.diagnostics.warn("playback-history", `${event}: ${this.presentFailure(cause, "playback")}`);
      }
    } finally {
      this.historyWrites.delete(write);
    }
  }

  private invalidatePause(): void {
    if (!this.pauseId) return;
    this.pauseId = undefined;
    this.publishCheckpoint(this.stateValue.currentTime, "INACTIVE");
  }

  private publishCheckpoint(position: number, state: SnapshotState = this.pauseId ? "PAUSED"
    : this.stateValue.isPlaying ? "PLAYING" : "INACTIVE"): void {
    if (!this.currentTrack || !this.checkpointListeners.size) return;
    const checkpoint: PlaybackCheckpoint = {
      tracks: this.stateValue.queue,
      currentIndex: this.stateValue.currentIndex,
      positionMs: playbackPositionMilliseconds(position),
      state,
      pauseId: state === "PAUSED" ? this.pauseId : undefined,
    };
    for (const listener of this.checkpointListeners) listener(checkpoint);
  }

  private async loadTrackWithRetry(
    track: ReadonlyTrack,
    controller: CancellationToken,
    request: number,
  ): Promise<void> {
    let lastError: unknown;
    for (let attempt = 0; attempt <= RETRY_DELAYS.length; attempt += 1) {
      if (request !== this.loadRequest || controller.aborted) throw cancellationReason(controller);
      try {
        const grant = await this.playbackGrants.get(
          track.id,
          controller.signal,
          attempt > 0,
        );
        if (request !== this.loadRequest || controller.aborted) throw cancellationReason(controller);
        this.activeGrant = grant;
        await this.loadAudioGrant(grant, controller.signal);
        return;
      } catch (cause) {
        if (controller.aborted || isAbortError(cause)) throw cause;
        lastError = cause;
        this.diagnostics.warn("playback", `${track.title}: playback attempt ${attempt + 1} failed`);
        this.playbackGrants.invalidate(track.id);
        if (!isRetryableLoadError(cause)) break;
        if (attempt < RETRY_DELAYS.length) await this.retryDelay(RETRY_DELAYS[attempt]!, controller);
      }
    }
    throw lastError;
  }

  private async prepareNext(): Promise<void> {
    if (!this.audio.preload) return;
    this.clearPrefetch();
    if (this.waitingForQueuePage) return;
    const index = this.nextQueueIndex("COMPLETED");
    const track = this.stateValue.queue[index];
    if (!track) return;
    const controller = this.createCancellation();
    this.prefetchController = controller;
    try {
      const grant = await this.playbackGrants.get(track.id, controller.signal);
      if (controller.aborted || this.prefetchController !== controller) return;
      await this.preloadAudioGrant(grant, controller.signal);
      if (!controller.aborted && this.prefetchController === controller) {
        this.prefetchedIndex = index;
        this.prefetchedGrant = grant;
      }
    } catch (cause) {
      if (this.prefetchController !== controller || controller.aborted || isAbortError(cause)) return;
      this.prefetchedIndex = -1;
      this.playbackGrants.invalidate(track.id);
      this.diagnostics.warn("playback", `${track.title}: preload failed`);
    } finally {
      if (this.prefetchController === controller) this.prefetchController = null;
    }
  }

  private async activatePrefetched(fadeSeconds: number, terminalEvent: PlaybackTerminalEvent): Promise<void> {
    if (this.transitioning || this.prefetchedIndex < 0) return;
    this.invalidatePause();
    const previousSession = this.capturePlaybackSession();
    const request = ++this.loadRequest;
    const index = this.prefetchedIndex;
    const prefetchedGrant = this.prefetchedGrant;
    const track = this.stateValue.queue[index];
    if (!track) {
      this.clearPrefetch();
      return;
    }
    const nextSessionId = this.sessionIds.next();
    let switched = false;
    this.transitioning = true;
    this.transitionActivated = false;
    this.endedDuringTransition = false;
    this.prefetchedIndex = -1;
    this.prefetchedGrant = null;
    const commitActivation = () => {
      if (switched || request !== this.loadRequest) return;
      switched = true;
      this.transitionActivated = true;
      const snapshot = this.audio.snapshot();
      this.finishPlaybackSession(previousSession, terminalEvent);
      this.activeGrant = prefetchedGrant;
      const duration = snapshot.duration || track.duration;
      this.playbackSessionId = nextSessionId;
      this.listeningBaselineMs = this.audio.listeningTimeMs();
      this.playbackSessionStarted = true;
      this.lastCheckpoint = snapshot.currentTime;
      this.lastNativePosition = snapshot.currentTime;
      this.lastNativeStatus = "playing";
      this.updateState({
        positionDiscontinuityVersion: this.nextPositionDiscontinuityVersion(),
        currentIndex: index,
        duration,
        currentTime: snapshot.currentTime,
        progress: duration > 0 ? snapshot.currentTime / duration * 100 : 0,
        isPlaying: true,
        error: "",
      });
      this.desktopPlayback.setTrack(track);
      this.desktopPlayback.setPlayback("playing", snapshot.currentTime, duration);
      this.announceTrack(track);
      void this.recordPlayback(track, nextSessionId, snapshot.currentTime, "STARTED");
      this.schedulePersistState();
    };

    try {
      const activated = await this.audio.activatePreloaded?.(fadeSeconds, commitActivation);
      if (!activated && !switched && request === this.loadRequest) {
        await this.playQueueIndex(index, terminalEvent);
        return;
      }
      if (switched && request === this.loadRequest) {
        void this.prepareNext();
      }
    } finally {
      this.transitioning = false;
      this.transitionActivated = false;
      const shouldHandleEnded = this.endedDuringTransition && request === this.loadRequest;
      this.endedDuringTransition = false;
      if (shouldHandleEnded) void this.handleEnded();
    }
  }

  private clearPrefetch(): void {
    this.prefetchController?.abort();
    this.prefetchController = null;
    this.prefetchedIndex = -1;
    this.prefetchedGrant = null;
    this.audio.clearPreloaded?.();
  }

  private loadAudioGrant(grant: PlaybackGrant, signal: CancellationSignal): Promise<void> {
    const metadata = audioMetadata(grant);
    return metadata
      ? this.audio.load(grant.streamUrl, signal, metadata)
      : this.audio.load(grant.streamUrl, signal);
  }

  private preloadAudioGrant(grant: PlaybackGrant, signal: CancellationSignal): Promise<void> {
    if (!this.audio.preload) return Promise.resolve();
    const metadata = audioMetadata(grant);
    return metadata
      ? this.audio.preload(grant.streamUrl, signal, metadata)
      : this.audio.preload(grant.streamUrl, signal);
  }

  private prepareNextIfReady(): void {
    if (!this.transitioning && !this.stateValue.loading && this.currentTrack && this.audio.snapshot().duration > 0) {
      void this.prepareNext();
    }
  }

  private refreshPrefetch(): void {
    this.clearPrefetch();
    if (this.currentTrack && this.audio.snapshot().duration > 0) void this.prepareNext();
  }

  private advanceQueueRevision(): number {
    this.extendingQueueRevision = null;
    this.pendingQueueAdvance = null;
    return this.stateValue.queueVersion + 1;
  }

  private advancePlaybackIntent(): void {
    this.updateState({ playbackIntentVersion: this.stateValue.playbackIntentVersion + 1 });
  }

  private nextPositionDiscontinuityVersion(): number {
    return this.stateValue.positionDiscontinuityVersion + 1;
  }

  private schedulePersistState(priority?: "normal" | "background"): void {
    this.playbackPersistence.scheduleSnapshot(() => this.createPlaybackSnapshot(), priority);
  }

  private scheduleProgressCheckpoint(): void {
    this.playbackPersistence.scheduleCheckpoint(() => this.createPlaybackCheckpoint());
  }

  private flushPersistState(): void {
    this.playbackPersistence.flush(
      () => this.createPlaybackSnapshot(),
      () => this.createPlaybackCheckpoint(),
    );
  }

  private async flush(): Promise<void> {
    this.cancelPlaybackRequests();
    if (this.playbackSessionStarted || !this.audio.snapshot().paused) this.audio.pause();
    this.finishPlaybackSession(this.capturePlaybackSession(), "PAUSED");
    this.updateState({ loading: false, isPlaying: false });
    this.flushPlayerPreferences();
    this.flushPersistState();
    await Promise.allSettled(this.historyWrites);
  }

  private createPlaybackSnapshot() {
    const ownerKey = this.playbackPersistence.ownerKey;
    if (!ownerKey) return null;
    return {
      ownerKey,
      queue: this.stateValue.queue,
      currentIndex: this.stateValue.currentIndex,
      position: this.stateValue.currentTime,
      shuffled: this.stateValue.shuffled,
      repeatMode: this.stateValue.repeatMode,
      source: this.stateValue.source,
    };
  }

  private createPlaybackCheckpoint() {
    const track = this.currentTrack;
    const ownerKey = this.playbackPersistence.ownerKey;
    if (!ownerKey || !track) return null;
    return {
      ownerKey,
      currentIndex: this.stateValue.currentIndex,
      trackId: track.id,
      position: this.stateValue.currentTime,
    };
  }

  private announceTrack(track: ReadonlyTrack): void {
    this.diagnostics.info("playback", `Now playing: ${track.title} - ${track.artist}`);
    if (!this.stateValue.notificationsEnabled) return;
    void this.notifier.notify("正在播放", `${track.title} · ${track.artist}`).catch((cause) => {
      this.diagnostics.warn("notification", this.presentFailure(cause, "notification"));
    });
  }

  private retryDelay(milliseconds: number, token: CancellationToken): Promise<void> {
    return new Promise((resolve, reject) => {
      let cancelDelay: (() => void) | undefined;
      const removeAbortListener = token.onAbort(() => {
        cancelDelay?.();
        reject(cancellationReason(token));
      });
      if (token.aborted) return;
      cancelDelay = this.scheduler.delay(() => {
        removeAbortListener();
        resolve();
      }, milliseconds);
    });
  }

  private ownQueue(tracks: readonly ReadonlyTrack[]): PlaybackQueue {
    return Object.freeze(tracks.map(ownTrack));
  }

  private resolveNextSource(source: PlaybackSource | null): PlaybackSource | null {
    const normalized = ownPlaybackSource(source);
    const current = this.stateValue.source;
    if (current && normalized && current.kind === normalized.kind && current.id === normalized.id) {
      return current;
    }
    return normalized;
  }

  private updateState(patch: Partial<PlaybackSessionState>): void {
    const entries = Object.entries(patch) as [keyof PlaybackSessionState, PlaybackSessionState[keyof PlaybackSessionState]][];
    if (!entries.some(([key, value]) => !Object.is(this.stateValue[key], value))) return;
    this.stateValue = Object.freeze({ ...this.stateValue, ...patch });
    for (const listener of this.listeners) listener(this.stateValue);
  }
}

function ownTrack(track: ReadonlyTrack): ReadonlyTrack {
  return Object.freeze({ ...track, artistIds: Object.freeze([...track.artistIds]) });
}

function ownPlaybackSource(source: PlaybackSource | null): PlaybackSource | null {
  if (!source) return null;
  const id = source.id.trim();
  if (!id) return null;
  return Object.freeze({ kind: source.kind, id });
}

function isRetryableLoadError(cause: unknown): boolean {
  return !(cause instanceof RequestFailure) || cause.retryable;
}

function isAbortError(cause: unknown): boolean {
  return typeof cause === "object"
    && cause !== null
    && "name" in cause
    && cause.name === "AbortError";
}

function audioMetadata(grant: PlaybackGrant) {
  const bitrate = validBitrate(grant.bitrate);
  const duration = validDuration(grant.durationMs) ? grant.durationMs / 1_000 : undefined;
  if (!bitrate && !duration) return undefined;
  return { ...(bitrate ? { bitrate } : {}), ...(duration ? { duration } : {}) };
}

function validBitrate(value: number | undefined): number {
  return Number.isFinite(value) && Number(value) > 0 ? Number(value) : 0;
}

function validDuration(value: number | undefined): value is number {
  return Number.isFinite(value) && Number(value) > 0;
}

function playbackPositionMilliseconds(seconds: number): number {
  return Math.round((Number.isFinite(seconds) ? Math.max(0, seconds) : 0) * 1_000);
}

function clampPlaybackPosition(position: number, duration: number): number {
  const safePosition = Number.isFinite(position) ? Math.max(0, position) : 0;
  const safeDuration = Number.isFinite(duration) ? Math.max(0, duration) : 0;
  return safeDuration > 0 ? Math.min(safePosition, safeDuration) : safePosition;
}

const EMPTY_QUEUE: PlaybackQueue = Object.freeze([]);
const RETRY_DELAYS = [300, 900];
const NATIVE_POSITION_INTERVAL_SECONDS = 3;
const HISTORY_CHECKPOINT_INTERVAL_SECONDS = 15;
const PERSIST_POSITION_INTERVAL_SECONDS = 15;
