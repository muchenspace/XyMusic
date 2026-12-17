import { mount } from "@vue/test-utils";
import { nextTick } from "vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import WordByWordLyricText from "../src/shared/lyrics/WordByWordLyricText.vue";

describe("word-by-word lyric component layout", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("drops stale overlay geometry before rebuilding after a resize", async () => {
    let observerCallback!: ResizeObserverCallback;
    let observerInstance!: ResizeObserver;
    class ResizeObserverStub {
      constructor(callback: ResizeObserverCallback) {
        observerCallback = callback;
        observerInstance = this as unknown as ResizeObserver;
      }

      observe() {}
      unobserve() {}
      disconnect() {}
    }
    vi.stubGlobal("ResizeObserver", ResizeObserverStub);

    let wrapped = false;
    const layoutSize = () => wrapped
      ? { width: 10, height: 40 }
      : { width: 100, height: 20 };
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockImplementation(() => layoutSize().width);
    vi.spyOn(HTMLElement.prototype, "offsetHeight", "get").mockImplementation(() => layoutSize().height);
    vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockImplementation(() => domRect(
      0,
      0,
      layoutSize().width,
      layoutSize().height,
    ));
    const createRange = vi.spyOn(document, "createRange").mockImplementation(() => {
      let startOffset = 0;
      return {
        setStart(_node: Node, offset: number) { startOffset = offset; },
        setEnd() {},
        getClientRects() {
          const rect = wrapped
            ? domRect(0, startOffset * 20, 10, 20)
            : domRect(startOffset * 10, 0, 10, 20);
          return [rect] as unknown as DOMRectList;
        },
      } as unknown as Range;
    });

    const wrapper = mount(WordByWordLyricText, {
      props: {
        text: "AB",
        words: [
          { time: 0, endTime: 1, text: "A" },
          { time: 1, endTime: 2, text: "B" },
        ],
        progresses: [1, 1],
        containerClass: "test-lyric",
        highlightColor: "#ffffff",
      },
      slots: { default: () => "AB" },
    });

    await nextTick();
    await nextTick();
    const initialOverlay = wrapper.get(".word-by-word-lyric-overlay");
    expect(initialOverlay.element.tagName).toBe("SPAN");
    expect(wrapper.find("svg").exists()).toBe(false);
    expect(wrapper.find("foreignObject").exists()).toBe(false);
    expect(initialOverlay.attributes("style")).toContain('clip-path: path("M0 0H20V20H0Z")');
    observerCallback([{ contentRect: domRect(0, 0, 100, 20) } as ResizeObserverEntry], observerInstance);
    await wrapper.setProps({ progresses: [1, 0.5] });
    expect(wrapper.get(".word-by-word-lyric-overlay").attributes("style")).toContain('clip-path: path("M0 0H15V20H0Z")');
    expect(createRange).toHaveBeenCalledOnce();
    await wrapper.setProps({ progresses: [1, 1] });

    wrapped = true;
    // Multiple callbacks from the same resize must produce one measurement.
    observerCallback([], observerInstance);
    observerCallback([], observerInstance);
    observerCallback([], observerInstance);
    await nextTick();
    expect(wrapper.find(".word-by-word-lyric-overlay").exists()).toBe(false);

    await nextTick();
    const rebuiltOverlay = wrapper.get(".word-by-word-lyric-overlay");
    expect(rebuiltOverlay.attributes("style")).toContain('clip-path: path("M0 0H10V20H0Z M0 20H10V40H0Z")');
    expect(createRange).toHaveBeenCalledTimes(2);

    const staleObserver = observerCallback;
    const staleInstance = observerInstance;
    await wrapper.setProps({
      words: [{ time: 0, text: "AB", endTime: 2 }],
      progresses: [0.75],
    });
    await nextTick();
    expect(createRange).toHaveBeenCalledTimes(3);
    staleObserver([], staleInstance);
    await nextTick();
    await nextTick();
    expect(createRange).toHaveBeenCalledTimes(3);
    expect(wrapper.get(".word-by-word-lyric-overlay").attributes("style")).toContain('clip-path: path("M0 0H10V20H0Z M0 20H5V40H0Z")');
    observerCallback([], observerInstance);
    wrapper.unmount();
    await nextTick();
    expect(createRange).toHaveBeenCalledTimes(3);
  });
});

function domRect(left: number, top: number, width: number, height: number): DOMRect {
  return {
    x: left,
    y: top,
    left,
    top,
    right: left + width,
    bottom: top + height,
    width,
    height,
    toJSON: () => ({}),
  } as DOMRect;
}
