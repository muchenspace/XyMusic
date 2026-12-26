<script setup lang="ts" generic="T">
import { computed, ref, watch } from "vue";
import { useVirtualRows, useVirtualViewportSync, type VirtualViewportMetrics } from "@/shared/presentation/virtual-scroll";

const props = withDefaults(defineProps<{
  items: readonly T[];
  itemHeight?: number;
  minItemWidth?: number;
  gap?: number;
  overscan?: number;
  height?: string;
  fill?: boolean;
  rowKey?: (item: T, index: number) => string | number;
  datasetKey?: string | number;
}>(), {
  itemHeight: 156,
  minItemWidth: 280,
  gap: 12,
  overscan: 6,
  height: "min(72vh, 760px)",
  fill: false,
  rowKey: undefined,
  datasetKey: undefined,
});

defineSlots<{
  default?: (props: { item: T; index: number }) => unknown;
}>();

const viewport = ref<HTMLElement>();
const viewportWidth = ref(0);
const viewportHeight = ref(0);
const scrollTop = ref(0);

const columns = computed(() => {
  if (viewportWidth.value <= 0) return 1;
  return Math.max(1, Math.floor((viewportWidth.value + props.gap) / (props.minItemWidth + props.gap)));
});
const rowCount = computed(() => Math.ceil(props.items.length / columns.value));
const rows = useVirtualRows(scrollTop, viewportHeight, () => props.itemHeight, () => rowCount.value, () => props.overscan);
const startRow = computed(() => rows.value.start);
const endRow = computed(() => rows.value.end);
const startIndex = computed(() => startRow.value * columns.value);
const endIndex = computed(() => Math.min(props.items.length, endRow.value * columns.value));
const visibleItems = computed(() => props.items.slice(startIndex.value, endIndex.value));
const contentHeight = computed(() => Math.max(0, rowCount.value * props.itemHeight));
const cellHeight = computed(() => Math.max(1, props.itemHeight - props.gap));

function applyMetrics(metrics: VirtualViewportMetrics): void {
  if (metrics.width !== undefined) viewportWidth.value = metrics.width;
  if (metrics.height !== undefined) viewportHeight.value = metrics.height;
  if (metrics.scrollTop !== undefined) scrollTop.value = metrics.scrollTop;
}

const sync = useVirtualViewportSync({
  viewport,
  items: () => props.items,
  rowKey: () => props.rowKey,
  datasetKey: () => props.datasetKey,
  contentHeight: () => contentHeight.value,
  applyMetrics,
});

function onScroll(): void {
  sync.scheduleScroll();
}

watch(columns, () => sync.clampScroll(), { flush: "post" });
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
    <div class="relative w-full" :style="{ height: `${contentHeight}px` }">
      <div
        class="absolute left-0 right-0 top-0 grid"
        :style="{
          transform: `translate3d(0, ${startRow * itemHeight}px, 0)`,
          gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))`,
          gridAutoRows: `${cellHeight}px`,
          gap: `${gap}px`,
        }"
      >
        <div
          v-for="(item, index) in visibleItems"
          :key="rowKey?.(item, startIndex + index) ?? startIndex + index"
          class="min-w-0"
          :style="{ height: `${cellHeight}px`, contain: 'layout style' }"
        >
          <slot :item="item" :index="startIndex + index" />
        </div>
      </div>
    </div>
  </div>
</template>
