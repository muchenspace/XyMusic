<script setup lang="ts">
import { useAdminServices } from "@/presentation/admin-services";
import { AlertTriangle, ChevronRight, Clock3, Folder, FolderOpen, Pencil, Play, Plus, RefreshCw, Square, Trash2 } from "lucide-vue-next";
import { keepPreviousData, useMutation, useQuery } from "@tanstack/vue-query";
import { useDocumentVisibility } from "@vueuse/core";
import { computed, defineComponent, h, onBeforeUnmount, reactive, ref, watch } from "vue";
import { z } from "zod";
import { scanCachePort } from "@/app/query-client";
import { appQueryKeys } from "@/app/query-keys";
import { ServiceFailure } from "@/shared/application/failure";
import AppButton from "@/components/AppButton.vue";
import AppPagination from "@/components/AppPagination.vue";
import BaseDialog from "@/components/BaseDialog.vue";
import PageHeader from "@/components/PageHeader.vue";
import StatePanel from "@/components/StatePanel.vue";
import VirtualTable from "@/components/VirtualTable.vue";
import StatusBadge from "@/components/StatusBadge.vue";
import { createScanActivity } from "@/features/sources/presentation/scan-activity";
import { sourceScanProgress } from "@/features/sources/application/scan-queue-health";
import { scanQueuePresentation, sourceScanRefetchInterval } from "@/features/sources/presentation/scan-queue-presentation";
import { sourceQueryKeys } from "@/features/sources/presentation/query-keys";
import type { LibrarySource, LibrarySourceInput, SourceScan } from "@/features/sources/domain/models";
import { DEFAULT_CATALOG_PAGE_SIZE, DEFAULT_PAGE_SIZE } from "@/shared/presentation/pagination";
import { useCursorPagination } from "@/shared/presentation/use-cursor-pagination";
import { useUiStore } from "@/stores/ui";
import { formatDate, formatRelative } from "@/utils/format";

const ui = useUiStore();
const { sourceAdmin, health } = useAdminServices();
const readinessQuery = useQuery({
  queryKey: appQueryKeys.serviceReadiness,
  queryFn: ({ signal }) => health.execute(signal),
  // The enclosing layout owns the readiness poll and shares its cache.
  refetchInterval: false,
  retry: false,
});
const workerAvailable = computed<boolean | null>(() =>
  readinessQuery.isError.value ? null : readinessQuery.data.value?.worker?.available ?? null,
);
const workerCanScan = computed(() =>
  !readinessQuery.isError.value &&
  readinessQuery.data.value?.status === "ready" &&
  workerAvailable.value === true,
);
const editorOpen = ref(false);
const deleteOpen = ref(false);
const cleanupConfirmation = ref<{ source: LibrarySource; runId: string }>();
const cleanupOpen = computed({
  get: () => cleanupConfirmation.value !== undefined,
  set: (open: boolean) => { if (!open) cleanupConfirmation.value = undefined; },
});
const browseOpen = ref(false);
const selected = ref<LibrarySource>();
const historySourceId = ref("");
const { page: sourcePage, pageSize: sourcePageSize, cursor: sourceCursor, reset: resetSourcePagingState, changePage: changeSourcePage } = useCursorPagination({
  initialPageSize: DEFAULT_PAGE_SIZE,
  isFetching: () => sourcesQuery.isFetching.value,
  nextCursor: () => sourcesQuery.data.value?.nextCursor,
  onPageChanged: () => { historySourceId.value = ""; resetScanPaging(); },
});
const { page, pageSize, cursor: scanCursor, reset: resetScanPaging, changePage: changeScanPage } = useCursorPagination({
  initialPageSize: DEFAULT_PAGE_SIZE,
  isFetching: () => scansQuery.isFetching.value,
  nextCursor: () => scansQuery.data.value?.nextCursor,
});
const browsePath = ref("");
const browseRequestPath = ref("");
const { page: browsePage, pageSize: directoryPageSize, cursor: browseCursor, reset: resetBrowsePaging, changePage: changeBrowsePage } = useCursorPagination({
  initialPageSize: DEFAULT_CATALOG_PAGE_SIZE,
  isFetching: () => browseQuery.isFetching.value,
  nextCursor: () => browseQuery.data.value?.nextCursor,
});
const fieldErrors = ref<Record<string, string>>({});
const actionError = ref("");
const patternText = reactive({ include: "", exclude: "" });
const form = reactive<Omit<LibrarySourceInput, "scanIntervalMinutes"> & { scanIntervalMinutes: number | null | ""; id: string; expectedVersion: number }>({ id: "", expectedVersion: 0, name: "", path: "", mode: "READ_ONLY", enabled: true, scanOnStartup: true, scanIntervalMinutes: null, includePatterns: [], excludePatterns: [] });
const scanNow = ref(Date.now());
const scanActivity = createScanActivity({
  gateway: sourceAdmin,
  cache: scanCachePort,
  onTerminal: (_sourceId, scan) => {
    void scanCachePort.refreshCatalog();
    if (scan.status === "COMPLETED") ui.notify("success", "扫描完成", "新曲目会立即显示；播放时直接提供已发布的源音频。");
  },
  onDisconnected: () => { void scanCachePort.refresh(); },
});
const scanSubmission = scanActivity.submission;
let allowEditorClose = false;
let allowDeleteClose = false;

const sourcesQuery = useQuery({
  queryKey: computed(() => sourceQueryKeys.list({ page: sourcePage.value, pageSize: sourcePageSize.value, cursor: sourceCursor.value })),
  queryFn: ({ signal, queryKey: [, , , params] }) => sourceAdmin.list({ ...params, cursor: params.cursor || undefined }, signal),
  refetchInterval: (query) => query.state.data?.items.some((source) => source.status === "SCANNING") ? 5_000 : 60_000,
});
function resetSourcePaging(): void {
  resetSourcePagingState();
  historySourceId.value = "";
}
watch(sourcePageSize, () => {
  resetSourcePaging();
  resetScanPaging();
});
watch(() => sourcesQuery.data.value?.items, (items) => {
  if (!items?.length) {
    historySourceId.value = "";
    resetScanPaging();
  } else if (!items.some((source) => source.id === historySourceId.value)) {
    historySourceId.value = items[0]?.id ?? "";
    resetScanPaging();
  }
}, { immediate: true });
const scansQuery = useQuery(() => {
  const subscribedSourceId = scanActivity.subscribedSourceId();
  const viewedSourceId = historySourceId.value;
  return {
    queryKey: sourceQueryKeys.scans(viewedSourceId, { page: page.value, pageSize: pageSize.value, cursor: scanCursor.value }),
    queryFn: ({ signal, queryKey: [, , sourceId, , params] }) => sourceAdmin.listScans(sourceId, { ...params, cursor: params.cursor || undefined }, signal),
    enabled: Boolean(viewedSourceId),
    placeholderData: (previousData, previousQuery) => previousQuery?.queryKey[2] === viewedSourceId
      ? keepPreviousData(previousData)
      : undefined,
    refetchInterval: (query) => sourceScanRefetchInterval(subscribedSourceId, viewedSourceId, query.state.data?.items),
  };
});
const activeScan = computed(() => scansQuery.data.value?.items.find((scan) =>
  scan.status === "PENDING" || scan.status === "RUNNING",
) ?? null);
const visibleScan = computed<SourceScan | null>(() => {
  if (activeScan.value) return activeScan.value;
  if (scanSubmission.value?.sourceId !== historySourceId.value) return null;
  return scanSubmission.value.scan ?? null;
});
const currentSubmission = computed(() =>
  scanSubmission.value?.sourceId === historySourceId.value ? scanSubmission.value : undefined,
);
const showingSubmission = computed(() => currentSubmission.value?.phase === "SUBMITTING");
const livePipelineVisible = computed(() => Boolean(currentSubmission.value || visibleScan.value));

function changeSourcePageSize(value: number): void { sourcePageSize.value = value; resetSourcePaging(); resetScanPaging(); }
function changeScanPageSize(value: number): void { pageSize.value = value; resetScanPaging(); }
function changeDirectoryPageSize(value: number): void { directoryPageSize.value = value; resetBrowsePaging(); }
function patterns(value: string): string[] { return value.split(/\r?\n/).map((item) => item.trim()).filter(Boolean); }
function openCreate(): void {
  Object.assign(form, { id: "", expectedVersion: 0, name: "", path: "", mode: "READ_ONLY", enabled: true, scanOnStartup: true, scanIntervalMinutes: null, includePatterns: [], excludePatterns: [] });
  Object.assign(patternText, { include: "", exclude: "" }); fieldErrors.value = {}; actionError.value = ""; editorOpen.value = true;
}
function openEdit(source: LibrarySource): void {
  selected.value = source;
  Object.assign(form, { id: source.id, expectedVersion: source.version, name: source.name, path: source.path, mode: source.mode, enabled: source.enabled, scanOnStartup: source.scanOnStartup, scanIntervalMinutes: source.scanIntervalMinutes, includePatterns: source.includePatterns, excludePatterns: source.excludePatterns });
  Object.assign(patternText, { include: source.includePatterns.join("\n"), exclude: source.excludePatterns.join("\n") }); fieldErrors.value = {}; actionError.value = ""; editorOpen.value = true;
}
function openBrowser(): void { browsePath.value = form.path; browseRequestPath.value = form.path; resetBrowsePaging(); browseOpen.value = true; }
function askDelete(source: LibrarySource): void { selected.value = source; actionError.value = ""; deleteOpen.value = true; }

const schema = z.object({ name: z.string().trim().min(1, "请输入音源名称").max(120), path: z.string().trim().min(1, "请输入服务器目录"), mode: z.enum(["READ_ONLY", "READ_WRITE"]), scanIntervalMinutes: z.number().int().min(5).max(10_080).nullable() });
function input(): LibrarySourceInput { return { name: form.name.trim(), path: form.path.trim(), mode: form.mode, enabled: form.enabled, scanOnStartup: form.scanOnStartup, scanIntervalMinutes: form.scanIntervalMinutes === "" ? null : form.scanIntervalMinutes, includePatterns: patterns(patternText.include), excludePatterns: patterns(patternText.exclude) }; }
function validate(): boolean {
  const result = schema.safeParse(input()); fieldErrors.value = {};
  if (!result.success) for (const issue of result.error.issues) fieldErrors.value[issue.path.join(".")] = issue.message;
  return result.success;
}
async function refresh(): Promise<void> { await scanCachePort.refresh(); }
async function refreshCatalog(): Promise<void> { await scanCachePort.refreshCatalog(); }
const saveMutation = useMutation({ mutationFn: () => sourceAdmin.save(form.id || null, input(), form.expectedVersion), onSuccess: async () => { allowEditorClose = true; editorOpen.value = false; ui.notify("success", form.id ? "音源配置已更新" : "音源已添加"); await refreshCatalog(); }, onError: (error) => { actionError.value = error instanceof ServiceFailure ? error.message : "保存音源失败"; } });
function save(): void { if (validate()) { actionError.value = ""; saveMutation.mutate(); } }
const browseQuery = useQuery({
  queryKey: computed(() => sourceQueryKeys.browse(browseRequestPath.value, { page: browsePage.value, pageSize: directoryPageSize.value, cursor: browseCursor.value })),
  queryFn: ({ signal, queryKey: [, , , path, params] }) => sourceAdmin.browse(path, { ...params, cursor: params.cursor || undefined }, signal),
  enabled: computed(() => browseOpen.value),
});
function browse(): void { resetBrowsePaging(); browseRequestPath.value = browsePath.value.trim(); }
function openDirectory(path: string): void { resetBrowsePaging(); browsePath.value = path; browseRequestPath.value = path; }
function chooseDirectory(path: string): void { form.path = path; browseOpen.value = false; }
const deleteMutation = useMutation({ mutationFn: () => sourceAdmin.delete(selected.value!.id, selected.value!.version), onSuccess: async () => { allowDeleteClose = true; deleteOpen.value = false; ui.notify("success", "音源已移除"); await refreshCatalog(); }, onError: (error) => { actionError.value = error instanceof ServiceFailure ? error.message : "移除音源失败"; } });
watch(editorOpen, (value) => { if (!value && saveMutation.isPending.value && !allowEditorClose) editorOpen.value = true; allowEditorClose = false; });
watch(deleteOpen, (value) => { if (!value && deleteMutation.isPending.value && !allowDeleteClose) deleteOpen.value = true; allowDeleteClose = false; });
watch(() => scansQuery.data.value?.items, (items) => {
  scanActivity.syncScanList(historySourceId.value, items);
});
const visibility = useDocumentVisibility();
watch([visibility, historySourceId, () => visibleScan.value?.id], ([state, sourceId, scanId]) => {
  if (state !== "visible" || !sourceId || !scanId) {
    scanActivity.close();
    return;
  }
  scanActivity.connect(sourceId, scanId);
}, { immediate: true });
const scanClockNeeded = computed(() => visibility.value === "visible" && (
  livePipelineVisible.value || scansQuery.data.value?.items.some((scan) => scan.status === "PENDING")
));
watch(scanClockNeeded, (needed, _, cleanup) => {
  if (!needed) return;
  scanNow.value = Date.now();
  const timer = window.setInterval(() => { scanNow.value = Date.now(); }, 5_000);
  cleanup(() => window.clearInterval(timer));
}, { immediate: true });
onBeforeUnmount(() => {
  scanActivity.close();
});
const scanMutation = useMutation({
  mutationFn: ({ source, confirmRunId }: { source: LibrarySource; confirmRunId?: string }) => sourceAdmin.startScan(
    source.id, confirmRunId ? { confirmEmptyCleanupRunId: confirmRunId } : undefined,
  ),
  onMutate: ({ source }) => {
    historySourceId.value = source.id;
    resetScanPaging();
    scanActivity.beginSubmission(source);
  },
  onSuccess: async (scan, { source, confirmRunId }) => {
    if (confirmRunId) cleanupConfirmation.value = undefined;
    scanActivity.markQueued(source, scan);
    scanCachePort.upsertScan(source.id, scan);
    ui.notify("success", "扫描任务已提交", "状态面板将持续显示音源扫描进度；扫描完成后即可按需播放。");
    await refresh();
  },
  onError: (error, { source, confirmRunId }) => {
    const message = error instanceof ServiceFailure ? error.message : "扫描请求失败";
    scanActivity.markFailed(source, message);
    ui.notify("error", error instanceof ServiceFailure && error.reason === "unavailable" ? "后台 Worker 不可用" : "无法启动扫描", message);
    if (confirmRunId && error instanceof ServiceFailure && error.reason === "conflict") {
      cleanupConfirmation.value = undefined;
      void refresh();
    }
  },
});
function askEmptyCleanup(source: LibrarySource): void {
  if (source.latestRun?.lastErrorCode !== "EMPTY_SCAN_CLEANUP_REQUIRES_CONFIRMATION") return;
  cleanupConfirmation.value = { source, runId: source.latestRun.id };
}
function confirmEmptyCleanup(): void {
  const confirmation = cleanupConfirmation.value;
  if (!confirmation || !workerCanScan.value || scanMutation.isPending.value) return;
  scanMutation.mutate({ source: confirmation.source, confirmRunId: confirmation.runId });
}
const cancelMutation = useMutation({ mutationFn: (scan: SourceScan) => sourceAdmin.cancelScan(scan.rootId, scan.id), onSuccess: async () => { ui.notify("success", "扫描取消请求已提交"); await scansQuery.refetch(); }, onError: (error) => ui.notify("error", "取消扫描失败", error instanceof ServiceFailure ? error.message : undefined) });
function progress(scan: SourceScan): number { return sourceScanProgress(scan); }
function scanHealth(scan: SourceScan) { return scanQueuePresentation(scan, workerAvailable.value, scanNow.value); }
function scanStatusLabel(scan: SourceScan): string {
  if (scan.status === "PENDING") return "扫描已排队";
  if (scan.status === "RUNNING") return "正在发现和分析文件";
  if (scan.status === "COMPLETED") return "扫描完成";
  if (scan.status === "FAILED") return "扫描失败";
  return "扫描已取消";
}
function elapsed(from: string, to?: string | null): string {
  const start = Date.parse(from);
  const end = to ? Date.parse(to) : scanNow.value;
  if (!Number.isFinite(start) || !Number.isFinite(end)) return "—";
  const seconds = Math.max(0, Math.floor((end - start) / 1_000));
  if (seconds < 60) return `${seconds} 秒`;
  const minutes = Math.floor(seconds / 60);
  const remainder = seconds % 60;
  return `${minutes} 分 ${remainder} 秒`;
}
function scanKey(scan: SourceScan): string { return scan.id; }

function sourceSubmitting(sourceId: string): boolean {
  return scanMutation.isPending.value && scanMutation.variables.value?.source.id === sourceId;
}

const ToggleSource = defineComponent({ inheritAttrs: false, props: { modelValue: Boolean, label: { type: String, required: true }, detail: { type: String, required: true } }, emits: ["update:modelValue"], setup: (props, { emit, attrs }) => () => h("label", { ...attrs, class: [attrs.class, "flex items-center justify-between gap-4 rounded-[8px] border border-[var(--border)] p-4"] }, [h("span", [h("span", { class: "block font-semibold" }, props.label), h("span", { class: "mt-1 block text-xs text-[var(--muted)]" }, props.detail)]), h("button", { type: "button", class: "switch", role: "switch", "aria-label": props.label, "aria-checked": String(props.modelValue), onClick: () => emit("update:modelValue", !props.modelValue) })]) });
</script>

<template>
  <div class="space-y-6 page-enter">
    <PageHeader title="音源与扫描" description="管理服务端音乐目录、访问模式、过滤规则和扫描任务。"><template #eyebrow>资料库输入</template><template #actions><AppButton variant="primary" @click="openCreate"><template #icon><Plus :size="16" /></template>添加音源</AppButton></template></PageHeader>
    <div v-if="readinessQuery.isError.value" class="flex items-center justify-between gap-4 rounded-[10px] border border-amber-500/25 bg-amber-500/10 p-4 text-sm"><div class="flex gap-3"><AlertTriangle :size="18" class="shrink-0 text-amber-500" /><div><p class="font-bold">无法确认后台 Worker 状态</p><p class="mt-1 text-xs text-[var(--muted)]">为避免任务永久排队，扫描功能暂时停用。</p></div></div><AppButton @click="readinessQuery.refetch()">重试</AppButton></div>
    <div v-else-if="readinessQuery.data.value && !workerCanScan" class="flex gap-3 rounded-[10px] border border-rose-500/25 bg-rose-500/10 p-4 text-sm"><AlertTriangle :size="18" class="shrink-0 text-[var(--danger)]" /><div><p class="font-bold text-[var(--danger)]">后台 Worker 不可用</p><p class="mt-1 text-xs text-[var(--muted)]">扫描不会再被静默加入无人消费的队列。请启动 Worker；服务恢复后此页面会自动解除限制。</p></div></div>
    <section>
      <div class="mb-4 flex items-center justify-between"><h2 class="font-bold">已配置音源</h2><span class="text-xs text-[var(--muted)]">{{ sourcesQuery.data.value?.total ?? 0 }} 个目录</span></div>
      <StatePanel v-if="sourcesQuery.isPending.value" state="loading" />
      <StatePanel v-else-if="sourcesQuery.isError.value" state="error" @retry="sourcesQuery.refetch()" />
      <div v-else-if="sourcesQuery.data.value?.items.length" class="grid gap-4 md:grid-cols-2 2xl:grid-cols-3">
        <article v-for="source in sourcesQuery.data.value.items" :key="source.id" class="ui-card p-5">
          <div class="flex items-start gap-3">
            <span class="grid h-11 w-11 place-items-center rounded-[10px] bg-[var(--primary-soft)] text-[var(--primary)]"><FolderOpen :size="21" /></span>
            <div class="min-w-0 flex-1"><div class="flex items-center gap-2"><h3 class="truncate font-bold">{{ source.name }}</h3><StatusBadge :status="sourceSubmitting(source.id) ? 'PENDING' : source.status" :label="sourceSubmitting(source.id) ? '正在提交' : undefined" dot /></div><p class="mt-1 truncate font-mono text-xs text-[var(--muted)]" :title="source.path">{{ source.path }}</p></div>
            <button class="btn btn-ghost btn-icon" type="button" :aria-label="`编辑音源：${source.name}`" @click="openEdit(source)"><Pencil :size="15" /></button>
          </div>
          <div class="mt-5 grid grid-cols-3 divide-x divide-[var(--border)] rounded-[8px] bg-[var(--surface-muted)] py-3 text-center"><div><p class="font-bold">{{ source.fileCount }}</p><p class="text-[10px] text-[var(--muted)]">物理文件</p></div><div><p class="font-bold">{{ source.trackCount }}</p><p class="text-[10px] text-[var(--muted)]">曲目</p></div><div><p class="font-bold" :class="source.failedFileCount > 0 ? 'text-[var(--danger)]' : undefined">{{ source.failedFileCount }}</p><p class="text-[10px] text-[var(--muted)]">失败</p></div></div>
          <p v-if="source.lastError" class="mt-4 flex gap-2 rounded-[8px] bg-rose-500/8 p-3 text-xs text-[var(--danger)]"><AlertTriangle :size="15" />{{ source.lastError }}</p>
          <AppButton
            v-if="source.latestRun?.lastErrorCode === 'EMPTY_SCAN_CLEANUP_REQUIRES_CONFIRMATION' && source.status === 'ERROR'"
            class="mt-2"
            :disabled="!workerCanScan || scanMutation.isPending.value"
            @click="askEmptyCleanup(source)"
          >确认清理缺失曲目</AppButton>
          <div class="mt-5 flex items-center justify-between"><span class="flex items-center gap-1.5 text-xs text-[var(--muted)]"><Clock3 :size="13" />{{ source.lastScanAt ? formatRelative(source.lastScanAt) : '尚未扫描' }}</span><div class="flex gap-1"><button class="btn btn-ghost btn-icon" type="button" :aria-label="`删除音源：${source.name}`" @click="askDelete(source)"><Trash2 :size="15" /></button><AppButton variant="primary" :disabled="!source.enabled || source.status === 'SCANNING' || scanMutation.isPending.value || !workerCanScan" :title="!workerCanScan ? '后台 Worker 不可用，暂时不能扫描' : scanMutation.isPending.value && !sourceSubmitting(source.id) ? '正在提交另一个音源的扫描任务' : undefined" :loading="sourceSubmitting(source.id)" @click="scanMutation.mutate({ source })"><template #icon><Play :size="14" /></template>扫描</AppButton></div></div>
        </article>
      </div>
      <div v-else class="ui-card"><StatePanel state="empty" title="还没有音源" detail="添加服务器可访问的音乐目录以开始扫描。" /></div>
      <AppPagination v-if="sourcesQuery.data.value?.total" :page="sourcePage" :page-size="sourcePageSize" :total="sourcesQuery.data.value.total" :total-pages="sourcesQuery.data.value.totalPages" @change="changeSourcePage" @page-size-change="changeSourcePageSize" />
    </section>

    <section class="ui-card overflow-hidden">
      <div class="flex flex-col gap-3 border-b border-[var(--border)] px-5 py-4 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h2 class="font-bold">扫描状态</h2>
          <p class="mt-1 text-xs text-[var(--muted)]">当前所选音源的实时扫描进度</p>
        </div>
        <div class="flex gap-2"><select v-model="historySourceId" class="ui-select min-w-48" @change="resetScanPaging()"><option v-for="source in sourcesQuery.data.value?.items" :key="source.id" :value="source.id">{{ source.name }}</option></select><AppButton icon-only :loading="scansQuery.isFetching.value" @click="scansQuery.refetch()"><template #icon><RefreshCw :size="16" /></template>刷新</AppButton></div>
      </div>
      <StatePanel v-if="!historySourceId" state="empty" compact title="请先添加音源" />
      <template v-else>
        <div v-if="livePipelineVisible" class="bg-[var(--surface-muted)] p-5" aria-live="polite">
          <div v-if="showingSubmission" class="flex flex-col gap-4 sm:flex-row sm:items-center">
            <span class="grid h-11 w-11 shrink-0 place-items-center rounded-full bg-[var(--primary-soft)] text-[var(--primary)]"><RefreshCw :size="19" class="animate-spin" /></span>
            <div class="min-w-0 flex-1"><div class="flex flex-wrap items-center gap-2"><p class="font-bold">正在提交扫描任务</p><StatusBadge status="PENDING" label="连接服务端" dot /></div><p class="mt-1 truncate text-xs text-[var(--muted)]">{{ currentSubmission?.sourceName }} · 请求已发出，页面无需等待返回即可看到此状态</p></div>
            <p class="text-xs font-semibold text-[var(--muted)]">{{ elapsed(currentSubmission!.requestedAt) }}</p>
          </div>
          <div v-else-if="currentSubmission?.phase === 'FAILED'" class="flex gap-3 rounded-[8px] bg-rose-500/10 p-4 text-sm text-[var(--danger)]"><AlertTriangle :size="18" class="shrink-0" /><div><p class="font-bold">扫描提交失败</p><p class="mt-1 text-xs">{{ currentSubmission.error }}</p></div></div>
          <div v-else-if="visibleScan" class="space-y-4">
            <div class="flex flex-col gap-3 sm:flex-row sm:items-center"><div class="min-w-0 flex-1"><div class="flex flex-wrap items-center gap-2"><p class="font-bold">{{ scanStatusLabel(visibleScan) }}</p><StatusBadge :status="scanHealth(visibleScan).status" :label="scanHealth(visibleScan).label ?? undefined" dot /></div><p class="mt-1 text-xs text-[var(--muted)]">已处理 {{ visibleScan.processedFiles }} / {{ visibleScan.discoveredFiles }} 个文件 · 失败 {{ visibleScan.failedFiles }} · 已用时 {{ elapsed(visibleScan.startedAt ?? visibleScan.createdAt, visibleScan.completedAt) }}</p></div><span class="text-2xl font-extrabold text-[var(--primary)]">{{ progress(visibleScan) }}%</span></div>
            <div class="h-2 overflow-hidden rounded-full bg-[var(--surface-solid)]"><div class="progress-fill h-full rounded-full bg-[var(--primary)]" :class="visibleScan.status === 'RUNNING' ? 'animate-pulse' : ''" :style="{ '--progress': (Math.max(visibleScan.status === 'PENDING' ? 4 : 0, progress(visibleScan))) / 100 }" /></div>
            <p v-if="scanHealth(visibleScan).warning" class="text-xs text-[var(--danger)]">{{ scanHealth(visibleScan).warning }}</p>
          </div>
        </div>
        <StatePanel v-else state="empty" compact title="当前无进行中的扫描任务" />
      </template>
    </section>

    <section class="ui-card overflow-hidden" :class="{ 'data-refreshing': scansQuery.isFetching.value && !scansQuery.isPending.value }" :aria-busy="scansQuery.isFetching.value"><div class="flex flex-col gap-3 border-b border-[var(--border)] px-5 py-4 sm:flex-row sm:items-center sm:justify-between"><div><h2 class="font-bold">扫描记录</h2><p class="mt-1 text-xs text-[var(--muted)]">每个音源独立保留扫描历史</p></div><AppButton icon-only :loading="scansQuery.isFetching.value" @click="scansQuery.refetch()"><template #icon><RefreshCw :size="16" /></template>刷新</AppButton></div><StatePanel v-if="!historySourceId" state="empty" compact title="请先添加音源" /><StatePanel v-else-if="scansQuery.isPending.value" state="loading" compact /><StatePanel v-else-if="scansQuery.isError.value" state="error" compact @retry="scansQuery.refetch()" /><StatePanel v-else-if="!scansQuery.data.value?.items.length" state="empty" compact title="尚无扫描记录" /><template v-else><div class="overflow-x-auto"><VirtualTable
            :items="scansQuery.data.value.items"
            :columns="6"
            :row-height="72"
            :overscan="8"
            min-width="760px"
            :row-key="scanKey"
          >
            <template #header>
<tr><th>状态</th><th>进度</th><th>发现文件</th><th>失败文件</th><th>开始时间</th><th>操作</th></tr>
            </template>
            <template #default="{ item: scan }">
<tr><td class="max-w-64"><StatusBadge :status="scanHealth(scan).status" :label="scanHealth(scan).label ?? undefined" dot /><p v-if="scanHealth(scan).warning" class="mt-1 text-[10px] leading-4 text-[var(--danger)]">{{ scanHealth(scan).warning }}</p></td><td class="w-56"><div class="flex items-center gap-3"><div class="h-1.5 flex-1 overflow-hidden rounded-full bg-[var(--surface-muted)]"><div class="progress-fill h-full bg-[var(--primary)]" :style="{ '--progress': (progress(scan)) / 100 }" /></div><span class="text-xs font-semibold">{{ progress(scan) }}%</span></div></td><td>{{ scan.processedFiles }} / {{ scan.discoveredFiles }}</td><td :class="scan.failedFiles > 0 ? 'text-[var(--danger)] font-semibold' : undefined">{{ scan.failedFiles }}</td><td class="text-xs text-[var(--muted)]">{{ formatDate(scan.startedAt ?? scan.createdAt) }}</td><td><button v-if="['PENDING','RUNNING'].includes(scan.status)" class="btn btn-danger" type="button" :disabled="cancelMutation.isPending.value" @click="cancelMutation.mutate(scan)"><Square :size="13" />取消</button><span v-else class="text-xs text-[var(--muted)]">—</span></td></tr>
            </template>
          </VirtualTable>
        </div><AppPagination :page="page" :page-size="pageSize" :total="scansQuery.data.value.total" :total-pages="scansQuery.data.value.totalPages" @change="changeScanPage" @page-size-change="changeScanPageSize" /></template></section>

    <BaseDialog v-model="editorOpen" :title="form.id ? '编辑音源' : '添加音乐音源'" description="保存时由服务端验证目录权限与过滤规则。" width="lg"><div class="grid gap-5 sm:grid-cols-2"><div><label class="ui-label">音源名称</label><input v-model="form.name" class="ui-input" /><p v-if="fieldErrors.name" class="ui-error">{{ fieldErrors.name }}</p></div><div><label class="ui-label">访问模式</label><select v-model="form.mode" class="ui-select"><option value="READ_ONLY">只读</option><option value="READ_WRITE">读写（Tag 修改或刮削时可选择写回）</option></select></div><div class="sm:col-span-2"><p class="rounded-[8px] bg-[var(--surface-muted)] p-3 text-xs leading-5 text-[var(--muted)]">只读模式不会修改音源；读写模式允许在 Tag 修改或刮削操作中按次选择写回。</p></div><div class="sm:col-span-2"><label class="ui-label">服务端目录</label><div class="flex gap-2"><input v-model="form.path" class="ui-input font-mono" placeholder="music、D:\Music 或 /srv/music" /><AppButton @click="openBrowser"><template #icon><Folder :size="15" /></template>浏览</AppButton></div><p class="mt-1 text-xs leading-5 text-[var(--muted)]">支持相对或绝对路径；相对路径以服务端二进制文件所在目录为基准。</p><p v-if="fieldErrors.path" class="ui-error">{{ fieldErrors.path }}</p></div><ToggleSource v-model="form.enabled" label="启用音源" detail="停用后不能启动扫描" /><ToggleSource v-model="form.scanOnStartup" label="启动时扫描" detail="服务启动后自动创建扫描任务" /><div><label class="ui-label">定时扫描间隔（分钟）</label><input v-model.number="form.scanIntervalMinutes" class="ui-input" type="number" min="5" max="10080" placeholder="留空则关闭" /><p v-if="fieldErrors.scanIntervalMinutes" class="ui-error">{{ fieldErrors.scanIntervalMinutes }}</p></div><div /><div><label class="ui-label">包含规则</label><textarea v-model="patternText.include" class="ui-textarea font-mono" placeholder="每行一个 Glob；留空包含全部支持格式" /></div><div><label class="ui-label">排除规则</label><textarea v-model="patternText.exclude" class="ui-textarea font-mono" placeholder="例如：**/Temp/**" /></div></div><p v-if="actionError" class="mt-5 rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ actionError }}</p><template #footer><AppButton @click="editorOpen = false">取消</AppButton><AppButton variant="primary" :loading="saveMutation.isPending.value" @click="save">保存音源</AppButton></template></BaseDialog>

    <BaseDialog v-model="browseOpen" title="浏览服务器目录" description="目录列表来自 XyMusic 服务端；相对路径以服务端二进制文件所在目录为基准，也支持绝对路径。" width="lg"><div class="flex gap-2"><input v-model="browsePath" class="ui-input font-mono" placeholder="music 或 D:\Music" @keydown.enter="browse" /><AppButton :loading="browseQuery.isFetching.value" @click="browse">打开</AppButton></div><StatePanel v-if="browseQuery.isPending.value" state="loading" compact /><StatePanel v-else-if="browseQuery.isError.value" state="error" compact @retry="browseQuery.refetch()" /><div v-else-if="browseQuery.data.value" class="mt-4"><button class="mb-3 flex w-full items-center justify-between rounded-[8px] bg-[var(--primary-soft)] p-3 text-left font-mono text-xs text-[var(--primary)]" type="button" @click="chooseDirectory(browseQuery.data.value.path)"><span class="truncate">选择 {{ browseQuery.data.value.path }}</span><ChevronRight :size="15" /></button><div class="max-h-80 divide-y divide-[var(--border)] overflow-y-auto rounded-[8px] border border-[var(--border)]"><button v-for="directory in browseQuery.data.value.directories" :key="directory.path" class="flex w-full items-center gap-3 p-3 text-left hover:bg-[var(--surface-muted)]" type="button" @click="openDirectory(directory.path)"><Folder :size="16" class="text-[var(--primary)]" /><span class="truncate">{{ directory.name }}</span></button></div><AppPagination v-if="browseQuery.data.value.total" :page="browsePage" :page-size="directoryPageSize" :total="browseQuery.data.value.total" :total-pages="browseQuery.data.value.totalPages" @change="changeBrowsePage" @page-size-change="changeDirectoryPageSize" /></div></BaseDialog>

    <BaseDialog v-model="cleanupOpen" title="确认清理缺失曲目">
      <p class="text-sm text-[var(--muted)]">请确认音源已挂载且目录确实没有符合扫描规则的音频。服务端会重新扫描。如果仍为空，清理将移除该音源的缺失记录，以及失去最后一个音源的曲目及其歌单条目、收藏和播放历史。</p>
      <p class="mt-3 break-all font-mono text-xs text-[var(--muted)]">{{ cleanupConfirmation?.source.path }}</p>
      <template #footer>
        <AppButton :disabled="scanMutation.isPending.value" @click="cleanupOpen = false">取消</AppButton>
        <AppButton variant="danger" :disabled="!workerCanScan" :loading="scanMutation.isPending.value" @click="confirmEmptyCleanup">重新扫描并确认清理</AppButton>
      </template>
    </BaseDialog>

    <BaseDialog v-model="deleteOpen" title="移除音源" description="磁盘上的媒体文件不会被删除。"><div class="rounded-[8px] bg-[var(--surface-muted)] p-4"><p class="font-semibold">{{ selected?.name }}</p><p class="mt-1 break-all font-mono text-xs text-[var(--muted)]">{{ selected?.path }}</p></div><p v-if="actionError" class="mt-4 rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ actionError }}</p><template #footer><AppButton @click="deleteOpen = false">取消</AppButton><AppButton variant="danger" :loading="deleteMutation.isPending.value" @click="deleteMutation.mutate()">移除音源</AppButton></template></BaseDialog>
  </div>
</template>
