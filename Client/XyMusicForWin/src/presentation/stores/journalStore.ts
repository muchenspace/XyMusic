import { defineStore } from "pinia";
import { shallowReactive, shallowRef } from "vue";
import type { Note } from "../../domain/memories";
import type { Track } from "../../domain/music";
import { useApplicationServices } from "../services";
import { errorMessage } from "../utils/errorMessage";
import { useToastStore } from "./toastStore";

interface JournalDraft {
  readonly note: Note;
  readonly source: "player" | "library";
  text: string;
  attach: boolean;
  busy: boolean;
  error: string;
}

export const useJournalStore = defineStore("journal", () => {
  const { memories } = useApplicationServices();
  const toast = useToastStore();
  const draft = shallowRef<JournalDraft | null>(null);
  const listeners = new Set<(saved: Note) => void>();
  function onSaved(listener: (saved: Note) => void) {
    listeners.add(listener);
    return () => listeners.delete(listener);
  }

  function edit(note: Note, source: JournalDraft["source"] = "library") {
    draft.value = shallowReactive({
      note, source, text: note.body, attach: note.positionMs !== null, busy: false, error: "",
    });
  }

  function write(track: Track, seconds?: number, source: JournalDraft["source"] = "library") {
    edit(memories.newNote(track, seconds), source);
  }

  async function save() {
    const editor = draft.value;
    if (!editor || editor.busy || !editor.text.trim()) return;
    const { note } = editor;
    editor.busy = true;
    try {
      const saved = await memories.save({
        id: note.id, trackId: note.trackId, version: note.version, body: editor.text,
        positionMs: editor.attach ? note.positionMs : null,
      });
      if (draft.value !== editor) return;
      draft.value = null;
      for (const listener of listeners) listener({ ...saved, track: saved.trackId === note.trackId ? note.track : null });
      toast.show("已保存到音乐手账", "success");
    } catch (e) {
      editor.error = errorMessage(e, "保存失败，请重试");
    } finally {
      editor.busy = false;
    }
  }
  return { draft, onSaved, write, edit, save };
});
