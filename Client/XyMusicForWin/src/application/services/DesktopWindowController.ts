import type { Diagnostics } from "../ports/Diagnostics";
import type { DesktopTheme, DesktopWindow } from "../ports/DesktopWindow";
import type {
  DesktopWindowController as DesktopWindowControllerPort,
  DesktopWindowControllerState as DesktopWindowState,
} from "../ports/DesktopWindowController";
import type { TaskScheduler } from "../ports/TaskScheduler";
import type { FailurePresenter } from "../ports/FailurePresenter";
import { SerialTaskQueue } from "../../shared/scheduling/SerialTaskQueue";

export type { DesktopWindowControllerState as DesktopWindowState } from "../ports/DesktopWindowController";

/**
 * Owns native window state observation and exposes one bounded state stream
 * to presentation. Resize bursts become a single trailing native refresh.
 */
export class DesktopWindowController implements DesktopWindowControllerPort {
  private readonly commandQueue = new SerialTaskQueue();
  private readonly listeners = new Set<(state: DesktopWindowState) => void>();
  private stateValue: DesktopWindowState = Object.freeze({
    maximized: false,
    fullscreen: false,
    miniMode: false,
    focused: false,
  });
  private miniModeRequest = 0;
  private miniModeRequested = false;
  private nativeMiniMode = false;
  private initializePromise: Promise<void> | undefined;
  private initialized = false;
  private removeResizeListener: (() => void) | undefined;
  private removeFocusListener: (() => void) | undefined;
  private cancelRefresh: (() => void) | undefined;
  private stateRevision = 0;
  private focusRevision = 0;
  private disposed = false;

  constructor(
    private readonly desktopWindow: DesktopWindow,
    private readonly diagnostics: Diagnostics,
    private readonly scheduler: TaskScheduler,
    private readonly presentFailure: FailurePresenter,
  ) {}

  state(): DesktopWindowState {
    return this.stateValue;
  }

  subscribe(listener: (state: DesktopWindowState) => void): () => void {
    if (this.disposed) return () => undefined;
    this.listeners.add(listener);
    listener(this.stateValue);
    void this.initialize();
    return () => this.listeners.delete(listener);
  }

  initialize(): Promise<void> {
    if (this.disposed || this.initialized) return Promise.resolve();
    if (this.initializePromise) return this.initializePromise;
    let initialization!: Promise<void>;
    initialization = Promise.all([
      this.refreshState(),
      this.registerResizeListener(),
      this.initializeFocusObservation(),
    ]).then(() => undefined).finally(() => {
      if (this.initializePromise === initialization) this.initializePromise = undefined;
      if (!this.disposed) this.initialized = true;
    });
    this.initializePromise = initialization;
    return initialization;
  }

  minimize(): Promise<void> {
    return this.runCommand("minimize the window", () => this.desktopWindow.minimize());
  }

  toggleMaximize(): Promise<void> {
    return this.runCommand("toggle window maximization", () => this.desktopWindow.toggleMaximize(), true);
  }

  toggleFullscreen(): Promise<void> {
    return this.runCommand("toggle window fullscreen mode", () => this.desktopWindow.toggleFullscreen(), true);
  }

  close(): Promise<void> {
    return this.runCommand("hide the main window", () => this.desktopWindow.close());
  }

  setTheme(theme: DesktopTheme): Promise<void> {
    return this.runCommand("apply the window theme", () => this.desktopWindow.setTheme(theme));
  }

  setMiniMode(enabled: boolean, canEnable?: () => boolean): Promise<void> {
    if (this.disposed || (enabled && canEnable && !canEnable())) return Promise.resolve();
    const request = ++this.miniModeRequest;
    this.miniModeRequested = true;
    return this.applyMiniMode(enabled, request, canEnable);
  }

  resetMiniMode(): Promise<void> {
    if (this.disposed || (!this.miniModeRequested && !this.nativeMiniMode && !this.stateValue.miniMode)) {
      return Promise.resolve();
    }
    const request = ++this.miniModeRequest;
    this.miniModeRequested = true;
    const resetting = this.applyMiniMode(false, request, undefined, true);
    this.updateState({ miniMode: false });
    return resetting;
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.stateRevision += 1;
    this.focusRevision += 1;
    this.cancelRefresh?.();
    this.cancelRefresh = undefined;
    this.removeResizeListener?.();
    this.removeResizeListener = undefined;
    this.removeFocusListener?.();
    this.removeFocusListener = undefined;
    this.listeners.clear();
  }

  private applyMiniMode(
    enabled: boolean,
    request: number,
    canEnable?: () => boolean,
    resetting = false,
  ): Promise<void> {
    return this.commandQueue.run(async () => {
      if (this.disposed) return;
      try {
        const requestedMode = enabled && (canEnable?.() ?? true);
        if (!enabled || requestedMode || this.nativeMiniMode) {
          this.invalidateWindowState();
          await this.desktopWindow.setMiniMode(requestedMode);
          this.nativeMiniMode = requestedMode;
        }
        if (this.disposed || request !== this.miniModeRequest) return;
        if (requestedMode && canEnable?.() === false) {
          // The current track can disappear while the native transition is in flight.
          await this.desktopWindow.setMiniMode(false);
          this.nativeMiniMode = false;
          if (this.disposed || request !== this.miniModeRequest) return;
        }
        this.updateState({ miniMode: this.nativeMiniMode });
        this.scheduleStateRefresh();
      } catch (cause) {
        if (!this.disposed && request === this.miniModeRequest) {
          if (!resetting) this.updateState({ miniMode: this.nativeMiniMode });
          this.diagnostics.error("window", this.presentFailure(cause, "miniMode"));
        }
      } finally {
        if (request === this.miniModeRequest) this.miniModeRequested = false;
      }
    });
  }

  private async registerResizeListener(): Promise<void> {
    try {
      const remove = await this.desktopWindow.onResized(() => this.scheduleStateRefresh());
      if (this.disposed) {
        remove();
        return;
      }
      this.removeResizeListener = remove;
    } catch (cause) {
      if (!this.disposed) this.report("observe native window changes", cause);
    }
  }

  private async initializeFocusObservation(): Promise<void> {
    await this.registerFocusListener();
    await this.refreshFocus();
  }

  private async registerFocusListener(): Promise<void> {
    try {
      const remove = await this.desktopWindow.onFocusChanged((focused) => {
        if (this.disposed) return;
        this.focusRevision += 1;
        this.updateState({ focused });
      });
      if (this.disposed) {
        remove();
        return;
      }
      this.removeFocusListener = remove;
    } catch (cause) {
      if (!this.disposed) this.report("observe native window focus", cause);
    }
  }

  private async refreshFocus(): Promise<void> {
    if (this.disposed) return;
    const revision = ++this.focusRevision;
    try {
      const focused = await this.desktopWindow.isFocused();
      if (this.disposed || revision !== this.focusRevision) return;
      this.updateState({ focused });
    } catch (cause) {
      if (!this.disposed && revision === this.focusRevision) this.report("read native window focus", cause);
    }
  }

  private scheduleStateRefresh(): void {
    if (this.disposed) return;
    this.cancelRefresh?.();
    this.cancelRefresh = this.scheduler.delay(() => {
      this.cancelRefresh = undefined;
      void this.refreshState();
    }, WINDOW_STATE_REFRESH_DEBOUNCE_MS);
  }

  private async runCommand(
    action: string,
    command: () => Promise<void>,
    refreshState = false,
  ): Promise<void> {
    return this.commandQueue.run(async () => {
      if (this.disposed) return;
      this.invalidateWindowState();
      try {
        await command();
      } catch (cause) {
        if (!this.disposed) this.report(action, cause);
        throw cause;
      }
      if (refreshState && !this.disposed) await this.refreshState();
    });
  }

  private async refreshState(): Promise<void> {
    if (this.disposed) return;
    const revision = ++this.stateRevision;
    try {
      const [maximized, fullscreen] = await Promise.all([
        this.desktopWindow.isMaximized(),
        this.desktopWindow.isFullscreen(),
      ]);
      if (this.disposed || revision !== this.stateRevision) return;
      this.updateState({ maximized, fullscreen });
    } catch (cause) {
      if (!this.disposed && revision === this.stateRevision) this.report("read native window state", cause);
    }
  }

  private invalidateWindowState(): void {
    this.cancelRefresh?.();
    this.cancelRefresh = undefined;
    this.stateRevision += 1;
  }

  private updateState(patch: Partial<DesktopWindowState>): void {
    const next = { ...this.stateValue, ...patch };
    if (next.fullscreen) next.maximized = false;
    if (this.stateValue.maximized === next.maximized
      && this.stateValue.fullscreen === next.fullscreen
      && this.stateValue.miniMode === next.miniMode
      && this.stateValue.focused === next.focused) return;
    this.stateValue = Object.freeze(next);
    for (const listener of this.listeners) listener(this.stateValue);
  }

  private report(action: string, cause: unknown): void {
    const detail = cause instanceof Error ? cause.message : String(cause);
    this.diagnostics.warn("window", `Could not ${action}: ${detail}`);
  }
}

const WINDOW_STATE_REFRESH_DEBOUNCE_MS = 120;
