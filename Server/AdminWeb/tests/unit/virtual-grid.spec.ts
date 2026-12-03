import { h } from "vue";
import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import VirtualGrid from "@/components/VirtualGrid.vue";

describe("VirtualGrid", () => {
  it("keeps large card pages bounded to the visible rows", async () => {
    const items = Array.from({ length: 100_000 }, (_, id) => ({ id }));
    const wrapper = mount(VirtualGrid<{ id: number }>, {
      props: {
        items,
        itemHeight: 120,
        minItemWidth: 200,
        gap: 10,
        overscan: 1,
        height: "240px",
        rowKey: (item) => item.id,
      },
      slots: {
        default: ({ item }) => h("article", { "data-card": item.id }, String(item.id)),
      },
    });

    await wrapper.vm.$nextTick();

    expect(wrapper.findAll("article[data-card]").length).toBeLessThan(20);
    expect(wrapper.find("article[data-card=\"0\"]").exists()).toBe(true);
    expect(wrapper.find("article[data-card=\"99999\"]").exists()).toBe(false);

    const viewport = wrapper.element as HTMLElement;
    Object.defineProperty(viewport, "clientWidth", { configurable: true, value: 500 });
    Object.defineProperty(viewport, "clientHeight", { configurable: true, value: 240 });
    Object.defineProperty(viewport, "scrollTop", { configurable: true, writable: true, value: 0 });
    await viewport.dispatchEvent(new Event("scroll"));
    await wrapper.vm.$nextTick();
    viewport.scrollTop = 1_200_000;
    await viewport.dispatchEvent(new Event("scroll"));
    await wrapper.vm.$nextTick();
    expect(wrapper.find("article[data-card=\"20000\"]").exists()).toBe(true);
    expect(wrapper.find("article[data-card=\"0\"]").exists()).toBe(false);
  });

  it("preserves scroll position when items append without changing head identity and resets on dataset switch", async () => {
    const items = Array.from({ length: 40 }, (_, id) => ({ id }));
    const wrapper = mount(VirtualGrid<{ id: number }>, {
      props: {
        items,
        itemHeight: 100,
        minItemWidth: 200,
        height: "200px",
      },
      slots: {
        default: ({ item }) => h("article", { "data-card": item.id }, String(item.id)),
      },
    });
    const viewport = wrapper.element as HTMLElement;
    Object.defineProperty(viewport, "clientWidth", { configurable: true, value: 450 });
    Object.defineProperty(viewport, "clientHeight", { configurable: true, value: 200 });
    Object.defineProperty(viewport, "scrollHeight", { configurable: true, value: 2000 });
    Object.defineProperty(viewport, "scrollTop", { configurable: true, writable: true, value: 400 });
    await viewport.dispatchEvent(new Event("scroll"));
    await wrapper.vm.$nextTick();

    await wrapper.setProps({ items: [...items, { id: 40 }] });
    await wrapper.vm.$nextTick();
    expect(viewport.scrollTop).toBe(400);

    await wrapper.setProps({ items: Array.from({ length: 40 }, (_, id) => ({ id: id + 1000 })) });
    await wrapper.vm.$nextTick();
    expect(viewport.scrollTop).toBe(0);
  });

  it("removes fixed height limits in fill mode and relies on flex container sizing", async () => {
    const items = Array.from({ length: 120 }, (_, id) => ({ id }));
    const wrapper = mount(VirtualGrid<{ id: number }>, {
      props: {
        items,
        itemHeight: 120,
        minItemWidth: 200,
        overscan: 1,
        fill: true,
        rowKey: (item) => item.id,
      },
      slots: {
        default: ({ item }) => h("article", { "data-card": item.id }, String(item.id)),
      },
    });

    await wrapper.vm.$nextTick();

    const viewport = wrapper.element as HTMLElement;
    expect(viewport.style.height).toBe("");
    expect(viewport.style.maxHeight).toBe("");
    expect(viewport.className).toContain("flex-1");
    expect(viewport.className).toContain("min-h-0");
  });
});
