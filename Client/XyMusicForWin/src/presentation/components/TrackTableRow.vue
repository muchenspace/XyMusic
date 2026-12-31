<script lang="ts">
const dateFormat = new Intl.DateTimeFormat("zh-CN", { year: "numeric", month: "2-digit", day: "2-digit" });
function formatDate(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "未知" : dateFormat.format(date);
}
</script>

<script setup lang="ts">
import { ArrowDown, ArrowUp, GripVertical, Heart, ListPlus, Trash2 } from "@lucide/vue";
import type { PlaylistEntry, Track } from "../../domain/music";
import { formatDurationSeconds } from "../../shared/formatTime";
import ArtworkImage from "./ui/ArtworkImage.vue";
import TrackLabel from "./ui/TrackLabel.vue";

defineProps<{
  track: Track;
  entry?: PlaylistEntry;
  index: number;
  current: boolean;
  isPlaying: boolean;
  liked: boolean;
  selected: boolean;
  last: boolean;
  busy: boolean;
  reorderDisabled: boolean;
  dragging: boolean;
  settling: boolean;
  dragOver: boolean;
}>();

const emit = defineEmits<{
  activate: [];
  navigate: [event: KeyboardEvent, index: number];
  select: [entryId: string, checked: boolean];
  move: [entryId: string, direction: -1 | 1];
  remove: [entryId: string];
  favorite: [track: Track];
  add: [track: Track];
  dragStart: [event: PointerEvent, entryId: string, index: number];
  dragMove: [event: PointerEvent];
  dragEnd: [event: PointerEvent];
  dragCancel: [event: PointerEvent];
  captureLost: [event: PointerEvent];
}>();

function handleRowClick(event: MouseEvent): void {
  const target = event.target;
  if (target instanceof Element && target.closest("button, input, select, textarea, a, [contenteditable='true']")) return;
  emit("activate");
}
</script>

<template>
  <div
    class="track-row"
    :class="{ current, dragging, settling, 'drag-over': dragOver }"
    role="row"
    :aria-rowindex="index + 2"
    :aria-current="current ? 'true' : undefined"
    :aria-grabbed="dragging || undefined"
    :data-entry-id="entry?.id"
    tabindex="0"
    @click="handleRowClick"
    @keydown.self="emit('navigate', $event, index)"
    @keydown.enter.self="emit('activate')"
  >
    <span class="track-index" role="cell">
      <input v-if="entry" type="checkbox" :checked="selected" :disabled="busy" :aria-label="`选择《${track.title}》`" @click.stop @change="emit('select', entry.id, ($event.target as HTMLInputElement).checked)" />
      <span v-else aria-hidden="true">{{ String(index + 1).padStart(2, "0") }}</span>
    </span>
    <span class="track-title" role="cell">
      <ArtworkImage :src="track.coverUrl" :alt="`${track.title}封面`" kind="track" />
      <TrackLabel :track="track" :current="current" :playing="isPlaying" />
    </span>
    <span class="track-album" role="cell" :title="track.album">{{ track.album || "未知专辑" }}</span>
    <time role="cell" :datetime="track.publishedAt">{{ formatDate(track.publishedAt) }}</time>
    <span role="cell">{{ formatDurationSeconds(track.duration) }}</span>
    <span class="track-actions" role="cell">
      <template v-if="entry">
        <button type="button" :disabled="busy || reorderDisabled || index === 0" :title="reorderDisabled ? '加载完整歌单后可排序' : `上移《${track.title}》`" @click.stop="emit('move', entry.id, -1)"><ArrowUp :size="16" /></button>
        <button type="button" :disabled="busy || reorderDisabled || last" :title="reorderDisabled ? '加载完整歌单后可排序' : `下移《${track.title}》`" @click.stop="emit('move', entry.id, 1)"><ArrowDown :size="16" /></button>
        <button type="button" class="danger-action" :disabled="busy" :title="`从歌单移除《${track.title}》`" @click.stop="emit('remove', entry.id)"><Trash2 :size="16" /></button>
        <button type="button" class="drag-handle" :disabled="busy || reorderDisabled" :title="reorderDisabled ? '加载完整歌单后可排序' : `拖动《${track.title}》排序`" @click.stop.prevent @pointerdown.stop.prevent="emit('dragStart', $event, entry.id, index)" @pointermove.stop.prevent="emit('dragMove', $event)" @pointerup.stop.prevent="emit('dragEnd', $event)" @pointercancel.stop.prevent="emit('dragCancel', $event)" @lostpointercapture.stop="emit('captureLost', $event)"><GripVertical :size="17" /></button>
      </template>
      <template v-else>
        <button type="button" :class="{ liked }" :title="liked ? `取消收藏《${track.title}》` : `收藏《${track.title}》`" :aria-pressed="liked" @click.stop="emit('favorite', track)"><Heart :key="track.id" :size="17" class="favorite-mark" fill="currentColor" /></button>
        <button type="button" :title="`添加《${track.title}》到歌单`" @click.stop="emit('add', track)"><ListPlus :size="17" /></button>
      </template>
    </span>
  </div>
</template>
