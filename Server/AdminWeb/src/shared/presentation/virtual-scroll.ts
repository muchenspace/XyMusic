import { onBeforeUnmount, onMounted, watch, type Ref } from "vue";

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

export interface VirtualViewportSyncOptions<T> {
  viewport: Ref<HTMLElement | undefined>;
  items: () => readonly T[];
  rowKey: () => ((item: T, index: number) => string | number) | undefined;
  datasetKey: () => string | number | undefined;
  updateMetrics: () => void;
}

/**
 * Keeps virtual list viewport metrics synchronized with ResizeObserver and
 * preserves scroll position across incremental list updates while resetting
 * scroll to top on dataset/page changes.
 */
export function useVirtualViewportSync<T>(options: VirtualViewportSyncOptions<T>): void {
  let resizeObserver: ResizeObserver | undefined;
  const initialItems = options.items();
  const initialRowKey = options.rowKey();
  let previousLength = initialItems.length;
  let previousFirstKey = previousLength > 0 ? virtualItemIdentity(initialItems[0]!, initialRowKey, 0) : undefined;
  let previousSecondKey = previousLength > 1 ? virtualItemIdentity(initialItems[1]!, initialRowKey, 1) : undefined;
  let previousDatasetKey = options.datasetKey();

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
        element.scrollTop = 0;
      } else {
        const maximumScrollTop = Math.max(0, element.scrollHeight - element.clientHeight);
        if (element.scrollTop > maximumScrollTop) {
          element.scrollTop = maximumScrollTop;
        }
      }
      options.updateMetrics();
    },
    { flush: "post" },
  );

  onMounted(() => {
    options.updateMetrics();
    if (typeof ResizeObserver !== "undefined" && options.viewport.value) {
      resizeObserver = new ResizeObserver(options.updateMetrics);
      resizeObserver.observe(options.viewport.value);
    }
  });

  onBeforeUnmount(() => resizeObserver?.disconnect());
}
