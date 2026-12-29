import { isTauri } from "@tauri-apps/api/core";
import { emitTo, listen, type UnlistenFn } from "@tauri-apps/api/event";
import type { PageHideListener, PageLifecycle } from "../../application/ports/PageLifecycle";

export class BrowserPageLifecycle implements PageLifecycle {
  private readonly listeners = new Set<PageHideListener>();
  private exitSubscription?: Promise<UnlistenFn | void>;

  onPageHide(listener: PageHideListener): () => void {
    if (!this.listeners.size) {
      window.addEventListener("pagehide", this.flush);
      if (isTauri()) {
        this.exitSubscription = listen("desktop://before-exit", this.beforeExit, { target: "main" })
          .catch(reportError);
      }
    }
    this.listeners.add(listener);
    return () => {
      if (!this.listeners.delete(listener) || this.listeners.size) return;
      window.removeEventListener("pagehide", this.flush);
      void this.exitSubscription?.then(remove => remove?.()).catch(reportError);
      this.exitSubscription = undefined;
    };
  }

  private readonly flush = async (): Promise<void> => {
    const results = await Promise.allSettled(Array.from(this.listeners, async listener => listener()));
    for (const result of results) {
      if (result.status === "rejected") reportError(result.reason);
    }
  };

  private readonly beforeExit = () => {
    void this.flush().then(() => emitTo({ kind: "App" }, "desktop://exit-ready")).catch(reportError);
  };
}
