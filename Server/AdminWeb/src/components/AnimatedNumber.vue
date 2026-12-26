<script lang="ts">
const numberFormat = new Intl.NumberFormat();
const animations = new Set<(now: number) => boolean>();
let frame: number | undefined;

function updateNumbers(now: number): void {
  frame = undefined;
  for (const animate of animations) {
    if (!animate(now)) animations.delete(animate);
  }
  if (animations.size) frame = window.requestAnimationFrame(updateNumbers);
}
</script>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";

const props = withDefaults(defineProps<{
  value: number;
  duration?: number;
}>(), { duration: 360 });

let displayed = normalize(props.value);
const visibleNumber = ref(Math.round(displayed));
let animation: ((now: number) => boolean) | undefined;
const reducedMotionQuery = typeof window !== "undefined" && typeof window.matchMedia === "function"
  ? window.matchMedia("(prefers-reduced-motion: reduce)")
  : undefined;

const formatted = computed(() => numberFormat.format(visibleNumber.value));

watch(() => props.value, (value) => animateTo(normalize(value)));
onBeforeUnmount(cancelAnimation);

function normalize(value: number): number {
  return Number.isFinite(value) ? value : 0;
}

function cancelAnimation(): void {
  if (animation) animations.delete(animation);
  animation = undefined;
  if (animations.size === 0 && frame !== undefined) {
    window.cancelAnimationFrame(frame);
    frame = undefined;
  }
}

function prefersReducedMotion(): boolean {
  return Boolean(reducedMotionQuery?.matches);
}

function animateTo(target: number): void {
  cancelAnimation();
  const startValue = displayed;
  const distance = target - startValue;
  const duration = props.duration;
  if (!distance || duration <= 0 || document.hidden || prefersReducedMotion()) {
    display(target);
    return;
  }

  const startedAt = performance.now();
  animation = (now: number): boolean => {
    if (document.hidden) {
      display(target);
      animation = undefined;
      return false;
    }
    const progress = Math.min(1, Math.max(0, (now - startedAt) / duration));
    const eased = 1 - Math.pow(1 - progress, 3);
    display(progress === 1 ? target : startValue + distance * eased);
    if (progress === 1) animation = undefined;
    return progress < 1;
  };
  animations.add(animation);
  if (frame === undefined) frame = window.requestAnimationFrame(updateNumbers);
}

function display(value: number): void {
  displayed = value;
  visibleNumber.value = Math.round(value);
}
</script>

<template>
  <span class="tabular-nums">{{ formatted }}</span>
</template>
