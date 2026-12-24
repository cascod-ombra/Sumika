//! Drives the window from stdin, one command a line, for the UI tests. Built only with `--features testkit`.

use crate::{AppWindow, Backend, Player};
use slint::platform::{Key, PointerEventButton, WindowEvent};
use slint::{ComponentHandle, LogicalPosition, LogicalSize, Model};
use std::io::BufRead;

pub fn listen(ui: &AppWindow) {
    let ui = ui.as_weak();
    std::thread::spawn(move || {
        for line in std::io::stdin().lock().lines().map_while(Result::ok) {
            let _ = ui.upgrade_in_event_loop(move |ui| {
                let done = run(&ui, &line);
                println!("{}", done.replace('\n', " "));
                if line != "state" {
                    crate::app::with(|a| a.redraw());
                }
            });
        }
        let _ = slint::invoke_from_event_loop(|| {
            let _ = slint::quit_event_loop();
        });
    });
}

/// `--ask`: requests for the extensions from stdin, without a window. A line without "source" loads the extension.
pub fn ask() {
    use crate::host::{Cancel, ExtFile, Host};
    let host = Host::new(std::sync::Arc::new(crate::paths::Paths::find().unwrap()));
    for line in std::io::stdin().lock().lines().map_while(Result::ok) {
        let v: serde_json::Value = serde_json::from_str(&line).unwrap();
        let s = |k: &str| v[k].as_str().unwrap_or_default().to_string();
        let ext = ExtFile { pkg: s("pkg"), key: s("key"), file: s("file") };
        let got = if s("source").is_empty() { host.try_load(&ext) } else { host.ask(&ext, &s("source"), &s("cmd"), v.clone(), &Cancel::default()) };
        println!("{}", got.unwrap_or_else(|e| serde_json::json!({ "error": e })));
    }
    host.stop();
    crate::browser::settle();
}

fn run(ui: &AppWindow, line: &str) -> String {
    let w = ui.window();
    let (cmd, rest) = line.split_once(' ').unwrap_or((line, ""));
    let n: Vec<f32> = rest.split(' ').filter_map(|v| v.parse().ok()).collect();
    let at = |i: usize| LogicalPosition::new(n.get(i).copied().unwrap_or(0.0), n.get(i + 1).copied().unwrap_or(0.0));
    let press = |position| {
        w.dispatch_event(WindowEvent::PointerMoved { position });
        w.dispatch_event(WindowEvent::PointerPressed { position, button: PointerEventButton::Left });
    };
    let release = |position| w.dispatch_event(WindowEvent::PointerReleased { position, button: PointerEventButton::Left });
    let key = |text: slint::SharedString| {
        w.dispatch_event(WindowEvent::KeyPressed { text: text.clone() });
        w.dispatch_event(WindowEvent::KeyReleased { text });
    };
    match cmd {
        "move" => w.dispatch_event(WindowEvent::PointerMoved { position: at(0) }),
        "click" => {
            press(at(0));
            release(at(0));
        }
        "drag" => {
            press(at(0));
            w.dispatch_event(WindowEvent::PointerMoved { position: at(2) });
            release(at(2));
        }
        "wheel" => w.dispatch_event(WindowEvent::PointerScrolled { position: at(0), delta_x: 0.0, delta_y: n.get(2).copied().unwrap_or(0.0) }),
        "text" => rest.chars().for_each(|c| key(c.into())),
        "key" => {
            let k = match rest {
                "enter" => Key::Return,
                "esc" => Key::Escape,
                "left" => Key::LeftArrow,
                "right" => Key::RightArrow,
                "up" => Key::UpArrow,
                "down" => Key::DownArrow,
                "pagedown" => Key::PageDown,
                "pageup" => Key::PageUp,
                "home" => Key::Home,
                "end" => Key::End,
                "f11" => Key::F11,
                "backspace" => Key::Backspace,
                "space" => Key::Space,
                _ => {
                    key(rest.into());
                    return "ok".into();
                }
            };
            key(k.into());
        }
        "size" => w.set_size(LogicalSize::new(at(0).x, at(0).y)),
        // What the host answers when a site asks for a check.
        "check" => ui.global::<Backend>().set_catalog_error(crate::host::friendly(&format!("IOException: SITE_CHECK {rest}")).into()),
        "repo" => ui.global::<Backend>().invoke_repo_read(rest.into()),
        "repo-add" => ui.global::<Backend>().invoke_repo_add(),
        "install" => ui.global::<Backend>().invoke_install(rest.into()),
        "source" => ui.global::<Backend>().invoke_open_source(rest.into()),
        "find" => ui.global::<Backend>().invoke_catalog_search(rest.into()),
        "item" => ui.global::<Backend>().invoke_catalog_open_item(rest.parse().unwrap_or(0)),
        "read" => ui.global::<Backend>().invoke_open_chapter(rest.parse().unwrap_or(0)),
        "film" => {
            let f = rest.to_string();
            crate::app::with(move |a| a.film(&f));
        }
        "fake" => {
            let v: serde_json::Value = serde_json::from_str(rest).unwrap_or_default();
            crate::app::with(move |a| a.fake_videos(v["videos"].as_array().cloned().unwrap_or_default(), v["start"].as_f64().unwrap_or(0.0)));
        }
        "inside" => {
            let (tx, rx) = std::sync::mpsc::channel();
            crate::app::with(move |a| drop(tx.send(a.inside())));
            return format!("- {}", rx.recv().unwrap_or_default());
        }
        "kind" => ui.global::<Backend>().invoke_pick_kind(rest.parse().unwrap_or(0)),
        "menu" => ui.global::<Player>().invoke_open_menu(rest.into()),
        "pick" => ui.global::<Player>().invoke_pick(rest.parse().unwrap_or(0)),
        "seek" => ui.global::<Player>().invoke_seek(rest.parse().unwrap_or(0.0)),
        "full" => ui.global::<Backend>().invoke_toggle_fullscreen(),
        "card" => ui.global::<Player>().invoke_check_card(),
        "settings" => ui.global::<Backend>().invoke_open_settings(rest.into()),
        "unfold" => ui.global::<Backend>().set_settings_open(rest.parse().unwrap_or(-1)),
        "shot" => {
            return match w.take_snapshot() {
                Ok(p) => match image::save_buffer(rest, p.as_bytes(), p.width(), p.height(), image::ColorType::Rgba8) {
                    Ok(()) => "ok".into(),
                    Err(e) => format!("error {e}"),
                },
                Err(e) => format!("error {e}"),
            };
        }
        "state" => {
            let b = ui.global::<Backend>();
            let backup = ui.global::<crate::BackupUi>();
            let items = b.get_reader_items();
            let sheet = serde_json::json!({
                "open": b.get_settings_sheet(), "busy": b.get_settings_busy(), "error": b.get_settings_error().as_str(),
                "note": b.get_settings_note().as_str(), "title": b.get_settings_title().as_str(),
                "items": b.get_settings().iter().map(|s| serde_json::json!([s.index, s.kind.as_str(), s.title.as_str(), s.now.as_str(), s.on, s.enabled])).collect::<Vec<_>>(),
            });
            let p = ui.global::<Player>();
            let player = serde_json::json!({
                "open": p.get_open(), "video": p.get_video(), "busy": p.get_busy(), "error": p.get_error().as_str(), "note": p.get_note().as_str(),
                "episode": p.get_episode().as_str(), "paused": p.get_paused(), "position": p.get_position().as_str(), "length": p.get_length().as_str(),
                "part": p.get_part(), "volume": p.get_volume(), "muted": p.get_muted(), "next": p.get_has_next(), "previous": p.get_has_previous(),
                "skip": p.get_skip_label().as_str(), "bars": p.get_bars(), "menu": p.get_menu().as_str(), "upscaling": p.get_upscaling(),
                "card": p.get_card_state().as_str(), "checking": p.get_card_checking(),
                "rows": p.get_rows().iter().map(|r| serde_json::json!([r.text.as_str(), r.note.as_str(), r.on])).collect::<Vec<_>>(),
            });
            return serde_json::json!({
                "player": player, "anime": b.get_anime(), "tab": b.get_tab(), "catalog": b.get_catalog_open(), "series": b.get_series_open(), "reader": b.get_reader_open(),
                "toast": b.get_toast().as_str(), "sources": b.get_sources().row_count(), "extensions": b.get_extensions().row_count(),
                "extLoading": b.get_ext_loading(), "extError": b.get_ext_error().as_str(),
                "repoSheet": b.get_repo_sheet(), "repoError": b.get_repo_error().as_str(), "repoBusy": b.get_repo_busy(),
                "library": b.get_library_size(), "reading": b.get_reading().row_count(),
                "catalogBusy": b.get_catalog_busy(), "catalogRows": b.get_catalog().row_count(), "catalogError": b.get_catalog_error().as_str(),
                "sheet": sheet,
                "backup": [backup.get_title().as_str(), backup.get_detail().as_str(), backup.get_busy(), backup.get_confirm()],
                "title": b.get_series().title.as_str(), "seriesBusy": b.get_series_busy(), "seriesError": b.get_series_error().as_str(),
                "chapters": b.get_chapter_count(), "action": b.get_series().action.as_str(),
                "favorite": b.get_series().favorite, "unread": b.get_series().unread.as_str(),
                "chapter": b.get_reader_chapter().as_str(), "page": b.get_reader_page(), "pages": b.get_reader_pages(),
                "x": b.get_reader_x(), "y": b.get_reader_y(), "mode": b.get_reader_mode(), "zoom": b.get_reader_zoom().as_str(),
                "readerError": b.get_reader_error().as_str(), "bars": b.get_reader_bars(), "fullscreen": w.is_fullscreen(),
                "ready": items.iter().filter(|i| i.ready).count(), "waiting": items.iter().filter(|i| !i.ready && !i.end).count(),
                "failed": items.iter().filter(|i| !i.error.is_empty()).count(), "end": items.iter().any(|i| i.end),
                "width": w.size().width, "height": w.size().height, "scale": w.scale_factor(),
            })
            .to_string();
        }
        _ => return "unknown command".into(),
    }
    "ok".into()
}
