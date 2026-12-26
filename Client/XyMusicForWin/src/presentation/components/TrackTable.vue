<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from "vue";
import { ArrowDown, ArrowUp, Clock3, GripVertical, Heart, ListPlus, Trash2 } from "@lucide/vue";
import type { PlaylistEntry, Track } from "../../domain/music";
import { formatDurationSeconds } from "../../shared/formatTime";
import { useVirtualRows } from "../composables/useVirtualRows";
import ArtworkImage from "./ui/ArtworkImage.vue";
import EmptyState from "./ui/EmptyState.vue";
import TrackLabel from "./ui/TrackLabel.vue";

const props = withDefaults(defineProps<{
  tracks: Track[];
  currentId?: string;
  isPlaying?: boolean;
  entries?: PlaylistEntry[];
  currentEntryId?: string;
  title?: string;
  emptyTitle?: string;
  emptyDescription?: string;
  busy?: boolean;
  reorderDisabled?: boolean;
}>(), {
  emptyTitle: "暂无歌曲",
  emptyDescription: "这里还没有可显示的歌曲。",
  busy: false,
  reorderDisabled: false,
});

const emit = defineEmits<{
  play: [track: Track, index: number];
  toggle: [];
  favorite: [track: Track];
  add: [track: Track];
  remove: [entryId: string];
  removeSelected: [entryIds: string[]];
  move: [entryId: string, direction: -1 | 1];
  reorder: [orderedEntryIds: string[]];
}>();

interface RenderedTrack {
  track: Track;
  index: number;
  entry?: PlaylistEntry;
  current: boolean;
  selected: boolean;
}

const rowGroup = ref<HTMLElement | null>(null);
const selectedEntryIds = ref<string[]>([]);
const draggedEntryId = ref<string | null>(null);
const dragOverEntryId = ref<string | null>(null);
const dragPreview = shallowRef<{ from: number; to: number } | null>(null);
const dragSettling = ref(false);
let dragPointerId: number | null = null;
let dragHandle: HTMLElement | null = null;
let dragRowElement: HTMLElement | null = null;
let dragOffsetValue = 0;
let dragLastClientY = 0;
const rowHeight = 64;
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
let dragOffsetFrame: number | null = null;
let dragSettleFrame: number | undefined;
let dragSettleTimer: number | undefined;
let pendingDragY: number | null = null;
const moveAnimations = new Map<string, Animation>();
const trackCount = computed(() => props.tracks.length);
const playlistMode = computed(() => Boolean(props.entries));
const allSelected = computed(() => Boolean(props.entries?.length) && selectedEntryIds.value.length === props.entries?.length);
const selectedEntrySet = computed(() => new Set(selectedEntryIds.value));
// For playback from another view, mark just the first match. Only an exact
// queue entry can toggle playback without switching to this playlist.
const markedEntryId = computed(() => {
  if (props.currentEntryId || !props.currentId) return props.currentEntryId;
  return props.entries?.find(entry => entry.track.id === props.currentId)?.id;
});

// Resolve only the visible slice of a single move. The full ID order is needed on release.
function sourceIndexAt(index: number): number {
  const preview = dragPreview.value;
  if (!preview) return index;
  const { from, to } = preview;
  if (index === to) return from;
  if (from <= index && index < to) return index + 1;
  if (to < index && index <= from) return index - 1;
  return index;
}

// Bound the first 50-track page as well as subsequent pages.
const virtualRows = useVirtualRows(trackCount, rowGroup, { rowHeight, threshold: 36, overscan: 5 });
const renderedTracks = computed<RenderedTrack[]>(() => {
  const rows: RenderedTrack[] = [];
  const end = Math.min(virtualRows.end.value, props.tracks.length);
  for (let index = virtualRows.start.value; index < end; index++) {
    const source = sourceIndexAt(index);
    const track = props.tracks[source]!;
    const entry = props.entries?.[source];
    rows.push({
      track, index, entry,
      current: entry ? markedEntryId.value === entry.id : props.currentId === track.id,
      selected: entry ? selectedEntrySet.value.has(entry.id) : false,
    });
  }
  return rows;
});

const needsEntryOrder = computed(() => Boolean(dragPreview.value || selectedEntryIds.value.length));
watch(() => needsEntryOrder.value ? props.entries?.map((entry) => entry.id) ?? [] : null, (ids, previous) => {
  if (!ids) return;
  if (selectedEntryIds.value.length) {
    const available = new Set(ids);
    selectedEntryIds.value = selectedEntryIds.value.filter((id) => available.has(id));
  }
  if (dragPreview.value && previous && !sameOrder(ids, previous)) {
    cancelActivePointerDrag();
    dragPreview.value = null;
  }
});
watch(() => props.busy, (busy, wasBusy) => {
  if (wasBusy && !busy) dragPreview.value = null;
});
watch(renderedTracks, animateMovedRows, { flush: "post" });
onMounted(() => window.addEventListener("blur", cancelActivePointerDrag));
onBeforeUnmount(() => {
  window.removeEventListener("blur", cancelActivePointerDrag);
  removeWindowPointerListeners();
  clearDragSettleWork();
  clearDragDom();
  for (const animation of moveAnimations.values()) animation.cancel();
  moveAnimations.clear();
  document.documentElement.classList.remove("track-reordering");
});

function toggleTrack(row: RenderedTrack): void {
  const inQueue = row.entry ? props.currentEntryId === row.entry.id : row.current;
  if (inQueue) emit("toggle");
  else emit("play", row.track, row.index);
}

function handleRowClick(event: MouseEvent, row: RenderedTrack): void {
  const target = event.target;
  if (target instanceof Element && target.closest("button, input, select, textarea, a, [contenteditable='true']")) return;
  toggleTrack(row);
}

function toggleEntry(entryId: string, checked: boolean): void {
  selectedEntryIds.value = checked
    ? [...new Set([...selectedEntryIds.value, entryId])]
    : selectedEntryIds.value.filter((id) => id !== entryId);
}

function toggleAll(checked: boolean): void {
  selectedEntryIds.value = checked ? props.entries?.map((entry) => entry.id) ?? [] : [];
}

function removeSelected(): void {
  if (!props.busy && selectedEntryIds.value.length) emit("removeSelected", [...selectedEntryIds.value]);
}

function beginPointerDrag(event: PointerEvent, entryId: string, rowIndex: number): void {
  if (dragPointerId !== null || props.busy || props.reorderDisabled || !props.entries) return;
  const from = sourceIndexAt(rowIndex);
  if (props.entries[from]?.id !== entryId) return;
  if (event.pointerType === "mouse" && event.button !== 0) return;
  clearDragSettleWork();
  clearDragDom();
  draggedEntryId.value = entryId;
  dragOverEntryId.value = null;
  dragPreview.value = { from, to: from };
  dragSettling.value = false;
  dragPointerId = event.pointerId;
  dragLastClientY = event.clientY;
  const handle = event.currentTarget;
  if (handle instanceof HTMLElement) {
    dragHandle = handle;
    dragRowElement = handle.closest<HTMLElement>(".track-row");
    moveAnimations.get(entryId)?.cancel();
    moveAnimations.delete(entryId);
    dragOffsetValue = 0;
    applyDragOffset();
    handle.setPointerCapture?.(event.pointerId);
  }
  addWindowPointerListeners();
  document.documentElement.classList.add("track-reordering");
}

function movePointerDrag(event: PointerEvent): void {
  if (event.pointerId !== dragPointerId || !Number.isFinite(event.clientY)) return;
  pendingDragY = event.clientY;
  if (dragOffsetFrame !== null) return;
  const frame = window.requestAnimationFrame(() => {
    if (dragOffsetFrame !== frame) return;
    dragOffsetFrame = null;
    flushDragPosition();
    applyDragOffset();
  });
  dragOffsetFrame = frame;
}

function flushDragPosition(): void {
  const y = pendingDragY;
  pendingDragY = null;
  if (y === null) return;
  const preview = dragPreview.value;
  if (!preview || dragSettling.value || !props.entries) return;
  const deltaY = y - dragLastClientY;
  if (deltaY === 0) return;
  dragLastClientY = y;
  const offset = dragOffsetValue + deltaY;
  const threshold = rowHeight / 2;
  const steps = Math.sign(offset) * Math.floor((Math.abs(offset) + threshold) / rowHeight);
  const to = Math.max(0, Math.min(props.entries.length - 1, preview.to + steps));
  if (to !== preview.to) {
    dragOverEntryId.value = props.entries[sourceIndexAt(to)]?.id ?? null;
    dragPreview.value = { from: preview.from, to };
  }
  dragOffsetValue = Math.max(-threshold, Math.min(threshold, offset - (to - preview.to) * rowHeight));
}

function endPointerDrag(event: PointerEvent): void {
  if (event.pointerId !== dragPointerId) return;
  if (Number.isFinite(event.clientY)) pendingDragY = event.clientY;
  flushDragPosition();
  releasePointerCapture(event.pointerId);
  settlePointerDrag(true);
}

function cancelPointerDrag(event: PointerEvent): void {
  if (event.pointerId !== dragPointerId) return;
  releasePointerCapture(event.pointerId);
  settlePointerDrag(false);
}

function handleWindowPointerMove(event: PointerEvent): void {
  if (event.pointerId !== dragPointerId) return;
  event.preventDefault();
  movePointerDrag(event);
}

function handleWindowPointerUp(event: PointerEvent): void {
  if (event.pointerId !== dragPointerId) return;
  event.preventDefault();
  endPointerDrag(event);
}

function handleWindowPointerCancel(event: PointerEvent): void {
  if (event.pointerId !== dragPointerId) return;
  event.preventDefault();
  cancelPointerDrag(event);
}

function handleLostPointerCapture(event: PointerEvent): void {
  if (event.pointerId !== dragPointerId) return;
  dragHandle = null;
}

function cancelActivePointerDrag(): void {
  if (dragPointerId === null) return;
  dragPointerId = null;
  releasePointerCaptureWork();
  document.documentElement.classList.remove("track-reordering");
  settlePointerDrag(false);
}

function releasePointerCapture(pointerId: number): void {
  if (dragHandle?.hasPointerCapture?.(pointerId)) dragHandle.releasePointerCapture(pointerId);
  dragHandle = null;
  dragPointerId = null;
  removeWindowPointerListeners();
  document.documentElement.classList.remove("track-reordering");
}

function releasePointerCaptureWork(): void {
  dragHandle = null;
  removeWindowPointerListeners();
}

function addWindowPointerListeners(): void {
  removeWindowPointerListeners();
  window.addEventListener("pointermove", handleWindowPointerMove, { passive: false });
  window.addEventListener("pointerup", handleWindowPointerUp, { passive: false });
  window.addEventListener("pointercancel", handleWindowPointerCancel, { passive: false });
}

function removeWindowPointerListeners(): void {
  window.removeEventListener("pointermove", handleWindowPointerMove);
  window.removeEventListener("pointerup", handleWindowPointerUp);
  window.removeEventListener("pointercancel", handleWindowPointerCancel);
}

function settlePointerDrag(commit: boolean): void {
  const sourceEntryId = draggedEntryId.value;
  const preview = dragPreview.value;
  cancelDragOffsetFrame();
  if (!sourceEntryId || !preview) return;
  const { from, to } = preview;
  if (!commit) dragOffsetValue += (to - from) * rowHeight;
  applyDragOffset();
  if (commit && to !== from && props.entries?.[from]?.id === sourceEntryId) {
    const entries = props.entries;
    const ordered = new Array<string>(entries.length);
    for (let index = 0; index < entries.length; index++) ordered[index] = entries[sourceIndexAt(index)]!.id;
    emit("reorder", ordered);
  } else {
    dragPreview.value = null;
  }
  dragOverEntryId.value = null;
  dragSettling.value = true;
  const settleFrame = window.requestAnimationFrame(() => {
    if (dragSettleFrame !== settleFrame) return;
    dragSettleFrame = undefined;
    dragOffsetValue = 0;
    applyDragOffset();
  });
  dragSettleFrame = settleFrame;
  dragSettleTimer = window.setTimeout(() => {
    dragSettleTimer = undefined;
    if (draggedEntryId.value === sourceEntryId) draggedEntryId.value = null;
    dragSettling.value = false;
    clearDragDom();
  }, 170);
}

function applyDragOffset(): void {
  dragRowElement?.style.setProperty("--track-drag-offset-y", `${dragOffsetValue}px`);
}

function clearDragDom(): void {
  dragRowElement?.style.removeProperty("--track-drag-offset-y");
  dragRowElement = null;
  dragOffsetValue = 0;
}

function cancelDragOffsetFrame(): void {
  if (dragOffsetFrame !== null) window.cancelAnimationFrame(dragOffsetFrame);
  dragOffsetFrame = null;
  pendingDragY = null;
}

function clearDragSettleWork(): void {
  cancelDragOffsetFrame();
  if (dragSettleFrame !== undefined) window.cancelAnimationFrame(dragSettleFrame);
  if (dragSettleTimer !== undefined) window.clearTimeout(dragSettleTimer);
  dragSettleFrame = undefined;
  dragSettleTimer = undefined;
}

function rowMemo(row: RenderedTrack): unknown[] {
  return [
    row.track,
    row.entry,
    row.track.id,
    row.track.title,
    row.track.artist,
    row.track.album,
    row.track.coverUrl,
    row.track.duration,
    row.track.liked,
    row.track.publishedAt,
    row.entry?.id,
    row.index,
    row.current,
    row.current && props.isPlaying,
    row.selected,
    row.index === props.tracks.length - 1,
    props.busy,
    props.reorderDisabled,
    draggedEntryId.value === row.entry?.id,
    dragSettling.value && draggedEntryId.value === row.entry?.id,
    dragOverEntryId.value === row.entry?.id,
  ];
}

function rowKey(row: RenderedTrack): string {
  return row.entry?.id ?? row.track.id;
}

function animateMovedRows(rows: RenderedTrack[], previous: RenderedTrack[]): void {
  if (!playlistMode.value || !rowGroup.value || reducedMotion.matches) {
    if (!moveAnimations.size) return;
    for (const animation of moveAnimations.values()) animation.cancel();
    moveAnimations.clear();
    return;
  }
  if (moveAnimations.size) {
    const visibleIds = new Set(rows.map(rowKey));
    for (const [id, animation] of moveAnimations) {
      if (!visibleIds.has(id)) {
        animation.cancel();
        moveAnimations.delete(id);
      }
    }
  }
  const previousPositions = new Map(previous.map((row) => [rowKey(row), row.index]));
  const moved = rows.filter((row) => {
    const id = rowKey(row);
    const before = previousPositions.get(id);
    return before !== undefined && before !== row.index && id !== draggedEntryId.value;
  });
  if (!moved.length) return;
  const elements = new Map(Array.from(rowGroup.value.querySelectorAll<HTMLElement>("[data-entry-id]"))
    .map((element) => [element.dataset.entryId, element]));
  const plans: Array<{ id: string; element: HTMLElement; existing?: Animation; shift: number }> = [];
  for (const row of moved) {
    const id = rowKey(row);
    const element = elements.get(id);
    if (!element || typeof element.animate !== "function") continue;
    const existing = moveAnimations.get(id);
    const transform = existing && existing.playState !== "finished" ? getComputedStyle(element).transform : "";
    const currentY = transform && transform !== "none" ? new DOMMatrixReadOnly(transform).m42 : 0;
    plans.push({ id, element, existing, shift: (previousPositions.get(id)! - row.index) * rowHeight + currentY });
  }
  for (const plan of plans) {
    plan.existing?.cancel();
    const animation = plan.element.animate({ transform: [`translateY(${plan.shift}px)`, "translateY(0)"] }, {
      duration: 150, easing: "cubic-bezier(0.2, 0, 0, 1)",
    });
    moveAnimations.set(plan.id, animation);
    animation.onfinish = () => {
      if (moveAnimations.get(plan.id) === animation) moveAnimations.delete(plan.id);
    };
  }
}

function sameOrder(left: string[], right: string[]): boolean {
  return left.length === right.length && left.every((entryId, index) => entryId === right[index]);
}

const dateFormat = new Intl.DateTimeFormat("zh-CN", { year: "numeric", month: "2-digit", day: "2-digit" });
function formatDate(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "未知" : dateFormat.format(date);
}
</script>

<template>
  <section class="content-section tracks-section" :aria-label="title || '曲目'">
    <div v-if="title" class="section-heading"><h2>{{ title }}</h2></div>
    <div v-if="playlistMode && entries?.length" class="playlist-selection-toolbar">
      <label><input type="checkbox" :checked="allSelected" :disabled="busy" @change="toggleAll(($event.target as HTMLInputElement).checked)" />全选</label>
      <span>已选择 {{ selectedEntryIds.length }} 首</span>
      <button class="danger-button" type="button" :disabled="busy || !selectedEntryIds.length" @click="removeSelected"><Trash2 :size="15" />移除所选</button>
      <small>拖动行末手柄可调整顺序</small>
    </div>
    <div class="track-table" role="table" :aria-label="title || '曲目'" :aria-rowcount="tracks.length + 1" :aria-busy="busy">
      <div class="track-row track-header" role="row">
        <span role="columnheader">#</span>
        <span role="columnheader">歌曲</span>
        <span role="columnheader">专辑</span>
        <span role="columnheader">发行日期</span>
        <span role="columnheader" aria-label="时长"><Clock3 :size="15" aria-hidden="true" /></span>
        <span role="columnheader" aria-label="操作"></span>
      </div>

      <div ref="rowGroup" class="track-row-group" role="rowgroup" :data-virtualized="virtualRows.enabled.value || undefined">
        <div v-if="virtualRows.topSpacer.value" class="track-virtual-spacer" :style="{ height: `${virtualRows.topSpacer.value}px` }" aria-hidden="true"></div>
        <div
          v-for="row in renderedTracks"
          :key="rowKey(row)"
          v-memo="rowMemo(row)"
          class="track-row"
          :class="{ current: row.current, dragging: draggedEntryId === row.entry?.id, settling: dragSettling && draggedEntryId === row.entry?.id, 'drag-over': dragOverEntryId === row.entry?.id }"
          role="row"
          :aria-rowindex="row.index + 2"
          :aria-current="row.current ? 'true' : undefined"
          :aria-grabbed="draggedEntryId === row.entry?.id || undefined"
          :data-entry-id="row.entry?.id"
          tabindex="0"
          @click="handleRowClick($event, row)"
          @keydown.enter.self="toggleTrack(row)"
        >
          <span class="track-index" role="cell">
            <input v-if="row.entry" type="checkbox" :checked="row.selected" :disabled="busy" :aria-label="`选择《${row.track.title}》`" @click.stop @change="toggleEntry(row.entry.id, ($event.target as HTMLInputElement).checked)" />
            <span v-else aria-hidden="true">{{ String(row.index + 1).padStart(2, "0") }}</span>
          </span>
          <span class="track-title" role="cell">
            <ArtworkImage :src="row.track.coverUrl" :alt="`${row.track.title}封面`" kind="track" />
            <TrackLabel :track="row.track" :current="row.current" :playing="isPlaying" />
          </span>
          <span class="track-album" role="cell" :title="row.track.album">{{ row.track.album || "未知专辑" }}</span>
          <time role="cell" :datetime="row.track.publishedAt">{{ formatDate(row.track.publishedAt) }}</time>
          <span role="cell">{{ formatDurationSeconds(row.track.duration) }}</span>
          <span class="track-actions" role="cell">
            <template v-if="row.entry">
              <button type="button" :disabled="busy || reorderDisabled || row.index === 0" :title="reorderDisabled ? '加载完整歌单后可排序' : `上移《${row.track.title}》`" @click.stop="emit('move', row.entry.id, -1)"><ArrowUp :size="16" /></button>
              <button type="button" :disabled="busy || reorderDisabled || row.index === tracks.length - 1" :title="reorderDisabled ? '加载完整歌单后可排序' : `下移《${row.track.title}》`" @click.stop="emit('move', row.entry.id, 1)"><ArrowDown :size="16" /></button>
              <button type="button" class="danger-action" :disabled="busy" :title="`从歌单移除《${row.track.title}》`" @click.stop="emit('remove', row.entry.id)"><Trash2 :size="16" /></button>
              <button type="button" class="drag-handle" :disabled="busy || reorderDisabled" :title="reorderDisabled ? '加载完整歌单后可排序' : `拖动《${row.track.title}》排序`" @click.stop.prevent @pointerdown.stop.prevent="beginPointerDrag($event, row.entry.id, row.index)" @pointermove.stop.prevent="movePointerDrag" @pointerup.stop.prevent="endPointerDrag" @pointercancel.stop.prevent="cancelPointerDrag" @lostpointercapture.stop="handleLostPointerCapture"><GripVertical :size="17" /></button>
            </template>
            <template v-else>
              <button type="button" :class="{ liked: row.track.liked }" :title="row.track.liked ? `取消收藏《${row.track.title}》` : `收藏《${row.track.title}》`" :aria-pressed="row.track.liked" @click.stop="emit('favorite', row.track)"><Heart :size="17" :fill="row.track.liked ? 'currentColor' : 'none'" /></button>
              <button type="button" :title="`添加《${row.track.title}》到歌单`" @click.stop="emit('add', row.track)"><ListPlus :size="17" /></button>
            </template>
          </span>
        </div>
        <div v-if="virtualRows.bottomSpacer.value" class="track-virtual-spacer" :style="{ height: `${virtualRows.bottomSpacer.value}px` }" aria-hidden="true"></div>
      </div>

      <EmptyState v-if="!tracks.length" :title="emptyTitle" :description="emptyDescription" compact />
    </div>
  </section>
</template>
