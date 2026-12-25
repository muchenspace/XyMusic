<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";

const emit = defineEmits<{ prepared: [] }>();
const painting = ref(false);
let idle: number | undefined;
let frame: number | undefined;

function cancel(): void {
  if (idle !== undefined) window.cancelIdleCallback(idle);
  if (frame !== undefined) window.cancelAnimationFrame(frame);
  idle = undefined;
  frame = undefined;
  painting.value = false;
}

function finish(): void {
  frame = undefined;
  painting.value = false;
  emit("prepared");
}

function schedule(): void {
  if (document.hidden) {
    cancel();
    return;
  }
  if (idle !== undefined || frame !== undefined) return;
  idle = window.requestIdleCallback(() => {
    idle = undefined;
    painting.value = true;
    // Keep the sample for a paint opportunity, then release its compositor layers.
    frame = window.requestAnimationFrame(() => {
      frame = window.requestAnimationFrame(finish);
    });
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
  <span v-if="painting" class="playback-effects-warmup album-backdrop-layer" aria-hidden="true"></span>
</template>
