import { CancellationSource } from "../ports/Cancellation";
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
  cancellation: CancellationSource;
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
  private read?: CancellationSource;
  private candidate?: PlaybackSnapshot;
  private cancelExpiry?: () => void;
  private present?: (snapshot: PlaybackSnapshot | null) => void;
  private mode: PlaybackHandoffMode;

  constructor(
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
      cancellation: new CancellationSource(),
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
    this.unsubscribe?.();
    this.unsubscribe = undefined;
    this.account?.cancellation.abort();
    this.account = undefined;
    this.present = undefined;
  }

  dismiss(): void {
    this.read?.abort();
    this.read = undefined;
    this.cancelExpiry?.();
    this.cancelExpiry = undefined;
    if (this.candidate) {
      this.candidate = undefined;
      this.present?.(null);
    }
  }

  async check(): Promise<void> {
    const account = this.account;
    const state = this.player.state();
    if (!account || this.read || this.candidate || state.loading || (this.mode === "silent" && state.isPlaying)) return;
    const request = new CancellationSource();
    this.read = request;
    try {
      const snapshot = await this.remote.readSnapshot(request.signal);
      if (request.aborted || this.account !== account || !snapshot || snapshot.completed
        || snapshot.revision <= account.progress.handledRevision
        || Date.parse(snapshot.occurredAt) <= account.progress.lastLocalEventMs
        || selectionChanged(state, this.player.state())) return;
      this.read = undefined;
      account.latestRemoteMs = Date.parse(snapshot.occurredAt);
      if (this.mode === "silent") {
        if (!await this.player.applyHandoff(snapshot, false) || this.account !== account) return;
      } else {
        this.candidate = snapshot;
        this.present?.(snapshot);
        this.cancelExpiry = this.scheduler.delay(() => this.dismiss(), 8_000);
      }
      this.remember(account, { ...account.progress, handledRevision: snapshot.revision });
    } catch {
      if (!request.aborted) this.diagnostics.warn("playback-handoff", "跨设备续播检查失败");
    } finally {
      if (this.read === request) this.read = undefined;
    }
  }

  async accept(): Promise<boolean> {
    const snapshot = this.candidate;
    if (!snapshot || !this.account) return false;
    this.dismiss();
    return this.player.applyHandoff(snapshot, true);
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
        const { tracks, currentIndex, positionMs, completed } = checkpoint;
        const write: PlaybackSnapshotWrite = { queueId, currentIndex, positionMs, completed, occurredAt };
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
