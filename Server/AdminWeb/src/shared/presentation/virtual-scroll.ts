import { computed, onBeforeUnmount, onMounted, watch, type Ref } from "vue";

export function useVirtualRows(
  scrollTop: Ref<number>,
  viewportHeight: Ref<number>,
  rowHeight: () => number,
  rowCount: () => number,
  overscan: () => number,
) {
  return computed<{ start: number; end: number }>((previous) => {
    const height = rowHeight();
    const count = rowCount();
    const buffer = overscan();
    const first = Math.min(Math.max(0, count - 1), Math.max(0, Math.floor(scrollTop.value / height)));
    const last = Math.min(count, Math.max(first + 1, Math.ceil((scrollTop.value + viewportHeight.value) / height)));
    const margin = Math.floor(buffer / 2);
    if (previous && previous.end <= count &&
        previous.start <= Math.max(0, first - margin) && previous.end >= Math.min(count, last + margin) &&
        previous.end - previous.start <= last - first + 2 * buffer) {
      return previous;
    }
    return { start: Math.max(0, first - buffer), end: Math.min(count, last + buffer) };
  });
}

const fallbackObjectKeys = new WeakMap<object, number>();
let nextFallbackObjectKey = 1;

/** Returns a stable identity key even when `rowKey` is omitted for object items. */
export function virtualItemIdentity<T>(
  item: T,
  rowKey?: (item: T, index: number) => string | number,
  index = 0,
): string | number {
  if (rowKey) return rowKey(item, index);
  if (typeof item === "object" && item !== null) {
    let key = fallbackObjectKeys.get(item);
    if (key === undefined) {
      key = nextFallbackObjectKey++;
      fallbackObjectKeys.set(item, key);
    }
    return `__obj:${key}`;
  }
  return `__prim:${typeof item}:${String(item)}`;
}

export interface VirtualViewportMetrics {
  scrollTop?: number;
  width?: number;
  height?: number;
}

export interface VirtualViewportSyncOptions<T> {
  viewport: Ref<HTMLElement | undefined>;
  items: () => readonly T[];
  rowKey: () => ((item: T, index: number) => string | number) | undefined;
  datasetKey: () => string | number | undefined;
  contentHeight?: () => number;
  applyMetrics: (metrics: VirtualViewportMetrics) => void;
}

export interface VirtualViewportSyncHandle {
  scheduleScroll: () => void;
  clampScroll: () => void;
}

/**
 * Keeps virtual list viewport metrics synchronized with ResizeObserver and
 * passive scroll events via a single rAF scheduler, avoiding forced reflows
 * while preserving scroll position across incremental list updates.
 */
export function useVirtualViewportSync<T>(options: VirtualViewportSyncOptions<T>): VirtualViewportSyncHandle {
  let resizeObserver: ResizeObserver | undefined;
  let rafId: number | undefined;
  let pendingRect: { width: number; height: number } | undefined;
  let scrollDirty = false;
  let cachedWidth = 0;
  let cachedHeight = 0;
  let lastScrollTop = 0;

  const initialItems = options.items();
  const initialRowKey = options.rowKey();
  let previousLength = initialItems.length;
  let previousFirstKey = previousLength > 0 ? virtualItemIdentity(initialItems[0]!, initialRowKey, 0) : undefined;
  let previousSecondKey = previousLength > 1 ? virtualItemIdentity(initialItems[1]!, initialRowKey, 1) : undefined;
  let previousDatasetKey = options.datasetKey();

  function cancelFrame(): void {
    if (rafId === undefined) return;
    window.cancelAnimationFrame(rafId);
    rafId = undefined;
  }

  function flush(): void {
    rafId = undefined;
    const element = options.viewport.value;
    if (!element) return;

    const metrics: VirtualViewportMetrics = {};
    let hasUpdate = false;

    if (pendingRect) {
      cachedWidth = pendingRect.width;
      cachedHeight = pendingRect.height;
      metrics.width = cachedWidth;
      metrics.height = cachedHeight;
      pendingRect = undefined;
      hasUpdate = true;
    }

    if (scrollDirty) {
      scrollDirty = false;
      lastScrollTop = element.scrollTop;
      metrics.scrollTop = lastScrollTop;
      hasUpdate = true;
      if (cachedHeight <= 0 && element.clientHeight > 0) {
        cachedHeight = element.clientHeight;
        metrics.height = cachedHeight;
      }
      if (cachedWidth <= 0 && element.clientWidth > 0) {
        cachedWidth = element.clientWidth;
        metrics.width = cachedWidth;
      }
    }

    if (hasUpdate) options.applyMetrics(metrics);
  }

  function scheduleFlush(): void {
    if (rafId !== undefined) return;
    rafId = window.requestAnimationFrame(flush);
  }

  function scheduleScroll(): void {
    scrollDirty = true;
    scheduleFlush();
  }

  function clampScroll(): void {
    const element = options.viewport.value;
    if (!element || !options.contentHeight) return;
    const maximumScrollTop = Math.max(0, options.contentHeight() - cachedHeight);
    if (lastScrollTop <= maximumScrollTop) return;
    lastScrollTop = maximumScrollTop;
    element.scrollTop = maximumScrollTop;
    options.applyMetrics({ scrollTop: maximumScrollTop });
  }

  watch(
    () => {
      const items = options.items();
      const rowKey = options.rowKey();
      return {
        datasetKey: options.datasetKey(),
        length: items.length,
        firstKey: items.length > 0 ? virtualItemIdentity(items[0]!, rowKey, 0) : undefined,
        secondKey: items.length > 1 ? virtualItemIdentity(items[1]!, rowKey, 1) : undefined,
      };
    },
    (next) => {
      const element = options.viewport.value;
      const datasetChanged = next.datasetKey !== previousDatasetKey;
      const headReplaced = next.length > 0 && previousLength > 0
        && next.firstKey !== previousFirstKey
        && next.firstKey !== previousSecondKey;

      previousDatasetKey = next.datasetKey;
      previousLength = next.length;
      previousFirstKey = next.firstKey;
      previousSecondKey = next.secondKey;

      if (!element) return;
      if (datasetChanged || headReplaced || next.length === 0) {
        scrollDirty = false;
        lastScrollTop = 0;
        element.scrollTop = 0;
        options.applyMetrics({ scrollTop: 0 });
        return;
      }

      const height = cachedHeight > 0 ? cachedHeight : element.clientHeight;
      const totalHeight = options.contentHeight ? options.contentHeight() : element.scrollHeight;
      const maximumScrollTop = Math.max(0, totalHeight - height);
      const currentScrollTop = element.scrollTop;
      const clampedScrollTop = currentScrollTop > maximumScrollTop ? maximumScrollTop : currentScrollTop;
      if (height !== cachedHeight && height > 0) cachedHeight = height;
      if (currentScrollTop > maximumScrollTop) {
        element.scrollTop = clampedScrollTop;
      }
      lastScrollTop = clampedScrollTop;
      options.applyMetrics({
        scrollTop: clampedScrollTop,
        ...(height > 0 ? { height } : {}),
      });
    },
    { flush: "post" },
  );

  onMounted(() => {
    const element = options.viewport.value;
    if (!element) return;
    cachedWidth = element.clientWidth;
    cachedHeight = element.clientHeight;
    lastScrollTop = element.scrollTop;
    options.applyMetrics({
      width: cachedWidth,
      height: cachedHeight,
      scrollTop: lastScrollTop,
    });
    if (typeof ResizeObserver !== "undefined") {
      resizeObserver = new ResizeObserver((entries) => {
        const entry = entries[entries.length - 1];
        if (!entry) return;
        pendingRect = {
          width: entry.contentRect.width,
          height: entry.contentRect.height,
        };
        scheduleFlush();
      });
      resizeObserver.observe(element);
    }
  });

  onBeforeUnmount(() => {
    resizeObserver?.disconnect();
    cancelFrame();
  });

  return { scheduleScroll, clampScroll };
}
