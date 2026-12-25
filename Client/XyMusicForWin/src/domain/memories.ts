import type { Track } from "./music";

export interface Note {
  id: string;
  trackId: string;
  trackTitle: string;
  track: Track | null;
  body: string;
  positionMs: number | null;
  createdAt: string;
  updatedAt: string;
  version: number;
}
export type NoteWrite = Pick<Note, "id" | "trackId" | "body" | "positionMs" | "version">;
export interface ListeningDay { date: string; plays: number; listenedMs: number }
export interface MemoryTrack { track: Track; plays: number; listenedMs: number; at?: string }
export interface Ranking { name: string; plays: number }
export interface ListeningSummary {
  plays: number;
  trackCount: number;
  listenedMs: number;
  tracks: MemoryTrack[];
  artists: Ranking[];
  albums: Ranking[];
}
export interface ListeningReport {
  allTime: ListeningSummary;
  year: ListeningSummary;
  month: ListeningSummary;
  days: ListeningDay[];
  timeline: MemoryTrack[];
  onThisDay: MemoryTrack[];
}
