import { onScopeDispose, ref } from "vue";
import { defineStore } from "pinia";

export type ToastKind = "success" | "error" | "info" | "warning";

export interface ToastMessage {
  id: string;
  kind: ToastKind;
  title: string;
  detail?: string;
}

const MAX_TOASTS = 5;

export const useUiStore = defineStore("ui", () => {
  const sidebarOpen = ref(false);
  const routePending = ref(false);
  const toasts = ref<ToastMessage[]>([]);
  let sequence = 0;
  const timers = new Map<string, number>();

  function clearTimer(id: string): void {
    const timer = timers.get(id);
    if (timer === undefined) return;
    window.clearTimeout(timer);
    timers.delete(id);
  }

  function scheduleDismiss(id: string, kind: ToastKind): void {
    clearTimer(id);
    const timer = window.setTimeout(() => {
      timers.delete(id);
      toasts.value = toasts.value.filter((item) => item.id !== id);
    }, kind === "error" ? 8000 : 4500);
    timers.set(id, timer);
  }

  function notify(kind: ToastKind, title: string, detail?: string): void {
    const normalizedDetail = detail || undefined;
    const existing = toasts.value.find(
      (item) => item.kind === kind && item.title === title && item.detail === normalizedDetail,
    );
    if (existing) {
      scheduleDismiss(existing.id, kind);
      return;
    }

    while (toasts.value.length >= MAX_TOASTS) {
      const oldest = toasts.value[0];
      if (!oldest) break;
      dismiss(oldest.id);
    }

    const id = String(++sequence);
    const message: ToastMessage = normalizedDetail ? { id, kind, title, detail: normalizedDetail } : { id, kind, title };
    toasts.value.push(message);
    scheduleDismiss(id, kind);
  }

  function dismiss(id: string): void {
    clearTimer(id);
    toasts.value = toasts.value.filter((item) => item.id !== id);
  }

  function reset(): void {
    for (const timer of timers.values()) window.clearTimeout(timer);
    timers.clear();
    toasts.value = [];
    sidebarOpen.value = false;
    routePending.value = false;
  }

  onScopeDispose(reset);
  return { sidebarOpen, routePending, toasts, notify, dismiss, reset };
});
