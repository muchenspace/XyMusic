<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { usePlayerStore } from "../stores/playerStore";

const props = withDefaults(defineProps<{
  fallbackDuration?: number;
  showTimes?: boolean;
}>(), {
  fallbackDuration: 0,
  showTimes: false,
});

const player = usePlayerStore();
const duration = computed(() => {
  const seconds = player.duration || props.fallbackDuration;
  return Number.isFinite(seconds) && seconds > 0 ? seconds : 0;
});
const draftProgress = ref<number | null>(null);
const visible = ref(!document.hidden);
const displayedProgress = computed<number>((previous) => visible.value
  ? draftProgress.value ?? clampProgress(player.progress)
  : previous ?? 0);
const wholeSeconds = computed(() => Math.floor(duration.value * displayedProgress.value / 100));
const elapsedLabel = computed(() => formatTime(wholeSeconds.value));
const durationLabel = computed(() => formatTime(duration.value));
const input = ref<HTMLInputElement | null>(null);
const fill = ref<HTMLElement | null>(null);
const thumb = ref<HTMLElement | null>(null);
const staticMotion = window.matchMedia("(prefers-reduced-motion: reduce), (forced-colors: active)");
const forcedColors = window.matchMedia("(forced-colors: active)");
const MAX_DRIFT_MS = 80;
const SAMPLE_TIMEOUT_MS = 260;
let motion: { fill: Animation; thumb: Animation; durationMs: number } | null = null;
let sampleTimer: number | null = null;
let lastSampleAt = 0;

function stopMotion(): void {
  if (sampleTimer !== null) window.clearTimeout(sampleTimer);
  sampleTimer = null;
  motion?.fill.cancel();
  motion?.thumb.cancel();
  motion = null;
}

function paintSample(): void {
  stopMotion();
  const percent = displayedProgress.value;
  if (fill.value) fill.value.style.transform = `scaleX(${percent / 100})`;
  if (thumb.value) thumb.value.style.transform = `translateX(${percent}%)`;
}

// A stalled audio element can stop publishing samples before a pause notification.
function checkSamples(): void {
  sampleTimer = null;
  const remaining = SAMPLE_TIMEOUT_MS - (performance.now() - lastSampleAt);
  if (remaining <= 0) paintSample();
  else sampleTimer = window.setTimeout(checkSamples, Math.ceil(remaining));
}

function syncMotion(): void {
  if (!visible.value) {
    stopMotion();
    return;
  }
  const percent = displayedProgress.value;
  if (input.value) {
    input.value.value = String(percent);
    if (forcedColors.matches) input.value.style.setProperty("--range-progress", `${percent}%`);
  }
  const durationMs = duration.value * 1_000;
  if (!fill.value || !thumb.value || !player.isPlaying || player.loading
    || staticMotion.matches || !durationMs || draftProgress.value !== null || percent >= 100) {
    paintSample();
    return;
  }
  const targetMs = durationMs * percent / 100;
  // Both compositor animations follow the same audio anchor. Routine progress
  // samples only check drift, keeping Vue off the display's frame clock.
  if (!motion || motion.durationMs !== durationMs) {
    stopMotion();
    const options: KeyframeAnimationOptions = { duration: durationMs, easing: "linear", fill: "both" };
    motion = {
      durationMs,
      fill: fill.value.animate({ transform: ["scaleX(0)", "scaleX(1)"] }, options),
      thumb: thumb.value.animate({ transform: ["translateX(0%)", "translateX(100%)"] }, options),
    };
    motion.fill.currentTime = motion.thumb.currentTime = targetMs;
  } else if (Math.abs(Number(motion.fill.currentTime) - targetMs) > MAX_DRIFT_MS) {
    motion.fill.currentTime = motion.thumb.currentTime = targetMs;
  }
  lastSampleAt = performance.now();
  if (sampleTimer === null) sampleTimer = window.setTimeout(checkSamples, SAMPLE_TIMEOUT_MS);
}

function syncVisibility(): void {
  visible.value = !document.hidden;
}

const playbackBoundary = [
  () => player.currentTrack?.id,
  () => player.currentIndex,
  () => player.positionDiscontinuityVersion,
] as const;
watch(playbackBoundary, () => {
  draftProgress.value = null;
  stopMotion();
});
watch([...playbackBoundary, visible, displayedProgress, duration, draftProgress, () => player.isPlaying, () => player.loading],
  syncMotion, { flush: "post" });
onMounted(() => {
  document.addEventListener("visibilitychange", syncVisibility);
  staticMotion.addEventListener("change", syncMotion);
  forcedColors.addEventListener("change", syncMotion);
  syncMotion();
});
onBeforeUnmount(() => {
  document.removeEventListener("visibilitychange", syncVisibility);
  staticMotion.removeEventListener("change", syncMotion);
  forcedColors.removeEventListener("change", syncMotion);
  stopMotion();
});

function formatTime(seconds: number): string {
  const value = Number.isFinite(seconds) && seconds > 0 ? seconds : 0;
  return `${Math.floor(value / 60)}:${String(Math.floor(value % 60)).padStart(2, "0")}`;
}

function previewProgress(event: Event): void {
  draftProgress.value = clampProgress(Number((event.target as HTMLInputElement).value));
}

function commitProgress(event: Event): void {
  if (draftProgress.value === null) return;
  const value = clampProgress(Number((event.target as HTMLInputElement).value));
  draftProgress.value = null;
  player.seek(value);
}

function clampProgress(value: number): number {
  return Number.isFinite(value) ? Math.max(0, Math.min(100, value)) : 0;
}
</script>

<template>
  <div :class="showTimes ? 'progress-row' : 'compact-progress'">
    <span v-if="showTimes">{{ elapsedLabel }}</span>
    <div class="seek-control">
      <input
        ref="input"
        type="range"
        min="0"
        max="100"
        step="0.1"
        aria-label="播放进度"
        :aria-valuetext="`${elapsedLabel} / ${durationLabel}`"
        @input="previewProgress"
        @change="commitProgress"
        @pointercancel="draftProgress = null"
        @blur="draftProgress = null"
      />
      <div class="seek-track" aria-hidden="true"><div ref="fill" class="seek-fill"></div></div>
      <div ref="thumb" class="seek-thumb" aria-hidden="true"></div>
    </div>
    <span v-if="showTimes">{{ durationLabel }}</span>
  </div>
</template>

<style scoped>
.seek-control {
  --knob: 10px;
  --rail: 3px;
  --edge: 1px;
  position: relative;
  display: grid;
  min-width: 0;
  align-items: center;
}
.compact-progress .seek-control { --knob: 10px; --rail: 2px; }
.seek-control input { opacity: 0; }
.seek-track, .seek-thumb { position: absolute; left: 0; pointer-events: none; }
.seek-track {
  width: 100%;
  height: var(--rail);
  overflow: hidden;
  border-radius: 99px;
  background: var(--control-track);
}
.seek-fill { height: 100%; transform-origin: left; transform: scaleX(0); background: var(--accent); }
.seek-thumb { width: calc(100% - var(--knob)); height: var(--knob); }
.seek-thumb::before {
  content: "";
  display: block;
  width: var(--knob);
  height: var(--knob);
  border: var(--edge) solid var(--surface-solid);
  border-radius: 50%;
  background: var(--accent);
  box-shadow: 0 0 0 1px var(--line-strong);
  transition: transform var(--motion-fast) var(--ease-emphasized), opacity var(--motion-fast), box-shadow var(--motion-fast);
}
@media (hover: hover) {
  input:not(:hover, :focus-visible, :active) ~ .seek-thumb::before { opacity: 0; }
}
input:is(:hover, :focus-visible) ~ .seek-thumb::before { transform: scale(1.08); }
input:focus-visible ~ .seek-thumb::before { box-shadow: 0 0 0 3px var(--accent-soft), var(--control-shadow); }
input:active ~ .seek-thumb::before { transform: scale(1.18); }
@media (forced-colors: active) {
  .seek-control input { opacity: 1; }
  .seek-track, .seek-thumb { display: none; }
}
</style>
