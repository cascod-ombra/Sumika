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

/// The file named by SUMIKA_FAKE answers downloads in place of an extension:
/// {"servers": [..], "videos": [[..], ..], "pages": [{"imageUrl": ..}, ..]}. Read each time.
pub fn pretend(cmd: &str, what: &serde_json::Value, to: Option<&std::path::Path>) -> Option<Result<serde_json::Value, String>> {
    let v: serde_json::Value = serde_json::from_slice(&std::fs::read(std::env::var_os("SUMIKA_FAKE")?).ok()?).ok()?;
    if let Some(e) = v["error"].as_str() {
        return Some(Err(e.into()));
    }
    Some(match (cmd, to) {
        ("search", _) => {
            let m = &v["search"][what["source"].as_str().unwrap_or_default()];
            m["error"].as_str().map_or(Ok(m.clone()), |e| Err(e.into()))
        }
        ("manga", _) => {
            std::thread::sleep(std::time::Duration::from_millis(v["slow"].as_u64().unwrap_or(0)));
            let m = &v["manga"][what["url"].as_str().unwrap_or_default()];
            m["error"].as_str().map_or(Ok(m.clone()), |e| Err(e.into()))
        }
        ("videos", _) => Ok(v["videos"][what["server"].as_u64().unwrap_or(0) as usize].clone()),
        ("image", Some(to)) => ureq::get(what["imageUrl"].as_str().unwrap_or_default())
            .call()
            .map_err(|e| match e {
                ureq::Error::StatusCode(c) => format!("HTTP error {c}"),
                e => format!("NETWORK {e}"),
            })
            .and_then(|r| {
                let mut f = std::fs::File::create(to).map_err(|e| format!("The file could not be saved ({e})"))?;
                std::io::copy(&mut r.into_body().into_reader(), &mut f).map_err(|e| format!("NETWORK {e}"))?;
                Ok(serde_json::Value::Null)
            }),
        _ => Ok(v[cmd].clone()),
    })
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
        "look-of" => ui.global::<Backend>().invoke_reader_option(rest.split(' ').next().unwrap_or_default().into(), rest.split(' ').nth(1).and_then(|v| v.parse().ok()).unwrap_or(0)),
        "reader-mode" => ui.global::<Backend>().invoke_reader_pick_mode(at(0).x as i32),
        "panel" => ui.global::<Backend>().set_reader_panel(at(0).x as i32),
        "advance" => ui.global::<Backend>().invoke_reader_advance(rest == "1"),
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
                "tab" => Key::Tab,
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
        // The bar of what plays on a TV with the player closed.
        "mini" => match rest {
            "open" => ui.global::<Player>().invoke_show(),
            "stop" => ui.global::<Player>().invoke_stop(),
            "toggle" => ui.global::<Player>().invoke_toggle(),
            _ => return "unknown command".into(),
        },
        "tv" => {
            let port = rest.parse().unwrap_or(0);
            crate::app::with(move |a| a.fake_tv(port));
        }
        "inside" => {
            let (tx, rx) = std::sync::mpsc::channel();
            crate::app::with(move |a| drop(tx.send(a.inside())));
            return format!("- {}", rx.recv().unwrap_or_default());
        }
        "engine" => {
            let (tx, rx) = std::sync::mpsc::channel();
            crate::app::with(move |a| drop(tx.send(a.engine())));
            let ask = rx.recv().ok().flatten();
            let name = rest.to_string();
            return format!("- {}", std::thread::spawn(move || ask.map_or(String::new(), |f| f(&name))).join().unwrap_or_default());
        }
        "target" => ui.global::<Player>().invoke_pick_target(rest.parse().unwrap_or(0)),
        "explore" => {
            ui.global::<Backend>().set_explore_tab(rest.parse().unwrap_or(0));
            if rest == "1" {
                ui.global::<Backend>().invoke_ext_refresh();
            } else {
                ui.global::<Backend>().invoke_find_seen();
            }
        }
        "langs" => ui.global::<crate::LangUi>().invoke_show(rest == "1"),
        "lang" => ui.global::<crate::LangUi>().invoke_pick(rest.into()),
        "lang-every" => ui.global::<crate::LangUi>().invoke_every(rest == "1"),
        "lang-find" => ui.global::<crate::LangUi>().invoke_search(rest.into()),
        "seed" => {
            let v: serde_json::Value = serde_json::from_str(rest).unwrap_or_default();
            crate::app::with(move |a| a.seed(&v));
        }
        "down" => ui.global::<Backend>().invoke_download(rest.parse().unwrap_or(0)),
        "down-many" => ui.global::<Backend>().invoke_download_many(rest.parse().unwrap_or(0)),
        "down-cancel" => ui.global::<Backend>().invoke_download_cancel(rest.parse().unwrap_or(0)),
        "down-cancel-all" => ui.global::<Backend>().invoke_download_cancel_all(),
        "down-retry" => ui.global::<Backend>().invoke_download_retry_all(),
        "down-pause" => ui.global::<Backend>().invoke_download_pause(),
        "down-delete" => ui.global::<Backend>().invoke_download_delete(rest.parse().unwrap_or(0)),
        "down-folder" => {
            let f = std::path::PathBuf::from(rest);
            crate::app::with(move |a| match crate::downloads::usable(&f, &a.paths.data) {
                Ok(()) => a.set_folder(&f),
                Err(e) => a.toast(&e),
            });
        }
        "down-together" => ui.global::<Backend>().invoke_pick_downloads_together(rest.parse().unwrap_or(0)),
        "down-quality" => ui.global::<Backend>().invoke_pick_downloads_quality(rest.parse().unwrap_or(0)),
        "down-after" => ui.global::<Backend>().invoke_pick_downloads_after(rest == "1"),
        "disk" => crate::save::pretend::FREE.store(rest.parse().unwrap_or(u64::MAX), std::sync::atomic::Ordering::Relaxed),
        "slow-disk" => crate::save::pretend::SLOW.store(rest.parse().unwrap_or(0), std::sync::atomic::Ordering::Relaxed),
        "offline" => crate::save::pretend::OFFLINE.store(rest == "1", std::sync::atomic::Ordering::Relaxed),
        "mark" => ui.global::<Backend>().invoke_mark_read(at(0).x as i32, at(0).y != 0.0),
        "below" => ui.global::<Backend>().invoke_mark_below(rest.parse().unwrap_or(0)),
        "track-connect" => ui.global::<crate::TrackUi>().invoke_connect(rest.parse().unwrap_or(0)),
        "track-cancel" => ui.global::<crate::TrackUi>().invoke_cancel(),
        "track-disconnect" => ui.global::<crate::TrackUi>().invoke_disconnect(rest.parse().unwrap_or(0)),
        "track-pull" => ui.global::<crate::TrackUi>().invoke_pull(at(0).x as i32, at(0).y != 0.0),
        "track-show" => ui.global::<crate::TrackUi>().invoke_show(),
        "track-tab" => ui.global::<crate::TrackUi>().invoke_pick_tab(rest.parse().unwrap_or(0)),
        "track-find" => ui.global::<crate::TrackUi>().invoke_search(rest.into()),
        "track-link" => ui.global::<crate::TrackUi>().invoke_link(rest.parse().unwrap_or(0)),
        "track-unlink" => ui.global::<crate::TrackUi>().invoke_unlink(),
        "track" => {
            let t = ui.global::<crate::TrackUi>();
            let screen = serde_json::json!({
                "accounts": t.get_accounts().iter().map(|a| serde_json::json!([a.state.as_str(), a.error.as_str(), a.connected, a.ready, a.busy, a.pull, a.note.as_str()])).collect::<Vec<_>>(),
                "failed": t.get_failed().as_str(), "leaving": t.get_leaving(), "open": t.get_open(), "tab": t.get_tab(), "tabs": t.get_tabs().row_count(),
                "linked": t.get_linked(), "title": t.get_title().as_str(), "status": t.get_status().as_str(), "progress": t.get_progress().as_str(),
                "score": t.get_score().as_str(), "waiting": t.get_waiting().as_str(), "message": t.get_message().as_str(), "busy": t.get_busy(),
                "results": t.get_results().iter().map(|r| serde_json::json!([r.title.as_str(), r.info.as_str()])).collect::<Vec<_>>(),
            });
            let (tx, rx) = std::sync::mpsc::channel();
            crate::app::with(move |a| drop(tx.send(a.track_state())));
            return serde_json::json!({ "ui": screen, "in": rx.recv().unwrap_or_default() }).to_string();
        }
        "yes" => ui.global::<Backend>().invoke_question_yes(),
        "page" => {
            ui.global::<Backend>().set_settings_page(rest.parse().unwrap_or(0));
            ui.global::<Backend>().set_settings_list(false);
        }
        "library" => ui.global::<Backend>().invoke_library_open_page(rest.parse().unwrap_or(0)),
        "filter" => ui.global::<Backend>().invoke_library_pick_filter(rest.parse().unwrap_or(0)),
        "sort" => ui.global::<Backend>().invoke_library_pick_sort(rest.parse().unwrap_or(0)),
        "look" => ui.global::<Backend>().invoke_check_library(),
        "forget" => ui.global::<Backend>().invoke_forget(rest.parse().unwrap_or(0), false),
        "watch" => {
            let (k, v) = rest.split_once(' ').unwrap_or_default();
            ui.global::<Player>().invoke_pick_watch(k.into(), v.parse().unwrap_or(-1));
        }
        "filters" => ui.global::<Backend>().invoke_open_filters(),
        "filter-pick" => {
            let b = ui.global::<Backend>();
            let row = b.get_filter_rows().iter().find_map(|r| if r.name == rest && r.kind == 2 { Some(r.id) } else { r.cells.iter().find(|c| c.name == rest).map(|c| c.id) });
            b.invoke_filter_pick(row.unwrap_or(-1));
        }
        "filter-apply" => ui.global::<Backend>().invoke_filter_apply(),
        "filter-reset" => ui.global::<Backend>().invoke_filter_reset(),
        "mark-all" => ui.global::<Backend>().invoke_mark_all(rest == "1"),
        "find-all" => ui.global::<Backend>().invoke_find(rest.into()),
        "find-open" => ui.global::<Backend>().invoke_find_open(at(0).x as i32, at(0).y as i32),
        "find-more" => ui.global::<Backend>().invoke_find_more(rest.parse().unwrap_or(0)),
        "pin" => ui.global::<Backend>().invoke_pin_source(rest.into()),
        "incognito" => ui.global::<Backend>().invoke_pick_incognito(rest == "1"),
        "theme" => ui.global::<Backend>().invoke_pick_theme(rest.parse().unwrap_or(0)),
        "glass-style" => ui.global::<Backend>().invoke_pick_glass_style(rest.parse().unwrap_or(0)),
        "follow" => ui.global::<Backend>().invoke_pick_follow(rest == "1"),
        "tab" => ui.global::<Backend>().invoke_go_tab(rest.parse().unwrap_or(0)),
        "check-update" => ui.global::<Backend>().invoke_check_update(),
        "update-install" => ui.global::<Backend>().invoke_install_update(),
        "update-state" => {
            let b = ui.global::<Backend>();
            return serde_json::json!({
                "version": b.get_new_version().as_str(), "open": b.get_update_open(), "checking": b.get_update_checking(),
                "status": b.get_update_status().as_str(), "progress": b.get_update_progress(), "error": b.get_update_error().as_str(),
            }).to_string();
        }
        "open" => ui.global::<Backend>().invoke_open_manga(rest.parse().unwrap_or(0)),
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
            let l = ui.global::<crate::LangUi>();
            let languages = serde_json::json!({
                "open": l.get_open(), "hidden": l.get_hidden(), "sources": [l.get_sources_now().as_str(), &l.get_sources_many().to_string()], "offers": [l.get_offers_now().as_str(), &l.get_offers_many().to_string()],
                "rows": l.get_rows().iter().map(|r| serde_json::json!([r.code.as_str(), r.name.as_str(), r.own.as_str(), r.on])).collect::<Vec<_>>(),
                "shown": b.get_sources().iter().map(|s| format!("{} · {}", s.name, s.info)).collect::<Vec<_>>(),
            });
            let p = ui.global::<Player>();
            let player = serde_json::json!({
                "open": p.get_open(), "mini": p.get_mini(), "title": p.get_title().as_str(), "tv": p.get_tv().as_str(), "video": p.get_video(), "busy": p.get_busy(), "error": p.get_error().as_str(), "note": p.get_note().as_str(),
                "episode": p.get_episode().as_str(), "paused": p.get_paused(), "position": p.get_position().as_str(), "length": p.get_length().as_str(),
                "part": p.get_part(), "volume": p.get_volume(), "muted": p.get_muted(), "next": p.get_has_next(), "previous": p.get_has_previous(),
                "skip": p.get_skip_label().as_str(), "bars": p.get_bars(), "menu": p.get_menu().as_str(), "upscaling": p.get_upscaling(), "target": [p.get_target().to_string(), p.get_target_note().to_string()],
                "card": p.get_card_state().as_str(), "checking": p.get_card_checking(),
                "rows": p.get_rows().iter().map(|r| serde_json::json!([r.text.as_str(), r.note.as_str(), r.on])).collect::<Vec<_>>(),
            });
            let downs = serde_json::json!({
                "paused": b.get_downloads_paused(), "trouble": b.get_downloads_trouble().as_str(), "space": b.get_downloads_space().as_str(),
                "folder": b.get_downloads_folder().as_str(), "question": b.get_question().as_str(), "questionBody": b.get_question_body().as_str(),
                "saved": b.get_series_saved(),
                "rows": b.get_downloads().iter().map(|r| serde_json::json!([r.kind, r.id, r.state, r.title.as_str(), r.info.as_str(), r.note.as_str(), r.part])).collect::<Vec<_>>(),
                "chapters": b.get_chapters().iter().map(|c| serde_json::json!([c.id, c.name.as_str(), c.down, c.part, c.read])).collect::<Vec<_>>(),
            });
            return serde_json::json!({
                "shelves": crate::categories::state(ui), "moves": crate::migrate::state(ui), "auto": crate::autobackup::state(ui),
                "downs": downs, "player": player, "anime": b.get_anime(), "tab": b.get_tab(), "catalog": b.get_catalog_open(), "series": b.get_series_open(), "reader": b.get_reader_open(),
                "icons": [b.get_sources().iter().filter(|s| s.has_icon).count(), b.get_extensions().iter().filter(|e| e.has_icon).count()],
                "languages": languages, "toast": b.get_toast().as_str(), "sources": b.get_sources().row_count(), "extensions": b.get_extensions().row_count(),
                "extLoading": b.get_ext_loading(), "extError": b.get_ext_error().as_str(),
                "theme": ui.global::<crate::Theme>().get_choice(), "systemDark": ui.global::<crate::Theme>().get_system_dark(), "settingsPage": b.get_settings_page(), "settingsList": b.get_settings_list(), "repoSheet": b.get_repo_sheet(), "repoName": b.get_repo_name().as_str(), "repoKey": b.get_repo_key().as_str(), "repos": b.get_repos().iter().map(|r| r.url.to_string()).collect::<Vec<_>>(), "suggested": b.get_suggested_repos().iter().map(|r| (r.name.to_string(), r.added)).collect::<Vec<_>>(), "repoError": b.get_repo_error().as_str(), "repoBusy": b.get_repo_busy(),
                "filters": b.get_filter_rows().iter().map(|r| serde_json::json!([r.kind, r.name.as_str(), r.note.as_str(), r.cells.iter().map(|c| format!("{}:{}", c.name, c.look)).collect::<Vec<_>>()])).collect::<Vec<_>>(),
                "filterSheet": b.get_filter_sheet(), "filterCount": b.get_filter_count(), "filterError": b.get_filter_error().as_str(),
                "found": b.get_find_rows().iter().map(|r| serde_json::json!([r.name.as_str(), r.note.as_str(), r.busy, r.cards.iter().map(|c| c.title.to_string()).collect::<Vec<_>>()])).collect::<Vec<_>>(),
                "words": b.get_find_words().as_str(), "sourceNames": b.get_sources().iter().map(|s| s.name.to_string()).collect::<Vec<_>>(), "incognito": b.get_incognito(),
                "feed": b.get_feed().iter().map(|f| serde_json::json!([f.id, f.chapter, f.title.as_str(), f.line.as_str(), f.note.as_str(), f.fresh, f.ready])).collect::<Vec<_>>(),
                "libraryPage": b.get_library_page(), "sort": b.get_library_sort(), "up": b.get_library_up(), "news": b.get_updates_new(),
                "shown": b.get_library().iter().flat_map(|r| r.cells.iter().map(|c| c.title.to_string()).collect::<Vec<_>>()).collect::<Vec<_>>(),
                "checking": b.get_checking(), "checkText": b.get_check_text().as_str(), "checkFailed": b.get_check_failed().as_str(),
                "home": { "rows": b.get_home().iter().map(|s| serde_json::json!([s.title.as_str(), s.cards.row_count(), s.cards.iter().filter(|c| c.card.ready).count(), s.chips.iter().map(|c| c.to_string()).collect::<Vec<_>>(), s.chip, s.busy, s.note.as_str(), s.cards.row_data(0).map(|c| format!("{} | {} | {}", c.card.title, c.sub, c.card.badge))])).collect::<Vec<_>>(), "empty": b.get_home_empty(), "hint": b.get_home_hint(), "busy": b.get_home_busy(), "scroll": b.get_home_scroll() },
                "library": b.get_library_size(), "reading": b.get_reading().row_count(),
                "catalogBusy": b.get_catalog_busy(), "catalogRows": b.get_catalog().row_count(), "catalogError": b.get_catalog_error().as_str(),
                "sheet": sheet,
                "backup": [backup.get_title().as_str(), backup.get_detail().as_str(), backup.get_busy(), backup.get_confirm()],
                "title": b.get_series().title.as_str(), "seriesBusy": b.get_series_busy(), "seriesError": b.get_series_error().as_str(),
                "chapters": b.get_chapter_count(), "action": b.get_series().action.as_str(), "upcoming": b.get_series().upcoming.as_str(),
                "favorite": b.get_series().favorite, "unread": b.get_series().unread.as_str(),
                "chapter": b.get_reader_chapter().as_str(), "page": b.get_reader_page(), "first": b.get_reader_first(), "pages": b.get_reader_pages(),
                "x": b.get_reader_x(), "y": b.get_reader_y(), "mode": b.get_reader_mode(), "zoom": b.get_reader_zoom().as_str(),
                "readerError": b.get_reader_error().as_str(), "bars": b.get_reader_bars(), "fullscreen": w.is_fullscreen(),
                "ready": items.iter().filter(|i| i.ready).count(), "waiting": items.iter().filter(|i| !i.ready && !i.end).count(),
                "failed": items.iter().filter(|i| !i.error.is_empty()).count(), "end": items.iter().any(|i| i.end),
                "width": w.size().width, "height": w.size().height, "scale": w.scale_factor(),
            })
            .to_string();
        }
        _ => {
            return crate::categories::testkit(ui, cmd, rest)
                .or_else(|| crate::autobackup::testkit(ui, cmd, rest))
                .or_else(|| crate::migrate::testkit(ui, cmd, rest))
                .unwrap_or_else(|| "unknown command".into());
        }
    }
    "ok".into()
}
