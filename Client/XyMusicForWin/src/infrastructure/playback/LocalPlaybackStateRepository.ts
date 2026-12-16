import type { PlaybackStateRepository } from "../../application/ports/PlaybackStateRepository";
import type { HandoffProgress, PlaybackHandoffMode, PlaybackHandoffPreferences } from "../../application/ports/PlaybackSnapshotRepository";
import { QuotaExceededError } from "../../application/ports/PlaybackStateRepository";
import type { PersistedPlaybackState, PlaybackProgressCheckpoint, PlaybackSource } from "../../domain/playbackState";
import { safeLocalStorage } from "../storage/webStorage";

type SnapshotStorage = Pick<Storage, "getItem" | "setItem" | "removeItem">;

export class LocalPlaybackStateRepository implements PlaybackStateRepository, PlaybackHandoffPreferences {
  constructor(private readonly storage: SnapshotStorage = safeLocalStorage()) {}

  readHandoffMode(): PlaybackHandoffMode {
    try {
      return this.storage.getItem(HANDOFF_MODE_KEY) === "silent" ? "silent" : "capsule";
    } catch {
      return "capsule";
    }
  }

  writeHandoffMode(mode: PlaybackHandoffMode): void {
    writeStorage(this.storage, HANDOFF_MODE_KEY, mode);
  }

  readHandoffProgress(ownerKey: string): HandoffProgress {
    try {
      const value = JSON.parse(this.storage.getItem(HANDOFF_PROGRESS_PREFIX + ownerKey) ?? "null");
      if (Number.isSafeInteger(value?.handledRevision) && value.handledRevision >= 0
        && typeof value.handledPauseId === "string"
        && Number.isSafeInteger(value?.lastLocalEventMs) && value.lastLocalEventMs >= 0) {
        return { handledRevision: value.handledRevision, handledPauseId: value.handledPauseId, lastLocalEventMs: value.lastLocalEventMs };
      }
    } catch {
      // An unavailable store must not interrupt local playback.
    }
    return { handledRevision: 0, handledPauseId: "", lastLocalEventMs: 0 };
  }

  writeHandoffProgress(ownerKey: string, progress: HandoffProgress): void {
    writeStorage(this.storage, HANDOFF_PROGRESS_PREFIX + ownerKey, JSON.stringify(progress));
  }

  read(ownerKey: string): PersistedPlaybackState | null {
    const snapshot = readSnapshot(this.storage, SNAPSHOT_STORAGE_KEY, ownerKey);
    if (!snapshot) return null;
    const checkpoint = readCheckpoint(this.storage, ownerKey);
    if (!checkpoint || checkpoint.snapshotSavedAt !== snapshot.savedAt) return snapshot;
    if (checkpoint.currentIndex !== snapshot.currentIndex || snapshot.queue[checkpoint.currentIndex]?.id !== checkpoint.trackId) return snapshot;
    return { ...snapshot, position: checkpoint.position };
  }

  write(state: PersistedPlaybackState): void {
    writeStorage(this.storage, SNAPSHOT_STORAGE_KEY, JSON.stringify(encodeSnapshot(state)));
    this.storage.removeItem(CHECKPOINT_STORAGE_KEY);
  }

  writeCheckpoint(checkpoint: PlaybackProgressCheckpoint): void {
    writeStorage(this.storage, CHECKPOINT_STORAGE_KEY, JSON.stringify(checkpoint));
  }

  clear(ownerKey: string): void {
    removeOwnedValue(this.storage, SNAPSHOT_STORAGE_KEY, ownerKey);
    removeOwnedCheckpoint(this.storage, ownerKey);
  }
}

function writeStorage(storage: SnapshotStorage, key: string, value: string): void {
  try {
    storage.setItem(key, value);
  } catch (cause) {
    throw isQuotaError(cause) ? new QuotaExceededError(cause instanceof Error ? cause.message : undefined, cause) : cause;
  }
}

function isQuotaError(cause: unknown): boolean {
  if (!cause || typeof cause !== "object") return false;
  const error = cause as { name?: unknown; code?: unknown };
  return error.name === "QuotaExceededError" || error.code === 22 || error.code === 1014;
}

function readSnapshot(storage: SnapshotStorage, key: string, ownerKey: string): PersistedPlaybackState | null {
  try {
    const value = JSON.parse(storage.getItem(key) ?? "null") as unknown;
    if (!isCompactSnapshot(value)) return null;
    return decodeSnapshot(value, ownerKey);
  } catch {
    return null;
  }
}

function encodeSnapshot(state: PersistedPlaybackState): CompactPlaybackState {
  return {
    v: COMPACT_SNAPSHOT_VERSION,
    o: state.ownerKey,
    q: state.queue.map((track) => [
      track.id,
      track.title,
      track.artist,
      track.artistIds,
      track.album,
      track.albumId ?? null,
      track.coverUrl,
      track.duration,
      track.liked,
      track.publishedAt,
    ]),
    i: state.currentIndex,
    p: state.position,
    s: state.shuffled,
    r: state.repeatMode,
    c: state.crossfadeSeconds,
    ...(state.source ? { src: [state.source.kind, state.source.id] as CompactPlaybackSource } : {}),
    a: state.savedAt,
  };
}

function decodeSnapshot(value: CompactPlaybackState, ownerKey: string): PersistedPlaybackState | null {
  if (value.o !== ownerKey || !Array.isArray(value.q)) return null;
  const queue = value.q.filter(isCompactTrack).map((track) => ({
    id: track[0],
    title: track[1],
    artist: track[2],
    artistIds: track[3],
    album: track[4],
    ...(track[5] ? { albumId: track[5] } : {}),
    coverUrl: track[6],
    duration: finiteNonNegative(track[7]),
    liked: track[8],
    publishedAt: track[9],
  }));
  const repeatMode = isRepeatMode(value.r) ? value.r : "off";
  const source = decodePlaybackSource(value.src);
  return {
    ownerKey,
    queue,
    currentIndex: Number.isInteger(value.i) ? Number(value.i) : -1,
    position: finiteNonNegative(value.p),
    shuffled: Boolean(value.s),
    repeatMode,
    crossfadeSeconds: Math.min(5, finiteNonNegative(value.c)),
    ...(source ? { source } : {}),
    savedAt: typeof value.a === "string" ? value.a : new Date(0).toISOString(),
  };
}

function isCompactSnapshot(value: unknown): value is CompactPlaybackState {
  return Boolean(value && typeof value === "object" && (value as { v?: unknown }).v === COMPACT_SNAPSHOT_VERSION);
}

function isCompactTrack(value: unknown): value is CompactTrack {
  return Array.isArray(value)
    && value.length >= 10
    && typeof value[0] === "string"
    && typeof value[1] === "string"
    && typeof value[2] === "string"
    && Array.isArray(value[3])
    && value[3].every((id) => typeof id === "string")
    && typeof value[4] === "string"
    && (value[5] === null || typeof value[5] === "string")
    && typeof value[6] === "string"
    && typeof value[7] === "number"
    && typeof value[8] === "boolean"
    && typeof value[9] === "string";
}

function readCheckpoint(storage: SnapshotStorage, ownerKey: string): PlaybackProgressCheckpoint | null {
  try {
    const value = JSON.parse(storage.getItem(CHECKPOINT_STORAGE_KEY) ?? "null") as Partial<PlaybackProgressCheckpoint> | null;
    if (!value || value.ownerKey !== ownerKey || !Number.isInteger(value.currentIndex)) return null;
    if (typeof value.trackId !== "string" || typeof value.savedAt !== "string" || typeof value.snapshotSavedAt !== "string") return null;
    return {
      ownerKey,
      currentIndex: Number(value.currentIndex),
      trackId: value.trackId,
      position: finiteNonNegative(value.position),
      savedAt: value.savedAt,
      snapshotSavedAt: value.snapshotSavedAt,
    };
  } catch {
    return null;
  }
}

function removeOwnedValue(storage: SnapshotStorage, key: string, ownerKey: string): void {
  try {
    const value = JSON.parse(storage.getItem(key) ?? "null") as unknown;
    if (isCompactSnapshot(value) && value.o === ownerKey) {
      storage.removeItem(key);
    }
  } catch {
    // Invalid values cannot be attributed safely to the requested owner.
  }
}

function removeOwnedCheckpoint(storage: SnapshotStorage, ownerKey: string): void {
  try {
    const value = JSON.parse(storage.getItem(CHECKPOINT_STORAGE_KEY) ?? "null") as { ownerKey?: unknown } | null;
    if (value && typeof value === "object" && value.ownerKey === ownerKey) {
      storage.removeItem(CHECKPOINT_STORAGE_KEY);
    }
  } catch {
    // Invalid values cannot be attributed safely to the requested owner.
  }
}

function isRepeatMode(value: unknown): value is PersistedPlaybackState["repeatMode"] {
  return value === "off" || value === "all" || value === "one";
}

function decodePlaybackSource(value: unknown): PlaybackSource | null {
  if (!Array.isArray(value) || value.length < 2) return null;
  const [kind, id] = value;
  if ((kind !== "album" && kind !== "playlist") || typeof id !== "string" || !id.trim()) return null;
  return { kind, id: id.trim() };
}

function finiteNonNegative(value: unknown): number {
  const number = Number(value);
  return Number.isFinite(number) ? Math.max(0, number) : 0;
}

const SNAPSHOT_STORAGE_KEY = "xymusic.desktop.playback-state.snapshot.v2";
const CHECKPOINT_STORAGE_KEY = "xymusic.desktop.playback-state.checkpoint.v2";
const HANDOFF_MODE_KEY = "xymusic.desktop.handoff-mode";
const HANDOFF_PROGRESS_PREFIX = "xymusic.desktop.handoff-progress.";
const COMPACT_SNAPSHOT_VERSION = 3;

type CompactTrack = [string, string, string, readonly string[], string, string | null, string, number, boolean, string];
type CompactPlaybackSource = [PlaybackSource["kind"], string];

interface CompactPlaybackState {
  v: typeof COMPACT_SNAPSHOT_VERSION;
  o: string;
  q: CompactTrack[];
  i: number;
  p: number;
  s: boolean;
  r: PersistedPlaybackState["repeatMode"];
  c: number;
  src?: CompactPlaybackSource;
  a: string;
}
