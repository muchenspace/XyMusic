import { mount } from "@vue/test-utils";
import { defineComponent, h, KeepAlive, nextTick, ref } from "vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import PaginationFooter from "../src/presentation/components/ui/PaginationFooter.vue";
import { usePlaybackCoverage } from "../src/presentation/composables/usePlaybackCoverage";
import { useViewEffect } from "../src/presentation/composables/useViewEffect";

afterEach(() => vi.unstubAllGlobals());

describe("cached library pages", () => {
  it("cancels interrupted coverage, restores focus and leaves no pending frame on unmount", async () => {
    const frames = new Map<number, FrameRequestCallback>();
    let id = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => { frames.set(++id, callback); return id; });
    vi.stubGlobal("cancelAnimationFrame", (handle: number) => frames.delete(handle));
    const expanded = ref(false);
    const host = mount(defineComponent({
      setup() {
        const covered = usePlaybackCoverage(() => expanded.value, () => false);
        return () => h("section", [h("button", { inert: covered.value || undefined }), h("input")]);
      },
    }), { attachTo: document.body });
    const frame = async () => {
      for (const [key, callback] of frames) { frames.delete(key); callback(0); }
      await nextTick();
    };
    const button = host.get("button");
    button.element.focus();
    expanded.value = true;
    await nextTick();
    host.get("input").element.focus();
    expanded.value = false;
    await nextTick();
    await nextTick();
    expect(frames.size).toBe(0);
    expect(document.activeElement).toBe(button.element);
    expanded.value = true;
    await nextTick();
    await frame();
    expect(button.attributes("inert")).toBeDefined();
    host.get("input").element.focus();
    expanded.value = false;
    await nextTick();
    await frame();
    await nextTick();
    expect(button.attributes("inert")).toBeUndefined();
    expect(document.activeElement).toBe(button.element);
    expanded.value = true;
    await nextTick();
    expect(frames.size).toBe(1);
    host.unmount();
    expect(frames.size).toBe(0);
  });

  it("maintains a single subscription through activation, suspension and final release", async () => {
    const shown = ref(true);
    const release = vi.fn();
    const subscribe = vi.fn(() => release);
    const Content = defineComponent({
      setup() {
        useViewEffect(subscribe);
        return () => h("div");
      },
    });
    const app = mount(defineComponent({
      setup: () => () => h(KeepAlive, null, { default: () => shown.value ? h(Content) : null }),
    }));
    expect(subscribe).toHaveBeenCalledOnce();
    shown.value = false;
    await nextTick();
    expect(release).toHaveBeenCalledOnce();
    shown.value = true;
    await nextTick();
    expect(subscribe).toHaveBeenCalledTimes(2);
    app.unmount();
    expect(release).toHaveBeenCalledTimes(2);
  });

  it("rejects callbacks for an old cursor or inactive page, and keeps a failed load manual", async () => {
    const observers: Observer[] = [];
    class Observer {
      disconnect = vi.fn();
      observe = vi.fn();
      constructor(readonly notify: (entries: { isIntersecting: boolean }[]) => void) { observers.push(this); }
      enter() { this.notify([{ isIntersecting: true }]); }
    }
    vi.stubGlobal("IntersectionObserver", Observer);
    const shown = ref(true);
    const pageKey = ref("page-1");
    const error = ref("");
    const load = vi.fn();
    const app = mount(defineComponent({
      setup: () => () => h(KeepAlive, null, {
        default: () => shown.value ? h(PaginationFooter, {
          hasMore: true, loading: false, pageKey: pageKey.value, error: error.value, onLoadMore: load,
        }) : null,
      }),
    }));
    try {
      expect(observers).toHaveLength(1);
      pageKey.value = "page-2";
      await nextTick();
      expect(observers[0]!.disconnect).toHaveBeenCalledOnce();
      observers[0]!.enter();
      expect(load).not.toHaveBeenCalled();
      observers[1]!.enter();
      expect(load).toHaveBeenCalledOnce();
      shown.value = false;
      await nextTick();
      expect(observers[1]!.disconnect).toHaveBeenCalledOnce();
      observers[1]!.enter();
      expect(load).toHaveBeenCalledOnce();
      error.value = "network";
      shown.value = true;
      await nextTick();
      expect(observers).toHaveLength(2);
      await app.get("button").trigger("click");
      expect(load).toHaveBeenCalledTimes(2);
      error.value = "";
      await nextTick();
      expect(observers).toHaveLength(3);
    } finally {
      app.unmount();
    }
    expect(observers.at(-1)!.disconnect).toHaveBeenCalledOnce();
  });
});
