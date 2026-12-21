<script lang="ts">
const numberFormat = new Intl.NumberFormat();
</script>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";

const props = withDefaults(defineProps<{
  value: number;
  duration?: number;
}>(), { duration: 360 });

let displayed = normalize(props.value);
const visibleNumber = ref(Math.round(displayed));
let frame: number | undefined;

const formatted = computed(() => numberFormat.format(visibleNumber.value));

watch(() => props.value, (value) => animateTo(normalize(value)));
onBeforeUnmount(cancelAnimation);

function normalize(value: number): number {
  return Number.isFinite(value) ? value : 0;
}

function cancelAnimation(): void {
  if (frame === undefined) return;
  window.cancelAnimationFrame(frame);
  frame = undefined;
}

function prefersReducedMotion(): boolean {
  return typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

function animateTo(target: number): void {
  cancelAnimation();
  const startValue = displayed;
  const distance = target - startValue;
  const duration = props.duration;
  if (!distance || duration <= 0 || prefersReducedMotion()) {
    display(target);
    return;
  }

  const startedAt = performance.now();
  const tick = (now: number): void => {
    const progress = Math.min(1, Math.max(0, (now - startedAt) / duration));
    const eased = 1 - Math.pow(1 - progress, 3);
    display(progress === 1 ? target : startValue + distance * eased);
    if (progress < 1) frame = window.requestAnimationFrame(tick);
    else frame = undefined;
  };
  frame = window.requestAnimationFrame(tick);
}

function display(value: number): void {
  displayed = value;
  visibleNumber.value = Math.round(value);
}
</script>

<template>
  <span>{{ formatted }}</span>
</template>
