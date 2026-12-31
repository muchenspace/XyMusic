import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useToastStore } from "../src/presentation/stores/toastStore";

describe("transient action feedback", () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it("preserves a warning while replacing old success feedback", () => {
    const store = useToastStore(createPinia());
    store.show("同步待重试", "warning");
    for (const action of ["已添加", "已移除", "已保存"]) store.show(action, "success");
    expect(store.messages.map(item => item.message)).toEqual(["同步待重试", "已保存"]);
    expect(vi.getTimerCount()).toBe(2);
    store.$dispose();
    expect(vi.getTimerCount()).toBe(0);
  });

  it("extends repeated feedback without stacking or stale timeout callbacks", () => {
    const store = useToastStore(createPinia());
    const id = store.show("离线", "error", 500);
    vi.advanceTimersByTime(400);
    expect(store.show("离线", "error", 500)).toBe(id);
    vi.advanceTimersByTime(400);
    expect(store.messages).toHaveLength(1);
    vi.advanceTimersByTime(100);
    expect(store.messages).toHaveLength(0);
    store.$dispose();
  });
});
