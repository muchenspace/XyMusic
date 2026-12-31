use std::sync::Mutex;
use std::sync::mpsc::sync_channel;
use tauri::{AppHandle, LogicalSize, Manager, PhysicalPosition, PhysicalSize, Size, WebviewWindow};

#[cfg(windows)]
use std::sync::atomic::{AtomicBool, Ordering};
#[cfg(windows)]
use tauri::Emitter;
#[cfg(windows)]
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
#[cfg(windows)]
use windows::Win32::UI::Shell::{DefSubclassProc, RemoveWindowSubclass, SetWindowSubclass};
#[cfg(windows)]
use windows::Win32::UI::WindowsAndMessaging::{
    GetForegroundWindow, IsIconic, IsWindowVisible, SIZE_MINIMIZED, WA_INACTIVE, WM_ACTIVATE,
    WM_NCDESTROY, WM_SHOWWINDOW, WM_SIZE,
};

const MAIN_WINDOW: &str = "main";
const MAIN_WINDOW_FOCUS_EVENT: &str = "desktop://main-window-focus";
#[cfg(windows)]
const FOREGROUND_SUBCLASS_ID: usize = 0x5859_4647;
const NORMAL_MIN_WIDTH: f64 = 1000.0;
const NORMAL_MIN_HEIGHT: f64 = 640.0;
const MINI_WIDTH: f64 = 420.0;
const MINI_HEIGHT: f64 = 156.0;

#[derive(Clone, Copy, Debug)]
struct WindowSnapshot {
    size: PhysicalSize<u32>,
    position: PhysicalPosition<i32>,
    maximized: bool,
}

#[derive(Default)]
pub struct MiniModeState(Mutex<Option<WindowSnapshot>>);

#[derive(Clone, Copy, Debug)]
struct TrueFullscreenSnapshot {
    maximized: bool,
}

#[derive(Default)]
pub struct TrueFullscreenState(Mutex<Option<TrueFullscreenSnapshot>>);

#[tauri::command]
pub fn hide_main_window(app: AppHandle) -> Result<(), String> {
    let window = app
        .get_webview_window(MAIN_WINDOW)
        .ok_or_else(|| "main window is unavailable".to_string())?;
    window.hide().map_err(|error| error.to_string())
}

/// Checks whether the top-level window is the OS foreground window.
/// On Windows this uses `GetForegroundWindow` so moving keyboard focus into
/// WebView2's child HWND (`WM_KILLFOCUS` on the parent) never reports false.
#[cfg(windows)]
pub fn is_window_foreground(window: &WebviewWindow) -> bool {
    let Ok(raw_hwnd) = window.hwnd() else {
        return false;
    };
    is_hwnd_foreground(HWND(raw_hwnd.0))
}

#[cfg(not(windows))]
pub fn is_window_foreground(window: &WebviewWindow) -> bool {
    let focused = window.is_focused().unwrap_or(false);
    let visible = window.is_visible().unwrap_or(false);
    let minimized = window.is_minimized().unwrap_or(false);
    focused && visible && !minimized
}

#[tauri::command]
pub fn is_main_window_focused(app: AppHandle) -> Result<bool, String> {
    let window = app
        .get_webview_window(MAIN_WINDOW)
        .ok_or_else(|| "main window is unavailable".to_string())?;
    Ok(is_window_foreground(&window))
}

#[cfg(windows)]
struct ForegroundObserver {
    app: AppHandle,
    last_foreground: AtomicBool,
}

#[cfg(windows)]
pub fn install_foreground_observer(window: &WebviewWindow) -> Result<(), String> {
    let raw_hwnd = window.hwnd().map_err(|error| error.to_string())?;
    let hwnd = HWND(raw_hwnd.0);
    let observer = Box::new(ForegroundObserver {
        app: window.app_handle().clone(),
        last_foreground: AtomicBool::new(is_hwnd_foreground(hwnd)),
    });
    let observer_ptr = Box::into_raw(observer);
    let installed = unsafe {
        SetWindowSubclass(
            hwnd,
            Some(main_window_foreground_subclass_proc),
            FOREGROUND_SUBCLASS_ID,
            observer_ptr as usize,
        )
    };
    if !installed.as_bool() {
        unsafe {
            drop(Box::from_raw(observer_ptr));
        }
        return Err("failed to install main window foreground observer".to_string());
    }
    Ok(())
}

#[cfg(not(windows))]
pub fn install_foreground_observer(_window: &WebviewWindow) -> Result<(), String> {
    Ok(())
}

#[cfg(windows)]
fn is_hwnd_foreground(hwnd: HWND) -> bool {
    unsafe {
        GetForegroundWindow() == hwnd
            && IsWindowVisible(hwnd).as_bool()
            && !IsIconic(hwnd).as_bool()
    }
}

#[cfg(windows)]
fn activate_wparam_is_active(wparam: usize) -> bool {
    let state = (wparam & 0xFFFF) as u32;
    let minimized = ((wparam >> 16) & 0xFFFF) != 0;
    state != WA_INACTIVE && !minimized
}

#[cfg(windows)]
unsafe extern "system" fn main_window_foreground_subclass_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
    uid_subclass: usize,
    dw_ref_data: usize,
) -> LRESULT {
    if msg == WM_NCDESTROY {
        let _ = unsafe {
            RemoveWindowSubclass(
                hwnd,
                Some(main_window_foreground_subclass_proc),
                uid_subclass,
            )
        };
        if dw_ref_data != 0 {
            unsafe {
                drop(Box::from_raw(dw_ref_data as *mut ForegroundObserver));
            }
        }
        return unsafe { DefSubclassProc(hwnd, msg, wparam, lparam) };
    }

    let result = unsafe { DefSubclassProc(hwnd, msg, wparam, lparam) };
    if dw_ref_data == 0 {
        return result;
    }

    let next_foreground = match msg {
        WM_ACTIVATE => Some(
            activate_wparam_is_active(wparam.0)
                && unsafe { IsWindowVisible(hwnd).as_bool() && !IsIconic(hwnd).as_bool() },
        ),
        WM_SHOWWINDOW => Some(wparam.0 != 0 && is_hwnd_foreground(hwnd)),
        WM_SIZE => Some(wparam.0 != SIZE_MINIMIZED as usize && is_hwnd_foreground(hwnd)),
        _ => None,
    };

    if let Some(next) = next_foreground {
        let observer = unsafe { &*(dw_ref_data as *const ForegroundObserver) };
        let previous = observer.last_foreground.swap(next, Ordering::AcqRel);
        if previous != next {
            let _ = observer
                .app
                .emit_to(MAIN_WINDOW, MAIN_WINDOW_FOCUS_EVENT, next);
        }
    }

    result
}

#[tauri::command]
pub fn toggle_main_window_maximize(app: AppHandle) -> Result<(), String> {
    let window = app
        .get_webview_window(MAIN_WINDOW)
        .ok_or_else(|| "main window is unavailable".to_string())?;
    if window.is_fullscreen().map_err(|error| error.to_string())? {
        return Ok(());
    }
    if window.is_maximized().map_err(|error| error.to_string())? {
        window.unmaximize().map_err(|error| error.to_string())
    } else {
        window.maximize().map_err(|error| error.to_string())
    }
}

#[tauri::command]
pub fn toggle_main_window_fullscreen(app: AppHandle) -> Result<(), String> {
    let window = app
        .get_webview_window(MAIN_WINDOW)
        .ok_or_else(|| "main window is unavailable".to_string())?;
    let fullscreen_state = app.state::<TrueFullscreenState>();

    if window.is_fullscreen().map_err(|error| error.to_string())? {
        let restore_maximized = fullscreen_state
            .0
            .lock()
            .map_err(|_| "true fullscreen state lock is poisoned")?
            .as_ref()
            .is_some_and(|snapshot| snapshot.maximized);
        let result = run_on_main_window_thread(&window, move |window| {
            window
                .set_fullscreen(false)
                .map_err(|error| error.to_string())?;
            window
                .set_resizable(true)
                .map_err(|error| error.to_string())?;
            if restore_maximized {
                window.maximize().map_err(|error| error.to_string())?;
            }
            Ok(())
        });
        if result.is_ok() {
            fullscreen_state
                .0
                .lock()
                .map_err(|_| "true fullscreen state lock is poisoned")?
                .take();
        }
        return result;
    }

    let mini_mode_active = {
        let state = app.state::<MiniModeState>();
        let snapshot = state
            .0
            .lock()
            .map_err(|_| "mini-mode state lock is poisoned")?;
        snapshot.is_some()
    };
    if mini_mode_active {
        return Err("true fullscreen is unavailable in mini mode".to_string());
    }
    // NOTE: Mini mode and true fullscreen are mutually exclusive platform
    // constraints. The application layer documents this in the
    // DesktopWindowController port; keep both sides in sync when changing it.

    let was_maximized = window.is_maximized().map_err(|error| error.to_string())?;
    let result = run_on_main_window_thread(&window, move |window| {
        let transition = (|| {
            if was_maximized {
                window.unmaximize().map_err(|error| error.to_string())?;
            }
            window
                .set_resizable(false)
                .map_err(|error| error.to_string())?;
            window
                .set_fullscreen(true)
                .map_err(|error| error.to_string())?;
            Ok(())
        })();
        if transition.is_err() {
            let _ = window.set_resizable(true);
            if was_maximized {
                let _ = window.maximize();
            }
        }
        transition
    });
    if result.is_ok() {
        *fullscreen_state
            .0
            .lock()
            .map_err(|_| "true fullscreen state lock is poisoned")? =
            Some(TrueFullscreenSnapshot {
                maximized: was_maximized,
            });
    }
    result
}

// tao applies fullscreen bounds on its window thread. Waiting for this callback keeps
// the maximize/fullscreen operations ordered instead of exposing an intermediate state.
fn run_on_main_window_thread<F>(window: &WebviewWindow, operation: F) -> Result<(), String>
where
    F: FnOnce(&WebviewWindow) -> Result<(), String> + Send + 'static,
{
    let (sender, receiver) = sync_channel(1);
    let target = window.clone();
    window
        .run_on_main_thread(move || {
            let _ = sender.send(operation(&target));
        })
        .map_err(|error| error.to_string())?;
    receiver
        .recv()
        .map_err(|_| "window thread did not complete the mode transition".to_string())?
}

fn apply_mini_window(window: &WebviewWindow, was_maximized: bool) -> Result<(), String> {
    if was_maximized {
        window.unmaximize().map_err(|error| error.to_string())?;
    }
    window
        .set_min_size(None::<Size>)
        .map_err(|error| error.to_string())?;
    window
        .set_max_size(Some(LogicalSize::new(MINI_WIDTH, MINI_HEIGHT)))
        .map_err(|error| error.to_string())?;
    window
        .set_size(LogicalSize::new(MINI_WIDTH, MINI_HEIGHT))
        .map_err(|error| error.to_string())?;
    window
        .set_resizable(false)
        .map_err(|error| error.to_string())?;
    window
        .set_always_on_top(true)
        .map_err(|error| error.to_string())
}

fn restore_window_from_mini(
    window: &WebviewWindow,
    previous: WindowSnapshot,
) -> Result<(), String> {
    window
        .set_always_on_top(false)
        .map_err(|error| error.to_string())?;
    window
        .set_resizable(true)
        .map_err(|error| error.to_string())?;
    window
        .set_max_size(None::<Size>)
        .map_err(|error| error.to_string())?;
    window
        .set_min_size(Some(LogicalSize::new(NORMAL_MIN_WIDTH, NORMAL_MIN_HEIGHT)))
        .map_err(|error| error.to_string())?;
    window
        .set_size(previous.size)
        .map_err(|error| error.to_string())?;
    window
        .set_position(previous.position)
        .map_err(|error| error.to_string())?;
    if previous.maximized {
        window.maximize().map_err(|error| error.to_string())?;
    }
    Ok(())
}

#[tauri::command]
pub fn set_mini_mode(app: AppHandle, enabled: bool) -> Result<(), String> {
    let window = app
        .get_webview_window(MAIN_WINDOW)
        .ok_or_else(|| "main window is unavailable".to_string())?;
    let state = app.state::<MiniModeState>();

    if enabled {
        let already_mini = state
            .0
            .lock()
            .map_err(|_| "mini-mode state lock is poisoned")?
            .is_some();
        if already_mini {
            return Ok(());
        }
        let (tx, rx) = sync_channel(1);
        let target = window.clone();
        window
            .run_on_main_thread(move || {
                let outcome = (|| {
                    if target.is_fullscreen().map_err(|error| error.to_string())? {
                        return Err(
                            "mini mode cannot change while true fullscreen is active".to_string()
                        );
                    }
                    let previous = WindowSnapshot {
                        size: target.outer_size().map_err(|error| error.to_string())?,
                        position: target.outer_position().map_err(|error| error.to_string())?,
                        maximized: target.is_maximized().map_err(|error| error.to_string())?,
                    };
                    if let Err(error) = apply_mini_window(&target, previous.maximized) {
                        let _ = restore_window_from_mini(&target, previous);
                        return Err(error);
                    }
                    Ok(previous)
                })();
                let _ = tx.send(outcome);
            })
            .map_err(|error| error.to_string())?;
        let previous = rx
            .recv()
            .map_err(|_| "window thread did not complete the mode transition".to_string())??;
        *state
            .0
            .lock()
            .map_err(|_| "mini-mode state lock is poisoned")? = Some(previous);
        return Ok(());
    }

    let Some(previous) = *state
        .0
        .lock()
        .map_err(|_| "mini-mode state lock is poisoned")?
    else {
        return Ok(());
    };
    run_on_main_window_thread(&window, move |window| {
        if window.is_fullscreen().map_err(|error| error.to_string())? {
            return Err("mini mode cannot change while true fullscreen is active".to_string());
        }
        if let Err(error) = restore_window_from_mini(window, previous) {
            let _ = apply_mini_window(window, false);
            return Err(error);
        }
        Ok(())
    })?;
    *state
        .0
        .lock()
        .map_err(|_| "mini-mode state lock is poisoned")? = None;
    Ok(())
}

#[cfg(all(test, windows))]
mod tests {
    use super::activate_wparam_is_active;

    #[test]
    fn wm_activate_wparam_recognizes_active_inactive_and_minimized_states() {
        assert!(!activate_wparam_is_active(0)); // WA_INACTIVE
        assert!(activate_wparam_is_active(1)); // WA_ACTIVE
        assert!(activate_wparam_is_active(2)); // WA_CLICKACTIVE
        assert!(!activate_wparam_is_active((1 << 16) | 1)); // WA_ACTIVE while minimized
        assert!(!activate_wparam_is_active((1 << 16) | 2)); // WA_CLICKACTIVE while minimized
    }
}
