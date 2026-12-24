import { presentFailure } from "../src/presentation/utils/errorMessage";
import { describe, expect, it, vi } from "vitest";
import type { Diagnostics } from "../src/application/ports/Diagnostics";
import type { DesktopWindow } from "../src/application/ports/DesktopWindow";
import type { TaskScheduler } from "../src/application/ports/TaskScheduler";
import { DesktopWindowController } from "../src/application/services/DesktopWindowController";

describe("desktop window controller", () => {
  it("coalesces a resize burst into one trailing native state refresh", async () => {
    let resized!: () => void;
    const desktop = createDesktop({
      onResized: async (listener) => {
        resized = listener;
        return () => undefined;
      },
    });
    const scheduler = new ManualTaskScheduler();
    const controller = new DesktopWindowController(desktop, diagnostics(), scheduler, presentFailure);

    await controller.initialize();
    expect(desktop.isMaximized).toHaveBeenCalledOnce();
    expect(desktop.isFullscreen).toHaveBeenCalledOnce();

    resized();
    resized();
    resized();
    expect(scheduler.pendingCount).toBe(1);

    scheduler.flush();
    await settle();

    expect(desktop.isMaximized).toHaveBeenCalledTimes(2);
    expect(desktop.isFullscreen).toHaveBeenCalledTimes(2);
  });

  it("does not let an older state query overwrite a newer fullscreen command", async () => {
    let resized!: () => void;
    const staleMaximized = deferred<boolean>();
    const staleFullscreen = deferred<boolean>();
    const desktop = createDesktop({
      onResized: async (listener) => {
        resized = listener;
        return () => undefined;
      },
      isMaximized: vi.fn()
        .mockResolvedValueOnce(false)
        .mockReturnValueOnce(staleMaximized.promise)
        .mockResolvedValueOnce(true),
      isFullscreen: vi.fn()
        .mockResolvedValueOnce(false)
        .mockReturnValueOnce(staleFullscreen.promise)
        .mockResolvedValueOnce(true),
    });
    const scheduler = new ManualTaskScheduler();
    const controller = new DesktopWindowController(desktop, diagnostics(), scheduler, presentFailure);

    await controller.initialize();
    resized();
    scheduler.flush();
    await settle();

    await controller.toggleFullscreen();
    expect(controller.state()).toEqual({ maximized: false, fullscreen: true, miniMode: false, focused: false });

    staleMaximized.resolve(false);
    staleFullscreen.resolve(false);
    await settle();

    expect(controller.state()).toEqual({ maximized: false, fullscreen: true, miniMode: false, focused: false });
  });

  it("serializes mini-mode reversal and publishes only the latest request", async () => {
    const first = deferred<void>();
    const setMiniMode = vi.fn(async (_enabled: boolean) => undefined).mockReturnValueOnce(first.promise);
    const controller = new DesktopWindowController(createDesktop({ setMiniMode }), diagnostics(), new ManualTaskScheduler(), presentFailure);
    const observed: boolean[] = [];
    controller.subscribe((state) => observed.push(state.miniMode));

    const entering = controller.setMiniMode(true);
    await settle();
    expect(setMiniMode).toHaveBeenCalledExactlyOnceWith(true);
    const exiting = controller.setMiniMode(false);
    expect(setMiniMode).toHaveBeenCalledOnce();
    first.resolve();
    await Promise.all([entering, exiting]);

    expect(setMiniMode.mock.calls).toEqual([[true], [false]]);
    expect(observed).toEqual([false]);
    controller.dispose();
  });

  it("keeps an earlier native success when a newer mini-mode request fails", async () => {
    const setMiniMode = vi.fn(async (enabled: boolean) => {
      if (!enabled) throw new Error("native error");
    });
    const error = vi.fn();
    const controller = new DesktopWindowController(createDesktop({ setMiniMode }), { ...diagnostics(), error }, new ManualTaskScheduler(), presentFailure);

    const entering = controller.setMiniMode(true);
    const exiting = controller.setMiniMode(false);
    await Promise.all([entering, exiting]);

    expect(setMiniMode.mock.calls).toEqual([[true], [false]]);
    expect(controller.state().miniMode).toBe(true);
    expect(error).toHaveBeenCalledExactlyOnceWith("window", "切换迷你播放器模式失败");
    controller.dispose();
  });

  it("resets immediately and undoes an in-flight mini-mode enable", async () => {
    const first = deferred<void>();
    const setMiniMode = vi.fn(async (_enabled: boolean) => undefined).mockReturnValueOnce(first.promise);
    const controller = new DesktopWindowController(createDesktop({ setMiniMode }), diagnostics(), new ManualTaskScheduler(), presentFailure);
    const entering = controller.setMiniMode(true);
    await settle();
    const resetting = controller.resetMiniMode();
    expect(controller.state().miniMode).toBe(false);
    first.resolve();
    await Promise.all([entering, resetting]);

    expect(setMiniMode.mock.calls).toEqual([[true], [false]]);
    expect(controller.state().miniMode).toBe(false);
    controller.dispose();
  });

  it("reverts native mini mode when the selected track disappears during the transition", async () => {
    const first = deferred<void>();
    const setMiniMode = vi.fn(async (_enabled: boolean) => undefined).mockReturnValueOnce(first.promise);
    const controller = new DesktopWindowController(createDesktop({ setMiniMode }), diagnostics(), new ManualTaskScheduler(), presentFailure);
    let trackAvailable = false;
    await controller.setMiniMode(true, () => trackAvailable);
    expect(setMiniMode).not.toHaveBeenCalled();

    trackAvailable = true;
    const entering = controller.setMiniMode(true, () => trackAvailable);
    await settle();
    trackAvailable = false;
    first.resolve();
    await entering;

    expect(setMiniMode.mock.calls).toEqual([[true], [false]]);
    expect(controller.state().miniMode).toBe(false);
    controller.dispose();
  });

  it("ignores in-flight and queued mini-mode changes after disposal", async () => {
    const first = deferred<void>();
    const setMiniMode = vi.fn(async (_enabled: boolean) => undefined).mockReturnValueOnce(first.promise);
    const controller = new DesktopWindowController(createDesktop({ setMiniMode }), diagnostics(), new ManualTaskScheduler(), presentFailure);
    const entering = controller.setMiniMode(true);
    await settle();
    const exiting = controller.setMiniMode(false);
    controller.dispose();
    first.resolve();
    await Promise.all([entering, exiting]);

    expect(setMiniMode).toHaveBeenCalledExactlyOnceWith(true);
    expect(controller.state().miniMode).toBe(false);
  });

  it("removes a resize listener that resolves after disposal", async () => {
    const registration = deferred<() => void>();
    const remove = vi.fn();
    const desktop = createDesktop({ onResized: () => registration.promise });
    const controller = new DesktopWindowController(desktop, diagnostics(), new ManualTaskScheduler(), presentFailure);

    const initialization = controller.initialize();
    controller.dispose();
    registration.resolve(remove);
    await initialization;

    expect(remove).toHaveBeenCalledOnce();
  });

  it("preserves the last observed state when a command fails", async () => {
    const warn = vi.fn();
    const desktop = createDesktop({
      toggleFullscreen: vi.fn(async () => { throw new Error("native failure"); }),
    });
    const controller = new DesktopWindowController(desktop, diagnostics(warn), new ManualTaskScheduler(), presentFailure);

    await controller.initialize();
    await expect(controller.toggleFullscreen()).rejects.toThrow("native failure");

    expect(controller.state()).toEqual({ maximized: false, fullscreen: false, miniMode: false, focused: false });
    expect(warn).toHaveBeenCalledWith("window", "Could not toggle window fullscreen mode: native failure");
  });

  it("exposes true fullscreen as its own state instead of a maximized fullscreen hybrid", async () => {
    const desktop = createDesktop({
      isMaximized: vi.fn(async () => true),
      isFullscreen: vi.fn(async () => true),
    });
    const controller = new DesktopWindowController(desktop, diagnostics(), new ManualTaskScheduler(), presentFailure);

    await controller.initialize();

    expect(controller.state()).toEqual({ maximized: false, fullscreen: true, miniMode: false, focused: false });
  });

  it("tracks native focus changes without letting a stale initial query overwrite a newer focus event", async () => {
    let focusChanged!: (focused: boolean) => void;
    const initialFocus = deferred<boolean>();
    const removeFocus = vi.fn();
    const desktop = createDesktop({
      isFocused: vi.fn(() => initialFocus.promise),
      onFocusChanged: vi.fn(async (listener) => {
        focusChanged = listener;
        return removeFocus;
      }),
    });
    const controller = new DesktopWindowController(desktop, diagnostics(), new ManualTaskScheduler(), presentFailure);

    const initializing = controller.initialize();
    await settle();
    focusChanged(true);
    expect(controller.state().focused).toBe(true);

    initialFocus.resolve(false);
    await initializing;
    expect(controller.state().focused).toBe(true);

    focusChanged(false);
    expect(controller.state().focused).toBe(false);

    controller.dispose();
    expect(removeFocus).toHaveBeenCalledOnce();
  });

  it("removes a focus listener that resolves after disposal", async () => {
    const registration = deferred<() => void>();
    const remove = vi.fn();
    const desktop = createDesktop({ onFocusChanged: () => registration.promise });
    const controller = new DesktopWindowController(desktop, diagnostics(), new ManualTaskScheduler(), presentFailure);

    const initialization = controller.initialize();
    controller.dispose();
    registration.resolve(remove);
    await initialization;

    expect(remove).toHaveBeenCalledOnce();
  });
});

function createDesktop(overrides: Partial<DesktopWindow> = {}): DesktopWindow & {
  isMaximized: ReturnType<typeof vi.fn>;
  isFullscreen: ReturnType<typeof vi.fn>;
  isFocused: ReturnType<typeof vi.fn>;
} {
  return {
    minimize: vi.fn(async () => undefined),
    toggleMaximize: vi.fn(async () => undefined),
    toggleFullscreen: vi.fn(async () => undefined),
    isMaximized: vi.fn(async () => false),
    isFullscreen: vi.fn(async () => false),
    isFocused: vi.fn(async () => false),
    close: vi.fn(async () => undefined),
    onResized: vi.fn(async () => () => undefined),
    onFocusChanged: vi.fn(async () => () => undefined),
    setTheme: vi.fn(async () => undefined),
    setMiniMode: vi.fn(async () => undefined),
    ...overrides,
  } as DesktopWindow & {
    isMaximized: ReturnType<typeof vi.fn>;
    isFullscreen: ReturnType<typeof vi.fn>;
    isFocused: ReturnType<typeof vi.fn>;
  };
}

function diagnostics(warn = vi.fn()): Diagnostics {
  return { info() {}, warn, error() {} };
}

class ManualTaskScheduler implements TaskScheduler {
  private tasks: Array<{ callback: () => void; cancelled: boolean }> = [];

  get pendingCount(): number {
    return this.tasks.filter((task) => !task.cancelled).length;
  }

  delay(callback: () => void): () => void {
    const task = { callback, cancelled: false };
    this.tasks.push(task);
    return () => { task.cancelled = true; };
  }

  whenIdle(callback: () => void): () => void {
    return this.delay(callback);
  }

  flush(): void {
    const tasks = this.tasks;
    this.tasks = [];
    for (const task of tasks) if (!task.cancelled) task.callback();
  }
}

function deferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void;
  const promise = new Promise<T>((resolvePromise) => { resolve = resolvePromise; });
  return { promise, resolve };
}

async function settle(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
}
