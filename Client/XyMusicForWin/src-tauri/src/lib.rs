mod credentials;
mod desktop_lyrics;
mod lyrics_state;
mod media;
mod tray;
mod window;

use tauri::{Manager, WindowEvent};

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(
            tauri_plugin_log::Builder::default()
                .level(log::LevelFilter::Info)
                .build(),
        )
        .plugin(tauri_plugin_notification::init())
        .manage(desktop_lyrics::DesktopLyricsManager::default())
        .manage(window::MiniModeState::default())
        .manage(window::TrueFullscreenState::default())
        .setup(|app| {
            app.manage(media::MediaSessionState::initialize(app.handle())?);
            tray::install(app)?;
            if let Some(window) = app.get_webview_window("main") {
                window::install_foreground_observer(&window)?;
            }
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                if window.label() == "main" {
                    api.prevent_close();
                    if let Err(error) = window.hide() {
                        log::warn!("Could not hide main window: {error}");
                    }
                    return;
                }
                if window.label() == "desktop-lyrics" {
                    api.prevent_close();
                    let app = window.app_handle().clone();
                    tauri::async_runtime::spawn(async move {
                        if let Err(error) =
                            desktop_lyrics::set_desktop_lyrics_visible(app, false).await
                        {
                            log::warn!("Could not hide desktop lyrics: {error}");
                        }
                    });
                    return;
                }
            }
            if window.label() == "main" && matches!(event, WindowEvent::Resized(_)) {
                if let Err(error) = desktop_lyrics::sync_fullscreen_if_changed(window.app_handle())
                {
                    log::warn!("Could not schedule desktop lyrics update: {error}");
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            credentials::credential_read,
            credentials::credential_write,
            credentials::credential_delete,
            desktop_lyrics::get_desktop_lyrics_window_state,
            desktop_lyrics::set_desktop_lyrics_visible,
            desktop_lyrics::toggle_desktop_lyrics_visible,
            desktop_lyrics::set_desktop_lyrics_locked,
            desktop_lyrics::set_desktop_lyrics_fullscreen_behavior,
            media::update_media_metadata,
            media::update_media_playback,
            media::clear_media_session,
            window::hide_main_window,
            window::is_main_window_focused,
            window::toggle_main_window_maximize,
            window::toggle_main_window_fullscreen,
            window::set_mini_mode,
        ])
        .run(tauri::generate_context!())
        .expect("error while running XyMusic desktop application");
}
