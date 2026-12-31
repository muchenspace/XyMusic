import { computed, onScopeDispose, ref, shallowRef } from "vue";
import type { MusicAdminUseCases } from "@/features/music/application/music-admin-use-cases";
import type { AlbumSummary } from "@/features/music/domain/models";

type MergeOrigin = { kind: "album" } | { kind: "group"; key: string };
type Notify = (kind: "info" | "error", message: string) => void;

export function useAlbumMerge(music: Pick<MusicAdminUseCases, "getCompleteAlbumDuplicateGroup">, notify: Notify) {
  const request = shallowRef<{ controller: AbortController; origin: MergeOrigin }>();
  const mergeOpen = ref(false);
  const mergeCandidates = shallowRef<AlbumSummary[]>([]);
  const mergePreferredId = ref<string>();
  const selectedDuplicateLoading = computed(() => request.value?.origin.kind === "album");
  const groupMergeLoadingKey = computed(() => {
    const origin = request.value?.origin;
    return origin?.kind === "group" ? origin.key : undefined;
  });

  function clearMerge(): void {
    request.value?.controller.abort();
    request.value = undefined;
    mergeOpen.value = false;
    mergeCandidates.value = [];
    mergePreferredId.value = undefined;
  }
  onScopeDispose(clearMerge);

  async function loadMerge(albumId: string, origin: MergeOrigin): Promise<void> {
    clearMerge();
    const controller = new AbortController();
    request.value = { controller, origin };
    try {
      const group = await music.getCompleteAlbumDuplicateGroup(albumId, controller.signal);
      if (controller.signal.aborted) return;
      if (!group || (origin.kind === "group" && group.key !== origin.key)) {
        notify("info", origin.kind === "group" ? "同名专辑组已变化，请刷新后重试" : "当前没有可合并的同名专辑");
        return;
      }
      mergeCandidates.value = group.albums;
      mergePreferredId.value = albumId;
      mergeOpen.value = true;
    } catch (error) {
      if (!controller.signal.aborted) notify("error", error instanceof Error ? error.message : "无法完整加载同名专辑组");
    } finally {
      if (request.value?.controller === controller) request.value = undefined;
    }
  }

  return { mergeOpen, mergeCandidates, mergePreferredId, selectedDuplicateLoading, groupMergeLoadingKey, loadMerge, clearMerge };
}
