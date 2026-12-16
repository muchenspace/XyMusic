<script setup lang="ts">
import { computed } from "vue";
import { Monitor, Play, Smartphone, X } from "@lucide/vue";
import type { PlaybackSnapshot } from "../../application/ports/PlaybackSnapshotRepository";

const props = defineProps<{ snapshot: PlaybackSnapshot }>();
defineEmits<{ accept: []; dismiss: [] }>();
const device = computed(() => ({ ANDROID: "手机端", WINDOWS: "电脑端", WEB: "网页端" })[props.snapshot.sourcePlatform]);
const track = computed(() => props.snapshot.tracks[props.snapshot.currentIndex]);
const position = computed(() => {
  const seconds = Math.floor(props.snapshot.positionMs / 1_000);
  return `${String(Math.floor(seconds / 60)).padStart(2, "0")}:${String(seconds % 60).padStart(2, "0")}`;
});
</script>

<template>
  <aside v-if="track" class="handoff-capsule" aria-label="跨设备续播" aria-live="polite">
    <button class="handoff-resume" type="button" @click="$emit('accept')">
      <component :is="snapshot.sourcePlatform === 'ANDROID' ? Smartphone : Monitor" :size="20" aria-hidden="true" />
      <span class="handoff-copy">
        <small>上次在{{ device }}播放 · {{ position }}</small>
        <strong :title="track.title">{{ track.title }}</strong>
      </span>
      <span class="handoff-action"><Play :size="13" fill="currentColor" aria-hidden="true" />继续播放</span>
    </button>
    <button class="handoff-close" type="button" aria-label="忽略本次续播" @click="$emit('dismiss')">
      <X :size="16" aria-hidden="true" />
    </button>
  </aside>
</template>

<style scoped>
.handoff-capsule {
  position: fixed;
  z-index: 320;
  top: calc(var(--titlebar-height) + 12px);
  left: 50%;
  transform: translateX(-50%);
  display: flex;
  align-items: center;
  width: min(404px, calc(100vw - 24px));
  padding: 6px 10px 6px 6px;
  border: 1px solid var(--glass-edge);
  border-radius: var(--radius-full);
  background: var(--glass-panel);
  color: var(--text);
  box-shadow: var(--shadow-md);
  backdrop-filter: blur(28px) saturate(135%);
}
button { border: 0; border-radius: var(--radius-full); color: inherit; background: transparent; cursor: pointer; }
button:hover { background: var(--surface-hover); }
.handoff-resume { flex: 1; display: grid; grid-template-columns: auto minmax(0, 1fr) auto; min-width: 0; align-items: center; gap: 12px; text-align: left; padding: 4px 8px 4px 12px; }
.handoff-copy { display: grid; gap: 2px; font-size: 14px; }
.handoff-copy > * { text-overflow: ellipsis; overflow: hidden; white-space: nowrap; }
small { color: var(--text-secondary); font-size: 12px; font-variant-numeric: tabular-nums; }
.handoff-action { display: flex; gap: 5px; align-items: center; padding: 8px 12px; border-radius: var(--radius-full); background: var(--accent); color: var(--accent-contrast); font-size: 13px; font-weight: 600; }
.handoff-close { display: grid; place-items: center; width: 30px; height: 30px; color: var(--text-secondary); }
</style>
