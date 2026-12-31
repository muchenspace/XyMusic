import { watch, type Ref } from "vue";
import { useViewEffect } from "./useViewEffect";

interface IndexedRow { readonly index: number }

/** Animate retained rows from their last visible positions, including a move interrupted by another move. */
export function useRowMovement<Row extends IndexedRow>(
  group: Ref<HTMLElement | null>,
  rows: Readonly<Ref<readonly Row[]>>,
  options: {
    height: number;
    key: (row: Row) => string;
    attribute: "data-entry-id" | "data-queue-key";
    enabled: () => boolean;
    excluded?: () => string | null;
  },
) {
  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
  const running = new Map<string, Animation>();

  function cancel(id: string): void {
    running.get(id)?.cancel();
    running.delete(id);
  }
  function cancelAll(): void {
    for (const id of running.keys()) cancel(id);
  }
  function syncMotion(): void {
    if (reducedMotion.matches) cancelAll();
  }

  watch(rows, (next, previous) => {
    if (!options.enabled() || !group.value || reducedMotion.matches) {
      cancelAll();
      return;
    }
    if (running.size) {
      const visible = new Set(next.map(options.key));
      for (const id of running.keys()) if (!visible.has(id)) cancel(id);
    }
    const previousPositions = new Map(previous.map(row => [options.key(row), row.index]));
    const excluded = options.excluded?.();
    const shifts = new Map<string, number>();
    for (const row of next) {
      const id = options.key(row);
      const before = previousPositions.get(id);
      if (before === undefined || before === row.index || id === excluded) continue;
      shifts.set(id, (before - row.index) * options.height);
    }
    if (!shifts.size) return;

    // All geometry reads finish before cancelling or starting any animations.
    const plans: Array<{ id: string; element: HTMLElement; shift: number }> = [];
    for (const element of group.value.querySelectorAll<HTMLElement>(`[${options.attribute}]`)) {
      const id = element.getAttribute(options.attribute);
      if (id === null || typeof element.animate !== "function") continue;
      const shift = shifts.get(id);
      if (shift === undefined) continue;
      const existing = running.get(id);
      const transform = existing && existing.playState !== "finished" ? getComputedStyle(element).transform : "";
      const offset = transform && transform !== "none" ? new DOMMatrixReadOnly(transform).m42 : 0;
      plans.push({ id, element, shift: shift + offset });
    }
    for (const { id, element, shift } of plans) {
      cancel(id);
      const animation = element.animate({ transform: [`translateY(${shift}px)`, "translateY(0)"] }, {
        duration: 150, easing: "cubic-bezier(0.2, 0, 0, 1)",
      });
      running.set(id, animation);
      animation.onfinish = animation.oncancel = () => {
        if (running.get(id) === animation) running.delete(id);
      };
    }
  }, { flush: "post" });
  watch(group, cancelAll, { flush: "sync" });
  useViewEffect(() => {
    reducedMotion.addEventListener("change", syncMotion);
    return () => {
      reducedMotion.removeEventListener("change", syncMotion);
      cancelAll();
    };
  });
  return { cancel };
}
