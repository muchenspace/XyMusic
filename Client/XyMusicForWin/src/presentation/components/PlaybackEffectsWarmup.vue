<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";

const emit = defineEmits<{ prepared: [] }>();
const painting = ref(false);
let frame: number | undefined;

function cancel(): void {
  if (frame !== undefined) window.cancelAnimationFrame(frame);
  frame = undefined;
  painting.value = false;
}

function finish(): void {
  frame = undefined;
  painting.value = false;
  emit("prepared");
}

function paint(): void {
  painting.value = true;
  // Allow the raster and the following composited frame to use the sample.
  frame = window.requestAnimationFrame(() => {
    frame = window.requestAnimationFrame(finish);
  });
}

function schedule(): void {
  if (document.hidden) {
    cancel();
    return;
  }
  if (frame !== undefined) return;
  // Give the dock its first paint, without waiting for its entrance to end.
  frame = window.requestAnimationFrame(() => {
    frame = window.requestAnimationFrame(paint);
  });
}

onMounted(() => {
  document.addEventListener("visibilitychange", schedule);
  schedule();
});
onBeforeUnmount(() => {
  document.removeEventListener("visibilitychange", schedule);
  cancel();
});
</script>

<template>
  <span v-if="painting" class="playback-effects-warmup album-backdrop-layer" aria-hidden="true">
    <span class="playback-effects-panel"><span class="lyrics-scroll-frame"></span></span>
  </span>
</template>
