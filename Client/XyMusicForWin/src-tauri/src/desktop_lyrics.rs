use crate::lyrics_state::{
    DesktopLyricsManagerState, DesktopLyricsState, FullscreenBehavior, NativeApplyPlan,
    WindowChange, WindowSnapshot,
};
use serde::Serialize;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, MutexGuard};
use tauri::{AppHandle, Emitter, Manager, WebviewWindowBuilder};

const MAIN_WINDOW: &str = "main";
const LYRICS_WINDOW: &str = "desktop-lyrics";
const WINDOW_STATE_EVENT: &str = "desktop://lyrics-window-state";

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopLyricsWindowState {
    revision: u64,
    requested_visible: bool,
    visible: bool,
    locked: bool,
    hidden_by_fullscreen: bool,
    fullscreen_behavior: &'static str,
}

impl From<WindowSnapshot> for DesktopLyricsWindowState {
    fn from(snapshot: WindowSnapshot) -> Self {
        Self {
            revision: snapshot.revision,
            requested_visible: snapshot.requested_visible,
            visible: snapshot.visible,
            locked: snapshot.locked,
            hidden_by_fullscreen: snapshot.hidden_by_fullscreen,
            fullscreen_behavior: match snapshot.fullscreen_behavior {
                FullscreenBehavior::Show => "show",
                FullscreenBehavior::Hide => "hide",
            },
        }
    }
}

/// Owns the native side of the desktop-lyrics window contract.
///
/// Authority split (single source of truth): the application layer
/// (`DesktopLyricsController`) owns the user's desired intent, optimistic
/// revisions and rollback policy. This module only mirrors the latest desired
/// state, applies native window primitives and reports the native state back
/// with its own monotonic revision so the application can confirm or recover.
/// It must not introduce additional product policy beyond the fullscreen
/// visibility rule below, which the application configures via
/// `fullscreen_behavior`.
#[derive(Default)]
pub struct DesktopLyricsManager {
    state: Mutex<DesktopLyricsManagerState>,
    refresh_queued: AtomicBool,
    visibility: tauri::async_runtime::Mutex<()>,
}

impl DesktopLyricsManager {
    fn state(&self) -> Result<MutexGuard<'_, DesktopLyricsManagerState>, String> {
        self.state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned".into())
    }
}

fn apply(app: &AppHandle, plan: NativeApplyPlan) -> Result<(), String> {
    if let Some(window) = app.get_webview_window(LYRICS_WINDOW) {
        if let Some(locked) = plan.ignore_cursor_events {
            window
                .set_ignore_cursor_events(locked)
                .map_err(|error| error.to_string())?;
        }
        if let Some(visible) = plan.visible {
            if visible {
                let restore_main_focus = app
                    .get_webview_window(MAIN_WINDOW)
                    .is_some_and(|main| crate::window::is_window_foreground(&main));
                window.show().map_err(|error| error.to_string())?;
                if restore_main_focus {
                    if let Some(main) = app.get_webview_window(MAIN_WINDOW) {
                        if let Err(error) = main.set_focus() {
                            log::warn!("Could not restore main window focus: {error}");
                        }
                    }
                }
            } else {
                window.hide().map_err(|error| error.to_string())?;
            }
        }
    } else if plan.visible == Some(true) {
        return Err("desktop lyrics window is unavailable".into());
    }
    if let Some(state) = plan.state_event {
        app.emit(WINDOW_STATE_EVENT, DesktopLyricsWindowState::from(state))
            .map_err(|error| error.to_string())?;
    }
    Ok(())
}

fn update(
    app: &AppHandle,
    change: impl FnOnce(&mut DesktopLyricsState),
) -> Result<DesktopLyricsWindowState, String> {
    let manager = app.state::<DesktopLyricsManager>();
    let response = {
        let mut manager_state = manager.state()?;
        let (snapshot, start) = manager_state.request(change);
        if !start {
            return Ok(snapshot.into());
        }
        snapshot.into()
    };

    loop {
        let next = manager.state()?.next_plan();
        let Some((desired, plan)) = next else { break };
        let result = apply(app, plan);
        let mut manager_state = manager.state()?;
        if let Err(error) = result {
            manager_state.apply_failed();
            return Err(error);
        }
        manager_state.applied(desired);
    }
    Ok(response)
}

fn main_fullscreen(app: &AppHandle) -> Result<bool, String> {
    app.get_webview_window(MAIN_WINDOW)
        .ok_or_else(|| "main window is unavailable".to_string())?
        .is_fullscreen()
        .map_err(|error| error.to_string())
}

pub fn sync_fullscreen_if_changed(app: &AppHandle) -> Result<(), String> {
    let manager = app.state::<DesktopLyricsManager>();
    if manager.state()?.desired().fullscreen_behavior == FullscreenBehavior::Show
        || manager.refresh_queued.swap(true, Ordering::AcqRel)
    {
        return Ok(());
    }
    // A resize may arrive while another command is creating the webview. Read
    // fullscreen only after that command finishes, never from a captured event.
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        let manager = app.state::<DesktopLyricsManager>();
        let _visibility = manager.visibility.lock().await;
        manager.refresh_queued.store(false, Ordering::Release);
        if let Err(error) = reconcile(&app, WindowChange::Refresh, main_fullscreen) {
            log::warn!("Could not synchronize desktop lyrics: {error}");
        }
    });
    Ok(())
}

fn build_lyrics_window(app: &AppHandle) -> Result<(), String> {
    let config = app
        .config()
        .app
        .windows
        .iter()
        .find(|window| window.label == LYRICS_WINDOW)
        .ok_or_else(|| "desktop lyrics window configuration is missing".to_string())?;
    WebviewWindowBuilder::from_config(app, config)
        .and_then(|builder| builder.build())
        .map_err(|error| error.to_string())?;
    // Lock and fullscreen preferences may have changed before the first show.
    app.state::<DesktopLyricsManager>()
        .state()?
        .invalidate_applied();
    Ok(())
}

// All changes to visibility pass through the same gate. Window construction may
// pump OS messages, so never hold the synchronous state lock during native calls.
fn reconcile(
    app: &AppHandle,
    change: WindowChange,
    read_fullscreen: impl Fn(&AppHandle) -> Result<bool, String>,
) -> Result<DesktopLyricsWindowState, String> {
    let manager = app.state::<DesktopLyricsManager>();
    let mut desired = {
        let current = manager.state()?;
        if change == WindowChange::Refresh {
            if let Some(snapshot) = current.synchronized_snapshot() {
                return Ok(snapshot.into());
            }
        }
        current.desired().with_change(change)
    };
    let observe = |state: &mut DesktopLyricsState| -> Result<(), String> {
        if state.fullscreen_behavior == FullscreenBehavior::Hide {
            state.sync_fullscreen(read_fullscreen(app)?);
        }
        Ok(())
    };
    observe(&mut desired)?;
    if desired.visible() && app.get_webview_window(LYRICS_WINDOW).is_none() {
        build_lyrics_window(app)?;
        observe(&mut desired)?;
    }
    update(app, |state| {
        // Lock commands are independent and may have arrived while building.
        desired.locked = state.locked;
        *state = desired;
    })
}

async fn change_visibility(
    app: &AppHandle,
    change: WindowChange,
) -> Result<DesktopLyricsWindowState, String> {
    let manager = app.state::<DesktopLyricsManager>();
    let _visibility = manager.visibility.lock().await;
    reconcile(app, change, main_fullscreen)
}

#[tauri::command]
pub async fn get_desktop_lyrics_window_state(
    app: AppHandle,
) -> Result<DesktopLyricsWindowState, String> {
    change_visibility(&app, WindowChange::Refresh).await
}

#[tauri::command]
pub async fn set_desktop_lyrics_visible(
    app: AppHandle,
    visible: bool,
) -> Result<DesktopLyricsWindowState, String> {
    change_visibility(&app, WindowChange::SetVisible(visible)).await
}

#[tauri::command]
pub async fn toggle_desktop_lyrics_visible(
    app: AppHandle,
) -> Result<DesktopLyricsWindowState, String> {
    change_visibility(&app, WindowChange::ToggleVisible).await
}

#[tauri::command]
pub fn set_desktop_lyrics_locked(
    app: AppHandle,
    locked: bool,
) -> Result<DesktopLyricsWindowState, String> {
    update(&app, |state| state.locked = locked)
}

#[tauri::command]
pub async fn set_desktop_lyrics_fullscreen_behavior(
    app: AppHandle,
    behavior: String,
) -> Result<DesktopLyricsWindowState, String> {
    let behavior = FullscreenBehavior::try_from(behavior.as_str())?;
    change_visibility(&app, WindowChange::SetBehavior(behavior)).await
}

#[cfg(test)]
mod tests {
    use super::{DesktopLyricsManagerState, DesktopLyricsWindowState, FullscreenBehavior};

    #[test]
    fn serialized_window_state_keeps_the_desktop_contract() {
        let mut manager = DesktopLyricsManagerState::default();
        let (snapshot, _) = manager.request(|state| {
            state.requested_visible = true;
            state.fullscreen_behavior = FullscreenBehavior::Hide;
            state.sync_fullscreen(true);
        });
        assert_eq!(
            serde_json::to_value(DesktopLyricsWindowState::from(snapshot)).unwrap(),
            serde_json::json!({
                "revision": 1, "requestedVisible": true, "visible": false, "locked": false,
                "hiddenByFullscreen": true, "fullscreenBehavior": "hide"
            })
        );
    }

    #[cfg(target_env = "msvc")]
    #[link(name = "resource", kind = "static", modifiers = "-bundle")]
    unsafe extern "C" {}

    #[cfg(windows)]
    #[test]
    #[ignore = "Requires Windows WebView2 and a desktop event loop"]
    fn lazy_overlay_uses_one_hidden_webview_and_restores_lock() {
        use super::{
            DesktopLyricsManager, LYRICS_WINDOW, WindowChange, change_visibility, reconcile, update,
        };
        use tauri::Manager;

        async fn exercise(app: &tauri::AppHandle) -> Result<bool, String> {
            update(app, |state| {
                state.locked = true;
                state.fullscreen_behavior = FullscreenBehavior::Hide;
                state.sync_fullscreen(true);
            })?;
            reconcile(app, WindowChange::SetVisible(false), |_| Ok(true))?;
            if app.get_webview_window(LYRICS_WINDOW).is_some() {
                return Ok(false);
            }
            let hidden_state = reconcile(app, WindowChange::SetVisible(true), |_| Ok(true))?;
            if hidden_state.visible
                || !hidden_state.requested_visible
                || app.get_webview_window(LYRICS_WINDOW).is_some()
            {
                return Ok(false);
            }
            let state = reconcile(app, WindowChange::Refresh, |_| Ok(false))?;
            let Some(window) = app.get_webview_window(LYRICS_WINDOW) else {
                return Ok(false);
            };
            let first = window.hwnd().map_err(|error| error.to_string())?.0 as usize;
            change_visibility(app, WindowChange::SetBehavior(FullscreenBehavior::Show)).await?;
            change_visibility(app, WindowChange::SetVisible(false)).await?;
            change_visibility(app, WindowChange::ToggleVisible).await?;
            let Some(reused) = app.get_webview_window(LYRICS_WINDOW) else {
                return Ok(false);
            };
            Ok(state.requested_visible
                && state.locked
                && state.visible
                && reused.hwnd().map_err(|error| error.to_string())?.0 as usize == first)
        }

        // No main window, account access, plugins or external network traffic.
        let mut context = tauri::generate_context!();
        let config = context.config_mut();
        config.identifier = "com.xymusic.test.overlay".into();
        config
            .app
            .windows
            .retain(|window| window.label == LYRICS_WINDOW);
        config.app.windows[0].url = tauri::WebviewUrl::External("about:blank".parse().unwrap());
        let (send, receive) = std::sync::mpsc::channel();
        let app = tauri::Builder::default()
            .any_thread()
            .manage(DesktopLyricsManager::default())
            .setup(move |app| {
                let handle = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    let _ = send.send(exercise(&handle).await);
                    handle.exit(0);
                });
                Ok(())
            })
            .build(context)
            .unwrap();
        app.run_return(|_, _| {});
        assert_eq!(receive.recv().unwrap(), Ok(true));
    }
}
