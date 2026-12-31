import type { CancellationSignal } from "../ports/Cancellation";
import type { Note, NoteWrite } from "../../domain/memories";
import type { Track } from "../../domain/music";
import type { MemoriesRepository } from "../ports/MemoriesRepository";
import type { PlaybackSession } from "../ports/PlaybackSession";
import type { SessionIdGenerator } from "../ports/SessionIdGenerator";

export class MemoriesUseCases {
  constructor(
    private readonly repository: MemoriesRepository,
    private readonly playback: Pick<PlaybackSession, "state" | "play" | "seekTo" | "toggle">,
    private readonly ids: SessionIdGenerator,
  ) {}

  newNote(track: Track, seconds?: number): Note {
    return {
      id: this.ids.next(), trackId: track.id, trackTitle: track.title, track,
      positionMs: seconds === undefined ? null : Math.max(0, Math.round(seconds * 1000)),
      body: "", createdAt: "", updatedAt: "", version: 0,
    };
  }
  replay(track: Track | null, positionMs: number | null = null) {
    if (!track) return;
    const state = this.playback.state();
    if (state.queue[state.currentIndex]?.id === track.id && positionMs !== null) {
      this.playback.seekTo(positionMs / 1000);
      if (!state.isPlaying && !state.loading) void this.playback.toggle();
      return;
    }
    void this.playback.play(track);
    // Selection is synchronous. The session holds a pending seek until the stream is ready.
    const selected = this.playback.state();
    if (positionMs !== null && selected.queue[selected.currentIndex]?.id === track.id) {
      this.playback.seekTo(positionMs / 1000);
    }
  }
  report(date: string, zone: string, signal: CancellationSignal) {
    return this.repository.report(date, zone, signal);
  }
  notes(query: string, cursor: string | null, signal: CancellationSignal) {
    return this.repository.notes(query.trim(), cursor, signal);
  }
  async save(note: NoteWrite) {
    const body = note.body.trim();
    if (!body || body.length > 2000) throw new Error("请输入 1 至 2000 个字符");
    return this.repository.save({ ...note, body });
  }
  remove(note: Pick<Note, "id" | "version">) {
    return this.repository.remove(note);
  }
}
