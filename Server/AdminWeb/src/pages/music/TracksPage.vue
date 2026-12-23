<script setup lang="ts">
import { artworkThumbnailUrl } from "@/shared/presentation/artwork-thumbnail";
import { AlertTriangle, Archive, Check, Disc3, FileAudio, ListFilter, Pencil, RefreshCw, RotateCcw, Save, Search, Sparkles, Tags, Trash2, Upload, X } from "lucide-vue-next";
import { keepPreviousData, useMutation, useQuery } from "@tanstack/vue-query";
import type { QueryFunctionContext } from "@tanstack/vue-query";
import { refDebounced } from "@vueuse/core";
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from "vue";
import { onBeforeRouteLeave, useRoute } from "vue-router";
import { ApiError } from "@/shared/application/api-error";
import { invalidateAdminMusicQueries, trackCachePort } from "@/app/query-client";
import { trackListAudioRefetchInterval } from "@/shared/application/audio-status-refresh";
import AppButton from "@/components/AppButton.vue";
import AppPagination from "@/components/AppPagination.vue";
import AudioStatusBadge from "@/components/AudioStatusBadge.vue";
import BaseDialog from "@/components/BaseDialog.vue";
import CollectionWorkspace from "@/components/CollectionWorkspace.vue";
import ConfirmDialog from "@/components/ConfirmDialog.vue";
import LyricsOffsetInput from "@/components/LyricsOffsetInput.vue";
import PageHeader from "@/components/PageHeader.vue";
import StatePanel from "@/components/StatePanel.vue";
import StatusBadge from "@/components/StatusBadge.vue";
import TrackStatusDisc from "@/components/TrackStatusDisc.vue";
import VirtualTable from "@/components/VirtualTable.vue";
import { useConfirmDialog } from "@/shared/presentation/use-confirm-dialog";
import type { MusicPage, PermanentDeleteTracksJob, TrackMetadataRecord, TrackSummary, TrackTagPatch } from "@/features/music/domain/models";
import type { ApplyTagResult } from "@/features/scraping/domain/models";
import { useMusicAdmin, useTrackMetadataSave } from "@/app/services/music";
import { TrackWritebackFailedError } from "@/features/music/application/track-metadata-save";
import { freshTrackMetadataRecord, resolveMetadataEditorSyncAction } from "@/features/music/application/track-metadata-session";
import { createPermanentDeleteJobState } from "@/features/music/presentation/permanent-delete-job-state";
import { musicQueryKeys } from "@/features/music/presentation/query-keys";
import { importLrcOffset } from "@/features/music/presentation/lyrics-offset";
import { trackTagCredits, trackTagForm, trackTagFormIsDirty, trackTagGenres, trackTagNames, trackTagPatch, type TrackTagForm } from "@/features/music/presentation/track-tag-form";
import { assertWritebackAllowed, sourceWritebackCapability, writebackBlockedMessage } from "@/features/music/presentation/writeback-capability";
import { DEFAULT_CATALOG_PAGE_SIZE } from "@/shared/presentation/pagination";
import { useCursorPagination } from "@/shared/presentation/use-cursor-pagination";
import { useUiStore } from "@/stores/ui";
import { formatDate, formatDuration } from "@/utils/format";

type EditorTab = "metadata" | "lyrics";
type TrackStateAction = "publish" | "archive" | "restore";
type TrackSelectionKind = "ACTIVE" | "ARCHIVED" | "MIXED" | null;
type TrackListQueryKey = readonly ["admin", "tracks", { page: number; pageSize: number; search: string; status: string; metadataStatus: string; cursor: string }];
type PermanentDeleteJobQueryKey = ReturnType<typeof musicQueryKeys.permanentDeleteJob>;
type TrackMetadataQueryKey = ReturnType<typeof musicQueryKeys.trackMetadata>;
interface TagEditBaseline {
  record: TrackMetadataRecord;
  form: TrackTagForm;
}

const route = useRoute();
const ui = useUiStore();
const musicAdmin = useMusicAdmin();
const trackMetadataSave = useTrackMetadataSave();
const search = ref(typeof route.query.search === "string" ? route.query.search : "");
const debouncedSearch = refDebounced(search, 300);
const status = ref("READY");
const metadataStatus = ref("");
const { page, pageSize, cursor, reset: resetPaging, changePage, changePageSize } = useCursorPagination({
  initialPageSize: DEFAULT_CATALOG_PAGE_SIZE,
  isFetching: () => tracksQuery.isFetching.value,
  nextCursor: () => tracksQuery.data.value?.nextCursor,
  filters: [debouncedSearch, status, metadataStatus],
});
const selectedTracks = shallowRef(new Map<string, TrackSummary>());
const selectedIds = computed(() => selectedTracks.value);
const batchTracks = computed(() => [...selectedTracks.value.values()]);
const selectedTrack = ref<TrackSummary>();
const editorOpen = ref(false);
const editorTab = ref<EditorTab>("metadata");
const writeBackAfterSave = ref(false);
const savingMetadata = ref(false);
const bulkOpen = ref(false);
const scrapeOpen = ref(false);
const batchScrapeOpen = ref(false);
const TagScrapeDialog = defineAsyncComponent(() => import("@/components/TagScrapeDialog.vue"));
const BatchTagScrapeDialog = defineAsyncComponent(() => import("@/components/BatchTagScrapeDialog.vue"));
const scrapeMounted = computed<boolean>((mounted) => mounted || scrapeOpen.value);
const batchScrapeMounted = computed<boolean>((mounted) => mounted || batchScrapeOpen.value);
const archiveOpen = ref(false);
const batchArchiveOpen = ref(false);
const batchRestoreOpen = ref(false);
const permanentDeleteOpen = ref(false);
const deletionTrack = ref<TrackSummary>();
const batchArchiveTargets = ref<TrackSummary[]>([]);
const batchRestoreTargets = ref<TrackSummary[]>([]);
const permanentDeleteTargets = ref<TrackSummary[]>([]);
const permanentDeleteConfirmation = ref("");
const permanentDeleteJobState = createPermanentDeleteJobState({
  getSelection: () => selectedTracks.value,
  getTargetsById: () => new Map(permanentDeleteTargets.value.map((track) => [track.id, track])),
  getEditorTrackId: () => selectedTrack.value?.id,
});
const permanentDeleteJob = permanentDeleteJobState.job;
const batchRestoreError = ref("");
const batchArchiveError = ref("");
const permanentDeleteError = ref("");
const actionError = ref("");
const editorBaseline = shallowRef<TagEditBaseline>();
const remoteChanged = ref(false);
let allowArchiveClose = false;
let allowBatchArchiveClose = false;
let allowBulkClose = false;
const bulk = reactive({ primary: "", albumArtists: "", album: "", genres: "", comment: "" });
const tags = reactive(trackTagForm());
const editorDirty = computed(() => {
  const baseline = editorBaseline.value;
  return !!baseline && trackTagFormIsDirty(tags, baseline.form);
});

const tracksQuery = useQuery<MusicPage<TrackSummary>, Error, MusicPage<TrackSummary>, TrackListQueryKey>({
  shallow: true,
  queryKey: computed<TrackListQueryKey>(() => musicQueryKeys.tracks({ page: page.value, pageSize: pageSize.value, search: debouncedSearch.value, status: status.value, metadataStatus: metadataStatus.value, cursor: cursor.value })),
  queryFn: ({ signal, queryKey }: QueryFunctionContext<TrackListQueryKey>) => {
    const params = queryKey[2];
    return musicAdmin.listTracks({ ...params, cursor: params.cursor || undefined, sort: "updatedAt", order: "desc" }, signal);
  },
  placeholderData: keepPreviousData,
  refetchInterval: (state) => trackListAudioRefetchInterval(state.state.data),
});
const permanentDeleteJobId = computed(() => permanentDeleteJob.value?.id ?? "");
const permanentDeleteJobQuery = useQuery<PermanentDeleteTracksJob, Error, PermanentDeleteTracksJob, PermanentDeleteJobQueryKey>({
  queryKey: computed<PermanentDeleteJobQueryKey>(() => musicQueryKeys.permanentDeleteJob(permanentDeleteJobId.value)),
  queryFn: ({ signal, queryKey }: QueryFunctionContext<PermanentDeleteJobQueryKey>) => musicAdmin.getPermanentDeleteTracksJob(queryKey[2], signal),
  enabled: computed(() => permanentDeleteOpen.value && Boolean(permanentDeleteJobId.value)),
  staleTime: 0,
  refetchInterval: (state) => permanentDeleteJobState.refetchInterval(state.state.data?.status),
});
const metadataQuery = useQuery<TrackMetadataRecord, Error, TrackMetadataRecord, TrackMetadataQueryKey>({
  queryKey: computed<TrackMetadataQueryKey>(() => musicQueryKeys.trackMetadata(selectedTrack.value?.id)),
  queryFn: ({ signal, queryKey }: QueryFunctionContext<TrackMetadataQueryKey>) => {
    const trackId = queryKey[2];
    if (!trackId) throw new Error("Track metadata query requires a track id");
    return musicAdmin.getTrackMetadata(trackId, signal);
  },
  enabled: computed(() => editorOpen.value && Boolean(selectedTrack.value)),
  staleTime: 0,
});
const selectedMetadata = computed(() => {
  const record = metadataQuery.data.value;
  return record?.trackId === selectedTrack.value?.id ? record : undefined;
});
const editorWritebackCapability = computed(() =>
  sourceWritebackCapability((selectedMetadata.value ?? editorBaseline.value?.record)?.source));
const scrapeMetadata = computed(() =>
  freshTrackMetadataRecord(selectedMetadata.value, selectedTrack.value));

function populate(record: TrackMetadataRecord): void {
  const form = trackTagForm(record.effective);
  Object.assign(tags, form);
  editorBaseline.value = { record, form };
  remoteChanged.value = false;
}
watch([selectedMetadata, savingMetadata, editorDirty], ([record, saving, dirty]) => {
  const action = resolveMetadataEditorSyncAction({
    editorOpen: editorOpen.value,
    saving,
    dirty,
    remoteChanged: remoteChanged.value,
    knownVersion: selectedTrack.value?.metadataVersion ?? 0,
    baselineRecord: editorBaseline.value?.record,
    incomingRecord: record,
  });
  if (action === "populate" && record) {
    populate(record);
  } else if (action === "notify_remote_changed") {
    ui.notify("warning", "曲目远端数据已变化", "未保存编辑已保留；保存时会进行版本冲突校验。");
    remoteChanged.value = true;
  }
});
watch(() => tags.lyricsFormat, (format) => {
  if (format === "PLAIN") {
    tags.lyricsTiming = "LINE";
    tags.offsetTenths = 0;
  } else {
    importLyrics(tags.lyrics);
  }
});

function importLyrics(content: string) {
  const imported = tags.lyricsFormat === "LRC" ? importLrcOffset(content) : null;
  tags.lyrics = imported?.content ?? content;
  if (imported) tags.offsetTenths = imported.offsetTenths;
}

watch(() => editorWritebackCapability.value.canWriteBack, (canWriteBack) => {
  if (!canWriteBack) writeBackAfterSave.value = false;
}, { immediate: true });
watch(editorOpen, (value) => {
  if (!value) {
    editorBaseline.value = undefined;
    remoteChanged.value = false;
  }
}, { flush: "sync" });
watch(() => route.query.search, (value) => {
  const next = typeof value === "string" ? value : "";
  if (search.value !== next) search.value = next;
});

function edit(track: TrackSummary): void {
  if (savingMetadata.value) return;
  if (track.status === "ARCHIVED") {
    ui.notify("warning", "已归档曲目需先恢复", `恢复“${track.title}”后才能编辑 Tag。`);
    return;
  }
  selectedTrack.value = track;
  editorTab.value = "metadata";
  writeBackAfterSave.value = false;
  editorBaseline.value = undefined;
  remoteChanged.value = false;
  actionError.value = "";
  editorOpen.value = true;
  const cached = freshTrackMetadataRecord(trackCachePort.getMetadataRecord(track.id), track);
  if (cached) populate(cached);
}
function askArchive(track: TrackSummary): void { deletionTrack.value = track; actionError.value = ""; archiveOpen.value = true; }
function askPermanentDelete(track: TrackSummary): void { openPermanentDelete([track]); }
function trackKey(track: TrackSummary): string { return track.id; }
function clearFilters(): void {
  if (!search.value || !debouncedSearch.value) resetPaging();
  search.value = "";
  status.value = "READY";
  metadataStatus.value = "";
}
function clearSelection(): void { selectedTracks.value = new Map(); }
function removeSelected(trackIds: Iterable<string>): void {
  const next = new Map(selectedTracks.value);
  for (const trackId of trackIds) next.delete(trackId);
  selectedTracks.value = next;
}
function trackSelectionKind(track: TrackSummary): Exclude<TrackSelectionKind, "MIXED" | null> {
  return track.status === "ARCHIVED" ? "ARCHIVED" : "ACTIVE";
}
const selectionKind = computed<TrackSelectionKind>(() => {
  let active = false;
  let archived = false;
  for (const track of selectedTracks.value.values()) {
    if (track.status === "ARCHIVED") archived = true;
    else active = true;
  }
  if (active && archived) return "MIXED";
  if (archived) return "ARCHIVED";
  if (active) return "ACTIVE";
  return null;
});
const selectionScope = computed<"ACTIVE" | "ARCHIVED">(() => status.value === "ARCHIVED" ? "ARCHIVED" : "ACTIVE");
function isSelectableTrack(track: TrackSummary): boolean {
  const kind = trackSelectionKind(track);
  return kind === selectionScope.value && (selectionKind.value === null || selectionKind.value === kind);
}
function toggle(track: TrackSummary): void {
  const next = new Map(selectedTracks.value);
  if (next.has(track.id)) {
    next.delete(track.id);
  } else {
    const kind = trackSelectionKind(track);
    if (!isSelectableTrack(track)) {
      ui.notify("warning", "不能混合选择曲目状态", kind === "ARCHIVED" ? "请先清除当前选择，再选择已归档曲目。" : "请先清除已归档曲目，再选择可操作曲目。");
      return;
    }
    next.set(track.id, track);
  }
  selectedTracks.value = next;
}
const selectablePageTracks = computed(() => tracksQuery.data.value?.items.filter(isSelectableTrack) ?? []);
function togglePage(): void {
  const tracks = selectablePageTracks.value;
  if (!tracks.length) return;
  const next = new Map(selectedTracks.value);
  const all = tracks.length > 0 && tracks.every((track) => next.has(track.id));
  for (const track of tracks) all ? next.delete(track.id) : next.set(track.id, track);
  selectedTracks.value = next;
}
const pageSelected = computed(() => selectablePageTracks.value.length > 0 && selectablePageTracks.value.every((track) => selectedIds.value.has(track.id)));
const pagePartiallySelected = computed(() => !pageSelected.value && selectablePageTracks.value.some((track) => selectedIds.value.has(track.id)));
watch([debouncedSearch, status, metadataStatus], () => {
  clearSelection();
});
watch(() => tracksQuery.data.value?.items, (items) => {
  if (!items?.length || !selectedTracks.value.size) return;
  const next = new Map(selectedTracks.value);
  let changed = false;
  let removed = 0;
  for (const track of items) {
    if (!next.has(track.id)) continue;
    if (trackSelectionKind(track) !== selectionScope.value) {
      next.delete(track.id);
      changed = true;
      removed += 1;
    } else if (next.get(track.id) !== track) {
      next.set(track.id, track);
      changed = true;
    }
  }
  if (!changed) return;
  selectedTracks.value = next;
  if (removed) ui.notify("warning", "选择已更新", `${removed} 首曲目状态已变化，已移出当前选择。`);
});
async function refresh(): Promise<void> { await invalidateAdminMusicQueries(); }

function beforeUnload(event: BeforeUnloadEvent): void {
  if (!editorOpen.value || !editorDirty.value) return;
  event.preventDefault();
  event.returnValue = "";
}
onMounted(() => window.addEventListener("beforeunload", beforeUnload));
onBeforeUnmount(() => window.removeEventListener("beforeunload", beforeUnload));
const confirmDialog = useConfirmDialog();
onBeforeRouteLeave(async () => !editorOpen.value || !editorDirty.value || confirmDialog.requestConfirm({
  title: "放弃未保存修改？",
  message: "曲目 Tag 尚未保存，确定离开当前页面吗？",
  confirmLabel: "确定离开",
  cancelLabel: "继续编辑",
}));
async function closeEditor(): Promise<void> {
  if (savingMetadata.value) return;
  if (editorDirty.value && !(await confirmDialog.requestConfirm({
    title: "放弃未保存修改？",
    message: "曲目 Tag 尚未保存，确定关闭吗？",
    confirmLabel: "放弃并关闭",
    cancelLabel: "继续编辑",
  }))) return;
  editorOpen.value = false;
}

async function saveMetadata(): Promise<void> {
  const baseline = editorBaseline.value;
  if (!editorOpen.value || savingMetadata.value || !baseline || baseline.record.trackId !== selectedTrack.value?.id) return;
  if (selectedTrack.value.status === "ARCHIVED") {
    actionError.value = "已归档曲目需先恢复后才能修改 Tag";
    ui.notify("warning", "已归档曲目需先恢复", `恢复“${selectedTrack.value.title}”后才能修改 Tag。`);
    return;
  }
  savingMetadata.value = true;
  actionError.value = "";
  try {
    const requestedWriteBack = writeBackAfterSave.value;
    assertWritebackAllowed(requestedWriteBack, editorWritebackCapability.value);
    // Pin the patch and the optimistic lock to the same populated snapshot.
    const { record, form } = baseline;
    const patch = trackTagPatch(tags, form, record.effective);
    const result = await trackMetadataSave.execute({ record, patch, requestedWriteBack });
    if (editorBaseline.value === baseline) {
      populate(result.record);
      writeBackAfterSave.value = false;
    }
    ui.notify("success", requestedWriteBack ? "Tag 已保存并创建写回任务" : "Tag 覆盖值已保存");
    await result.refresh;
  } catch (error) {
    if (error instanceof TrackWritebackFailedError) {
      if (editorBaseline.value === baseline) {
        populate(error.saved);
        writeBackAfterSave.value = false;
      }
      await error.refresh;
    }
    const message = error instanceof Error ? error.message : "Tag 保存失败";
    if (editorOpen.value && selectedTrack.value?.id === baseline.record.trackId) actionError.value = message;
    ui.notify("error", error instanceof TrackWritebackFailedError ? "Tag 写回失败" : "Tag 保存失败", message);
  } finally {
    savingMetadata.value = false;
  }
}
const stateMutation = useMutation({ mutationFn: ({ track, action }: { track: TrackSummary; action: TrackStateAction }) => musicAdmin.setTrackState(track.id, track.version, action), onSuccess: async (_, variables) => { if (variables.action === "archive") { allowArchiveClose = true; archiveOpen.value = false; } removeSelected([variables.track.id]); const title = variables.action === "archive" ? "曲目已移入回收站" : variables.action === "restore" ? "曲目已恢复" : "曲目已恢复为可用"; ui.notify("success", title); await refresh(); }, onError: (error) => { actionError.value = error instanceof ApiError ? error.message : "更新曲目状态失败"; ui.notify("error", "更新曲目状态失败", actionError.value); } });

const batchRestoreMutation = useMutation({
  mutationFn: () => musicAdmin.batchRestoreTracks(batchRestoreTargets.value),
  onSuccess: async (result) => {
    removeSelected(result.items.map((item) => item.trackId));
    batchRestoreOpen.value = false;
    ui.notify("success", `已恢复 ${result.restored} 首曲目`);
    await refresh();
  },
  onError: (error) => { batchRestoreError.value = error instanceof Error ? error.message : "批量恢复失败"; },
});

const batchArchiveMutation = useMutation({
  mutationFn: () => musicAdmin.batchArchiveTracks(batchArchiveTargets.value),
  onSuccess: async (result) => {
    allowBatchArchiveClose = true;
    batchArchiveOpen.value = false;
    removeSelected(result.items.map((item) => item.trackId));
    ui.notify("success", `已归档 ${result.archived} 首曲目`);
    await refresh();
  },
  onError: (error) => { batchArchiveError.value = error instanceof Error ? error.message : "批量归档失败"; },
});

const deleteJobCreateMutation = useMutation({
  mutationFn: () => musicAdmin.createPermanentDeleteTracksJob(permanentDeleteTargets.value),
  onSuccess: (job) => {
    permanentDeleteJob.value = job;
    trackCachePort.setPermanentDeleteJob(job);
  },
  onError: (error) => { permanentDeleteError.value = error instanceof Error ? error.message : "无法创建永久删除任务"; },
});
const permanentDeletePending = computed(() => deleteJobCreateMutation.isPending.value || permanentDeleteJobState.active.value);
const selectionLocked = computed(() => batchArchiveMutation.isPending.value || batchRestoreMutation.isPending.value || permanentDeletePending.value);
const permanentDeleteCounts = permanentDeleteJobState.counts;
const permanentDeleteFailedItems = permanentDeleteJobState.failedItems;
const permanentDeleteTargetById = computed(() => new Map(permanentDeleteTargets.value.map((track) => [track.id, track])));

function permanentDeleteTargetTitle(trackId: string): string {
  return permanentDeleteTargetById.value.get(trackId)?.title ?? trackId;
}
async function finalizePermanentDeleteJob(job: PermanentDeleteTracksJob): Promise<void> {
  const finalized = permanentDeleteJobState.accept(job);
  if (!finalized) return;
  selectedTracks.value = finalized.selection;
  if (finalized.closedEditorTrackId) editorOpen.value = false;
  const counts = finalized.counts;
  const detail = `已删除本地文件 ${counts.deletedFiles} 个，待清理文件 ${counts.quarantinedFiles} 个，媒体对象 ${counts.scheduledObjects} 个进入清理队列。`;
  if (job.failed > 0) ui.notify(job.succeeded > 0 ? "warning" : "error", `永久删除完成：成功 ${job.succeeded}，失败 ${job.failed}`, detail);
  else ui.notify(counts.quarantinedFiles > 0 ? "warning" : "success", `已永久删除 ${job.succeeded} 首曲目`, detail);
  await refresh();
}

watch(() => permanentDeleteJobQuery.data.value, (job) => {
  if (!job) return;
  permanentDeleteJob.value = job;
  void finalizePermanentDeleteJob(job);
});

const bulkMutation = useMutation({ mutationFn: () => { const tracks = [...selectedTracks.value.values()]; const archived = tracks.find((track) => track.status === "ARCHIVED"); if (archived) throw new Error(`已归档曲目“${archived.title}”需先恢复后才能批量修改`); const patch: TrackTagPatch = {}; if (bulk.primary.trim()) patch.credits = trackTagNames(bulk.primary).map((name) => ({ name, role: "PRIMARY" })); if (bulk.albumArtists.trim()) { const albumArtists = trackTagNames(bulk.albumArtists); if (!albumArtists.length) throw new Error("请填写至少一个专辑艺术家"); patch.albumArtists = albumArtists; } if (bulk.album.trim()) patch.album = bulk.album.trim(); if (bulk.genres.trim()) patch.genres = trackTagGenres(bulk.genres); if (bulk.comment.trim()) patch.comment = bulk.comment.trim(); if (!Object.keys(patch).length) throw new Error("至少填写一个批量修改字段"); return musicAdmin.batchUpdateTrackMetadata(tracks, patch); }, onSuccess: async (result) => { allowBulkClose = true; bulkOpen.value = false; clearSelection(); ui.notify("success", `已更新 ${result.items.length} 首曲目`); await refresh(); }, onError: (error) => { actionError.value = error instanceof Error ? error.message : "批量修改失败"; } });
function selectedArchivedTrack(): TrackSummary | undefined { return [...selectedTracks.value.values()].find((track) => track.status === "ARCHIVED"); }
function archivedTargetsOrNotify(tracks: readonly TrackSummary[]): TrackSummary[] | undefined {
  if (!tracks.length) { ui.notify("warning", "请先选择已归档曲目"); return undefined; }
  const invalid = tracks.find((track) => track.status !== "ARCHIVED");
  if (invalid) { ui.notify("warning", "选择中包含非归档曲目", `曲目“${invalid.title}”状态已变化，请刷新后重新选择。`); return undefined; }
  return [...tracks];
}
function activeTargetsOrNotify(tracks: readonly TrackSummary[]): TrackSummary[] | undefined {
  if (!tracks.length) { ui.notify("warning", "请先选择曲目"); return undefined; }
  const invalid = tracks.find((track) => track.status === "ARCHIVED");
  if (invalid) { ui.notify("warning", "选择中包含已归档曲目", `曲目“${invalid.title}”状态已变化，请刷新后重新选择。`); return undefined; }
  return [...tracks];
}
function openBatchArchive(): void {
  const targets = activeTargetsOrNotify([...selectedTracks.value.values()]);
  if (!targets) return;
  batchArchiveTargets.value = targets;
  batchArchiveError.value = "";
  batchArchiveOpen.value = true;
}
function openBatchRestore(): void {
  const targets = archivedTargetsOrNotify([...selectedTracks.value.values()]);
  if (!targets) return;
  batchRestoreTargets.value = targets;
  batchRestoreError.value = "";
  batchRestoreOpen.value = true;
}
function openPermanentDelete(tracks: readonly TrackSummary[]): void {
  const targets = archivedTargetsOrNotify(tracks);
  if (!targets) return;
  permanentDeleteTargets.value = targets;
  permanentDeleteConfirmation.value = "";
  permanentDeleteJob.value = undefined;
  permanentDeleteError.value = "";
  permanentDeleteOpen.value = true;
}
function openBatchPermanentDelete(): void { openPermanentDelete([...selectedTracks.value.values()]); }
function closePermanentDelete(): void { if (!permanentDeletePending.value) permanentDeleteOpen.value = false; }
function openBulk(): void {
  const archived = selectedArchivedTrack();
  if (archived) { ui.notify("warning", "已归档曲目不能批量修改", `请先恢复“${archived.title}”。`); return; }
  Object.assign(bulk, { primary: "", albumArtists: "", album: "", genres: "", comment: "", reason: "" }); actionError.value = ""; bulkOpen.value = true;
}
function openScrape(): void {
  if (savingMetadata.value || !scrapeMetadata.value) return;
  if (selectedTrack.value?.status === "ARCHIVED") { ui.notify("warning", "已归档曲目不能在线刮削", `请先恢复“${selectedTrack.value.title}”。`); return; }
  actionError.value = ""; scrapeOpen.value = true;
}
function openBatchScrape(): void {
  const archived = selectedArchivedTrack();
  if (archived) { ui.notify("warning", "已归档曲目不能批量刮削", `请先恢复“${archived.title}”。`); return; }
  actionError.value = ""; batchScrapeOpen.value = true;
}
function applyScrapeVersion(result?: ApplyTagResult): void {
  const metadata = result?.metadata;
  if (!metadata || typeof metadata.trackId !== "string" || !metadata.trackId.trim()
    || !Number.isSafeInteger(metadata.version) || metadata.version < 1) return;
  const trackId = metadata.trackId.trim();
  trackCachePort.applyMetadataVersion(trackId, metadata.version);

  if (selectedTrack.value?.id === trackId
    && (selectedTrack.value.metadataVersion === null || selectedTrack.value.metadataVersion < metadata.version)) {
    selectedTrack.value = { ...selectedTrack.value, metadataVersion: metadata.version };
  }
}
async function scrapingCompleted(result?: ApplyTagResult): Promise<void> {
  applyScrapeVersion(result);
  clearSelection();
  await refresh();
}
watch(archiveOpen, (value) => { if (!value && stateMutation.isPending.value && stateMutation.variables.value?.action === "archive" && !allowArchiveClose) archiveOpen.value = true; allowArchiveClose = false; });
watch(batchArchiveOpen, (value) => { if (!value && batchArchiveMutation.isPending.value && !allowBatchArchiveClose) batchArchiveOpen.value = true; if (!value && !batchArchiveMutation.isPending.value) { batchArchiveTargets.value = []; batchArchiveError.value = ""; } allowBatchArchiveClose = false; });
watch(batchRestoreOpen, (value) => { if (!value && !batchRestoreMutation.isPending.value) { batchRestoreTargets.value = []; batchRestoreError.value = ""; } });
watch(permanentDeleteOpen, (value) => { if (!value && !permanentDeletePending.value) { permanentDeleteTargets.value = []; permanentDeleteConfirmation.value = ""; permanentDeleteJob.value = undefined; permanentDeleteError.value = ""; } });
watch(bulkOpen, (value) => { if (!value && bulkMutation.isPending.value && !allowBulkClose) bulkOpen.value = true; allowBulkClose = false; });
</script>

<template>
  <CollectionWorkspace
    :busy="tracksQuery.isFetching.value"
    :refreshing="tracksQuery.isFetching.value && !tracksQuery.isPending.value"
  >
    <template #header>
      <PageHeader title="曲目" description="检索全部状态的曲目，修改版本化 Tag 并写回可写音源。"><template #eyebrow>音乐资料库</template><template #actions><AppButton :loading="tracksQuery.isFetching.value" @click="tracksQuery.refetch()"><template #icon><RefreshCw :size="16" /></template>刷新</AppButton></template></PageHeader>
    </template>
    <template #toolbar>
      <nav class="flex gap-1 overflow-x-auto rounded-[8px] bg-[var(--surface-muted)] p-1 sm:w-max"><RouterLink class="pressable rounded-[6px] bg-[var(--surface-solid)] px-4 py-2 text-sm font-bold text-[var(--primary)]" to="/music/tracks">曲目</RouterLink><RouterLink class="pressable rounded-[6px] px-4 py-2 text-sm font-semibold text-[var(--muted)]" to="/music/albums">专辑</RouterLink><RouterLink class="pressable rounded-[6px] px-4 py-2 text-sm font-semibold text-[var(--muted)]" to="/music/artists">艺术家</RouterLink></nav>
      <Transition name="content-swap">
        <div v-if="selectedIds.size && selectionKind === 'ARCHIVED'" class="flex flex-wrap items-center gap-3 rounded-[10px] border border-slate-500/25 bg-[var(--surface-solid)] p-3"><span class="grid h-9 w-9 place-items-center rounded-[8px] bg-slate-500/10 text-slate-500"><Archive :size="17" /></span><p class="mr-auto font-semibold">已选择 {{ selectedIds.size }} 首已归档曲目</p><AppButton variant="ghost" :disabled="selectionLocked" @click="clearSelection"><template #icon><X :size="15" /></template>取消</AppButton><AppButton :disabled="selectionLocked" @click="openBatchRestore"><template #icon><RotateCcw :size="15" /></template>批量恢复</AppButton><AppButton variant="danger" :disabled="selectionLocked" @click="openBatchPermanentDelete"><template #icon><Trash2 :size="15" /></template>批量永久删除</AppButton></div>
        <div v-else-if="selectedIds.size && selectionKind === 'ACTIVE'" class="flex flex-wrap items-center gap-3 rounded-[10px] border border-[color-mix(in_srgb,var(--primary)_28%,var(--border))] bg-[var(--surface-solid)] p-3"><span class="grid h-9 w-9 place-items-center rounded-[8px] bg-[var(--primary-soft)] text-[var(--primary)]"><Check :size="17" /></span><p class="mr-auto font-semibold">已选择 {{ selectedIds.size }} 首曲目</p><AppButton variant="ghost" :disabled="selectionLocked" @click="clearSelection"><template #icon><X :size="15" /></template>取消</AppButton><AppButton variant="danger" :disabled="selectionLocked" @click="openBatchArchive"><template #icon><Archive :size="15" /></template>批量归档</AppButton><AppButton :disabled="selectionLocked" @click="openBatchScrape"><template #icon><Sparkles :size="15" /></template>在线刮削</AppButton><AppButton variant="primary" :disabled="selectionLocked" @click="openBulk"><template #icon><Tags :size="15" /></template>批量修改</AppButton></div>
        <div v-else-if="selectedIds.size" class="flex flex-wrap items-center gap-3 rounded-[10px] border border-amber-500/30 bg-[var(--surface-solid)] p-3"><AlertTriangle :size="18" class="text-amber-500" /><p class="mr-auto font-semibold">选择中包含不同曲目状态，请清除后重新选择</p><AppButton variant="ghost" @click="clearSelection"><template #icon><X :size="15" /></template>清除选择</AppButton></div>
      </Transition>
    </template>
    <template #filters>
      <div class="flex flex-col gap-3 border-b border-[var(--border)] p-4 lg:flex-row">
        <div class="relative flex-1">
          <Search :size="16" class="absolute left-3.5 top-1/2 -translate-y-1/2 text-[var(--muted)]" aria-hidden="true" />
          <input v-model="search" class="ui-input !pl-10" type="search" aria-label="搜索曲目" placeholder="搜索标题、艺术家、专辑或路径" />
        </div>
        <select v-model="status" class="ui-select lg:!w-40" aria-label="音频状态"><option value="READY">可用</option><option value="PROCESSING">处理中</option><option value="ERROR">异常</option><option value="ARCHIVED">已归档</option></select>
        <select v-model="metadataStatus" class="ui-select lg:!w-48" aria-label="Tag 状态"><option value="">全部 Tag 状态</option><option value="NORMAL">正常</option><option value="PENDING_WRITE">等待写回</option><option value="WRITE_FAILED">写回失败</option></select>
        <AppButton class="shrink-0 whitespace-nowrap" variant="ghost" @click="clearFilters"><template #icon><ListFilter :size="15" /></template>清除</AppButton>
      </div>
    </template>
    <StatePanel v-if="tracksQuery.isPending.value" state="loading" fill />
    <StatePanel v-else-if="tracksQuery.isError.value" state="error" fill @retry="tracksQuery.refetch()" />
    <StatePanel v-else-if="!tracksQuery.data.value?.items.length" state="empty" fill :title="status === 'ARCHIVED' ? '回收站为空' : '没有符合条件的曲目'" />
    <template v-else>
      <VirtualTable
        :items="tracksQuery.data.value.items"
        :columns="8"
        :row-height="76"
        :overscan="10"
        fill
        min-width="1080px"
        :row-key="trackKey"
      >
        <template #header>
          <tr><th><input type="checkbox" :checked="pageSelected" :indeterminate="pagePartiallySelected" :disabled="!selectablePageTracks.length || selectionLocked" :aria-label="selectionScope === 'ARCHIVED' ? '选择当前页全部已归档曲目' : '选择当前页全部曲目'" @change="togglePage" /></th><th>曲目</th><th>专辑</th><th>时长 / 格式</th><th>音源</th><th>音频状态</th><th>Tag 状态</th><th>操作</th></tr>
        </template>
        <template #default="{ item: track }">
            <tr :style="{ height: '76px' }" :class="track.status !== 'ARCHIVED' ? 'cursor-pointer' : undefined" :tabindex="track.status === 'ARCHIVED' ? -1 : 0" :aria-label="track.status === 'ARCHIVED' ? `已归档曲目：${track.title}` : `编辑曲目：${track.title}`" @click="track.status !== 'ARCHIVED' && edit(track)" @keydown.enter="track.status !== 'ARCHIVED' && edit(track)" @keydown.space.prevent="track.status !== 'ARCHIVED' && edit(track)">
              <td @click.stop @keydown.stop><input type="checkbox" :checked="selectedIds.has(track.id)" :disabled="!isSelectableTrack(track) || selectionLocked" :aria-label="track.status === 'ARCHIVED' ? `选择已归档曲目：${track.title}` : `选择曲目：${track.title}`" @change="toggle(track)" /></td>
              <td><div class="flex items-center gap-3"><span class="grid h-11 w-11 place-items-center overflow-hidden rounded-[8px] bg-[var(--surface-muted)]"><img v-if="track.artwork" :src="artworkThumbnailUrl(track.artwork.url, 128)" class="h-full w-full object-cover" alt="封面" width="44" height="44" loading="lazy" decoding="async" /><FileAudio v-else :size="18" /></span><div><p class="max-w-72 truncate font-semibold">{{ track.title }}</p><p class="mt-0.5 max-w-72 truncate text-xs text-[var(--muted)]">{{ track.artists.join('、') || '未知艺术家' }}</p></div></div></td>
              <td>{{ track.album?.title ?? '—' }}</td>
              <td><p class="font-mono text-xs">{{ formatDuration(track.durationMs) }}</p><p class="text-[10px] text-[var(--muted)]">{{ track.source?.format ?? '—' }}</p></td>
              <td><p class="max-w-44 truncate">{{ track.source?.rootName ?? '未关联' }}</p><p class="max-w-44 truncate font-mono text-[10px] text-[var(--muted)]">{{ track.source?.relativePath ?? '—' }}</p></td>
              <td @click.stop @keydown.stop><TrackStatusDisc :track="track" /></td>
              <td><StatusBadge :status="track.metadataStatus" /></td>
              <td @click.stop @keydown.stop><div class="flex gap-1"><button v-if="track.status !== 'ARCHIVED'" class="btn btn-ghost btn-icon" type="button" :aria-label="`编辑曲目：${track.title}`" :disabled="selectionLocked" @click="edit(track)"><Pencil :size="15" /></button><button v-if="track.status === 'ERROR'" class="btn btn-ghost btn-icon" type="button" :aria-label="`恢复曲目为可用：${track.title}`" :disabled="stateMutation.isPending.value || selectionLocked" @click="stateMutation.mutate({ track, action: 'publish' })"><Upload :size="15" /></button><button v-if="track.status === 'READY' || track.status === 'ERROR'" class="btn btn-ghost btn-icon text-[var(--danger)]" type="button" :aria-label="`移入回收站：${track.title}`" :disabled="selectionLocked" @click="askArchive(track)"><Archive :size="15" /></button><template v-if="track.status === 'ARCHIVED'"><button class="btn btn-ghost btn-icon" type="button" :aria-label="`恢复已归档曲目：${track.title}`" :disabled="stateMutation.isPending.value || selectionLocked" @click="stateMutation.mutate({ track, action: 'restore' })"><RotateCcw :size="15" /></button><button class="btn btn-ghost btn-icon text-[var(--danger)]" type="button" :aria-label="`永久删除曲目：${track.title}`" :disabled="selectionLocked" @click="askPermanentDelete(track)"><Trash2 :size="15" /></button></template></div></td>
            </tr>
        </template>
      </VirtualTable>
      <AppPagination :page="page" :page-size="pageSize" :total="tracksQuery.data.value.total" :total-pages="tracksQuery.data.value.totalPages" @change="changePage" @page-size-change="changePageSize" />
    </template>

    <template #dialogs>

    <BaseDialog v-model="editorOpen" title="编辑音乐 Tag" :description="selectedTrack?.source?.relativePath ?? selectedTrack?.title" side="right" :prevent-close="savingMetadata" :confirm-close="editorDirty ? '曲目 Tag 尚未保存，确定关闭吗？' : undefined"><StatePanel v-if="!editorBaseline && metadataQuery.isError.value" state="error" compact @retry="metadataQuery.refetch()" /><StatePanel v-else-if="!editorBaseline" state="loading" compact /><template v-else><div class="flex gap-4 rounded-[10px] bg-[var(--surface-muted)] p-4"><span class="grid h-16 w-16 place-items-center overflow-hidden rounded-[8px] bg-[var(--surface-solid)]"><img v-if="selectedTrack?.artwork" :src="selectedTrack.artwork.url" class="h-full w-full object-cover" alt="封面" width="64" height="64" decoding="async" /><Disc3 v-else :size="24" /></span><div class="min-w-0 flex-1"><h3 class="truncate text-lg font-bold">{{ editorBaseline.record.effective.title }}</h3><p class="mt-1 text-sm text-[var(--muted)]">{{ trackTagCredits(editorBaseline.record.effective, 'PRIMARY') }}</p><div class="mt-2 flex flex-wrap gap-2"><AudioStatusBadge v-if="selectedTrack" :status="selectedTrack.audioStatus" :source-status="selectedTrack.source?.status" /><StatusBadge :status="selectedTrack?.metadataStatus ?? 'NORMAL'" /><StatusBadge :status="editorWritebackCapability.canWriteBack ? 'READ_WRITE' : 'READ_ONLY'" /></div></div></div><div class="mt-5 flex gap-1 overflow-x-auto rounded-[8px] bg-[var(--surface-muted)] p-1"><button v-for="item in [{key:'metadata',label:'基本 Tag'},{key:'lyrics',label:'歌词'}]" :key="item.key" class="pressable min-w-max flex-1 rounded-[6px] px-3 py-2 text-xs font-bold" :class="editorTab === item.key ? 'bg-[var(--surface-solid)] text-[var(--primary)]' : 'text-[var(--muted)]'" type="button" @click="editorTab = item.key as EditorTab">{{ item.label }}</button></div>
      <StatePanel v-if="metadataQuery.isError.value" state="error" title="无法刷新 Tag 数据" compact @retry="metadataQuery.refetch()" />
      <fieldset :disabled="savingMetadata" class="min-w-0">
      <Transition name="content-swap" mode="out-in">
      <div v-if="editorTab === 'metadata'" key="metadata" class="mt-6 grid gap-5 sm:grid-cols-2"><div class="sm:col-span-2"><label class="ui-label">标题</label><input v-model="tags.title" class="ui-input" /></div><div class="sm:col-span-2"><label class="ui-label">主要艺术家</label><input v-model="tags.primary" class="ui-input" /></div><div class="sm:col-span-2"><label class="ui-label">专辑艺术家</label><input v-model="tags.albumArtists" class="ui-input" placeholder="多个艺术家使用分号或换行分隔" /></div><div><label class="ui-label">合作艺术家</label><input v-model="tags.featured" class="ui-input" /></div><div><label class="ui-label">专辑</label><input v-model="tags.album" class="ui-input" /></div><div><label class="ui-label">作曲</label><input v-model="tags.composers" class="ui-input" /></div><div><label class="ui-label">作词</label><input v-model="tags.lyricists" class="ui-input" /></div><div><label class="ui-label">制作人</label><input v-model="tags.producers" class="ui-input" /></div><div><label class="ui-label">发行日期</label><input v-model="tags.releaseDate" class="ui-input" inputmode="numeric" maxlength="10" placeholder="YYYY、YYYY-MM 或 YYYY-MM-DD" /></div><div class="grid grid-cols-2 gap-2"><div><label class="ui-label">音轨号</label><input v-model="tags.trackNumber" class="ui-input" type="number" min="1" max="9999" step="1" /></div><div><label class="ui-label">总音轨</label><input v-model="tags.trackTotal" class="ui-input" type="number" min="1" max="9999" step="1" /></div></div><div class="grid grid-cols-2 gap-2"><div><label class="ui-label">碟号</label><input v-model="tags.discNumber" class="ui-input" type="number" min="1" max="999" step="1" /></div><div><label class="ui-label">总碟数</label><input v-model="tags.discTotal" class="ui-input" type="number" min="1" max="999" step="1" /></div></div><div><label class="ui-label">流派</label><input v-model="tags.genres" class="ui-input" /></div><div><label class="ui-label">BPM</label><input v-model="tags.bpm" class="ui-input" type="number" min="1" max="999.99" step="any" /></div><div><label class="ui-label">ISRC</label><input v-model="tags.isrc" class="ui-input uppercase" maxlength="20" placeholder="USABC1234567" /></div><div><label class="ui-label">版权</label><input v-model="tags.copyright" class="ui-input" /></div><div class="sm:col-span-2"><label class="ui-label">备注</label><textarea v-model="tags.comment" class="ui-textarea" /></div></div>
      <div v-else-if="editorTab === 'lyrics'" key="lyrics" class="mt-6 grid gap-5 sm:grid-cols-2">
        <div>
          <label class="ui-label">歌词格式</label>
          <select v-model="tags.lyricsFormat" class="ui-select" aria-label="歌词格式">
            <option value="PLAIN">普通文本</option>
            <option value="LRC">LRC 时间轴</option>
          </select>
        </div>
        <div>
          <label class="ui-label">歌词粒度</label>
          <select v-model="tags.lyricsTiming" class="ui-select" aria-label="歌词粒度" :disabled="tags.lyricsFormat === 'PLAIN'">
            <option value="LINE">逐行歌词</option>
            <option value="WORD">逐字歌词</option>
          </select>
        </div>
        <div>
          <label class="ui-label">歌词语言</label>
          <input v-model="tags.lyricsLanguage" class="ui-input" maxlength="35" aria-label="歌词语言" placeholder="例如 zh-CN 或 und" />
        </div>
        <LyricsOffsetInput v-model="tags.offsetTenths" :disabled="tags.lyricsFormat === 'PLAIN'" />
        <div class="sm:col-span-2">
          <label class="ui-label">歌词内容</label>
          <textarea :value="tags.lyrics" @input="importLyrics(($event.target as HTMLTextAreaElement).value)" class="ui-textarea min-h-[280px] font-mono leading-7" aria-label="歌词内容" />
        </div>
        <div class="sm:col-span-2">
          <label class="ui-label">歌词翻译（可选）</label>
          <textarea
            v-model="tags.lyricsTranslation"
            class="ui-textarea min-h-[180px] font-mono leading-7"
            aria-label="歌词翻译"
            placeholder="可选，支持与原歌词时间轴对应的 LRC 译文或纯文本译文"
            :disabled="!tags.lyrics.trim()"
          />
        </div>
        <div class="sm:col-span-2">
          <label class="ui-label">歌词音译 / 粤拼（可选）</label>
          <textarea
            v-model="tags.lyricsRomanization"
            class="ui-textarea min-h-[180px] font-mono leading-7"
            aria-label="歌词音译"
            placeholder="可选，支持与原歌词时间轴对应的 LRC 粤拼 / 罗马音音译或纯文本音译"
            :disabled="!tags.lyrics.trim()"
          />
        </div>
      </div>
      </Transition>
      <label v-if="editorWritebackCapability.canWriteBack" class="mt-4 flex items-center justify-between rounded-[8px] border border-[var(--border)] p-4"><span><span class="block font-semibold">写回源文件 Tag</span><span class="text-xs text-[var(--muted)]">保存后创建安全写回任务；默认关闭。</span></span><button type="button" class="switch" role="switch" :aria-checked="writeBackAfterSave" @click="writeBackAfterSave = !writeBackAfterSave" /></label><p v-else class="mt-4 rounded-[8px] bg-[var(--surface-muted)] p-4 text-xs leading-5 text-[var(--muted)]">{{ writebackBlockedMessage(editorWritebackCapability) }}，只保存数据库中的 Tag 修改。</p>
      </fieldset>
      <p v-if="actionError" class="mt-4 rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ actionError }}</p></template>
      <template #footer><AppButton v-if="selectedTrack?.status !== 'ARCHIVED'" :disabled="savingMetadata || !scrapeMetadata" @click="openScrape"><template #icon><Sparkles :size="15" /></template>在线刮削</AppButton><span class="flex-1" /><AppButton :disabled="savingMetadata" @click="closeEditor">关闭</AppButton><AppButton v-if="selectedTrack?.status !== 'ARCHIVED'" variant="primary" :disabled="!editorBaseline" :loading="savingMetadata" @click="saveMetadata"><template #icon><Save :size="15" /></template>{{ writeBackAfterSave ? '保存并写回' : '保存覆盖值' }}</AppButton></template>
    </BaseDialog>

    <BaseDialog v-model="bulkOpen" :title="`批量修改 ${selectedIds.size} 首曲目`" description="服务端在一个事务中校验全部元数据版本；任一冲突则整体回滚。" width="lg"><div class="grid gap-5 sm:grid-cols-2"><div><label class="ui-label">主要艺术家</label><input v-model="bulk.primary" class="ui-input" placeholder="填写后会替换全部署名" /></div><div><label class="ui-label">专辑艺术家</label><input v-model="bulk.albumArtists" class="ui-input" placeholder="可选；多个名称使用分号或换行分隔" /></div><div><label class="ui-label">专辑</label><input v-model="bulk.album" class="ui-input" /></div><div><label class="ui-label">流派</label><input v-model="bulk.genres" class="ui-input" /></div><div><label class="ui-label">备注</label><input v-model="bulk.comment" class="ui-input" /></div></div><p v-if="actionError" class="mt-4 rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ actionError }}</p><template #footer><AppButton @click="bulkOpen = false">取消</AppButton><AppButton variant="primary" :loading="bulkMutation.isPending.value" @click="bulkMutation.mutate()">应用批量修改</AppButton></template></BaseDialog>
    <BaseDialog v-model="batchRestoreOpen" :title="`批量恢复 ${batchRestoreTargets.length} 首曲目`" description="恢复操作会原子校验全部曲目版本；任一曲目状态或版本变化时不会恢复任何曲目。" :prevent-close="batchRestoreMutation.isPending.value">
      <div class="rounded-[8px] bg-[var(--surface-muted)] p-4"><p class="font-semibold">恢复后曲目会重新进入曲库</p><p class="mt-1 text-xs leading-5 text-[var(--muted)]">不会删除本地文件或媒体对象；服务端会再次确认每首曲目仍然可播放。</p></div>
      <div class="mt-4 max-h-56 divide-y divide-[var(--border)] overflow-y-auto rounded-[8px] border border-[var(--border)]"><div v-for="track in batchRestoreTargets.slice(0, 8)" :key="track.id" class="px-4 py-3"><p class="truncate font-semibold">{{ track.title }}</p><p class="mt-0.5 truncate text-xs text-[var(--muted)]">{{ track.artists.join('、') || '未知艺术家' }}</p></div><p v-if="batchRestoreTargets.length > 8" class="px-4 py-3 text-xs text-[var(--muted)]">另有 {{ batchRestoreTargets.length - 8 }} 首曲目</p></div>
      <p v-if="batchRestoreError" class="mt-4 whitespace-pre-line rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ batchRestoreError }}</p>
      <template #footer><AppButton :disabled="batchRestoreMutation.isPending.value" @click="batchRestoreOpen = false">取消</AppButton><AppButton variant="primary" :loading="batchRestoreMutation.isPending.value" @click="batchRestoreMutation.mutate()"><template #icon><RotateCcw :size="15" /></template>确认恢复</AppButton></template>
    </BaseDialog>
    <BaseDialog v-model="batchArchiveOpen" :title="`批量归档 ${batchArchiveTargets.length} 首曲目`" description="归档操作会原子校验全部曲目版本；空专辑和艺术家会同步归档，恢复曲目后会重新出现。" :prevent-close="batchArchiveMutation.isPending.value">
      <div class="rounded-[8px] border border-amber-500/30 bg-amber-500/10 p-4"><p class="font-semibold">将 {{ batchArchiveTargets.length }} 首曲目移入回收站</p><p class="mt-2 text-xs leading-5 text-[var(--muted)]">曲目会立即从默认列表和客户端中消失；没有其他曲目的专辑和艺术家也会同步隐藏，但关联和本地文件会保留。</p></div>
      <div class="mt-4 max-h-56 divide-y divide-[var(--border)] overflow-y-auto rounded-[8px] border border-[var(--border)]"><div v-for="track in batchArchiveTargets.slice(0, 8)" :key="track.id" class="px-4 py-3"><p class="truncate font-semibold">{{ track.title }}</p><p class="mt-0.5 truncate text-xs text-[var(--muted)]">{{ track.artists.join('、') || '未知艺术家' }}</p></div><p v-if="batchArchiveTargets.length > 8" class="px-4 py-3 text-xs text-[var(--muted)]">另有 {{ batchArchiveTargets.length - 8 }} 首曲目</p></div>
      <p v-if="batchArchiveError" class="mt-4 whitespace-pre-line rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ batchArchiveError }}</p>
      <template #footer><AppButton :disabled="batchArchiveMutation.isPending.value" @click="batchArchiveOpen = false">取消</AppButton><AppButton variant="danger" :loading="batchArchiveMutation.isPending.value" @click="batchArchiveMutation.mutate()"><template #icon><Archive :size="15" /></template>确认批量归档</AppButton></template>
    </BaseDialog>
    <BaseDialog v-model="archiveOpen" title="删除曲目" description="曲目会移入回收站；空专辑和艺术家会同步隐藏，恢复曲目后会重新出现。"><div class="rounded-[8px] bg-[var(--surface-muted)] p-4"><p class="font-semibold">{{ deletionTrack?.title }}</p><p class="mt-1 text-xs text-[var(--muted)]">本地文件和关联会保留；可以在回收站中恢复曲目，或永久删除原始文件和全部数据。</p></div><p v-if="actionError" class="mt-4 rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ actionError }}</p><template #footer><AppButton @click="archiveOpen = false">取消</AppButton><AppButton variant="danger" :loading="stateMutation.isPending.value" @click="stateMutation.mutate({ track: deletionTrack!, action: 'archive' })">移入回收站</AppButton></template></BaseDialog>
    <BaseDialog v-model="permanentDeleteOpen" :title="permanentDeleteJob ? '永久删除任务' : `永久删除 ${permanentDeleteTargets.length} 首曲目`" :description="permanentDeleteJob ? '任务由服务端持久化执行，页面持续查询逐项结果。' : '此操作不可恢复，并会清理曲目关联的本地文件与媒体对象。'" width="lg" :prevent-close="permanentDeletePending">
      <template v-if="!permanentDeleteJob">
        <div class="rounded-[8px] border border-rose-500/30 bg-rose-500/10 p-4"><p class="font-semibold text-[var(--danger)]">将永久删除 {{ permanentDeleteTargets.length }} 首曲目</p><p class="mt-2 text-xs leading-5 text-[var(--muted)]">歌单引用、收藏、播放历史、Tag、歌词及媒体资产都会进入删除或安全清理流程；不再有任何曲目的专辑和艺术家也会一并删除。</p></div>
        <div class="mt-4 max-h-48 divide-y divide-[var(--border)] overflow-y-auto rounded-[8px] border border-[var(--border)]"><div v-for="track in permanentDeleteTargets.slice(0, 8)" :key="track.id" class="px-4 py-3"><p class="truncate font-semibold">{{ track.title }}</p><p class="mt-0.5 truncate text-xs text-[var(--muted)]">{{ track.source?.relativePath ?? track.id }}</p></div><p v-if="permanentDeleteTargets.length > 8" class="px-4 py-3 text-xs text-[var(--muted)]">另有 {{ permanentDeleteTargets.length - 8 }} 首曲目</p></div>
        <div class="mt-5"><label class="ui-label">输入“永久删除”以确认</label><input v-model="permanentDeleteConfirmation" class="ui-input" autocomplete="off" aria-label="永久删除确认文字" placeholder="永久删除" /></div>
        <p v-if="permanentDeleteError" class="mt-4 whitespace-pre-line rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ permanentDeleteError }}</p>
      </template>
      <template v-else>
        <div class="rounded-[8px] bg-[var(--surface-muted)] p-4" aria-live="polite"><div class="flex items-center justify-between gap-3"><StatusBadge :status="permanentDeleteJob.status" dot /><span class="font-semibold">{{ permanentDeleteJob.processed }} / {{ permanentDeleteJob.total }}</span></div><div class="mt-3 h-2 overflow-hidden rounded-full bg-[var(--surface-solid)]"><div class="progress-fill h-full rounded-full" :class="permanentDeleteJob.failed ? 'bg-amber-500' : 'bg-[var(--primary)]'" :style="{ '--progress': (permanentDeleteJob.total ? permanentDeleteJob.processed / permanentDeleteJob.total * 100 : 0) / 100 }" /></div><p class="mt-2 text-xs text-[var(--muted)]">成功 {{ permanentDeleteJob.succeeded }} · 失败 {{ permanentDeleteJob.failed }}</p></div>
        <div class="mt-4 grid grid-cols-3 gap-px overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--border)] text-center"><div class="bg-[var(--surface-solid)] p-3"><p class="text-lg font-bold">{{ permanentDeleteCounts.deletedFiles }}</p><p class="text-[10px] text-[var(--muted)]">已删除本地文件</p></div><div class="bg-[var(--surface-solid)] p-3"><p class="text-lg font-bold" :class="permanentDeleteCounts.quarantinedFiles ? 'text-amber-500' : undefined">{{ permanentDeleteCounts.quarantinedFiles }}</p><p class="text-[10px] text-[var(--muted)]">待清理文件</p></div><div class="bg-[var(--surface-solid)] p-3"><p class="text-lg font-bold">{{ permanentDeleteCounts.scheduledObjects }}</p><p class="text-[10px] text-[var(--muted)]">待清理媒体对象</p></div></div>
        <div class="mt-4 max-h-72 divide-y divide-[var(--border)] overflow-y-auto rounded-[8px] border border-[var(--border)]"><article v-for="item in permanentDeleteJob.items" :key="item.id" class="px-4 py-3"><div class="flex items-start justify-between gap-3"><div class="min-w-0"><p class="truncate font-semibold">{{ permanentDeleteTargetTitle(item.trackId) }}</p><p v-if="item.status === 'FAILED'" class="mt-1 whitespace-pre-line text-xs leading-5 text-[var(--danger)]">{{ permanentDeleteJobState.itemMessage(item) }}</p><p v-else-if="item.status === 'SUCCEEDED'" class="mt-1 text-xs text-[var(--muted)]">本地文件 {{ item.deletedFiles }} · 待清理文件 {{ item.quarantinedFiles }} · 媒体对象 {{ item.scheduledObjects }}</p><p v-else class="mt-1 text-xs text-[var(--muted)]">尝试 {{ item.attempts }} 次</p></div><StatusBadge :status="item.status" /></div></article></div>
        <div v-if="permanentDeleteJobQuery.isError.value" class="mt-4 rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]"><p>{{ permanentDeleteJobQuery.error.value instanceof Error ? permanentDeleteJobQuery.error.value.message : '读取删除任务失败' }}</p><AppButton class="mt-3" variant="ghost" :loading="permanentDeleteJobQuery.isFetching.value" @click="permanentDeleteJobQuery.refetch()">重新查询</AppButton></div>
        <p v-if="permanentDeleteFailedItems.length" class="mt-4 rounded-[8px] bg-amber-500/10 p-3 text-xs leading-5 text-amber-700 dark:text-amber-300">失败曲目会保留在当前选择中。版本或状态冲突必须刷新列表并重新确认，系统不会自动使用新版本永久删除。</p>
      </template>
      <template #footer><template v-if="!permanentDeleteJob"><AppButton :disabled="deleteJobCreateMutation.isPending.value" @click="closePermanentDelete">取消</AppButton><AppButton variant="danger" :loading="deleteJobCreateMutation.isPending.value" :disabled="permanentDeleteConfirmation !== '永久删除' || !permanentDeleteTargets.length" @click="deleteJobCreateMutation.mutate()"><template #icon><Trash2 :size="15" /></template>永久删除 {{ permanentDeleteTargets.length }} 首</AppButton></template><AppButton v-else-if="permanentDeletePending" variant="danger" loading disabled>永久删除处理中</AppButton><AppButton v-else @click="closePermanentDelete">关闭</AppButton></template>
    </BaseDialog>
    <TagScrapeDialog v-if="scrapeMounted" v-model="scrapeOpen" :track="selectedTrack" :expected-version="scrapeMetadata?.version" :writeback-source="scrapeMetadata?.source" @applied="scrapingCompleted" />
    <BatchTagScrapeDialog v-if="batchScrapeMounted" v-model="batchScrapeOpen" :tracks="batchTracks" @completed="scrapingCompleted" />
    <ConfirmDialog :open="confirmDialog.open.value" :options="confirmDialog.options.value" @update:open="confirmDialog.setOpen" @confirm="confirmDialog.confirm" @cancel="confirmDialog.cancel" />
    </template>
  </CollectionWorkspace>
</template>
