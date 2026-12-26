use crate::lyrics_state::{
    DesktopLyricsManagerState, DesktopLyricsState, FullscreenBehavior, NativeApplyPlan, WindowSnapshot,
};
use serde::Serialize;
use std::sync::Mutex;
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
    last_fullscreen: Mutex<Option<bool>>,
    visibility: tauri::async_runtime::Mutex<()>,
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
                        let _ = main.set_focus();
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
        let mut manager_state = manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?;
        let (snapshot, start) = manager_state.request(change);
        if !start {
            return Ok(snapshot.into());
        }
        snapshot.into()
    };

    loop {
        let next = manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?
            .next_plan();
        let Some((desired, plan)) = next else { break };
        let result = apply(app, plan);
        let mut manager_state = manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?;
        if let Err(error) = result {
            manager_state.apply_failed();
            return Err(error);
        }
        manager_state.applied(desired);
    }
    Ok(response)
}

pub fn synchronize_fullscreen(app: &AppHandle) -> Result<DesktopLyricsWindowState, String> {
    let manager = app.state::<DesktopLyricsManager>();
    {
        let current = manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?;
        if let Some(snapshot) = current.synchronized_snapshot() {
            return Ok(snapshot.into());
        }
    }
    let fullscreen = app
        .get_webview_window(MAIN_WINDOW)
        .and_then(|window| window.is_fullscreen().ok())
        .unwrap_or(false);
    *manager
        .last_fullscreen
        .lock()
        .map_err(|_| "desktop lyrics fullscreen cache lock is poisoned")? = Some(fullscreen);
    update(app, |state| state.sync_fullscreen(fullscreen))
}

pub fn sync_fullscreen_if_changed(app: &AppHandle) -> Result<(), String> {
    let fullscreen = app
        .get_webview_window(MAIN_WINDOW)
        .and_then(|window| window.is_fullscreen().ok())
        .unwrap_or(false);
    let manager = app.state::<DesktopLyricsManager>();
    {
        let mut last = manager
            .last_fullscreen
            .lock()
            .map_err(|_| "desktop lyrics fullscreen cache lock is poisoned")?;
        if *last == Some(fullscreen) {
            return Ok(());
        }
        *last = Some(fullscreen);
    }
    let needs_lazy_create = app.get_webview_window(LYRICS_WINDOW).is_none()
        && manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?
            .needs_window_for_fullscreen(fullscreen);
    if needs_lazy_create {
        let handle = app.clone();
        tauri::async_runtime::spawn(async move {
            let _ = ensure_window_for_fullscreen(&handle, fullscreen).await;
        });
        return Ok(());
    }
    let _ = update(app, |state| state.sync_fullscreen(fullscreen))?;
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
        .state
        .lock()
        .map_err(|_| "desktop lyrics state lock is poisoned")?
        .invalidate_applied();
    Ok(())
}

async fn ensure_window_for_fullscreen(
    app: &AppHandle,
    fullscreen: bool,
) -> Result<DesktopLyricsWindowState, String> {
    let manager = app.state::<DesktopLyricsManager>();
    let _visibility = manager.visibility.lock().await;
    let should_create = manager
        .state
        .lock()
        .map_err(|_| "desktop lyrics state lock is poisoned")?
        .needs_window_for_fullscreen(fullscreen);
    if should_create && app.get_webview_window(LYRICS_WINDOW).is_none() {
        build_lyrics_window(app)?;
    }
    update(app, |state| state.sync_fullscreen(fullscreen))
}

#[tauri::command]
pub fn get_desktop_lyrics_window_state(app: AppHandle) -> Result<DesktopLyricsWindowState, String> {
    synchronize_fullscreen(&app)
}

// WebView2 creation must run outside synchronous window event handlers.
// Never hold the state lock while building: native events can re-enter update().
async fn change_visibility(
    app: &AppHandle,
    requested: Option<bool>,
) -> Result<DesktopLyricsWindowState, String> {
    let manager = app.state::<DesktopLyricsManager>();
    let _visibility = manager.visibility.lock().await;
    let visible = match requested {
        Some(value) => value,
        None => !manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?
            .requested_visible(),
    };
    let fullscreen = app
        .get_webview_window(MAIN_WINDOW)
        .and_then(|window| window.is_fullscreen().ok())
        .unwrap_or(false);
    let should_create = manager
        .state
        .lock()
        .map_err(|_| "desktop lyrics state lock is poisoned")?
        .should_create_window(visible, fullscreen);
    if should_create && app.get_webview_window(LYRICS_WINDOW).is_none() {
        build_lyrics_window(app)?;
    }
    update(app, |state| state.requested_visible = visible)
}

pub fn hide_desktop_lyrics(app: &AppHandle) -> Result<DesktopLyricsWindowState, String> {
    update(app, |state| state.requested_visible = false)
}

#[tauri::command]
pub async fn set_desktop_lyrics_visible(
    app: AppHandle,
    visible: bool,
) -> Result<DesktopLyricsWindowState, String> {
    change_visibility(&app, Some(visible)).await
}

#[tauri::command]
pub async fn toggle_desktop_lyrics_visible(
    app: AppHandle,
) -> Result<DesktopLyricsWindowState, String> {
    change_visibility(&app, None).await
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
    let manager = app.state::<DesktopLyricsManager>();
    let _visibility = manager.visibility.lock().await;
    let fullscreen = app
        .get_webview_window(MAIN_WINDOW)
        .and_then(|window| window.is_fullscreen().ok())
        .unwrap_or(false);
    let should_create = manager
        .state
        .lock()
        .map_err(|_| "desktop lyrics state lock is poisoned")?
        .needs_window_for_behavior(behavior, fullscreen);
    if should_create && app.get_webview_window(LYRICS_WINDOW).is_none() {
        build_lyrics_window(&app)?;
    }
    update(&app, |state| {
        state.fullscreen_behavior = behavior;
        state.sync_fullscreen(fullscreen);
    })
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
        use super::{DesktopLyricsManager, LYRICS_WINDOW, change_visibility, update};
        use tauri::Manager;

        async fn exercise(app: &tauri::AppHandle) -> Result<bool, String> {
            update(app, |state| {
                state.locked = true;
                state.fullscreen_behavior = FullscreenBehavior::Hide;
                state.hidden_by_fullscreen = true;
            })?;
            change_visibility(app, Some(false)).await?;
            if app.get_webview_window(LYRICS_WINDOW).is_some() {
                return Ok(false);
            }
            let hidden_state = change_visibility(app, Some(true)).await?;
            if hidden_state.visible
                || !hidden_state.requested_visible
                || app.get_webview_window(LYRICS_WINDOW).is_some()
            {
                return Ok(false);
            }
            update(app, |state| state.hidden_by_fullscreen = false)?;
            let state = change_visibility(app, Some(true)).await?;
            let Some(window) = app.get_webview_window(LYRICS_WINDOW) else {
                return Ok(false);
            };
            let first = window.hwnd().map_err(|error| error.to_string())?.0 as usize;
            change_visibility(app, Some(false)).await?;
            change_visibility(app, None).await?;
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
