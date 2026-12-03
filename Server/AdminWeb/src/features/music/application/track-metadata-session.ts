import type { TrackMetadataRecord, TrackSummary } from "@/features/music/domain/models";

export type MetadataEditorSyncAction = "noop" | "populate" | "notify_remote_changed";

export interface MetadataEditorSyncInput {
  editorOpen: boolean;
  saving: boolean;
  dirty: boolean;
  remoteChanged: boolean;
  knownVersion: number;
  baselineRecord?: TrackMetadataRecord;
  incomingRecord?: TrackMetadataRecord;
}

/**
 * Accepts a cached or fetched metadata snapshot only if it matches the selected
 * track and is at least as fresh as the track summary's known metadataVersion.
 */
export function freshTrackMetadataRecord(
  record: TrackMetadataRecord | undefined,
  track: TrackSummary | undefined,
): TrackMetadataRecord | undefined {
  if (!record || !track || record.trackId !== track.id) return undefined;
  const knownVersion = track.metadataVersion ?? 0;
  return record.version >= knownVersion ? record : undefined;
}

export function resolveMetadataEditorSyncAction(input: MetadataEditorSyncInput): MetadataEditorSyncAction {
  const {
    editorOpen,
    saving,
    dirty,
    remoteChanged,
    knownVersion,
    baselineRecord,
    incomingRecord,
  } = input;
  if (!editorOpen || !incomingRecord || saving) return "noop";
  if (!baselineRecord && incomingRecord.version < knownVersion) return "noop";
  if (baselineRecord && incomingRecord.version < baselineRecord.version) return "noop";
  if (!dirty) {
    return !baselineRecord || incomingRecord !== baselineRecord ? "populate" : "noop";
  }
  if (baselineRecord && incomingRecord.version > baselineRecord.version && !remoteChanged) {
    return "notify_remote_changed";
  }
  return "noop";
}
