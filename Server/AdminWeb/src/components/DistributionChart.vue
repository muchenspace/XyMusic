<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from "vue";

const props = defineProps<{
  values: Partial<Record<string, number | undefined>>;
  labels?: Partial<Record<string, string>>;
}>();

const radius = 42;
const circumference = 2 * Math.PI * radius;
const chart = ref<HTMLElement>();
const activeKey = ref<string>();
const tooltip = reactive({ x: 72, y: 12 });
let cachedBounds: DOMRect | undefined;
let hoverListenersActive = false;
let moveRafId: number | undefined;
let pendingPointer: { x: number; y: number } | undefined;

const statusColors: Record<string, string> = {
  PROCESSING: "#3b82f6",
  READY: "#10b981",
  ERROR: "#f43f5e",
  ARCHIVED: "#64748b",
};
const fallbackColors = ["#3b82f6", "#8b5cf6", "#f59e0b", "#06b6d4"];
const defaultLabels: Record<string, string> = {
  PROCESSING: "处理中",
  READY: "可用",
  ERROR: "异常",
  ARCHIVED: "已归档",
};
const total = computed(() => Object.values(props.values).reduce<number>((sum, value) => sum + (value ?? 0), 0));
const segments = computed(() => {
  let offset = 0;
  return Object.entries(props.values).map(([key, rawValue], index) => {
    const value = rawValue ?? 0;
    const percentage = total.value ? value / total.value * 100 : 0;
    const length = percentage / 100 * circumference;
    const segment = {
      key,
      value,
      percentage,
      color: statusColors[key] ?? fallbackColors[index % fallbackColors.length],
      label: props.labels?.[key] ?? defaultLabels[key] ?? key,
      dasharray: `${length} ${Math.max(0, circumference - length)}`,
      dashoffset: -offset,
    };
    offset += length;
    return segment;
  });
});
const activeSegment = computed(() => segments.value.find((segment) => segment.key === activeKey.value));

function refreshBounds(): void {
  cachedBounds = chart.value?.getBoundingClientRect();
}

function attachHoverListeners(): void {
  if (hoverListenersActive) return;
  hoverListenersActive = true;
  window.addEventListener("resize", refreshBounds, { passive: true });
  window.addEventListener("scroll", refreshBounds, { passive: true, capture: true });
}

function detachHoverListeners(): void {
  if (!hoverListenersActive) return;
  hoverListenersActive = false;
  window.removeEventListener("resize", refreshBounds);
  window.removeEventListener("scroll", refreshBounds, true);
}

function cancelMoveFrame(): void {
  if (moveRafId === undefined) return;
  window.cancelAnimationFrame(moveRafId);
  moveRafId = undefined;
}

function applyTooltipPosition(clientX: number, clientY: number): void {
  const bounds = cachedBounds;
  if (!bounds) {
    tooltip.x = 72;
    tooltip.y = 12;
    return;
  }
  tooltip.x = Math.max(66, Math.min(bounds.width - 66, clientX - bounds.left));
  tooltip.y = Math.max(8, clientY - bounds.top - 8);
}

function enterSegment(key: string, event?: Event): void {
  activeKey.value = key;
  refreshBounds();
  attachHoverListeners();
  if (event instanceof MouseEvent) {
    applyTooltipPosition(event.clientX, event.clientY);
  } else {
    tooltip.x = 72;
    tooltip.y = 12;
  }
}

function moveSegment(key: string, event: MouseEvent): void {
  if (activeKey.value !== key) activeKey.value = key;
  pendingPointer = { x: event.clientX, y: event.clientY };
  if (moveRafId !== undefined) return;
  moveRafId = window.requestAnimationFrame(() => {
    moveRafId = undefined;
    if (!pendingPointer) return;
    applyTooltipPosition(pendingPointer.x, pendingPointer.y);
    pendingPointer = undefined;
  });
}

function hideSegment(): void {
  activeKey.value = undefined;
  cachedBounds = undefined;
  pendingPointer = undefined;
  cancelMoveFrame();
  detachHoverListeners();
}

onBeforeUnmount(() => {
  cancelMoveFrame();
  detachHoverListeners();
});
</script>

<template>
  <div class="grid h-44 w-full place-items-center" :aria-label="`曲目状态分布，共 ${total} 首`">
    <div ref="chart" class="relative h-36 w-36">
      <svg class="h-full w-full overflow-visible" viewBox="0 0 100 100" role="img">
        <circle cx="50" cy="50" :r="radius" fill="none" stroke="var(--surface-muted)" stroke-width="12" />
        <circle
          v-for="segment in segments"
          :key="segment.key"
          class="distribution-segment"
          :class="{
            'distribution-segment--empty': segment.value <= 0,
            'distribution-segment--dimmed': Boolean(activeKey) && activeKey !== segment.key && segment.value > 0,
          }"
          cx="50"
          cy="50"
          :r="radius"
          fill="none"
          :stroke="segment.color"
          stroke-width="12"
          :stroke-dasharray="segment.dasharray"
          :stroke-dashoffset="segment.dashoffset"
          transform="rotate(-90 50 50)"
          :tabindex="segment.value > 0 ? 0 : -1"
          :aria-hidden="segment.value <= 0 ? 'true' : undefined"
          role="button"
          :aria-label="`${segment.label}：${segment.value} 首，占 ${segment.percentage.toFixed(1)}%`"
          @mouseenter="enterSegment(segment.key, $event)"
          @mousemove="moveSegment(segment.key, $event)"
          @mouseleave="hideSegment"
          @focus="enterSegment(segment.key)"
          @blur="hideSegment"
        />
      </svg>
      <div class="pointer-events-none absolute inset-[20%] grid place-items-center rounded-full bg-[var(--surface-solid)] text-center">
        <div class="min-w-0 px-1">
          <p class="truncate text-[10px] font-semibold text-[var(--muted)]">曲目总数</p>
          <p class="mt-0.5 text-xl font-black">{{ total.toLocaleString() }}</p>
        </div>
      </div>
      <Transition name="chart-tooltip">
        <div
          v-if="activeSegment"
          class="pointer-events-none absolute left-0 top-0 z-10 w-36 rounded-md border border-[var(--border-strong)] bg-[var(--surface-solid)] px-3 py-2 text-left will-change-transform"
          :style="{ transform: `translate3d(calc(${tooltip.x}px - 50%), calc(${tooltip.y}px - 100%), 0)` }"
          role="tooltip"
        >
          <div class="flex items-center gap-2"><span class="h-2 w-2 rounded-full" :style="{ backgroundColor: activeSegment.color }" /><span class="text-xs font-semibold">{{ activeSegment.label }}</span></div>
          <div class="mt-1 flex items-baseline justify-between gap-3"><strong>{{ activeSegment.value.toLocaleString() }} 首</strong><span class="text-xs text-[var(--muted)]">{{ activeSegment.percentage.toFixed(1) }}%</span></div>
        </div>
      </Transition>
    </div>
  </div>
</template>

<style scoped>
.distribution-segment {
  cursor: pointer;
  opacity: 1;
  outline: none;
  transition:
    stroke-dasharray var(--motion-data) var(--motion-ease-out),
    stroke-dashoffset var(--motion-data) var(--motion-ease-out),
    opacity var(--motion-fast) ease;
}
.distribution-segment--empty { pointer-events: none; opacity: 0; }
.distribution-segment--dimmed { opacity: 0.4; }
.chart-tooltip-enter-active,
.chart-tooltip-leave-active { transition: opacity var(--motion-fast) ease, scale var(--motion-fast) var(--motion-ease-out); transform-origin: bottom center; }
.chart-tooltip-enter-from,
.chart-tooltip-leave-to { opacity: 0; scale: .97; }
@media (prefers-reduced-motion: reduce) {
  .distribution-segment { transition: none; }
}
</style>
