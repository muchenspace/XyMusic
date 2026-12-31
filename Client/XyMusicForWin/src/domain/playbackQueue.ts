import type { ReadonlyTrack } from "./music";

export interface QueueSelection {
  tracks: ReadonlyTrack[];
  currentIndex: number;
}

// A library object can identify one specific occurrence of the same song.
// An independent search result only carries the song identity.
export function selectedTrackIndex(track: ReadonlyTrack, source: readonly ReadonlyTrack[]): number {
  const occurrence = source.indexOf(track);
  return occurrence >= 0 ? occurrence : source.findIndex(item => item.id === track.id);
}

export function nextTrackIndex(length: number, currentIndex: number, shuffled: boolean, random: () => number): number {
  if (length <= 0) return -1;
  if (!shuffled || length === 1) return (currentIndex + 1) % length;
  const sample = random();
  if (!Number.isFinite(sample) || sample < 0 || sample >= 1) throw new RangeError("Invalid shuffle sample");
  if (currentIndex < 0 || currentIndex >= length) return Math.floor(sample * length);
  const candidate = Math.floor(sample * (length - 1));
  return candidate >= currentIndex ? candidate + 1 : candidate;
}

export function previousTrackIndex(length: number, currentIndex: number): number {
  return length > 0 ? (currentIndex - 1 + length) % length : -1;
}

export function removeTrackAtIndex(queue: readonly ReadonlyTrack[], currentIndex: number, removeIndex: number): QueueSelection | null {
  if (!Number.isInteger(removeIndex) || removeIndex < 0 || removeIndex >= queue.length || removeIndex === currentIndex) return null;
  const tracks = queue.slice();
  tracks.splice(removeIndex, 1);
  return { tracks, currentIndex: removeIndex < currentIndex ? currentIndex - 1 : currentIndex };
}

export function keepCurrentTrack(queue: readonly ReadonlyTrack[], currentIndex: number): QueueSelection {
  const current = currentIndex >= 0 ? queue[currentIndex] : undefined;
  return current ? { tracks: [current], currentIndex: 0 } : { tracks: [], currentIndex: -1 };
}
