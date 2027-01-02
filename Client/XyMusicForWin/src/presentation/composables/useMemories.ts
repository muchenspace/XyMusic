import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, toRefs, watch } from "vue";
import type { ListeningReport, Note } from "../../domain/memories";
import { useApplicationServices } from "../services";
import { useJournalStore } from "../stores/journalStore";
import { useNavigationStore, type MemorySelection } from "../stores/navigationStore";
import { errorMessage } from "../utils/errorMessage";
import { localDate } from "../utils/memories";

/** Scoped to a single server, account and route by the keyed memories view. */
export function useMemories(view: "journal" | "memories") {
  const { memories } = useApplicationServices();
  const journal = useJournalStore();
  const isJournal = view === "journal";
  const notes = shallowRef<Note[]>([]);
  const report = shallowRef<ListeningReport>();
  const today = ref(localDate(new Date()));
  const entry = useNavigationStore().current;
  const history = entry.kind === "library" && entry.view === "memories" ? entry : undefined;
  // Keep filters on their own history entry, never the account's listening report.
  const selection = reactive<MemorySelection>(history?.memories ?? { date: today.value, period: "month", ranking: "tracks" });
  if (history) history.memories = selection;
  const { date, period, ranking } = toRefs(selection);
  const loadedDate = ref("");
  const monthKey = computed(() => date.value.slice(0, 7));
  const search = ref("");
  let query = "";
  const cursor = ref<string | null>(null);
  const busy = ref(false);
  const failure = ref("");
  const removing = shallowRef<Note>();
  const deleting = ref(false);
  const deleteError = ref("");
  let request: AbortController | undefined;
  const zone = isJournal ? "" : Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";

  async function load(more = false) {
    if (deleting.value || (more && (busy.value || !cursor.value))) return;
    request?.abort();
    const controller = new AbortController();
    request = controller;
    busy.value = true;
    failure.value = "";
    try {
      if (isJournal) {
        const result = await memories.notes(query, more ? cursor.value : null, controller.signal);
        if (controller.signal.aborted) return;
        notes.value = more ? notes.value.concat(result.items) : result.items;
        cursor.value = result.nextCursor;
      } else {
        today.value = localDate(new Date());
        const day = date.value;
        const result = await memories.report(day, zone, controller.signal);
        if (controller.signal.aborted || day !== date.value) return;
        loadedDate.value = day;
        report.value = result;
      }
    } catch (e) {
      if (!controller.signal.aborted) failure.value = errorMessage(e, "加载失败，请检查网络并刷新");
    } finally {
      if (request === controller) {
        request = undefined;
        busy.value = false;
      }
    }
  }

  function searchNotes() {
    const next = search.value.trim();
    if (next === query && busy.value) return;
    if (query !== next) {
      query = next;
      notes.value = [];
      cursor.value = null;
    }
    void load();
  }

  function updateNote(saved: Note) {
    // A filtered list needs the server's matching rules. An in-flight page may be stale.
    if (query || busy.value || failure.value) {
      void load();
      return;
    }
    const index = notes.value.findIndex(note => note.id === saved.id);
    if (index < 0) notes.value = [saved, ...notes.value];
    else {
      const next = notes.value.slice();
      next[index] = saved;
      notes.value = next;
    }
  }

  async function remove() {
    const note = removing.value;
    if (!note || deleting.value) return;
    deleting.value = true;
    try {
      await memories.remove(note);
      request?.abort();
      notes.value = notes.value.filter(item => item.id !== note.id);
      removing.value = undefined;
    } catch (e) {
      deleteError.value = errorMessage(e);
    } finally {
      deleting.value = false;
    }
  }

  function refreshOnFocus() {
    if (!busy.value && !removing.value && !journal.draft) void load();
  }

  const unsubscribe = isJournal ? journal.onSaved(updateNote) : undefined;
  if (!isJournal) watch(date, () => {
    if (loadedDate.value.slice(0, 7) !== monthKey.value) report.value = undefined;
    void load();
  });
  onMounted(() => {
    void load();
    window.addEventListener("focus", refreshOnFocus);
  });
  onBeforeUnmount(() => {
    request?.abort();
    unsubscribe?.();
    window.removeEventListener("focus", refreshOnFocus);
  });
  return {
    isJournal, notes, report, date, period, ranking, today, monthKey, loadedDate, search, cursor, busy, failure, removing, deleting,
    deleteError, load, searchNotes, remove, replay: memories.replay.bind(memories),
  };
}
