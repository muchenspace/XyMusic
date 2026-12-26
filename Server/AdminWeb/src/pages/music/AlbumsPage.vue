<script setup lang="ts">
import { useAdminServices } from "@/presentation/admin-services";
import { artworkThumbnailUrl } from "@/shared/presentation/artwork-thumbnail";
import { AlertTriangle, Album as AlbumIcon, GitMerge, Pencil, RefreshCw, Search } from "lucide-vue-next";
import { keepPreviousData, useMutation, useQuery } from "@tanstack/vue-query";
import type { QueryFunctionContext } from "@tanstack/vue-query";
import { refDebounced } from "@vueuse/core";
import { computed, defineAsyncComponent, reactive, ref } from "vue";
import { useRouter } from "vue-router";
import { invalidateAdminMusicQueries } from "@/app/query-client";
import AlbumMergeDialog from "@/components/AlbumMergeDialog.vue";
import AppButton from "@/components/AppButton.vue";
import AppPagination from "@/components/AppPagination.vue";
import VirtualGrid from "@/components/VirtualGrid.vue";
import BaseDialog from "@/components/BaseDialog.vue";
import CollectionWorkspace from "@/components/CollectionWorkspace.vue";
import PageHeader from "@/components/PageHeader.vue";
import StatePanel from "@/components/StatePanel.vue";
import type { AlbumDuplicateGroup, AlbumDuplicateSummary, AlbumSummary, CreditRole, MusicPage } from "@/features/music/domain/models";
import { DEFAULT_CATALOG_PAGE_SIZE, DEFAULT_PAGE_SIZE } from "@/shared/presentation/pagination";
import { useCursorPagination } from "@/shared/presentation/use-cursor-pagination";
import { musicQueryKeys } from "@/features/music/presentation/query-keys";
import { useUiStore } from "@/stores/ui";
import { formatDate } from "@/utils/format";

type AlbumListQueryKey = readonly ["admin", "albums", { page: number; pageSize: number; search: string; cursor: string }];
type AlbumDuplicatesQueryKey = readonly ["admin", "albums", "duplicates", { page: number; pageSize: number; cursor: string }];

const router = useRouter();
const ui = useUiStore();
const { musicAdmin } = useAdminServices();
const search = ref("");
const debounced = refDebounced(search, 300);
const { page, pageSize, cursor, changePage, changePageSize } = useCursorPagination({
  initialPageSize: DEFAULT_CATALOG_PAGE_SIZE,
  isFetching: () => query.isFetching.value,
  nextCursor: () => query.data.value?.nextCursor,
  filters: [debounced],
});
const { page: duplicatePage, pageSize: duplicatePageSize, cursor: duplicateCursor, changePage: changeDuplicatePage, changePageSize: changeDuplicatePageSize } = useCursorPagination({
  initialPageSize: DEFAULT_PAGE_SIZE,
  isFetching: () => duplicatesQuery.isFetching.value,
  nextCursor: () => duplicatesQuery.data.value?.nextCursor,
});
const selected = ref<AlbumSummary>();
const editorOpen = ref(false);
const duplicatesOpen = ref(false);
const mergeOpen = ref(false);
const mergeCandidates = ref<AlbumSummary[]>([]);
const mergePreferredId = ref<string>();
const mergeFromEditor = ref(false);
const selectedDuplicateLoading = ref(false);
const groupMergeLoadingKey = ref<string>();
const actionError = ref("");
const ArtworkUploadField = defineAsyncComponent(() => import("@/components/ArtworkUploadField.vue"));
const form = reactive({ title: "", releaseDate: "", description: "", credits: [] as Array<{ key: string; artistId: string; name: string; role: CreditRole; sortOrder: number }> });
const query = useQuery<MusicPage<AlbumSummary>, Error, MusicPage<AlbumSummary>, AlbumListQueryKey>({
  shallow: true,
  queryKey: computed<AlbumListQueryKey>(() => musicQueryKeys.albums({ page: page.value, pageSize: pageSize.value, search: debounced.value, cursor: cursor.value })),
  queryFn: ({ signal, queryKey }: QueryFunctionContext<AlbumListQueryKey>) => {
    const params = queryKey[2];
    return musicAdmin.listAlbums({ ...params, cursor: params.cursor || undefined, sort: "updatedAt", order: "desc" }, signal);
  },
  placeholderData: keepPreviousData,
});
const duplicateSummaryQuery = useQuery({
  queryKey: musicQueryKeys.albumDuplicateSummary,
  queryFn: ({ signal }) => musicAdmin.getAlbumDuplicates({ page: 1, pageSize: 1, albumPageSize: 1 }, signal),
  select: (result) => ({ groupCount: result.groupCount, duplicateAlbumCount: result.duplicateAlbumCount }),
});
const duplicatesQuery = useQuery<AlbumDuplicateSummary, Error, AlbumDuplicateSummary, AlbumDuplicatesQueryKey>({
  shallow: true,
  queryKey: computed<AlbumDuplicatesQueryKey>(() => musicQueryKeys.albumDuplicates({ page: duplicatePage.value, pageSize: duplicatePageSize.value, cursor: duplicateCursor.value })),
  queryFn: ({ signal, queryKey }: QueryFunctionContext<AlbumDuplicatesQueryKey>) => {
    const params = queryKey[3];
    return musicAdmin.getAlbumDuplicates({ ...params, cursor: params.cursor || undefined, albumPageSize: 8 }, signal);
  },
  placeholderData: keepPreviousData,
  enabled: duplicatesOpen,
});
function albumKey(album: AlbumSummary): string { return album.id; }
function openAlbum(album: AlbumSummary): void { void router.push({ name: "album-detail", params: { id: album.id } }); }
function edit(album: AlbumSummary): void { selected.value = album; Object.assign(form, { title: album.title, releaseDate: album.releaseDate ?? "", description: album.description ?? "", credits: album.artistCredits.map((credit) => ({ key: `${credit.artist.id}:${credit.role}:${credit.sortOrder}`, artistId: credit.artist.id, name: credit.artist.name, role: credit.role, sortOrder: credit.sortOrder })) }); actionError.value = ""; editorOpen.value = true; }
async function refresh(): Promise<void> { await invalidateAdminMusicQueries(); }
async function artworkUploaded(): Promise<void> {
  ui.notify("success", "专辑封面已更新");
  if (selected.value) selected.value = { ...selected.value, version: selected.value.version + 1 };
  await invalidateAdminMusicQueries();
  const updated = query.data.value?.items.find((album) => album.id === selected.value?.id);
  if (updated) selected.value = updated;
}
const saveMutation = useMutation({ mutationFn: () => { if (!form.title.trim()) throw new Error("专辑标题不能为空"); if (!form.credits.length) throw new Error("专辑至少需要一个艺术家署名"); return musicAdmin.updateAlbum(selected.value!.id, { expectedVersion: selected.value!.version, title: form.title.trim(), releaseDate: form.releaseDate.trim() || null, description: form.description.trim() || null, artistCredits: form.credits.map((credit, index) => ({ artistId: credit.artistId, role: credit.role, sortOrder: index })) }); }, onSuccess: async () => { editorOpen.value = false; ui.notify("success", "专辑信息已更新"); await refresh(); }, onError: (error) => { actionError.value = error instanceof Error ? error.message : "专辑保存失败"; } });
async function openSelectedMerge(): Promise<void> {
  if (!selected.value) return;
  selectedDuplicateLoading.value = true;
  try {
    const group = await musicAdmin.getCompleteAlbumDuplicateGroup(selected.value.id);
    if (!group) {
      ui.notify("info", "当前没有可合并的同名专辑");
      return;
    }
    mergeCandidates.value = group.albums;
    mergePreferredId.value = selected.value.id;
    mergeFromEditor.value = true;
    mergeOpen.value = true;
  } catch (error) {
    ui.notify("error", error instanceof Error ? error.message : "无法读取同名专辑");
  } finally {
    selectedDuplicateLoading.value = false;
  }
}
async function openGroupMerge(group: AlbumDuplicateGroup): Promise<void> {
  const albumId = group.albums[0]?.id;
  if (!albumId) return;
  groupMergeLoadingKey.value = group.key;
  try {
    const complete = await musicAdmin.getCompleteAlbumDuplicateGroup(albumId);
    if (!complete) {
      ui.notify("info", "该同名专辑组已不存在，请刷新后重试");
      return;
    }
    mergeCandidates.value = complete.albums;
    mergePreferredId.value = albumId;
    mergeFromEditor.value = false;
    mergeOpen.value = true;
  } catch (error) {
    ui.notify("error", error instanceof Error ? error.message : "无法完整加载同名专辑组");
  } finally {
    groupMergeLoadingKey.value = undefined;
  }
}
async function merged(): Promise<void> {
  duplicatesOpen.value = false;
  if (mergeFromEditor.value) editorOpen.value = false;
  await invalidateAdminMusicQueries();
}
</script>

<template>
  <CollectionWorkspace
    :busy="query.isFetching.value"
    :refreshing="query.isFetching.value && !query.isPending.value"
  >
    <template #header>
      <PageHeader title="专辑" description="维护专辑标题、艺术家署名、发行日期与简介。"><template #eyebrow>音乐资料库</template><template #actions><AppButton :loading="query.isFetching.value" @click="query.refetch()"><template #icon><RefreshCw :size="16" /></template>刷新</AppButton></template></PageHeader>
    </template>
    <template #toolbar>
      <nav class="flex gap-1 overflow-x-auto rounded-[8px] bg-[var(--surface-muted)] p-1 sm:w-max"><RouterLink class="rounded-[6px] px-4 py-2 text-sm font-semibold text-[var(--muted)]" to="/music/tracks">曲目</RouterLink><RouterLink class="rounded-[6px] bg-[var(--surface-solid)] px-4 py-2 text-sm font-bold text-[var(--primary)]" to="/music/albums">专辑</RouterLink><RouterLink class="rounded-[6px] px-4 py-2 text-sm font-semibold text-[var(--muted)]" to="/music/artists">艺术家</RouterLink></nav>
      <section v-if="duplicateSummaryQuery.data.value?.duplicateAlbumCount" class="flex flex-col gap-3 rounded-[10px] border border-amber-500/30 bg-amber-500/10 p-4 sm:flex-row sm:items-center"><AlertTriangle :size="20" class="shrink-0 text-amber-500" /><div class="flex-1"><p class="font-bold">当前有 {{ duplicateSummaryQuery.data.value.groupCount }} 组同名专辑，是否合并？</p><p class="mt-1 text-xs text-[var(--muted)]">共 {{ duplicateSummaryQuery.data.value.duplicateAlbumCount }} 个可合并专辑；只按规范化后的专辑名称分组，不限制艺术家。</p></div><AppButton @click="duplicatesOpen = true"><template #icon><GitMerge :size="16" /></template>选择并合并</AppButton></section>
    </template>
    <template #filters>
      <div class="border-b border-[var(--border)] p-4"><div class="relative"><Search :size="16" class="absolute left-3.5 top-1/2 -translate-y-1/2 text-[var(--muted)]" /><input v-model="search" class="ui-input !pl-10" type="search" placeholder="搜索专辑或艺术家" /></div></div>
    </template>
    <StatePanel v-if="query.isPending.value" state="loading" fill />
    <StatePanel v-else-if="query.isError.value" state="error" fill @retry="query.refetch()" />
    <StatePanel v-else-if="!query.data.value?.items.length" state="empty" fill title="没有符合条件的专辑" />
    <template v-else>
      <VirtualGrid
        :items="query.data.value.items"
        :item-height="132"
        :min-item-width="280"
        :gap="1"
        :overscan="6"
        fill
        :row-key="albumKey"
      >
        <template #default="{ item: album }">
          <article class="group media-tile flex h-full cursor-pointer gap-4 bg-[var(--surface-solid)] p-4 hover:bg-[var(--surface-muted)]" role="link" tabindex="0" @click="openAlbum(album)" @keydown.enter.self="openAlbum(album)" @keydown.space.prevent.self="openAlbum(album)"><span class="grid h-20 w-20 shrink-0 place-items-center overflow-hidden rounded-[8px] bg-[var(--surface-muted)]"><img v-if="album.artwork" :src="artworkThumbnailUrl(album.artwork.url, 256)" :alt="`${album.title} 封面`" class="media-artwork h-full w-full object-cover" width="80" height="80" loading="lazy" decoding="async" /><AlbumIcon v-else :size="24" /></span><div class="min-w-0 flex-1"><div class="flex items-start justify-between"><div class="min-w-0"><h3 class="truncate font-bold">{{ album.title }}</h3><p class="mt-1 truncate text-xs text-[var(--muted)]">{{ album.artistCredits.map((credit) => credit.artist.name).join('、') || '未知艺术家' }}</p></div><button class="btn btn-ghost btn-icon" type="button" aria-label="编辑专辑" @click.stop="edit(album)"><Pencil :size="15" /></button></div><div class="mt-4 flex items-center justify-end"><span class="text-xs text-[var(--muted)]">{{ album.trackCount }} 首</span></div></div></article>
        </template>
      </VirtualGrid>
      <AppPagination :page="page" :page-size="pageSize" :total="query.data.value.total" :total-pages="query.data.value.totalPages" @change="changePage" @page-size-change="changePageSize" />
    </template>
    <template #dialogs>
      <BaseDialog v-model="editorOpen" title="编辑专辑" :description="selected ? `更新于 ${formatDate(selected.updatedAt)}` : ''" width="lg" :prevent-close="saveMutation.isPending.value"><div v-if="selected" class="grid gap-6 sm:grid-cols-[120px_1fr]"><ArtworkUploadField :target-id="selected.id" purpose="ALBUM_ARTWORK" :image-url="selected.artwork?.url" alt="专辑封面" @completed="artworkUploaded"><AlbumIcon :size="30" /></ArtworkUploadField><div class="space-y-5"><div><label class="ui-label">专辑标题</label><input v-model="form.title" class="ui-input" /></div><div><label class="ui-label">发行日期</label><input v-model="form.releaseDate" class="ui-input" type="date" /></div><div><label class="ui-label">艺术家署名</label><div class="space-y-2"><div v-for="credit in form.credits" :key="credit.key" class="flex items-center gap-2 rounded-[8px] bg-[var(--surface-muted)] p-2"><span class="min-w-0 flex-1 truncate font-semibold">{{ credit.name }}</span><select v-model="credit.role" class="ui-select !w-40"><option value="PRIMARY">主要艺术家</option><option value="FEATURED">合作艺术家</option><option value="COMPOSER">作曲</option><option value="LYRICIST">作词</option><option value="PRODUCER">制作人</option></select></div></div></div><div><label class="ui-label">专辑简介</label><textarea v-model="form.description" class="ui-textarea" /></div></div></div><p v-if="actionError" class="mt-5 rounded-[8px] bg-rose-500/10 p-3 text-sm text-[var(--danger)]">{{ actionError }}</p><template #footer><AppButton :loading="selectedDuplicateLoading" :disabled="saveMutation.isPending.value" @click="openSelectedMerge"><template #icon><GitMerge :size="15" /></template>合并同名专辑</AppButton><span class="flex-1" /><AppButton :disabled="saveMutation.isPending.value" @click="editorOpen = false">取消</AppButton><AppButton variant="primary" :loading="saveMutation.isPending.value" @click="saveMutation.mutate()">保存专辑</AppButton></template></BaseDialog>
      <BaseDialog v-model="duplicatesOpen" title="同名专辑" :description="duplicatesQuery.data.value ? `${duplicatesQuery.data.value.groupCount} 组同名专辑` : ''" width="2xl">
        <StatePanel v-if="duplicatesQuery.isPending.value" state="loading" compact />
        <StatePanel v-else-if="duplicatesQuery.isError.value" state="error" compact @retry="duplicatesQuery.refetch()" />
        <StatePanel v-else-if="!duplicatesQuery.data.value?.groups.length" state="empty" compact title="暂无同名专辑" />
        <template v-else>
          <div class="space-y-4"><article v-for="group in duplicatesQuery.data.value.groups" :key="group.key" class="rounded-[8px] border border-[var(--border)] p-4"><div class="flex flex-col gap-3 sm:flex-row sm:items-start"><div class="min-w-0 flex-1"><h3 class="font-bold">{{ group.title }}</h3><p class="mt-1 text-xs text-[var(--muted)]">涉及艺术家：{{ group.primaryArtists.map((artist) => artist.name).join('、') || '无主要艺术家' }}</p><p v-if="group.albumTotal > group.albums.length" class="mt-1 text-xs text-[var(--muted)]">当前展示 {{ group.albums.length }} / {{ group.albumTotal }} 张；打开合并时会按页加载完整候选。</p></div><AppButton :loading="groupMergeLoadingKey === group.key" @click="openGroupMerge(group)"><template #icon><GitMerge :size="15" /></template>选择并合并</AppButton></div><div class="mt-3 grid gap-2 md:grid-cols-2"><div v-for="album in group.albums" :key="album.id" class="rounded-[8px] bg-[var(--surface-muted)] p-3"><p class="truncate font-semibold">{{ album.title }}</p><p class="mt-1 truncate text-xs text-[var(--muted)]">{{ album.artistCredits.map((credit) => credit.artist.name).join('、') || '无艺术家' }}</p><p class="mt-1 text-xs text-[var(--muted)]">{{ album.trackCount }} 首 · 创建于 {{ formatDate(album.createdAt) }} · {{ album.id.slice(0, 8) }}</p></div></div></article></div>
          <AppPagination v-if="duplicatesQuery.data.value.total" :page="duplicatePage" :page-size="duplicatePageSize" :total="duplicatesQuery.data.value.total" :total-pages="duplicatesQuery.data.value.totalPages" @change="changeDuplicatePage" @page-size-change="changeDuplicatePageSize" />
        </template>
        <template #footer><AppButton @click="duplicatesOpen = false">关闭</AppButton></template>
      </BaseDialog>
      <AlbumMergeDialog v-model="mergeOpen" :albums="mergeCandidates" :preferred-album-id="mergePreferredId" @merged="merged" />
    </template>
  </CollectionWorkspace>
</template>
