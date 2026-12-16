import { invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
import type { DesktopTheme, DesktopWindow } from "../../application/ports/DesktopWindow";
import { SerialTaskQueue } from "../../shared/scheduling/SerialTaskQueue";

export class TauriDesktopWindow implements DesktopWindow {
  private readonly windowModeTransitions = new SerialTaskQueue();

  async minimize(): Promise<void> {
    if (isTauriRuntime()) await getCurrentWindow().minimize();
  }

  toggleMaximize(): Promise<void> {
    return this.windowModeTransitions.run(async () => {
      if (!isTauriRuntime()) return;
      await invoke("toggle_main_window_maximize");
    });
  }

  toggleFullscreen(): Promise<void> {
    return this.windowModeTransitions.run(async () => {
      if (!isTauriRuntime()) return;
      await invoke("toggle_main_window_fullscreen");
    });
  }

  async isMaximized(): Promise<boolean> {
    return isTauriRuntime() ? getCurrentWindow().isMaximized() : false;
  }

  async isFullscreen(): Promise<boolean> {
    return isTauriRuntime() ? getCurrentWindow().isFullscreen() : false;
  }

  async isFocused(): Promise<boolean> {
    if (!isTauriRuntime()) return browserWindowFocused();
    const appWindow = getCurrentWindow();
    const [focused, visible, minimized] = await Promise.all([
      appWindow.isFocused(),
      appWindow.isVisible(),
      appWindow.isMinimized(),
    ]);
    return focused && visible && !minimized;
  }

  async close(): Promise<void> {
    if (isTauriRuntime()) await invoke("hide_main_window");
  }

  async onResized(listener: () => void): Promise<() => void> {
    return isTauriRuntime() ? getCurrentWindow().onResized(listener) : () => undefined;
  }

  async onFocusChanged(listener: (focused: boolean) => void): Promise<() => void> {
    if (isTauriRuntime()) {
      return getCurrentWindow().onFocusChanged(({ payload }) => listener(payload));
    }
    const sync = () => listener(browserWindowFocused());
    const blur = () => listener(false);
    window.addEventListener("focus", sync);
    window.addEventListener("blur", blur);
    document.addEventListener("visibilitychange", sync);
    return () => {
      window.removeEventListener("focus", sync);
      window.removeEventListener("blur", blur);
      document.removeEventListener("visibilitychange", sync);
    };
  }

  async setTheme(theme: DesktopTheme): Promise<void> {
    if (!isTauriRuntime()) return;
    const appWindow = getCurrentWindow() as ReturnType<typeof getCurrentWindow> & { setTheme?: (value: DesktopTheme) => Promise<void> };
    await appWindow.setTheme?.(theme);
  }

  setMiniMode(enabled: boolean): Promise<void> {
    return this.windowModeTransitions.run(async () => {
      if (!isTauriRuntime()) return;
      await invoke("set_mini_mode", { enabled });
    });
  }
}

function isTauriRuntime(): boolean {
  return "__TAURI_INTERNALS__" in window;
}

function browserWindowFocused(): boolean {
  return typeof document === "undefined" ? true : !document.hidden && document.hasFocus();
}
