import { computed, nextTick, ref, watch, type Ref } from "vue";
import { useViewEffect } from "./useViewEffect";

interface VirtualRowsOptions {
  rowHeight: number;
  threshold?: number;
  overscan?: number;
  initialRows?: number;
}

export function useVirtualRows(count: Readonly<Ref<number>>, listElement: Ref<HTMLElement | null>, options: VirtualRowsOptions) {
  const threshold = options.threshold ?? 80;
  const overscan = options.overscan ?? 8;
  const viewportRows = Math.ceil(window.innerHeight / options.rowHeight);
  const initialWindowSize = options.initialRows ?? Math.max(1, viewportRows + overscan);
  // Keep two rows of slack for sub-row scrolling. Shift the window in small
  // increments so a long wheel gesture does not mount a batch of covers at once.
  const rangeBuffer = Math.max(1, overscan - 2);
  const start = ref(0);
  const end = ref(count.value > threshold ? Math.min(count.value, initialWindowSize) : count.value);
  const poolSize = ref(viewportRows + 2 * overscan + 1);
  let scrollParent: HTMLElement | Window | null = null;
  let resizeObserver: ResizeObserver | null = null;
  let animationFrame: number | null = null;
  let mounted = false;
  let connectQueued = false;
  let scrollAnchorTop: number | null = null;
  let scrollViewportHeight = 0;

  const enabled = computed(() => count.value > threshold);
  const topSpacer = computed(() => enabled.value ? start.value * options.rowHeight : 0);
  const bottomSpacer = computed(() => enabled.value ? Math.max(0, (count.value - end.value) * options.rowHeight) : 0);

  function refresh(): void {
    if (!enabled.value) {
      cancelRefresh();
      measure(true);
      return;
    }
    if (animationFrame !== null) return;
    animationFrame = window.requestAnimationFrame(() => {
      animationFrame = null;
      measure();
    });
  }

  function measure(force = false, stage = false): void {
    const element = listElement.value;
    if (!element) {
      updateRange(0, enabled.value ? Math.min(count.value, initialWindowSize) : count.value);
      return;
    }
    if (!enabled.value) {
      updateRange(0, count.value);
      return;
    }

    const totalHeight = count.value * options.rowHeight;
    const { visibleTop, visibleBottom } = visibleRange(element, totalHeight);
    const visibleStart = Math.max(0, Math.min(count.value - 1, Math.floor(visibleTop / options.rowHeight)));
    const visibleEnd = Math.min(count.value, Math.max(visibleStart + 1, Math.ceil(visibleBottom / options.rowHeight)));
    if (!force && !rangeNeedsUpdate(visibleStart, visibleEnd)) return;

    if (stage && options.initialRows && visibleStart === 0 && end.value < visibleEnd) {
      updateRange(0, Math.min(end.value + options.initialRows, visibleEnd));
      if (end.value < visibleEnd) requestNextStage();
      else refresh();
      return;
    }
    const nextStart = Math.max(0, Math.min(count.value - 1, Math.floor(visibleTop / options.rowHeight) - overscan));
    const nextEnd = Math.min(count.value, Math.max(nextStart + 1, Math.ceil(visibleBottom / options.rowHeight) + overscan));
    updateRange(nextStart, nextEnd);
  }

  function rangeNeedsUpdate(visibleStart: number, visibleEnd: number): boolean {
    const currentStart = start.value;
    const currentEnd = end.value;
    if (currentStart < 0 || currentEnd > count.value || currentStart >= currentEnd) return true;
    if (visibleStart < currentStart || visibleEnd > currentEnd) return true;
    return (currentStart > 0 && visibleStart < currentStart + rangeBuffer)
      || (currentEnd < count.value && visibleEnd > currentEnd - rangeBuffer);
  }

  function navigate(
    event: KeyboardEvent,
    index: number,
    targetFor: (index: number) => HTMLElement | null | undefined,
  ): void {
    if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || event.isComposing) return;
    const page = () => Math.max(1, Math.floor((scrollViewportHeight || window.innerHeight) / options.rowHeight) - 1);
    let target: number;
    switch (event.key) {
      case "ArrowDown": target = index + 1; break;
      case "ArrowUp": target = index - 1; break;
      case "Home": target = 0; break;
      case "End": target = count.value - 1; break;
      case "PageUp": target = index - page(); break;
      case "PageDown": target = index + page(); break;
      default: return;
    }
    event.preventDefault();
    target = Math.max(0, Math.min(target, count.value - 1));
    if (target === index) return;
    if (enabled.value && (target < start.value || target >= end.value)) {
      const size = Math.max(1, end.value - start.value);
      const first = Math.max(0, Math.min(target - Math.floor(size / 2), count.value - size));
      updateRange(first, Math.min(count.value, first + size));
    }
    void nextTick(() => {
      if (mounted && target < count.value) targetFor(target)?.focus();
    });
  }

  // A fixed pool lets stateless rows crossing the viewport reuse the DOM
  // from the opposite edge. Entries in a reorderable list keep their own keys.
  function slot(index: number): number {
    return index % poolSize.value;
  }

  function updateRange(nextStart: number, nextEnd: number): void {
    if (enabled.value && nextEnd - nextStart > poolSize.value) poolSize.value = nextEnd - nextStart;
    if (start.value !== nextStart) start.value = nextStart;
    if (end.value !== nextEnd) end.value = nextEnd;
  }

  function connect(): void {
    connectQueued = false;
    disconnect();
    if (!mounted) return;
    const element = listElement.value;
    if (!element || !enabled.value) {
      measure(true);
      return;
    }
    scrollParent = findScrollParent(element);
    scrollParent.addEventListener("scroll", refresh, { passive: true });
    window.addEventListener("resize", refreshAfterLayout, { passive: true });
    if (typeof ResizeObserver !== "undefined") {
      resizeObserver = new ResizeObserver(refreshAfterLayout);
      resizeObserver.observe(element);
      if (scrollParent instanceof HTMLElement) resizeObserver.observe(scrollParent);
    }
    if (options.initialRows) {
      // Paint the leading controls before growing the viewport and its offscreen
      // buffer. A real scroll or keyboard jump always wins over staged work.
      requestNextStage();
    } else {
      measure(true);
    }
  }

  function requestNextStage(): void {
    animationFrame = window.requestAnimationFrame(() => {
      animationFrame = null;
      measure(true, true);
    });
  }

  function scheduleConnect(): void {
    if (connectQueued) return;
    connectQueued = true;
    void nextTick(() => {
      connectQueued = false;
      if (mounted) connect();
    });
  }

  function disconnect(): void {
    scrollParent?.removeEventListener("scroll", refresh);
    window.removeEventListener("resize", refreshAfterLayout);
    resizeObserver?.disconnect();
    resizeObserver = null;
    scrollParent = null;
    invalidateScrollMetrics();
    cancelRefresh();
  }

  function refreshAfterLayout(): void {
    invalidateScrollMetrics();
    refresh();
  }

  function invalidateScrollMetrics(): void {
    scrollAnchorTop = null;
    scrollViewportHeight = 0;
  }

  function visibleRange(element: HTMLElement, totalHeight: number): { visibleTop: number; visibleBottom: number } {
    if (scrollParent instanceof HTMLElement) {
      if (scrollAnchorTop === null) {
        const listRect = element.getBoundingClientRect();
        const viewport = scrollParent.getBoundingClientRect();
        scrollAnchorTop = scrollParent.scrollTop + listRect.top - viewport.top;
        scrollViewportHeight = scrollParent.clientHeight || Math.max(0, viewport.bottom - viewport.top);
      }
      const localTop = scrollParent.scrollTop - scrollAnchorTop;
      return {
        visibleTop: Math.max(0, localTop),
        visibleBottom: Math.max(0, Math.min(totalHeight, localTop + scrollViewportHeight)),
      };
    }

    const listRect = element.getBoundingClientRect();
    const viewport = viewportRect(scrollParent);
    return {
      visibleTop: Math.max(0, viewport.top - listRect.top),
      visibleBottom: Math.max(0, Math.min(totalHeight, viewport.bottom - listRect.top)),
    };
  }

  function cancelRefresh(): void {
    if (animationFrame !== null) window.cancelAnimationFrame(animationFrame);
    animationFrame = null;
  }

  useViewEffect(() => {
    mounted = true;
    scheduleConnect();
    return () => {
      mounted = false;
      disconnect();
      if (options.initialRows && enabled.value) updateRange(0, Math.min(count.value, initialWindowSize));
    };
  });
  watch(count, (nextCount, previousCount) => {
    const wasEnabled = previousCount > threshold;
    const isEnabled = nextCount > threshold;
    if (wasEnabled !== isEnabled) {
      if (!isEnabled) disconnect();
      scheduleConnect();
      return;
    }
    if (!isEnabled) {
      cancelRefresh();
      invalidateScrollMetrics();
      updateRange(0, nextCount);
      return;
    }
    if (!listElement.value) {
      cancelRefresh();
      invalidateScrollMetrics();
      updateRange(0, Math.min(nextCount, initialWindowSize));
      return;
    }
    invalidateScrollMetrics();
    void nextTick(() => { if (mounted) refresh(); });
  });
  watch(listElement, scheduleConnect);

  return { enabled, start, end, topSpacer, bottomSpacer, refresh, navigate, slot };
}

function findScrollParent(element: HTMLElement): HTMLElement | Window {
  let current = element.parentElement;
  while (current) {
    const overflowY = window.getComputedStyle(current).overflowY;
    if (overflowY === "auto" || overflowY === "scroll") return current;
    current = current.parentElement;
  }
  return window;
}

function viewportRect(scrollParent: HTMLElement | Window | null): { top: number; bottom: number } {
  if (scrollParent instanceof HTMLElement) {
    const rect = scrollParent.getBoundingClientRect();
    return { top: rect.top, bottom: rect.bottom };
  }
  return { top: 0, bottom: window.innerHeight };
}
