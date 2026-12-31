import { computed, onScopeDispose, shallowRef } from "vue";
import { defineStore } from "pinia";
import { useApplicationServices } from "../services";
import { useToastStore } from "./toastStore";

/** A reactive presentation projection of the bounded application controller. */
export const useDesktopWindowStore = defineStore("desktop-window", () => {
  const controller = useApplicationServices().desktopWindowController;
  const state = shallowRef(controller.state());
  const unsubscribe = controller.subscribe((next) => { state.value = next; });

  const toast = useToastStore();
  let disposed = false;
  async function windowAction(action: () => Promise<void>, failure: string): Promise<void> {
    try {
      await action();
    } catch {
      // The controller has recorded the underlying native error.
      if (!disposed) toast.show(failure, "error");
    }
  }
  onScopeDispose(() => {
    disposed = true;
    unsubscribe();
  });

  return {
    maximized: computed(() => state.value.maximized),
    fullscreen: computed(() => state.value.fullscreen),
    miniMode: computed(() => state.value.miniMode),
    focused: computed(() => state.value.focused),
    setMiniMode: (enabled: boolean, canEnable?: () => boolean) => controller.setMiniMode(enabled, canEnable),
    minimize: () => windowAction(() => controller.minimize(), "无法最小化窗口"),
    toggleMaximize: () => windowAction(() => controller.toggleMaximize(), "无法调整窗口大小"),
    toggleFullscreen: () => windowAction(() => controller.toggleFullscreen(), "无法切换全屏模式"),
    close: () => windowAction(() => controller.close(), "无法将窗口隐藏到托盘"),
  };
});
