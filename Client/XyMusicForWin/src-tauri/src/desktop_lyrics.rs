use serde::Serialize;
use std::sync::Mutex;
use tauri::{AppHandle, Emitter, Manager, WebviewWindowBuilder};

const MAIN_WINDOW: &str = "main";
const LYRICS_WINDOW: &str = "desktop-lyrics";
const WINDOW_STATE_EVENT: &str = "desktop://lyrics-window-state";

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum FullscreenBehavior {
    #[default]
    Show,
    Hide,
}

impl TryFrom<&str> for FullscreenBehavior {
    type Error = String;

    fn try_from(value: &str) -> Result<Self, Self::Error> {
        match value {
            "show" => Ok(Self::Show),
            "hide" => Ok(Self::Hide),
            _ => Err("fullscreen behavior must be 'show' or 'hide'".into()),
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct DesktopLyricsState {
    requested_visible: bool,
    locked: bool,
    hidden_by_fullscreen: bool,
    fullscreen_behavior: FullscreenBehavior,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopLyricsWindowState {
    revision: u64,
    requested_visible: bool,
    visible: bool,
    locked: bool,
    hidden_by_fullscreen: bool,
    fullscreen_behavior: FullscreenBehavior,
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
#[derive(Debug, Default)]
struct DesktopLyricsManagerState {
    desired: DesktopLyricsState,
    applied: Option<DesktopLyricsState>,
    revision: u64,
    applying: bool,
}

#[derive(Default)]
pub struct DesktopLyricsManager {
    state: Mutex<DesktopLyricsManagerState>,
    visibility: tauri::async_runtime::Mutex<()>,
}

fn public_state(state: DesktopLyricsState, revision: u64) -> DesktopLyricsWindowState {
    DesktopLyricsWindowState {
        revision,
        requested_visible: state.requested_visible,
        visible: state.requested_visible && !state.hidden_by_fullscreen,
        locked: state.locked,
        hidden_by_fullscreen: state.hidden_by_fullscreen,
        fullscreen_behavior: state.fullscreen_behavior,
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
struct NativeApplyPlan {
    ignore_cursor_events: Option<bool>,
    visible: Option<bool>,
    state_event: Option<DesktopLyricsWindowState>,
}

impl NativeApplyPlan {
    fn is_empty(self) -> bool {
        self.ignore_cursor_events.is_none() && self.visible.is_none() && self.state_event.is_none()
    }
}

fn native_apply_plan(
    applied: Option<DesktopLyricsState>,
    desired: DesktopLyricsState,
    revision: u64,
) -> NativeApplyPlan {
    let desired_public = public_state(desired, revision);
    let applied_public = applied.map(|state| public_state(state, revision));

    NativeApplyPlan {
        ignore_cursor_events: match applied {
            Some(previous) if previous.locked == desired.locked => None,
            _ => Some(desired.locked),
        },
        visible: match applied_public {
            Some(previous) if previous.visible == desired_public.visible => None,
            _ => Some(desired_public.visible),
        },
        state_event: if applied_public == Some(desired_public) {
            None
        } else {
            Some(desired_public)
        },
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
        app.emit(WINDOW_STATE_EVENT, state)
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
        let mut desired = manager_state.desired;
        change(&mut desired);
        if desired != manager_state.desired {
            manager_state.desired = desired;
            manager_state.revision = manager_state.revision.saturating_add(1);
        }
        let response = public_state(manager_state.desired, manager_state.revision);
        if manager_state.applying {
            return Ok(response);
        }
        manager_state.applying = true;
        response
    };

    loop {
        let next = {
            let mut manager_state = manager
                .state
                .lock()
                .map_err(|_| "desktop lyrics state lock is poisoned")?;
            let desired = manager_state.desired;
            let plan = native_apply_plan(manager_state.applied, desired, manager_state.revision);
            if plan.is_empty() {
                manager_state.applying = false;
                break;
            }
            (desired, plan)
        };
        let result = apply(app, next.1);
        let mut manager_state = manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?;
        if let Err(error) = result {
            manager_state.applying = false;
            return Err(error);
        }
        manager_state.applied = Some(next.0);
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
        if current.desired.fullscreen_behavior == FullscreenBehavior::Show
            && current.applied == Some(current.desired)
        {
            return Ok(public_state(current.desired, current.revision));
        }
    }
    let fullscreen = app
        .get_webview_window(MAIN_WINDOW)
        .and_then(|window| window.is_fullscreen().ok())
        .unwrap_or(false);
    update(app, |state| {
        state.hidden_by_fullscreen =
            fullscreen && state.fullscreen_behavior == FullscreenBehavior::Hide;
    })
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
            .desired
            .requested_visible,
    };
    if visible && app.get_webview_window(LYRICS_WINDOW).is_none() {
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
        manager
            .state
            .lock()
            .map_err(|_| "desktop lyrics state lock is poisoned")?
            .applied = None;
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
pub fn set_desktop_lyrics_fullscreen_behavior(
    app: AppHandle,
    behavior: String,
) -> Result<DesktopLyricsWindowState, String> {
    let behavior = FullscreenBehavior::try_from(behavior.as_str())?;
    let fullscreen = app
        .get_webview_window(MAIN_WINDOW)
        .and_then(|window| window.is_fullscreen().ok())
        .unwrap_or(false);
    update(&app, |state| {
        state.fullscreen_behavior = behavior;
        state.hidden_by_fullscreen = fullscreen && behavior == FullscreenBehavior::Hide;
    })
}

#[cfg(test)]
mod tests {
    use super::{
        DesktopLyricsState, FullscreenBehavior, NativeApplyPlan, native_apply_plan, public_state,
    };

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
                && !state.visible
                && !reused.is_visible().map_err(|error| error.to_string())?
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

    #[test]
    fn fullscreen_hiding_preserves_requested_visibility() {
        let state = DesktopLyricsState {
            requested_visible: true,
            hidden_by_fullscreen: true,
            fullscreen_behavior: FullscreenBehavior::Hide,
            ..DesktopLyricsState::default()
        };
        let public = public_state(state, 3);
        assert_eq!(public.revision, 3);
        assert!(public.requested_visible);
        assert!(!public.visible);
        assert!(public.hidden_by_fullscreen);
    }

    #[test]
    fn fullscreen_behavior_is_strictly_parsed() {
        assert_eq!(
            FullscreenBehavior::try_from("show").unwrap(),
            FullscreenBehavior::Show
        );
        assert_eq!(
            FullscreenBehavior::try_from("hide").unwrap(),
            FullscreenBehavior::Hide
        );
        assert!(FullscreenBehavior::try_from("invalid").is_err());
    }

    #[test]
    fn unchanged_applied_state_schedules_no_native_window_work() {
        let state = DesktopLyricsState {
            requested_visible: true,
            locked: true,
            hidden_by_fullscreen: false,
            fullscreen_behavior: FullscreenBehavior::Show,
        };

        assert_eq!(
            native_apply_plan(Some(state), state, 4),
            NativeApplyPlan::default()
        );
    }

    #[test]
    fn fullscreen_visibility_change_does_not_repeat_cursor_configuration() {
        let applied = DesktopLyricsState {
            requested_visible: true,
            locked: true,
            hidden_by_fullscreen: false,
            fullscreen_behavior: FullscreenBehavior::Hide,
        };
        let desired = DesktopLyricsState {
            hidden_by_fullscreen: true,
            ..applied
        };

        let plan = native_apply_plan(Some(applied), desired, 5);
        assert_eq!(plan.ignore_cursor_events, None);
        assert_eq!(plan.visible, Some(false));
        assert_eq!(plan.state_event, Some(public_state(desired, 5)));
    }
}
