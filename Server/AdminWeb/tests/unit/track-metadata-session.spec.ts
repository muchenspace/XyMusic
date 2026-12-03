import { describe, expect, it } from "vitest";
import { freshTrackMetadataRecord, resolveMetadataEditorSyncAction } from "@/features/music/application/track-metadata-session";
import type { TrackMetadataRecord, TrackSummary } from "@/features/music/domain/models";

function summary(metadataVersion: number | null = null): TrackSummary {
  return {
    id: "track-1",
    title: "Song",
    artistCredits: [],
    artists: ["Artist"],
    album: null,
    artwork: null,
    durationMs: 120_000,
    trackNumber: 1,
    discNumber: 1,
    status: "READY",
    audioStatus: "READY",
    metadataStatus: "NORMAL",
    metadataVersion,
    source: null,
    activeWritebackJobId: null,
    latestWritebackErrorCode: null,
    latestWritebackError: null,
    publishedAt: null,
    version: 1,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:00:00Z",
  };
}

function metadata(version: number): TrackMetadataRecord {
  return {
    trackId: "track-1",
    raw: {
      title: "Song",
      credits: [{ name: "Artist", role: "PRIMARY" }],
      albumArtists: ["Artist"],
      album: null,
      releaseDate: null,
      trackNumber: 1,
      trackTotal: null,
      discNumber: 1,
      discTotal: null,
      genres: [],
      bpm: null,
      isrc: null,
      comment: null,
      copyright: null,
      lyrics: null,
      hasArtwork: false,
    },
    overrides: {},
    effective: {
      title: `Song v${version}`,
      credits: [{ name: "Artist", role: "PRIMARY" }],
      albumArtists: ["Artist"],
      album: null,
      releaseDate: null,
      trackNumber: 1,
      trackTotal: null,
      discNumber: 1,
      discTotal: null,
      genres: [],
      bpm: null,
      isrc: null,
      comment: null,
      copyright: null,
      lyrics: null,
      hasArtwork: false,
    },
    overriddenFields: [],
    source: null,
    version,
    lastScannedAt: null,
    updatedBy: null,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:00:00Z",
  };
}

describe("track metadata editor session synchronization", () => {
  it("rejects stale cached snapshots when a newer metadataVersion is already known", () => {
    const stale = metadata(1);
    const fresh = metadata(2);
    const track = summary(2);

    expect(freshTrackMetadataRecord(stale, track)).toBeUndefined();
    expect(freshTrackMetadataRecord(fresh, track)).toBe(fresh);
    expect(freshTrackMetadataRecord(fresh, { ...track, id: "other" })).toBeUndefined();
  });

  it("holds off baseline initialization on stale snapshots and populates when a fresh snapshot arrives", () => {
    const v1 = metadata(1);
    const v2 = metadata(2);

    expect(resolveMetadataEditorSyncAction({
      editorOpen: true,
      saving: false,
      dirty: false,
      remoteChanged: false,
      knownVersion: 2,
      baselineRecord: undefined,
      incomingRecord: v1,
    })).toBe("noop");

    expect(resolveMetadataEditorSyncAction({
      editorOpen: true,
      saving: false,
      dirty: false,
      remoteChanged: false,
      knownVersion: 2,
      baselineRecord: undefined,
      incomingRecord: v2,
    })).toBe("populate");
  });

  it("notifies once while dirty and automatically populates the pending snapshot once edits are reverted", () => {
    const v1 = metadata(1);
    const v2 = metadata(2);

    expect(resolveMetadataEditorSyncAction({
      editorOpen: true,
      saving: false,
      dirty: true,
      remoteChanged: false,
      knownVersion: 1,
      baselineRecord: v1,
      incomingRecord: v2,
    })).toBe("notify_remote_changed");

    expect(resolveMetadataEditorSyncAction({
      editorOpen: true,
      saving: false,
      dirty: false,
      remoteChanged: true,
      knownVersion: 1,
      baselineRecord: v1,
      incomingRecord: v2,
    })).toBe("populate");
  });
});
