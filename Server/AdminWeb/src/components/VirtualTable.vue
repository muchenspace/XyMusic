<script setup lang="ts" generic="T">
import { computed, ref } from "vue";
import { useVirtualRows, useVirtualViewportSync, type VirtualViewportMetrics } from "@/shared/presentation/virtual-scroll";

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

const rows = useVirtualRows(scrollTop, viewportHeight, () => props.rowHeight, () => props.items.length, () => props.overscan);
const startIndex = computed(() => rows.value.start);
const endIndex = computed(() => rows.value.end);
const visibleItems = computed(() => props.items.slice(startIndex.value, endIndex.value));
const topSpacerHeight = computed(() => startIndex.value * props.rowHeight);
const bottomSpacerHeight = computed(() => Math.max(0, (props.items.length - endIndex.value) * props.rowHeight));

function applyMetrics(metrics: VirtualViewportMetrics): void {
  if (metrics.height !== undefined) viewportHeight.value = metrics.height;
  if (metrics.scrollTop !== undefined) scrollTop.value = metrics.scrollTop;
}

const sync = useVirtualViewportSync({
  viewport,
  items: () => props.items,
  rowKey: () => props.rowKey,
  datasetKey: () => props.datasetKey,
  contentHeight: () => props.items.length * props.rowHeight,
  applyMetrics,
});

function onScroll(): void {
  sync.scheduleScroll();
}
</script>

<template>
  <div
    ref="viewport"
    class="overflow-auto overscroll-contain"
    :class="fill ? 'min-h-0 flex-1' : undefined"
    :style="fill ? undefined : { height, maxHeight: height }"
    :aria-rowcount="items.length"
    @scroll.passive="onScroll"
  >
    <table class="data-table table-fixed" :style="{ minWidth }">
      <thead class="sticky top-0 z-10 translate-z-0 bg-[var(--surface-solid)]">
        <slot name="header" />
      </thead>
      <tbody>
        <tr v-if="topSpacerHeight" aria-hidden="true" class="pointer-events-none">
          <td :colspan="columns" class="!p-0 !border-0" :style="{ height: `${topSpacerHeight}px`, contain: 'strict' }" />
        </tr>
        <template v-for="(item, index) in visibleItems" :key="rowKey?.(item, startIndex + index) ?? startIndex + index">
          <slot :item="item" :index="startIndex + index" />
        </template>
        <tr v-if="bottomSpacerHeight" aria-hidden="true" class="pointer-events-none">
          <td :colspan="columns" class="!p-0 !border-0" :style="{ height: `${bottomSpacerHeight}px`, contain: 'strict' }" />
        </tr>
      </tbody>
    </table>
  </div>
</template>
