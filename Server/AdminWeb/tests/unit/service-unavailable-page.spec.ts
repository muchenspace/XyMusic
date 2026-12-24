import { VueQueryPlugin, QueryClient } from "@tanstack/vue-query";
import { flushPromises, mount } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import ServiceUnavailablePage from "@/pages/ServiceUnavailablePage.vue";
import { adminServices } from "@/app/bootstrap";
import { adminServicesKey } from "@/presentation/admin-services";
import { useAuthStore } from "@/stores/auth";

describe("ServiceUnavailablePage", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("stays on the unavailable page when setup is ready but the admin session probe still fails", async () => {
    vi.spyOn(adminServices.setup, "status").mockResolvedValue({
      setupRequired: false,
      configured: true,
      configurationSource: "managed",
      platform: "linux",
      runtime: { phase: "READY", generation: 1, source: "managed" },
    });
    const pinia = createPinia();
    setActivePinia(pinia);

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: "/unavailable", name: "service-unavailable", component: ServiceUnavailablePage },
        { path: "/dashboard", name: "dashboard", component: { template: "<div>dashboard</div>" } },
      ],
    });
    await router.push({ path: "/unavailable", query: { redirect: "/dashboard" } });
    await router.isReady();
    const replaceSpy = vi.spyOn(router, "replace");

    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = mount(ServiceUnavailablePage, {
      global: {
        provide: { [adminServicesKey as symbol]: adminServices },
        plugins: [pinia, router, [VueQueryPlugin, { queryClient: client }]],
      },
    });
    const auth = useAuthStore(pinia);
    vi.spyOn(auth, "ensureSession").mockRejectedValueOnce(new Error("503 Service Unavailable"));
    await flushPromises();

    expect(auth.ensureSession).toHaveBeenCalledWith(true);
    expect(replaceSpy).not.toHaveBeenCalled();
    expect(router.currentRoute.value.path).toBe("/unavailable");

    vi.spyOn(auth, "ensureSession").mockResolvedValueOnce(null);
    await wrapper.get("button").trigger("click");
    await flushPromises();

    expect(replaceSpy).toHaveBeenCalledWith("/dashboard");
    wrapper.unmount();
    client.clear();
  });
});
