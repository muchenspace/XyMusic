import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import { h } from "vue";
import VirtualTable from "@/components/VirtualTable.vue";

describe("VirtualTable", () => {
  it("renders only a small viewport window for a very large page", async () => {
    const items = Array.from({ length: 100_000 }, (_, id) => ({ id }));
    const wrapper = mount(VirtualTable<{ id: number }>, {
      props: {
        items,
        columns: 1,
        rowHeight: 40,
        overscan: 4,
        height: "200px",
        rowKey: (item) => item.id,
      },
      slots: {
        header: "<tr><th>Item</th></tr>",
        default: ({ item }) => h("tr", { "data-row": item.id }, [h("td", item.id)]),
      },
    });

    await wrapper.vm.$nextTick();

    expect(wrapper.findAll("tbody tr[data-row]").length).toBeLessThan(20);
    expect(wrapper.find("tbody tr[data-row=\"0\"]").exists()).toBe(true);
    expect(wrapper.find("tbody tr[data-row=\"99999\"]").exists()).toBe(false);

    const viewport = wrapper.element as HTMLElement;
    Object.defineProperty(viewport, "clientHeight", { configurable: true, value: 200 });
    Object.defineProperty(viewport, "scrollHeight", { configurable: true, value: 4_000_000 });
    Object.defineProperty(viewport, "scrollTop", { configurable: true, writable: true, value: 2_000_000 });
    await viewport.dispatchEvent(new Event("scroll"));
    await wrapper.vm.$nextTick();

    expect(wrapper.find("tbody tr[data-row=\"50000\"]").exists()).toBe(true);
    expect(wrapper.find("tbody tr[data-row=\"0\"]").exists()).toBe(false);
  });

  it("preserves scroll position across incremental updates and resets when the leading item changes", async () => {
    const items = Array.from({ length: 40 }, (_, id) => ({ id }));
    const wrapper = mount(VirtualTable<{ id: number }>, {
      props: { items, columns: 1, rowHeight: 40, height: "200px" },
      slots: {
        header: "<tr><th>Item</th></tr>",
        default: ({ item }) => h("tr", { "data-row": item.id }, [h("td", item.id)]),
      },
    });
    const viewport = wrapper.element as HTMLElement;
    Object.defineProperty(viewport, "clientHeight", { configurable: true, value: 200 });
    Object.defineProperty(viewport, "scrollHeight", { configurable: true, value: 1600 });
    Object.defineProperty(viewport, "scrollTop", { configurable: true, writable: true, value: 320 });
    await viewport.dispatchEvent(new Event("scroll"));
    await wrapper.vm.$nextTick();

    await wrapper.setProps({ items: [...items, { id: 40 }] });
    await wrapper.vm.$nextTick();
    expect(viewport.scrollTop).toBe(320);

    await wrapper.setProps({ items: Array.from({ length: 40 }, (_, id) => ({ id: id + 500 })) });
    await wrapper.vm.$nextTick();
    expect(viewport.scrollTop).toBe(0);
  });

  it("removes fixed height limits in fill mode and expands visible rows when container grows", async () => {
    const items = Array.from({ length: 200 }, (_, id) => ({ id }));
    const wrapper = mount(VirtualTable<{ id: number }>, {
      props: {
        items,
        columns: 1,
        rowHeight: 50,
        overscan: 1,
        fill: true,
        rowKey: (item) => item.id,
      },
      slots: {
        header: "<tr><th>Item</th></tr>",
        default: ({ item }) => h("tr", { "data-row": item.id }, [h("td", item.id)]),
      },
    });

    await wrapper.vm.$nextTick();

    const viewport = wrapper.element as HTMLElement;
    expect(viewport.style.height).toBe("");
    expect(viewport.style.maxHeight).toBe("");
    expect(viewport.className).toContain("flex-1");
    expect(viewport.className).toContain("min-h-0");

    Object.defineProperty(viewport, "clientHeight", { configurable: true, value: 900 });
    await viewport.dispatchEvent(new Event("scroll"));
    await wrapper.vm.$nextTick();

    expect(wrapper.findAll("tbody tr[data-row]").length).toBeGreaterThanOrEqual(18);
  });
});
