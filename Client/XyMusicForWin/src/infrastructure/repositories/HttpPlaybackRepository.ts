import type { CancellationSignal } from "../../application/ports/Cancellation";
import type { PlaybackEvent, PlaybackRepository } from "../../application/ports/PlaybackRepository";
import type { HandoffProgress, PlaybackSnapshot, PlaybackSnapshotRepository, PlaybackSnapshotWrite } from "../../application/ports/PlaybackSnapshotRepository";
import type { PlaybackGrant } from "../../domain/music";
import { ApiClient } from "../http/ApiClient";
import { ApiError } from "../http/ApiError";
import type { TrackDto } from "../http/musicDtos";
import { mapTrack } from "../http/musicMappers";

const SNAPSHOT_PATH = "api/v1/library/playback-snapshot";
type SnapshotDto = Omit<PlaybackSnapshot, "tracks"> & { tracks: TrackDto[] };

export class HttpPlaybackRepository implements PlaybackRepository, PlaybackSnapshotRepository {
  constructor(private readonly api: ApiClient) {}

  async readSnapshot(signal: CancellationSignal, progress: HandoffProgress): Promise<PlaybackSnapshot | null> {
    const filters = new URLSearchParams();
    if (Number.isSafeInteger(progress.handledRevision) && progress.handledRevision > 0) {
      filters.set("afterRevision", String(progress.handledRevision));
    }
    const occurredAt = new Date(progress.lastLocalEventMs);
    if (progress.lastLocalEventMs > 0 && Number.isFinite(occurredAt.getTime())) {
      filters.set("afterOccurredAt", occurredAt.toISOString());
    }
    if (/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(progress.handledPauseId)) {
      filters.set("excludePauseId", progress.handledPauseId);
    }
    const path = filters.size ? `${SNAPSHOT_PATH}?${filters}` : SNAPSHOT_PATH;
    const { snapshot } = await this.api.request<{ snapshot: SnapshotDto | null }>(path, { signal });
    if (snapshot === null) return null;
    if (!snapshot || !Array.isArray(snapshot.tracks)
      || !snapshot.tracks.every((track) => typeof track?.id === "string" && track.id && typeof track.title === "string")
      || !Number.isSafeInteger(snapshot.currentIndex) || !snapshot.tracks[snapshot.currentIndex]
      || !Number.isSafeInteger(snapshot.revision) || snapshot.revision <= 0
      || !Number.isSafeInteger(snapshot.positionMs) || snapshot.positionMs < 0
      || !Number.isFinite(Date.parse(snapshot.occurredAt)) || snapshot.state !== "PAUSED"
      || typeof snapshot.pauseId !== "string" || !snapshot.pauseId
      || !["ANDROID", "WINDOWS", "WEB"].includes(snapshot.sourcePlatform) || !snapshot.queueId) {
      throw new ApiError("跨设备续播记录无效", 0, "INVALID_PLAYBACK_SNAPSHOT");
    }
    return { ...snapshot, tracks: snapshot.tracks.map(mapTrack) };
  }

  async confirmPlayback(snapshot: PlaybackSnapshot, claim: boolean, signal: CancellationSignal): Promise<boolean> {
    const result = await this.api.request<{ valid: boolean }>(`${SNAPSHOT_PATH}/confirm`, {
      method: "POST", signal, body: JSON.stringify({ pauseId: snapshot.pauseId, revision: snapshot.revision, claim }),
    });
    return result.valid === true;
  }

  async writeSnapshot(snapshot: PlaybackSnapshotWrite, signal: CancellationSignal): Promise<"saved" | "queue-conflict"> {
    try {
      await this.api.request(SNAPSHOT_PATH, { method: "PUT", signal, body: JSON.stringify(snapshot) });
      return "saved";
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 409) return "queue-conflict";
      throw cause;
    }
  }

  getPlaybackGrant(
    trackId: string,
    signal?: CancellationSignal,
  ): Promise<PlaybackGrant> {
    return this.api.request(`api/v1/tracks/${encodeURIComponent(trackId)}/playback`, {
      method: "POST",
      body: JSON.stringify({}),
      signal,
    });
  }

  async recordPlayback(trackId: string, sessionId: string, positionMs: number, event: PlaybackEvent, listenedMs: number): Promise<void> {
    await this.api.request(`api/v1/library/history/${encodeURIComponent(trackId)}`, {
      method: "PUT",
      keepalive: event === "PAUSED" || event === "COMPLETED",
      headers: { "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({
        playbackSessionId: sessionId,
        listenedMs: Math.max(0, Math.floor(listenedMs)),
        positionMs: Math.max(0, Math.round(positionMs)),
        occurredAt: this.api.serverTimeIsoString(),
        event,
      }),
    });
  }
}
