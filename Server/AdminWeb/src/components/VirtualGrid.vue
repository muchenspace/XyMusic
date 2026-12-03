<script setup lang="ts" generic="T">
import { computed, ref, watch } from "vue";
import { useVirtualViewportSync } from "@/shared/presentation/virtual-scroll";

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
const startRow = computed(() => {
  const firstVisible = Math.floor(scrollTop.value / props.itemHeight);
  return Math.max(0, firstVisible - props.overscan);
});
const endRow = computed(() => {
  const visibleRows = Math.ceil((scrollTop.value + viewportHeight.value) / props.itemHeight);
  return Math.min(rowCount.value, Math.max(startRow.value + 1, visibleRows + props.overscan));
});
const startIndex = computed(() => startRow.value * columns.value);
const endIndex = computed(() => Math.min(props.items.length, endRow.value * columns.value));
const visibleItems = computed(() => props.items.slice(startIndex.value, endIndex.value));
const contentHeight = computed(() => Math.max(0, rowCount.value * props.itemHeight));
const cellHeight = computed(() => Math.max(1, props.itemHeight - props.gap));

function updateMetrics(): void {
  const element = viewport.value;
  if (!element) return;
  viewportWidth.value = element.clientWidth;
  viewportHeight.value = element.clientHeight;
  scrollTop.value = element.scrollTop;
}

function onScroll(event: Event): void {
  const element = event.currentTarget as HTMLElement;
  scrollTop.value = element.scrollTop;
  if (viewportWidth.value <= 0 || viewportHeight.value <= 0) {
    viewportWidth.value = element.clientWidth;
    viewportHeight.value = element.clientHeight;
  }
}

useVirtualViewportSync({
  viewport,
  items: () => props.items,
  rowKey: () => props.rowKey,
  datasetKey: () => props.datasetKey,
  updateMetrics,
});

watch(columns, () => {
  const element = viewport.value;
  if (!element) return;
  const maximumScrollTop = Math.max(0, element.scrollHeight - element.clientHeight);
  if (element.scrollTop > maximumScrollTop) {
    element.scrollTop = maximumScrollTop;
  }
  updateMetrics();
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
    <div class="relative w-full" :style="{ height: `${contentHeight}px` }">
      <div
        class="absolute left-0 right-0 top-0 grid"
        :style="{
          transform: `translate3d(0, ${startRow * itemHeight}px, 0)`,
          willChange: 'transform',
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
