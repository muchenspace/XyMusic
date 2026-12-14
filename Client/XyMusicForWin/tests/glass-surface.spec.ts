import { mount } from "@vue/test-utils";
import { nextTick } from "vue";
import { afterEach, expect, it, vi } from "vitest";
import GlassSurface from "../src/presentation/components/ui/GlassSurface.vue";

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

it("bends opposite sides inward, diffuses the center and keeps the map when only the tint changes", async () => {
  let resize!: (width: number, height: number) => void;
  const disconnect = vi.fn();
  vi.stubGlobal("ResizeObserver", class {
    constructor(callback: ResizeObserverCallback) {
      resize = (width, height) => callback([{ contentRect: { width, height } } as ResizeObserverEntry], this as unknown as ResizeObserver);
    }
    observe() {}
    disconnect = disconnect;
  });
  const putImageData = vi.fn();
  const context = {
    createImageData: (width: number, height: number) => ({ data: new Uint8ClampedArray(width * height * 4) }),
    putImageData,
  };
  vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(context as unknown as CanvasRenderingContext2D);
  vi.spyOn(HTMLCanvasElement.prototype, "toDataURL").mockReturnValue("data:image/png;base64,AA==");
  vi.useFakeTimers();
  const wrapper = mount(GlassSurface);
  try {
    resize(0, 0);
    expect(putImageData).not.toHaveBeenCalled();
    resize(864, 76);
    await nextTick();
    const data = putImageData.mock.calls[0]![0].data as Uint8ClampedArray;
    const channel = (x: number, y: number, index: number) => data[4 * (864 * y + x) + index]!;
    expect(channel(0, 38, 0)).toBeGreaterThan(200);
    expect(channel(863, 38, 0)).toBeLessThan(55);
    expect(channel(432, 0, 1)).toBeGreaterThan(200);
    expect(channel(432, 75, 1)).toBeLessThan(55);
    expect(channel(432, 38, 0)).toBe(128);
    expect(channel(432, 38, 1)).toBe(128);
    expect(channel(432, 38, 2)).toBe(255);
    expect(wrapper.get("feImage").attributes("width")).toBe("864");
    expect(wrapper.get("feImage").attributes("height")).toBe("76");
    await wrapper.setProps({ refraction: 18 });
    expect(wrapper.get("feDisplacementMap").attributes("scale")).toBe("18");
    expect(putImageData).toHaveBeenCalledOnce();
    resize(765, 72);
    resize(720, 68);
    await nextTick();
    expect(wrapper.get("feImage").attributes("width")).toBe("720");
    expect(wrapper.get("feImage").attributes("height")).toBe("68");
    expect(putImageData).toHaveBeenCalledOnce();
    vi.advanceTimersByTime(100);
    expect(putImageData).toHaveBeenCalledTimes(2);
    resize(864, 76);
    vi.advanceTimersByTime(100);
    expect(putImageData).toHaveBeenCalledTimes(2);
    resize(800, 74);
  } finally {
    wrapper.unmount();
  }
  expect(disconnect).toHaveBeenCalledOnce();
  vi.advanceTimersByTime(100);
  expect(putImageData).toHaveBeenCalledTimes(2);
});
