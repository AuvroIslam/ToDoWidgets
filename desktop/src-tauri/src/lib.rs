//! TodoWidget for Windows.
//!
//! Rust does only what a web page cannot: the tray icon, the borderless desktop-widget windows,
//! starting with Windows and staying a single instance. Everything else, sync included, lives in
//! the hub page (`src/hub.ts`), which runs in the hidden `main` window for as long as the app does.

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Manager, WebviewUrl, WebviewWindowBuilder, WindowEvent};

/// Must match `app.windows[0].additionalBrowserArgs` in tauri.conf.json: every window shares one
/// WebView2 environment, and WebView2 refuses a second window that asks for different arguments.
/// The throttling switches keep the hub's cloud connection alive while its window is hidden.
const BROWSER_ARGS: &str = "--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection \
--disable-background-timer-throttling --disable-renderer-backgrounding \
--disable-backgrounding-occluded-windows";

const AUTOSTART_FLAG: &str = "--autostart";

#[derive(serde::Deserialize)]
struct Geometry {
    x: Option<f64>,
    y: Option<f64>,
    width: f64,
    height: f64,
}

/// List ids are UUIDs; anything else is refused rather than turned into a window label.
fn widget_label(list_id: &str) -> Result<String, String> {
    let valid = !list_id.is_empty()
        && list_id.len() <= 64
        && list_id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_');
    if valid {
        Ok(format!("widget-{list_id}"))
    } else {
        Err("invalid list id".into())
    }
}

/// A saved position is only used if some monitor still contains it: a widget restored onto a
/// screen that has since been unplugged would be open but nowhere to be seen.
fn on_some_monitor(app: &AppHandle, x: f64, y: f64) -> bool {
    let Ok(monitors) = app.available_monitors() else { return false };
    monitors.iter().any(|m| {
        let scale = m.scale_factor();
        let pos = m.position().to_logical::<f64>(scale);
        let size = m.size().to_logical::<f64>(scale);
        x >= pos.x && y >= pos.y && x < pos.x + size.width - 40.0 && y < pos.y + size.height - 40.0
    })
}

/// Where a widget with no remembered place first appears: the top-right of the main screen,
/// each new one a little lower than the last. Not the centre — that is where the main window is,
/// and a widget sits *under* every window, so it would open invisibly behind it.
fn first_position(app: &AppHandle, width: f64) -> Option<(f64, f64)> {
    let monitor = app.primary_monitor().ok().flatten()?;
    let scale = monitor.scale_factor();
    let pos = monitor.position().to_logical::<f64>(scale);
    let size = monitor.size().to_logical::<f64>(scale);
    let open = app.webview_windows().keys().filter(|l| l.starts_with("widget-")).count() as f64;
    let step = 36.0 * (open % 8.0);
    Some((pos.x + size.width - width - 32.0 - step, pos.y + 32.0 + step))
}

// Async on purpose: a window created from a synchronous command runs on the main thread, where
// on Windows WebView2 cannot finish starting — the window exists but its page never loads
// (stuck on about:blank). An async command runs off the main thread and does not hit this.
#[tauri::command]
async fn open_widget(app: AppHandle, list_id: String, geometry: Option<Geometry>) -> Result<(), String> {
    let label = widget_label(&list_id)?;
    if let Some(existing) = app.get_webview_window(&label) {
        let _ = existing.show();
        return Ok(());
    }
    let (width, height) = geometry
        .as_ref()
        .map(|g| (g.width.clamp(220.0, 900.0), g.height.clamp(160.0, 1200.0)))
        .unwrap_or((300.0, 380.0));

    let mut builder = WebviewWindowBuilder::new(&app, &label, WebviewUrl::App("widget.html".into()))
        .title("TodoWidget")
        .decorations(false)
        // Sits on the desktop, under every other window, like a widget rather than a window.
        .always_on_bottom(true)
        .skip_taskbar(true)
        .resizable(true)
        .shadow(true)
        .min_inner_size(220.0, 160.0)
        .inner_size(width, height)
        // Shown by the page itself once it has drawn, so it never flashes up blank.
        .visible(false)
        .focused(false)
        .additional_browser_args(BROWSER_ARGS);
    match geometry.and_then(|g| Some((g.x?, g.y?))) {
        Some((x, y)) if on_some_monitor(&app, x, y) => builder = builder.position(x, y),
        _ => match first_position(&app, width) {
            Some((x, y)) => builder = builder.position(x, y),
            None => builder = builder.center(),
        },
    }
    builder.build().map_err(|e| e.to_string())?;
    Ok(())
}

#[tauri::command]
async fn close_widget(app: AppHandle, list_id: String) -> Result<(), String> {
    if let Some(window) = app.get_webview_window(&widget_label(&list_id)?) {
        window.close().map_err(|e| e.to_string())?;
    }
    Ok(())
}

/// The name a phone shows for this PC in its list of connected devices.
#[tauri::command]
fn device_name() -> String {
    std::env::var("COMPUTERNAME")
        .ok()
        .map(|n| n.trim().to_string())
        .filter(|n| !n.is_empty())
        .unwrap_or_else(|| "PC".into())
}

/// True when Windows started the app at sign-in, in which case it stays in the tray.
#[tauri::command]
fn launched_at_login() -> bool {
    std::env::args().any(|a| a == AUTOSTART_FLAG)
}

fn show_main(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

pub fn run() {
    tauri::Builder::default()
        // First, so a second launch is caught before anything else starts.
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| show_main(app)))
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_autostart::init(
            tauri_plugin_autostart::MacosLauncher::LaunchAgent,
            Some(vec![AUTOSTART_FLAG]),
        ))
        .invoke_handler(tauri::generate_handler![
            open_widget,
            close_widget,
            device_name,
            launched_at_login
        ])
        .setup(|app| {
            let open = MenuItem::with_id(app, "open", "Open TodoWidget", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
            let separator = PredefinedMenuItem::separator(app)?;
            let menu = Menu::with_items(app, &[&open, &separator, &quit])?;
            let mut tray = TrayIconBuilder::with_id("tray")
                .tooltip("TodoWidget")
                .menu(&menu)
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "open" => show_main(app),
                    "quit" => app.exit(0),
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        show_main(tray.app_handle());
                    }
                });
            if let Some(icon) = app.default_window_icon() {
                tray = tray.icon(icon.clone());
            }
            tray.build(app)?;
            Ok(())
        })
        .on_window_event(|window, event| match event {
            // Closing the hub only hides it: it is what keeps the widgets in sync.
            WindowEvent::CloseRequested { api, .. } if window.label() == "main" => {
                api.prevent_close();
                let _ = window.hide();
            }
            // "Show desktop" minimises every window. A widget is part of the desktop, and with no
            // taskbar button it would have no way back, so it puts itself straight back.
            WindowEvent::Resized(_) if window.label().starts_with("widget-") => {
                if window.is_minimized().unwrap_or(false) {
                    let _ = window.unminimize();
                }
            }
            _ => {}
        })
        .run(tauri::generate_context!())
        .expect("error while running TodoWidget");
}
