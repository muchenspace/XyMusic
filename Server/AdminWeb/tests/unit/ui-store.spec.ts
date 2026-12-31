import { createPinia } from "pinia";
import { afterEach, expect, it, vi } from "vitest";
import { useUiStore } from "@/stores/ui";

afterEach(() => { vi.useRealTimers(); });

it("owns one expiry timer per visible toast and releases every timer on disposal", () => {
  vi.useFakeTimers();
  const store = useUiStore(createPinia());
  store.notify("success", "完成");
  store.notify("success", "完成");
  expect(vi.getTimerCount()).toBe(1);
  for (let i = 0; i < 12; i++) store.notify("info", String(i));
  expect(store.toasts).toHaveLength(5);
  expect(vi.getTimerCount()).toBe(5);
  store.$dispose();
  expect(vi.getTimerCount()).toBe(0);
});
