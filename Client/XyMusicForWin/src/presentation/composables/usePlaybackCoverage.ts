import { nextTick, ref, watch } from "vue";

// Covering the library changes the computed style of every control beneath
// the player. Keep that work off the cover's first frame and release keyboard
// focus only after the underlying view accepts interaction again.
export function usePlaybackCoverage(expanded: () => boolean, queueOpen: () => boolean) {
  const covered = ref(expanded());
  let returnFocus: HTMLElement | null = null;
  watch(expanded, (open, _, cleanup) => {
    if (open && document.activeElement instanceof HTMLElement) returnFocus ??= document.activeElement;
    const update = () => {
      covered.value = open;
      if (open) return;
      const target = returnFocus;
      returnFocus = null;
      void nextTick(() => {
        if (!expanded() && !queueOpen() && target?.isConnected) target.focus({ preventScroll: true });
      });
    };
    if (covered.value === open || document.hidden || window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
      update();
      return;
    }
    const frame = window.requestAnimationFrame(update);
    cleanup(() => window.cancelAnimationFrame(frame));
  });
  return covered;
}
