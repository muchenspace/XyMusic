<script setup lang="ts">
import { computed } from "vue";
import { storeToRefs } from "pinia";
import type { PlayerBackdrop } from "../composables/usePlaybackBackdrop";
import { useJournalStore } from "../stores/journalStore";
import { timestamp } from "../utils/memories";
import AlbumBackdropLayers from "./ui/AlbumBackdropLayers.vue";
import AppDialog from "./ui/AppDialog.vue";

const props = defineProps<{ backdrop?: PlayerBackdrop; windowBackdrop?: PlayerBackdrop }>();
const journal = useJournalStore();
const { draft } = storeToRefs(journal);
const editorBackdrop = computed(() => draft.value?.source === "player" ? props.backdrop : props.windowBackdrop);
</script>

<template>
  <AppDialog v-if="draft" :key="draft.note.id" open class="journal-dialog"
    :title="draft.note.version ? '编辑手账' : '写音乐手账'"
    :description="draft.note.track?.title ?? draft.note.trackTitle"
    :class="{ 'has-album-backdrop': editorBackdrop }" :dismissible="!draft.busy"
    @keydown.esc.stop @close="journal.draft = null">
    <template #background>
      <AlbumBackdropLayers v-if="editorBackdrop" :backdrop-style="editorBackdrop.style" :drift="editorBackdrop.drift" />
      <span v-else class="journal-surface" aria-hidden="true"></span>
    </template>
    <form class="dialog-form" id="journal-form" @submit.prevent="journal.save">
      <label class="field-group"><span>仅自己可见 · {{ draft.text.length }} / 2000</span>
        <textarea v-model="draft.text" rows="6" maxlength="2000" placeholder="听到这里，你想起了什么？" :readonly="draft.busy" required autofocus />
      </label>
      <label v-if="draft.note.positionMs !== null" class="anchor"><input v-model="draft.attach" :disabled="draft.busy" type="checkbox" /> 记住 {{ timestamp(draft.note.positionMs) }} 这个时间点</label>
      <p v-if="draft.error" class="dialog-error" role="alert">{{ draft.error }}</p>
    </form>
    <template #actions>
      <button class="secondary-button" :disabled="draft.busy" @click="journal.draft = null">取消</button>
      <button class="primary-button" type="submit" form="journal-form" :disabled="draft.busy || !draft.text.trim()">{{ draft.busy ? "正在保存…" : "保存" }}</button>
    </template>
  </AppDialog>
</template>

<style scoped>
.anchor { display: flex; gap: 8px; align-items: center; color: var(--text-secondary); }
.anchor input { width: 16px; height: 16px; margin: 0; }
</style>
