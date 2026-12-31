use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc;
use std::time::Duration;
use tauri::{
    App, AppHandle, Emitter, Listener, Manager,
    menu::MenuBuilder,
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
};

const MAIN_WINDOW: &str = "main";
const TRAY_ID: &str = "xymusic-tray";
const SHOW_MENU_ID: &str = "tray-show";
const EXIT_MENU_ID: &str = "tray-exit";
const EXIT_FLUSH_TIMEOUT: Duration = Duration::from_secs(3);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum TrayMenuAction {
    Show,
    Exit,
}

fn menu_action(id: &str) -> Option<TrayMenuAction> {
    match id {
        SHOW_MENU_ID => Some(TrayMenuAction::Show),
        EXIT_MENU_ID => Some(TrayMenuAction::Exit),
        _ => None,
    }
}

pub fn install(app: &App) -> tauri::Result<()> {
    let exiting = AtomicBool::new(false);
    let menu = MenuBuilder::new(app)
        .text(SHOW_MENU_ID, "打开 XyMusic")
        .separator()
        .text(EXIT_MENU_ID, "退出")
        .build()?;
    let mut builder = TrayIconBuilder::with_id(TRAY_ID)
        .menu(&menu)
        .show_menu_on_left_click(false)
        .tooltip("XyMusic")
        .on_menu_event(move |app, event| match menu_action(event.id().as_ref()) {
            Some(TrayMenuAction::Show) => show_main_window(app),
            Some(TrayMenuAction::Exit) => request_exit(app, &exiting),
            None => {}
        })
        .on_tray_icon_event(|tray, event| {
            if matches!(
                event,
                TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                }
            ) {
                show_main_window(tray.app_handle());
            }
        });
    if let Some(icon) = app.default_window_icon().cloned() {
        builder = builder.icon(icon);
    }
    builder.build(app)?;
    Ok(())
}

fn request_exit(app: &AppHandle, exiting: &AtomicBool) {
    if exiting.swap(true, Ordering::Relaxed) {
        return;
    }
    let (ready, pending) = mpsc::channel();
    let listener = app.once("desktop://exit-ready", move |_| {
        // The receiver is already gone if the main webview missed the deadline.
        let _ = ready.send(());
    });
    if let Err(error) = app.emit_to(MAIN_WINDOW, "desktop://before-exit", ()) {
        log::warn!("Could not request playback flush: {error}");
        app.unlisten(listener);
        app.exit(0);
        return;
    }

    // The event loop must stay responsive to the webview's completion signal.
    let app = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        wait_for_flush(pending, EXIT_FLUSH_TIMEOUT, || app.unlisten(listener));
        app.exit(0);
    });
}

fn wait_for_flush(pending: mpsc::Receiver<()>, timeout: Duration, cancel_listener: impl FnOnce()) {
    // A successful `once` listener removes itself.
    if let Err(error) = pending.recv_timeout(timeout) {
        cancel_listener();
        log::warn!("Playback flush did not finish before exit: {error}");
    }
}

fn show_main_window(app: &AppHandle) {
    let Some(window) = app.get_webview_window(MAIN_WINDOW) else {
        log::warn!("Cannot restore an unavailable main window");
        return;
    };
    let restore = || {
        if window.is_minimized()? {
            window.unminimize()?;
        }
        window.show()?;
        window.set_focus()
    };
    if let Err(error) = restore() {
        log::warn!("Could not restore main window: {error}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tray_identifiers_remain_distinct() {
        assert_ne!(SHOW_MENU_ID, EXIT_MENU_ID);
        assert_ne!(TRAY_ID, SHOW_MENU_ID);
    }

    #[test]
    fn tray_menu_actions_are_strictly_mapped() {
        assert_eq!(menu_action(SHOW_MENU_ID), Some(TrayMenuAction::Show));
        assert_eq!(menu_action(EXIT_MENU_ID), Some(TrayMenuAction::Exit));
        assert_eq!(menu_action("unknown"), None);
    }

    #[test]
    fn exit_wait_only_cancels_a_listener_that_missed_the_deadline() {
        let (ready, pending) = mpsc::channel();
        ready.send(()).unwrap();
        wait_for_flush(pending, EXIT_FLUSH_TIMEOUT, || panic!("already removed"));
        let (_unresponsive, pending) = mpsc::channel();
        let mut removed = false;
        wait_for_flush(pending, Duration::from_millis(5), || removed = true);
        assert!(removed);
    }
}
