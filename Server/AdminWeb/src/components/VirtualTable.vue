<script setup lang="ts" generic="T">
import { computed, ref } from "vue";
import { useVirtualViewportSync } from "@/shared/presentation/virtual-scroll";

const props = withDefaults(defineProps<{
  items: readonly T[];
  columns: number;
  rowHeight?: number;
  overscan?: number;
  height?: string;
  fill?: boolean;
  minWidth?: string;
  rowKey?: (item: T, index: number) => string | number;
  datasetKey?: string | number;
}>(), {
  rowHeight: 72,
  overscan: 8,
  height: "min(72vh, 760px)",
  fill: false,
  minWidth: "0",
  rowKey: undefined,
  datasetKey: undefined,
});

defineSlots<{
  header?: () => unknown;
  default?: (props: { item: T; index: number }) => unknown;
}>();

const viewport = ref<HTMLElement>();
const scrollTop = ref(0);
const viewportHeight = ref(0);

const startIndex = computed(() => {
  const firstVisible = Math.floor(scrollTop.value / props.rowHeight);
  return Math.max(0, firstVisible - props.overscan);
});
const endIndex = computed(() => {
  const lastVisible = Math.ceil((scrollTop.value + viewportHeight.value) / props.rowHeight);
  return Math.min(props.items.length, Math.max(startIndex.value + 1, lastVisible + props.overscan));
});
const visibleItems = computed(() => props.items.slice(startIndex.value, endIndex.value));
const topSpacerHeight = computed(() => startIndex.value * props.rowHeight);
const bottomSpacerHeight = computed(() => Math.max(0, (props.items.length - endIndex.value) * props.rowHeight));

function updateViewportMetrics(): void {
  const element = viewport.value;
  if (!element) return;
  viewportHeight.value = element.clientHeight;
  scrollTop.value = element.scrollTop;
}

function onScroll(event: Event): void {
  const element = event.currentTarget as HTMLElement;
  scrollTop.value = element.scrollTop;
  if (viewportHeight.value <= 0) {
    viewportHeight.value = element.clientHeight;
  }
}

useVirtualViewportSync({
  viewport,
  items: () => props.items,
  rowKey: () => props.rowKey,
  datasetKey: () => props.datasetKey,
  updateMetrics: updateViewportMetrics,
});
</script>

<template>
  <div
    ref="viewport"
    class="overflow-auto overscroll-contain"
    :class="fill ? 'min-h-0 flex-1' : undefined"
    :style="fill ? { willChange: 'scroll-position' } : { height, maxHeight: height, willChange: 'scroll-position' }"
    :aria-rowcount="items.length"
    @scroll="onScroll"
  >
    <table class="data-table" :style="{ minWidth }">
      <thead class="sticky top-0 z-10 bg-[var(--surface-solid)]">
        <slot name="header" />
      </thead>
      <tbody>
        <tr v-if="topSpacerHeight" aria-hidden="true" class="pointer-events-none">
          <td :colspan="columns" class="!p-0 !border-0" :style="{ height: `${topSpacerHeight}px` }" />
        </tr>
        <template v-for="(item, index) in visibleItems" :key="rowKey?.(item, startIndex + index) ?? startIndex + index">
          <slot :item="item" :index="startIndex + index" />
        </template>
        <tr v-if="bottomSpacerHeight" aria-hidden="true" class="pointer-events-none">
          <td :colspan="columns" class="!p-0 !border-0" :style="{ height: `${bottomSpacerHeight}px` }" />
        </tr>
      </tbody>
    </table>
  </div>
</template>
