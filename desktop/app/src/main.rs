#![cfg_attr(feature = "testkit", recursion_limit = "256")]
#![cfg_attr(not(feature = "testkit"), windows_subsystem = "windows")]

/// What the person sees. A release has the tag `windows-0.01-alpha`: never one that starts with "v", which are Android's.
pub(crate) const VERSION: &str = "0.01(alpha)";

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
    if let Err(e) = run() {
        let Ok(w) = MessageWindow::new() else { return };
        w.set_message(e.into());
        w.on_closed(|| {
            let _ = slint::quit_event_loop();
        });
        let _ = w.run();
    }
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
    let r = ui.run().map_err(|e| e.to_string());
    app::end();
    browser::settle();
    player::settle();
    tracking::settle();
    r
}
