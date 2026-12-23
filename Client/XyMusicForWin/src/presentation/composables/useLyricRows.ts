import { computed, nextTick, onBeforeUnmount, ref, watch, type Ref } from "vue";
import type { LyricLine } from "../../domain/music";

// Only unseen rows use this estimate. Wrapped words and translations keep
// their natural heights, including during a font or window size change.
const ESTIMATED_HEIGHT = 80;
const MIN_HEIGHT = 50;
const BUFFER = 16;
const STEP = 10;

export function useLyricRows(
  lines: () => readonly LyricLine[] | undefined,
  scroll: Ref<HTMLElement | null>,
  elementAt: (index: number) => HTMLElement | undefined,
  shiftCoordinates: (delta: number) => void,
) {
  const start = ref(0);
  const capacity = ref(windowCapacity());
  const count = computed(() => lines()?.length ?? 0);
  const virtual = computed(() => count.value > Math.max(80, capacity.value));
  const end = computed(() => virtual.value ? Math.min(count.value, start.value + capacity.value) : count.value);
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

  function windowCapacity(): number {
    return Math.ceil(window.innerHeight / MIN_HEIGHT) + 2 * BUFFER;
  }

  function move(requested: number, size = capacity.value, edge?: "start" | "end"): void {
    const next = count.value > Math.max(80, size)
      ? Math.max(0, Math.min(requested, count.value - size))
      : 0;
    if (next === start.value && size === capacity.value) return;
    const viewport = scroll.value;
    const sharedIndex = Math.max(next, start.value);
    const anchor = sharedIndex < Math.min(end.value, next + size) ? elementAt(sharedIndex) : undefined;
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

  function reveal(index: number): void {
    if (!virtual.value || index < 0 || index >= count.value) return;
    if (index < start.value || index >= end.value) move(index - Math.floor(capacity.value / 2));
  }

  function onFocus(index: number): void {
    // Tab can advance past the mounted range before the browser delivers scroll.
    if (!virtual.value) return;
    if (index - start.value < STEP) move(start.value - STEP);
    else if (end.value - index <= STEP) move(start.value + STEP);
  }

  function onScroll(): void {
    const viewport = scroll.value;
    if (!virtual.value || !viewport) return;
    const top = viewport.scrollTop;
    const remaining = viewport.scrollHeight - top - viewport.clientHeight;
    const margin = (BUFFER - STEP) * MIN_HEIGHT;
    if (top <= 0) move(0, capacity.value, "start");
    else if (remaining <= 1) move(count.value, capacity.value, "end");
    else if (before.value && top < before.value + paddingTop + margin) {
      const distance = before.value + paddingTop - top;
      move(start.value - Math.max(STEP, Math.ceil(distance / ESTIMATED_HEIGHT) + BUFFER));
    } else if (after.value && remaining < after.value + paddingBottom + margin) {
      const distance = after.value + paddingBottom - remaining;
      move(start.value + Math.max(STEP, Math.ceil(distance / ESTIMATED_HEIGHT) + BUFFER));
    }
  }

  function resize(): void {
    if (scroll.value && virtual.value) {
      const style = getComputedStyle(scroll.value);
      paddingTop = parseFloat(style.paddingTop) || 0;
      paddingBottom = parseFloat(style.paddingBottom) || 0;
    }
    move(start.value, windowCapacity());
  }

  watch(lines, (next, previous) => {
    revision++;
    if (!next || !previous || next.length !== previous.length) start.value = 0;
  }, { flush: "sync" });
  watch([scroll, virtual], ([viewport, enabled], _, cleanup) => {
    if (!viewport || !enabled) return;
    resize();
    viewport.addEventListener("scroll", onScroll, { passive: true });
    window.addEventListener("resize", resize);
    cleanup(() => {
      viewport.removeEventListener("scroll", onScroll);
      window.removeEventListener("resize", resize);
    });
  }, { flush: "post" });
  onBeforeUnmount(() => { revision++; });

  return { rows, before, after, reveal, onFocus };
}
