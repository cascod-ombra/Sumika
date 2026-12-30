#![cfg_attr(feature = "testkit", recursion_limit = "256")]
#![cfg_attr(not(feature = "testkit"), windows_subsystem = "windows")]

/// What the person sees. A release has the tag `windows-0.01-alpha`: never one that starts with "v", which are Android's.
pub(crate) const VERSION: &str = "0.04(alpha)";

mod app;
mod autobackup;
mod backup;
mod browser;
mod categories;
mod confine;
mod db;
mod discover;
mod downloads;
mod filters;
mod find;
mod follow;
mod fonts;
mod glass;
mod grid;
mod hls;
mod home;
mod host;
mod icons;
mod langs;
mod layout;
mod local;
mod migrate;
mod mpv;
mod pages;
mod paths;
mod pictures;
mod player;
mod proxy;
mod reader;
mod repo;
mod save;
mod settings;
mod sitecheck;
#[cfg(feature = "testkit")]
mod testkit;
mod tracking;
mod update;
mod watch;

slint::include_modules!();

use slint::{CloseRequestResponse, ComponentHandle, LogicalSize};
use std::os::windows::fs::OpenOptionsExt;
use std::sync::Arc;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().is_some_and(|a| a == "--site-check") {
        return sitecheck::main(&args[1..]);
    }
    if args.first().is_some_and(|a| a == "--pages") {
        return pages::main(&args[1..]);
    }
    if args.first().is_some_and(|a| a == "--track-login") {
        return tracking::signin::main(&args[1..]);
    }
    #[cfg(feature = "testkit")]
    if args.first().is_some_and(|a| a == "--ask") {
        return testkit::ask();
    }
    match paths::startup(args.first().is_some_and(|s| s == "--installed")) {
        paths::Startup::Here => {
            if let Err(e) = run() {
                message(&e, false);
            }
            return;
        }
        paths::Startup::Installed(exe) => {
            if std::process::Command::new(&exe).arg("--installed").current_dir(exe.parent().unwrap()).spawn().is_ok() {
                return;
            }
        }
        paths::Startup::Missing => {}
    }
    message("Some parts of Sumika are missing. Download and run the Windows installer, then use the Sumika shortcut. Your library will stay where it is.", true);
}

fn message(text: &str, repair: bool) {
    let Ok(w) = MessageWindow::new() else { return };
    w.set_message(text.into());
    w.set_repair(repair);
    let weak = w.as_weak();
    w.on_releases(move || {
        const PAGE: &str = "https://github.com/cascod-ombra/Sumika/releases";
        if !paths::open_site(PAGE) && let Some(w) = weak.upgrade() {
            w.set_message(format!("The browser could not open. Download the Windows installer from {PAGE}").into());
        }
    });
    w.on_closed(|| {
        let _ = slint::quit_event_loop();
    });
    let _ = w.run();
}

fn run() -> Result<(), String> {
    let paths = Arc::new(paths::Paths::find().map_err(|e| format!("Sumika cannot use its data folder. {e}"))?);
    // One window at a time: two would write the same library. The file cannot be opened twice.
    let _only = std::fs::File::options()
        .create(true)
        .truncate(false)
        .write(true)
        .share_mode(0)
        .open(paths.dir("lock"))
        .map_err(|_| "Sumika is already open.")?;
    // The uninstaller looks for it: it cannot remove a program that is open.
    let _open = unsafe { windows::Win32::System::Threading::CreateMutexW(None, false, windows::core::w!("Sumika.Windows.Open")) };
    // While there is no other thread and no window: see there.
    confine::station();
    let db = db::Db::open(&paths.dir("library.db")).map_err(|e| format!("Your library could not be opened. {e}"))?;

    let ui = AppWindow::new().map_err(|e| format!("The window could not be opened. {e}"))?;
    fonts::complete();
    let size = db.get("window").and_then(|v| {
        let (w, h) = v.split_once('x')?;
        Some((w.parse::<f32>().ok()?, h.parse::<f32>().ok()?))
    });
    if let Some((w, h)) = size {
        ui.window().set_size(LogicalSize::new(w.clamp(760.0, 8000.0), h.clamp(520.0, 5000.0)));
    }
    if db.get("maximized").as_deref() == Some("1") {
        ui.window().set_maximized(true);
    }
    ui.window().on_close_requested(|| {
        app::end();
        let _ = slint::quit_event_loop();
        CloseRequestResponse::HideWindow
    });
    #[cfg(feature = "testkit")]
    testkit::listen(&ui);
    app::start(app::App::new(ui.clone_strong(), paths, db));
    // Winit creates the native window only once the event loop starts.
    slint::Timer::single_shot(std::time::Duration::ZERO, listen_for_restart);
    let r = ui.run().map_err(|e| e.to_string());
    app::end();
    browser::settle();
    player::settle();
    tracking::settle();
    r
}

fn listen_for_restart() {
    use windows::Win32::{Foundation::HWND, UI::Shell::SetWindowSubclass};
    app::with(|a| {
        if let Some(window) = a.window_id()
            && unsafe { SetWindowSubclass(HWND(window as _), Some(session), 1, 0) }.as_bool() {
            return;
        }
        slint::Timer::single_shot(std::time::Duration::from_millis(100), listen_for_restart);
    });
}

/// Restart Manager sends a session end instead of clicking the close button.
unsafe extern "system" fn session(
    hwnd: windows::Win32::Foundation::HWND, msg: u32, wp: windows::Win32::Foundation::WPARAM,
    lp: windows::Win32::Foundation::LPARAM, _: usize, _: usize,
) -> windows::Win32::Foundation::LRESULT {
    use windows::Win32::{Foundation::LRESULT, UI::{Shell::DefSubclassProc, WindowsAndMessaging::*}};
    if lp.0 as u32 & ENDSESSION_CLOSEAPP != 0 {
        if msg == WM_QUERYENDSESSION {
            return LRESULT(1);
        }
        if msg == WM_ENDSESSION && wp.0 != 0 {
            app::end();
            let _ = slint::quit_event_loop();
            return LRESULT(0);
        }
    }
    unsafe { DefSubclassProc(hwnd, msg, wp, lp) }
}
