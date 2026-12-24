import type { CancellationFactory, CancellationToken } from "../ports/Cancellation";
import type { Diagnostics } from "../ports/Diagnostics";
import type { PlaybackSession, PlaybackSessionState } from "../ports/PlaybackSession";
import type {
  HandoffProgress,
  PlaybackCheckpoint,
  PlaybackHandoffMode,
  PlaybackHandoffPreferences,
  PlaybackSnapshot,
  PlaybackSnapshotRepository,
  PlaybackSnapshotWrite,
} from "../ports/PlaybackSnapshotRepository";
import type { SessionIdGenerator } from "../ports/SessionIdGenerator";
import type { TaskScheduler } from "../ports/TaskScheduler";

interface Upload {
  checkpoint: PlaybackCheckpoint;
  queueId: string;
  occurredAt: string;
}

interface Account {
  ownerKey: string;
  progress: HandoffProgress;
  cancellation: CancellationToken;
  uploading: boolean;
  latestRemoteMs: number;
  pending?: Upload;
  queue?: PlaybackCheckpoint["tracks"];
  queueId: string;
  acknowledgedId: string;
}

function selectionChanged(before: PlaybackSessionState, after: PlaybackSessionState): boolean {
  return before.queue !== after.queue || before.currentIndex !== after.currentIndex
    || before.playbackIntentVersion !== after.playbackIntentVersion
    || before.positionDiscontinuityVersion !== after.positionDiscontinuityVersion
    || before.isPlaying !== after.isPlaying || before.loading !== after.loading;
}

export class PlaybackHandoff {
  private account?: Account;
  private unsubscribe?: () => void;
  private read?: CancellationToken;
  private candidate?: PlaybackSnapshot;
  private applied?: { pauseId: string; queueVersion: number };
  private cancelExpiry?: () => void;
  private cancelRecheck?: () => void;
  private present?: (snapshot: PlaybackSnapshot | null) => void;
  private mode: PlaybackHandoffMode;

  constructor(
    private readonly createCancellation: CancellationFactory,
    private readonly player: PlaybackSession,
    private readonly remote: PlaybackSnapshotRepository,
    private readonly local: PlaybackHandoffPreferences,
    private readonly ids: SessionIdGenerator,
    private readonly serverTime: () => string,
    private readonly scheduler: TaskScheduler,
    private readonly diagnostics: Diagnostics,
  ) {
    this.mode = local.readHandoffMode();
  }

  get preference(): PlaybackHandoffMode {
    return this.mode;
  }

  setMode(mode: PlaybackHandoffMode): void {
    this.local.writeHandoffMode(mode);
    this.mode = mode;
    this.dismiss();
  }

  attach(ownerKey: string, present: (snapshot: PlaybackSnapshot | null) => void): void {
    this.detach();
    const account: Account = {
      ownerKey,
      progress: this.local.readHandoffProgress(ownerKey),
      cancellation: this.createCancellation(),
      uploading: false,
      latestRemoteMs: 0,
      queueId: "",
      acknowledgedId: "",
    };
    this.account = account;
    this.present = present;
    const removeCheckpoint = this.player.onCheckpoint((event) => this.publish(account, event));
    let previous = this.player.state();
    const removeState = this.player.subscribe((state) => {
      if ((this.read || this.candidate) && selectionChanged(previous, state)) this.dismiss();
      previous = state;
    });
    this.unsubscribe = () => { removeState(); removeCheckpoint(); };
  }

  detach(): void {
    this.dismiss();
    this.applied = undefined;
    this.unsubscribe?.();
    this.unsubscribe = undefined;
    this.account?.cancellation.abort();
    this.account = undefined;
    this.present = undefined;
  }

  // A window can lose focus while Vue is still bringing the capsule on screen.
  // Only the entry that actually finished earns a full display interval.
  markPresented(snapshot: PlaybackSnapshot): void {
    if (!this.account || this.candidate !== snapshot || this.cancelExpiry) return;
    this.rememberHandled(this.account, snapshot);
    this.cancelExpiry = this.scheduler.delay(() => {
      if (this.candidate === snapshot) this.dismiss();
    }, 8_000);
  }

  ignore(): void {
    if (!this.account || !this.candidate) return;
    this.rememberHandled(this.account, this.candidate);
    this.dismiss();
  }

  dismiss(): void {
    this.read?.abort();
    this.read = undefined;
    this.cancelExpiry?.();
    this.cancelExpiry = undefined;
    this.cancelRecheck?.();
    this.cancelRecheck = undefined;
    if (this.candidate) {
      this.candidate = undefined;
      this.present?.(null);
    }
  }

  async check(): Promise<void> {
    const account = this.account;
    const state = this.player.state();
    if (!account || this.read || this.candidate || !this.player.canApplyHandoff()) return;
    const request = this.createCancellation();
    this.read = request;
    try {
      const snapshot = await this.remote.readSnapshot(request.signal, account.progress);
      if (request.aborted || this.account !== account || !snapshot || snapshot.state !== "PAUSED" || !snapshot.pauseId
        || snapshot.revision <= account.progress.handledRevision
        || snapshot.pauseId === account.progress.handledPauseId
        || Date.parse(snapshot.occurredAt) <= account.progress.lastLocalEventMs
        || !this.player.canApplyHandoff() || selectionChanged(state, this.player.state())) return;
      account.latestRemoteMs = Date.parse(snapshot.occurredAt);
      if (this.mode === "silent") {
        if (!await this.remote.confirmPlayback(snapshot, false, request.signal)
          || request.aborted || this.account !== account || !this.player.canApplyHandoff()
          || selectionChanged(state, this.player.state())) return;
        this.read = undefined;
        if (!await this.player.applyHandoff(snapshot, false) || this.account !== account) return;
        this.rememberHandled(account, snapshot);
      } else {
        this.candidate = snapshot;
        this.watchPause(snapshot);
        this.present?.(snapshot);
      }
    } catch {
      if (!request.aborted) this.diagnostics.warn("playback-handoff", "跨设备续播检查失败");
    } finally {
      if (this.read === request) this.read = undefined;
    }
  }

  // Check only the displayed offer, never discover new ones while foregrounded.
  private watchPause(snapshot: PlaybackSnapshot): void {
    this.cancelRecheck = this.scheduler.delay(async () => {
      if (this.candidate !== snapshot) return;
      const request = this.createCancellation();
      this.read = request;
      const valid = await this.remote.confirmPlayback(snapshot, false, request.signal).catch(() => false);
      if (this.read !== request || request.aborted || this.candidate !== snapshot) return;
      this.read = undefined;
      if (valid && this.player.canApplyHandoff()) this.watchPause(snapshot);
      else this.dismiss();
    }, 1_000);
  }

  appliedToQueue(pauseId: string, queueVersion: number): boolean {
    return this.applied?.pauseId === pauseId && this.applied.queueVersion === queueVersion;
  }

  async accept(): Promise<boolean> {
    const snapshot = this.candidate;
    const account = this.account;
    if (!snapshot || !account) return false;
    const before = this.player.state();
    this.rememberHandled(account, snapshot);
    this.dismiss();
    if (!this.player.canApplyHandoff()) return false;
    const request = this.createCancellation();
    this.read = request;
    try {
      const valid = await this.remote.confirmPlayback(snapshot, true, request.signal);
      if (!valid || request.aborted || this.account !== account || !this.player.canApplyHandoff()
        || selectionChanged(before, this.player.state())) return false;
      this.read = undefined;
      // Queue replacement is synchronous once confirmed. Bind this occurrence
      // before the UI observes it, independently of audio buffering.
      const playback = this.player.applyHandoff(snapshot, true);
      const queueVersion = this.player.state().queueVersion;
      if (queueVersion !== before.queueVersion) this.applied = { pauseId: snapshot.pauseId, queueVersion };
      return playback;
    } catch {
      return false;
    } finally {
      if (this.read === request) this.read = undefined;
    }
  }

  private rememberHandled(account: Account, snapshot: PlaybackSnapshot): void {
    if (account.progress.handledPauseId === snapshot.pauseId) return;
    this.remember(account, {
      ...account.progress, handledRevision: snapshot.revision, handledPauseId: snapshot.pauseId,
    });
  }

  private remember(account: Account, progress: HandoffProgress): void {
    account.progress = progress;
    try {
      this.local.writeHandoffProgress(account.ownerKey, progress);
    } catch {
      this.diagnostics.warn("playback-handoff", "无法保存本机续播记录");
    }
  }

  private publish(account: Account, checkpoint: PlaybackCheckpoint): void {
    if (this.account !== account || !checkpoint.tracks[checkpoint.currentIndex]) return;
    this.dismiss();
    const occurredMs = Math.max(Date.parse(this.serverTime()), account.progress.lastLocalEventMs + 1, account.latestRemoteMs + 1);
    this.remember(account, { ...account.progress, lastLocalEventMs: occurredMs });
    const previous = account.queue;
    if (previous !== checkpoint.tracks) {
      if (!previous || previous.length !== checkpoint.tracks.length
        || checkpoint.tracks.some((track, index) => track.id !== previous[index]?.id)) {
        account.queueId = this.ids.next();
      }
      account.queue = checkpoint.tracks;
    }
    account.pending = { checkpoint, queueId: account.queueId, occurredAt: new Date(occurredMs).toISOString() };
    if (!account.uploading) void this.upload(account);
  }

  private async upload(account: Account): Promise<void> {
    account.uploading = true;
    const { signal } = account.cancellation;
    try {
      while (!signal.aborted && account.pending) {
        const { checkpoint, queueId, occurredAt } = account.pending;
        account.pending = undefined;
        const { tracks, currentIndex, positionMs, state, pauseId } = checkpoint;
        const write: PlaybackSnapshotWrite = { queueId, currentIndex, positionMs, state, pauseId, occurredAt };
        const full = () => ({ ...write, trackIds: tracks.map((track) => track.id) });
        try {
          const incremental = account.acknowledgedId === queueId;
          let result = await this.remote.writeSnapshot(incremental ? write : full(), signal);
          if (result === "queue-conflict") {
            account.acknowledgedId = "";
            // A newer local checkpoint takes priority over a rejected update.
            if (incremental && !account.pending && !signal.aborted) {
              result = await this.remote.writeSnapshot(full(), signal);
            }
          }
          if (result === "saved") account.acknowledgedId = queueId;
        } catch {
          if (!signal.aborted) this.diagnostics.warn("playback-handoff", "跨设备播放进度上传失败");
        }
      }
    } finally {
      account.uploading = false;
    }
  }
}
