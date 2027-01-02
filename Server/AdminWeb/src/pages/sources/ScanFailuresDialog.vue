<script setup lang="ts">
import { computed } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { RefreshCw } from "lucide-vue-next";
import AppButton from "@/components/AppButton.vue";
import AppPagination from "@/components/AppPagination.vue";
import BaseDialog from "@/components/BaseDialog.vue";
import StatePanel from "@/components/StatePanel.vue";
import type { FailedSourceFilePage, ScanFailurePage, SourceScan } from "@/features/sources/domain/models";
import { sourceQueryKeys } from "@/features/sources/presentation/query-keys";
import { scanNotice, scanStageLabel } from "@/features/sources/presentation/scan-queue-presentation";
import { useAdminServices } from "@/presentation/admin-services";
import { apiErrorMessage } from "@/shared/presentation/error-message";
import { DEFAULT_PAGE_SIZE } from "@/shared/presentation/pagination";
import { useCursorPagination } from "@/shared/presentation/use-cursor-pagination";
import { formatDate } from "@/utils/format";

const props = defineProps<{ sourceId: string; sourceName: string; scan: SourceScan | null }>();
const emit = defineEmits<{ close: []; showCurrent: [] }>();
const { sourceAdmin } = useAdminServices();
const { page, pageSize, cursor, changePage, changePageSize, reset } = useCursorPagination({
  initialPageSize: DEFAULT_PAGE_SIZE,
  isFetching: () => query.isFetching.value,
  nextCursor: () => query.data.value?.nextCursor,
  filters: [() => props.sourceId, () => props.scan?.id],
});
const showFiles = computed(() => !props.scan || props.scan.failedFiles > 0);
const taskError = computed(() => props.scan?.status === "FAILED" ? props.scan.lastError ?? scanNotice(props.scan)?.detail : null);
const query = useQuery({
  queryKey: computed(() => {
    const params = { page: page.value, pageSize: pageSize.value, cursor: cursor.value };
    return props.scan
      ? sourceQueryKeys.failures(props.sourceId, props.scan, params)
      : sourceQueryKeys.failedFiles(props.sourceId, params);
  }),
  enabled: showFiles,
  queryFn: ({ signal, queryKey: [, , sourceId, , scanId, params] }): Promise<ScanFailurePage | FailedSourceFilePage> => {
    const request = { ...params, cursor: params.cursor || undefined };
    return scanId === null
      ? sourceAdmin.listFailedFiles(sourceId, request, signal)
      : sourceAdmin.listScanFailures(sourceId, scanId, request, signal);
  },
  staleTime: () => !props.scan || props.scan.status === "RUNNING" ? 0 : 60_000,
});
function refresh(): void {
  if (page.value === 1) void query.refetch();
  else reset();
}
</script>

<template>
  <BaseDialog
    :model-value="true"
    :title="scan ? '扫描失败明细' : '当前失败文件'"
    :description="scan ? `${sourceName} · ${formatDate(scan.startedAt ?? scan.createdAt)}` : `${sourceName} · 当前曲库中的失败文件，重扫后会更新。`"
    width="xl"
    @update:model-value="open => { if (!open) emit('close'); }"
  >
    <div v-if="scan" class="mb-4 space-y-2">
      <p class="break-all text-xs text-[var(--muted)]">扫描 ID <code class="select-all">{{ scan.id }}</code></p>
      <div v-if="taskError" class="rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">
        <p class="break-words font-semibold">{{ taskError }}</p>
        <p v-if="scan.lastErrorCode" class="mt-1 font-mono text-xs">{{ scan.lastErrorCode }}</p>
      </div>
      <p v-if="!showFiles" class="text-sm text-[var(--muted)]">本次任务没有记录单个文件的失败。</p>
    </div>
    <template v-if="showFiles">
      <div class="mb-3 flex items-center justify-between gap-4">
        <p class="text-xs text-[var(--muted)]">路径相对于音源目录，可选中复制。</p>
        <AppButton v-if="!scan || scan.status === 'RUNNING'" :loading="query.isFetching.value" @click="refresh">
          <template #icon><RefreshCw :size="14" /></template>刷新
        </AppButton>
      </div>
      <StatePanel v-if="query.isPending.value" state="loading" compact title="正在加载失败文件" />
      <StatePanel v-else-if="query.isError.value" state="error" compact title="无法加载失败文件"
        :detail="apiErrorMessage(query.error.value, '请稍后重试。')" @retry="query.refetch()" />
      <div v-else-if="!query.data.value?.items.length" class="space-y-3 py-5 text-center">
        <template v-if="scan">
          <p class="text-sm">这次扫描记录了 {{ scan.failedFiles }} 个失败项，未保存逐文件明细。</p>
          <p class="text-xs text-[var(--muted)]">可单独查看当前失败文件，或重新扫描以生成新的明细。</p>
          <AppButton @click="emit('showCurrent')">查看当前失败文件</AppButton>
        </template>
        <p v-else class="text-sm">该音源当前没有失败文件。</p>
      </div>
      <ol v-else class="divide-y divide-[var(--border)] rounded-[8px] border border-[var(--border)]">
        <li v-for="item in query.data.value.items" :key="'id' in item ? item.id : item.path" class="space-y-2 p-4">
          <p class="select-text whitespace-pre-wrap break-all font-mono text-sm font-semibold" dir="auto">{{ item.path }}</p>
          <template v-if="'stage' in item">
            <div class="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs">
              <span class="rounded bg-rose-500/10 px-2 py-1 font-medium text-[var(--danger)]">{{ scanStageLabel[item.stage] }}</span>
              <code class="break-all text-[var(--muted)]">{{ item.code }}</code>
            </div>
            <p class="break-words text-sm leading-6">{{ item.message }}</p>
          </template>
          <p v-else class="break-all text-sm leading-6 text-[var(--danger)]">{{ item.lastError ?? '该文件未记录失败原因。' }}</p>
        </li>
      </ol>
    </template>
    <template #footer>
      <AppPagination v-if="showFiles && query.data.value?.total" class="w-full !border-0 !p-0"
        :page="page" :page-size="pageSize" :total="query.data.value.total" :total-pages="query.data.value.totalPages"
        @change="changePage" @page-size-change="changePageSize" />
      <AppButton v-else @click="emit('close')">关闭</AppButton>
    </template>
  </BaseDialog>
</template>
