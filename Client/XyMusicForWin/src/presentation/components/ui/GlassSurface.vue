<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, useId } from "vue";
import { lensMap } from "./glassLens";

const props = withDefaults(defineProps<{
  radius?: number;
  refraction?: number;
  diffusion?: number;
}>(), { radius: 18, refraction: 8, diffusion: 14 });

const filterId = `glass-${useId()}`;
const surface = ref<HTMLSpanElement>();
const size = ref({ width: 0, height: 0 });
const lens = ref("");
const opaque = window.matchMedia("(prefers-reduced-transparency: reduce), (forced-colors: active)");
let observer: ResizeObserver | undefined;
let timer: number | undefined;

function syncLens(): void {
  observer?.disconnect();
  window.clearTimeout(timer);
  if (!surface.value || opaque.matches) {
    lens.value = "";
    size.value = { width: 0, height: 0 };
    return;
  }
  observer = new ResizeObserver(([entry]) => {
    const width = Math.round(entry.contentRect.width);
    const height = Math.round(entry.contentRect.height);
    if (!width || !height || (width === size.value.width && height === size.value.height)) return;
    window.clearTimeout(timer);
    size.value = { width, height };
    // During live resize, stretch the current map and rebuild once at rest.
    const render = () => { lens.value = lensMap(width, height, props.radius); };
    if (!lens.value) render();
    else timer = window.setTimeout(render, 100);
  });
  observer.observe(surface.value);
}

onMounted(() => {
  opaque.addEventListener("change", syncLens);
  syncLens();
});
onBeforeUnmount(() => {
  opaque.removeEventListener("change", syncLens);
  window.clearTimeout(timer);
  observer?.disconnect();
});
</script>

<template>
  <span
    ref="surface"
    class="glass-surface"
    aria-hidden="true"
    :style="{ '--lens': lens ? `url(#${filterId})` : undefined }"
  >
    <svg width="0" height="0" focusable="false">
      <defs>
        <filter :id="filterId" x="0" y="0" width="100%" height="100%" color-interpolation-filters="sRGB">
          <!-- The enclosing SVG has zero layout size, so the map needs explicit pixel dimensions. -->
          <feImage :href="lens || undefined" :width="size.width" :height="size.height" preserveAspectRatio="none" result="lens" />
          <feDisplacementMap in="SourceGraphic" in2="lens" :scale="refraction" xChannelSelector="R" yChannelSelector="G" result="bent" />
          <feGaussianBlur in="SourceGraphic" :stdDeviation="diffusion" edgeMode="duplicate" result="blur" />
          <feColorMatrix in="lens" type="matrix" values="0 0 0 0 0  0 0 0 0 0  0 0 0 0 0  0 0 1 0 0" result="center" />
          <feComposite in="blur" in2="center" operator="in" result="diffuse" />
          <feComposite in="diffuse" in2="bent" operator="over" />
        </filter>
      </defs>
    </svg>
  </span>
</template>
