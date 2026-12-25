import type { ListeningReport, Note, NoteWrite } from "../../domain/memories";

export interface MemoriesRepository {
  report(date: string, zone: string, signal: AbortSignal): Promise<ListeningReport>;
  notes(query: string, cursor: string | null, signal: AbortSignal): Promise<{ items: Note[]; nextCursor: string | null }>;
  save(note: NoteWrite): Promise<Omit<Note, "track">>;
  remove(note: Pick<Note, "id" | "version">): Promise<void>;
}
