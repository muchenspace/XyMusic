import { createApp, defineComponent, h, nextTick } from "vue";
import { createPinia } from "pinia";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import { applicationServicesKey } from "../src/presentation/services";
import { useThemeStore } from "../src/presentation/stores/themeStore";

const initialDocumentTheme = document.documentElement.dataset.theme;
const initialColorScheme = document.documentElement.style.colorScheme;

describe("theme store", () => {
  afterEach(() => {
    vi.restoreAllMocks();
    if (initialDocumentTheme === undefined) delete document.documentElement.dataset.theme;
    else document.documentElement.dataset.theme = initialDocumentTheme;
    document.documentElement.style.colorScheme = initialColorScheme;
  });

  it("applies the initial system theme once and persists the window backdrop independently", async () => {
    const mediaQuery = {
      matches: true,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    } as unknown as MediaQueryList;
    vi.spyOn(window, "matchMedia").mockReturnValue(mediaQuery);
    const setTheme = vi.fn(async () => undefined);
    const writeWindowBackdropEnabled = vi.fn();
    const writePlayerBackdropMode = vi.fn();
    const writePlayerBarBackdropEnabled = vi.fn();
    const pinia = createPinia();
    const app = createApp(defineComponent({
      setup() {
        useThemeStore().initialize();
        return () => h("div");
      },
    }));
    app.use(pinia);
    app.provide(applicationServicesKey, {
      desktopWindowController: { setTheme },
      uiPreferences: {
        readTheme: () => "system",
        writeTheme: vi.fn(),
        readWindowBackdropEnabled: () => true,
        writeWindowBackdropEnabled,
        readPlayerBarBackdropEnabled: () => false,
        writePlayerBarBackdropEnabled,
        readPlayerBackdropMode: () => "static",
        writePlayerBackdropMode,
      },
    } as unknown as ApplicationServices);
    const element = document.createElement("div");
    document.body.appendChild(element);
    app.mount(element);
    await nextTick();

    expect(document.documentElement.dataset.theme).toBe("light");
    const theme = useThemeStore(pinia);
    expect(theme.playerBackdropMode).toBe("static");
    theme.setPlayerBackdropMode("theme");
    theme.setPlayerBackdropMode("theme");
    expect(writePlayerBackdropMode).toHaveBeenCalledExactlyOnceWith("theme");
    expect(theme.windowBackdropEnabled).toBe(true);
    expect(writeWindowBackdropEnabled).not.toHaveBeenCalled();
    expect(theme.playerBarBackdropEnabled).toBe(false);
    theme.setPlayerBarBackdropEnabled(true);
    theme.setPlayerBarBackdropEnabled(true);
    expect(writePlayerBarBackdropEnabled).toHaveBeenCalledExactlyOnceWith(true);
    expect(theme.playerBackdropMode).toBe("theme");
    theme.setWindowBackdropEnabled(false);
    await nextTick();
    expect(theme.windowBackdropEnabled).toBe(false);
    expect(theme.playerBarBackdropEnabled).toBe(true);
    expect(writeWindowBackdropEnabled).toHaveBeenCalledExactlyOnceWith(false);
    expect(setTheme).toHaveBeenCalledExactlyOnceWith("light");

    app.unmount();
    element.remove();
  });
});
