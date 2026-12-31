import { nextTick, onScopeDispose, ref, watch } from "vue";
import { defineStore } from "pinia";
import type { PlayerBackdropMode, ThemePreference } from "../../application/ports/UserInterfacePreferences";
import { useApplicationServices } from "../services";
import { useToastStore } from "./toastStore";

export type Theme = "dark" | "light";
export type { ThemePreference } from "../../application/ports/UserInterfacePreferences";

export const useThemeStore = defineStore("theme", () => {
  const services = useApplicationServices();
  const toast = useToastStore();
  const desktopWindowController = services.desktopWindowController;
  const uiPreferences = services.uiPreferences;
  const theme = ref<Theme>("dark");
  const preference = ref<ThemePreference>(uiPreferences.readTheme());
  const windowBackdropEnabled = ref(uiPreferences.readWindowBackdropEnabled());
  const playerBarBackdropEnabled = ref(uiPreferences.readPlayerBarBackdropEnabled());
  const playerBackdropMode = ref(uiPreferences.readPlayerBackdropMode());
  let initialized = false;
  let mediaQuery: MediaQueryList | null = null;

  function initialize() {
    if (initialized) return;
    initialized = true;
    mediaQuery = window.matchMedia("(prefers-color-scheme: light)");
    const initialTheme = resolveTheme(preference.value, mediaQuery.matches);
    if (theme.value === initialTheme) applyTheme();
    else theme.value = initialTheme;
    mediaQuery.addEventListener("change", syncSystemTheme);
  }

  function applyTheme() {
    document.documentElement.dataset.theme = theme.value;
    document.documentElement.style.colorScheme = theme.value;
    const requested = theme.value;
    void desktopWindowController.setTheme(requested).catch(() => {
      if (initialized && requested === theme.value) toast.show("窗口主题同步失败", "warning");
    });
  }

  function toggle() {
    setPreference(theme.value === "dark" ? "light" : "dark");
  }

  function setPreference(value: ThemePreference): void {
    const target = resolveTheme(value, mediaQuery?.matches ?? false);
    if (
      !initialized
      || theme.value === target
      || document.hidden
      || window.matchMedia("(prefers-reduced-motion: reduce)").matches
      || typeof document.startViewTransition !== "function"
    ) {
      preference.value = value;
      return;
    }
    // Crossfade two rendered frames instead of repainting each glass layer,
    // gradient, icon and list row at every intermediate color.
    document.startViewTransition(() => {
      preference.value = value;
      return nextTick();
    });
  }

  function setWindowBackdropEnabled(enabled: boolean): void {
    windowBackdropEnabled.value = enabled;
    uiPreferences.writeWindowBackdropEnabled(enabled);
  }

  function setPlayerBarBackdropEnabled(enabled: boolean): void {
    if (playerBarBackdropEnabled.value === enabled) return;
    playerBarBackdropEnabled.value = enabled;
    uiPreferences.writePlayerBarBackdropEnabled(enabled);
  }

  function setPlayerBackdropMode(mode: PlayerBackdropMode): void {
    if (playerBackdropMode.value === mode) return;
    playerBackdropMode.value = mode;
    uiPreferences.writePlayerBackdropMode(mode);
  }

  function syncSystemTheme(event: MediaQueryListEvent): void {
    if (preference.value === "system") theme.value = event.matches ? "light" : "dark";
  }

  watch(preference, (value) => {
    uiPreferences.writeTheme(value);
    theme.value = resolveTheme(value, mediaQuery?.matches ?? window.matchMedia("(prefers-color-scheme: light)").matches);
  });
  // Apply theme changes in the same turn so first paint and native chrome agree.
  watch(theme, applyTheme, { flush: "sync" });

  onScopeDispose(() => {
    initialized = false;
    mediaQuery?.removeEventListener("change", syncSystemTheme);
    mediaQuery = null;
  });

  return {
    theme, preference, windowBackdropEnabled, playerBarBackdropEnabled, playerBackdropMode,
    initialize, toggle, setPreference, setWindowBackdropEnabled, setPlayerBarBackdropEnabled, setPlayerBackdropMode,
  };
});

function resolveTheme(preference: ThemePreference, systemLight: boolean): Theme {
  return preference === "system" ? systemLight ? "light" : "dark" : preference;
}
