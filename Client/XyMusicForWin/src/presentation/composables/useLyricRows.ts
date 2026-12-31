import { computed, nextTick, onBeforeUnmount, ref, watch, type Ref } from "vue";
import type { Lyrics } from "../../domain/music";

// Only unseen rows use this estimate. Wrapped words and translations keep
// their natural heights, including during a font or window size change.
const ESTIMATED_HEIGHT = 80;
const MIN_HEIGHT = 50;
const BUFFER = 16;
const STEP = 10;

export function rowCapacity(height: number): number {
  return Math.ceil(height / MIN_HEIGHT) + 2 * BUFFER;
}

export function useLyricRows(
  content: () => Lyrics | null | undefined,
  canExpand: () => boolean,
  panel: Ref<HTMLElement | null>,
  scroll: Ref<HTMLElement | null>,
  elementAt: (index: number) => HTMLElement | undefined,
  shiftCoordinates: (delta: number) => void,
) {
  const lines = () => content()?.lines;
  const start = ref(0);
  // The panel is laid out before an uncached response, and survives content changes.
  let fullCapacity = rowCapacity(window.innerHeight);
  const capacity = ref(fullCapacity);
  let expanding = false;
  let fillFrame: number | undefined;
  const count = computed(() => lines()?.length ?? 0);
  const virtual = computed(() => count.value > capacity.value);
  const end = computed(() => Math.min(count.value, start.value + capacity.value));
  const rows = computed(() => {
    const all = lines() ?? [];
    const first = start.value;
    return all.slice(first, end.value).map((line, offset) => ({ line, index: first + offset }));
  });
  const before = computed(() => start.value * ESTIMATED_HEIGHT);
  const after = computed(() => (count.value - end.value) * ESTIMATED_HEIGHT);
  let revision = 0;
  let paddingTop = 0;
  let paddingBottom = 0;

  function move(requested: number, size = capacity.value, edge?: "start" | "end"): void {
    const next = Math.max(0, Math.min(requested, count.value - size));
    if (next === start.value) {
      capacity.value = size;
      return;
    }
    const viewport = scroll.value;
    const sharedIndex = Math.max(next, start.value);
    const anchor = !edge && sharedIndex < Math.min(end.value, next + size) ? elementAt(sharedIndex) : undefined;
    const previousTop = anchor?.getBoundingClientRect().top;
    const previousScroll = viewport?.scrollTop ?? 0;
    const generation = ++revision;
    start.value = next;
    capacity.value = size;
    if (!viewport) return;

    // Replacing a spacer with real lines above the viewport must not move
    // the visible text or change the path of an in-progress drag/animation.
    void nextTick(() => {
      if (generation !== revision || viewport !== scroll.value) return;
      const current = elementAt(sharedIndex);
      if (edge) {
        viewport.scrollTop = edge === "start" ? 0 : viewport.scrollHeight;
      } else if (previousTop !== undefined && current) {
        const delta = current.getBoundingClientRect().top - previousTop;
        viewport.scrollTop += delta;
      }
      const offset = viewport.scrollTop - previousScroll;
      if (offset) shiftCoordinates(offset);
    });
  }

  function cancelFill(): void {
    if (fillFrame === undefined) return;
    window.cancelAnimationFrame(fillFrame);
    fillFrame = undefined;
  }

  function scheduleFill(): void {
    if (!expanding || fillFrame !== undefined) return;
    fillFrame = window.requestAnimationFrame(() => {
      fillFrame = window.requestAnimationFrame(fillBuffer);
    });
  }

  watch(canExpand, expand => {
    if (expand) scheduleFill();
    else cancelFill();
  }, { flush: "sync" });

  // Paint a full viewport first. Expand around the same anchor, so wrapped
  // translations above the viewport cannot shift the active line.
  function fillBuffer(): void {
    fillFrame = undefined;
    if (!canExpand() || !scroll.value) return;
    const growth = Math.min(STEP, fullCapacity - capacity.value);
    move(start.value - Math.floor(growth / 2), capacity.value + growth);
    expanding = capacity.value < fullCapacity;
    if (expanding) fillFrame = window.requestAnimationFrame(fillBuffer);
  }

  function reveal(index: number): void {
    if (!virtual.value || index < 0 || index >= count.value) return;
    if (!scroll.value || index < start.value || index >= end.value) move(index - Math.floor(capacity.value / 2));
  }

  function onFocus(index: number): void {
    // Tab can advance past the mounted range before the browser delivers scroll.
    if (!virtual.value) return;
    const step = Math.min(STEP, Math.max(1, Math.floor(capacity.value / 3)));
    if (index - start.value < step) move(start.value - step);
    else if (end.value - index <= step) move(start.value + step);
  }

  function onScroll(): void {
    const viewport = scroll.value;
    if (!virtual.value || !viewport) return;
    const top = viewport.scrollTop;
    const remaining = viewport.scrollHeight - top - viewport.clientHeight;
    const buffer = expanding ? 1 : BUFFER;
    const step = expanding ? 1 : STEP;
    const margin = (buffer - step) * MIN_HEIGHT;
    if (top <= 0) move(0, capacity.value, "start");
    else if (remaining <= 1) move(count.value, capacity.value, "end");
    else if (before.value && top < before.value + paddingTop + margin) {
      const distance = before.value + paddingTop - top;
      move(start.value - Math.max(step, Math.ceil(distance / ESTIMATED_HEIGHT) + buffer));
    } else if (after.value && remaining < after.value + paddingBottom + margin) {
      const distance = after.value + paddingBottom - remaining;
      move(start.value + Math.max(step, Math.ceil(distance / ESTIMATED_HEIGHT) + buffer));
    }
  }

  function resizedStart(viewport: HTMLElement, size: number): number {
    if (size >= end.value - start.value) return start.value;
    const height = viewport.clientHeight;
    if (viewport.scrollHeight - height - viewport.scrollTop <= 1) return count.value - size;
    if (viewport.scrollTop <= 0) return 0;

    // Resizing changes wrapping and padding. Keep the visible line in the new
    // range before replacing any of the old rows with estimated spacers.
    const center = viewport.getBoundingClientRect().top + height / 2;
    let low = start.value;
    let high = end.value - 1;
    while (low < high) {
      const mid = Math.floor((low + high) / 2);
      const line = elementAt(mid);
      if (!line) return start.value;
      if (line.getBoundingClientRect().bottom < center) low = mid + 1;
      else high = mid;
    }
    return low - Math.floor(size / 2);
  }

  function readPadding(viewport: HTMLElement): void {
    const style = getComputedStyle(viewport);
    paddingTop = parseFloat(style.paddingTop);
    paddingBottom = parseFloat(style.paddingBottom);
  }

  watch(panel, (element, _, cleanup) => {
    if (!element) return;
    const observer = new ResizeObserver(([entry]) => {
      if (element !== panel.value || !entry.contentRect.height) return;
      fullCapacity = rowCapacity(entry.contentRect.height);
      const size = expanding
        ? Math.min(fullCapacity, Math.max(capacity.value, fullCapacity - 2 * BUFFER + 2))
        : fullCapacity;
      const viewport = scroll.value;
      if (viewport && virtual.value && count.value > size) readPadding(viewport);
      move(viewport ? resizedStart(viewport, size) : start.value, size);
    });
    observer.observe(element);
    cleanup(() => observer.disconnect());
  }, { flush: "post" });

  watch(lines, (next, previous) => {
    revision++;
    if (next && previous && next.length === previous.length) return;
    cancelFill();
    start.value = 0;
    expanding = Boolean(next && next.length > fullCapacity && content()?.timing === "WORD" && !scroll.value);
    if (expanding) {
      capacity.value = fullCapacity - 2 * BUFFER + 2;
      if (canExpand()) scheduleFill();
    } else {
      capacity.value = fullCapacity;
    }
  }, { flush: "sync" });
  watch([scroll, virtual], ([viewport, enabled], _, cleanup) => {
    if (!viewport || !enabled) return;
    readPadding(viewport);
    viewport.addEventListener("scroll", onScroll, { passive: true });
    cleanup(() => viewport.removeEventListener("scroll", onScroll));
  }, { flush: "post" });
  onBeforeUnmount(() => {
    revision++;
    cancelFill();
  });

  return { rows, before, after, reveal, onFocus };
}
