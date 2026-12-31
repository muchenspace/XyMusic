import { onScopeDispose, ref } from "vue";
import { defineStore } from "pinia";

export type ToastTone = "success" | "error" | "warning" | "info";
export interface ToastMessage { id: string; message: string; tone: ToastTone }

export const useToastStore = defineStore("toast", () => {
  const messages = ref<ToastMessage[]>([]);
  const timers = new Map<string, number>();
  let nextId = 1;

  function show(message: string, tone: ToastTone = "info", duration = 3200): string {
    const duplicate = messages.value.find(item => item.message === message && item.tone === tone);
    if (duplicate) {
      schedule(duplicate.id, duration);
      return duplicate.id;
    }

    // Success feedback belongs to the latest action. Keep warnings and
    // errors visible when several successful operations finish in a burst.
    if (tone === "success") {
      const previous = messages.value.find(item => item.tone === "success");
      if (previous) dismiss(previous.id);
    }
    if (messages.value.length >= MAX_TOASTS) {
      const oldest = messages.value.find(item => item.tone === "success" || item.tone === "info")
        ?? messages.value[0]!;
      dismiss(oldest.id);
    }
    const id = `toast-${nextId++}`;
    messages.value.push({ id, message, tone });
    schedule(id, duration);
    return id;
  }

  function schedule(id: string, duration: number): void {
    const timer = timers.get(id);
    if (timer !== undefined) window.clearTimeout(timer);
    timers.delete(id);
    if (duration > 0) timers.set(id, window.setTimeout(() => dismiss(id), duration));
  }

  function dismiss(id: string): void {
    schedule(id, 0);
    messages.value = messages.value.filter((message) => message.id !== id);
  }

  function clear(): void {
    for (const timer of timers.values()) window.clearTimeout(timer);
    timers.clear();
    messages.value = [];
  }

  onScopeDispose(clear);

  return { messages, show, dismiss, clear };
});

const MAX_TOASTS = 3;
