//! What the window shows and what happens when something is clicked. Everything here runs on the
//! window's thread; slow work goes to the pools and comes back with `post`.

use crate::db::{Chapter, Db, Extension, Manga, Source, now};
use crate::downloads::Downloads;
use crate::grid::{Cover, Covers, Entry, GridModel, letter, want};
use crate::host::{Cancel, ExtFile, Host, friendly, is_cancelled};
use crate::sitecheck;
use crate::layout::Mode;
use crate::paths::{Paths, dir_size, prune};
use crate::pictures::{self, Pool};
use crate::reader::Reader;
use crate::repo::{self, Available};
use crate::settings;
use crate::tracking::store::{last_chapter, reached};
use crate::mpv;
use crate::player::Player;
use crate::{AppWindow, Backend, ChapterItem, ExtItem, Player as PlayerUi, ReadingCard, RepoItem, SeriesInfo, SettingItem, SourceItem, SuggestedRepo, Theme};
use serde_json::{Value, json};
use slint::{ComponentHandle, Image, Model, ModelRc, SharedString, Timer, TimerMode, VecModel};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::Arc;
use std::time::{Duration, Instant};

/// Covers of fixed size, before the density of the screen: the page of a series, "Continue reading".
/// Nothing is resized while drawing: that would be fast but coarse.
const COVER: (f32, f32) = (200.0, 300.0);
const COVER_SMALL: (f32, f32) = (52.0, 78.0);
const COVER_RADIUS: f32 = 12.0;
const MAX_PAGES: u64 = 1 << 30;
const MAX_COVERS: u64 = 200 << 20;
const MAX_ICONS: u64 = 40 << 20;
/// A series opened again after this long asks the source for news.
const STALE: i64 = 6 * 3_600_000;

thread_local! {
    static APP: RefCell<Option<App>> = const { RefCell::new(None) };
}

/// Runs `f` with the app. If the app is already at work further up the stack, right after.
pub fn with(f: impl FnOnce(&mut App) + 'static) {
    APP.with(|cell| match cell.try_borrow_mut() {
        Ok(mut app) => {
            if let Some(app) = app.as_mut() {
                f(app);
            }
        }
        Err(_) => Timer::single_shot(Duration::ZERO, move || with(f)),
    });
}

/// Runs `f` with the app from any thread.
pub fn post(f: impl FnOnce(&mut App) + Send + 'static) {
    let _ = slint::invoke_from_event_loop(move || with(f));
}

pub fn start(app: App) {
    APP.with(|cell| *cell.borrow_mut() = Some(app));
    with(|app| app.begin());
}

/// Lets go of everything; the extension host leaves with it.
pub fn end() {
    if let Some(mut app) = APP.with(|cell| cell.try_borrow_mut().ok()?.take()) {
        app.save_window();
        app.end_update();
        app.end_downloads();
        app.end_follow();
        app.end_tracking();
        app.close_player();
        app.close_reader();
        app.check.close();
        app.host.stop();
    }
}

struct Catalog {
    source: Source,
    ext: ExtFile,
    mode: i32,
    query: String,
    /// As they were when applied: the panel may be changing meanwhile.
    filters: Vec<Value>,
    page: i64,
    more: bool,
    busy: bool,
    items: Vec<Value>,
    seen: HashSet<String>,
    /// Changes with every new list: answers for an older one are dropped.
    turn: u64,
    cancel: Cancel,
}

struct Prefs {
    source: String,
    ext: ExtFile,
    items: Vec<Value>,
    cancel: Cancel,
    changed: bool,
}

struct Series {
    manga: Manga,
    cancel: Cancel,
    busy: bool,
}

pub struct App {
    pub shelves: crate::categories::Shelves,
    pub auto: crate::autobackup::AutoBackup,
    pub pending_backup: Option<crate::backup::Backup>,
    pub ui: AppWindow,
    pub paths: Arc<Paths>,
    pub db: Db,
    pub host: Arc<Host>,
    pub net: Pool,
    /// Settings of sources, in order: an older change must not come after a newer one.
    prefs_net: Pool,
    /// Covers have their own threads: a slow cover server must not hold up a chapter.
    pub cover_net: Pool,
    cover_cancel: Cancel,
    pub cpu: Pool,
    pub session: u64,
    pub reader: Option<Reader>,
    pub player: Option<Player>,
    pub player_turn: u64,
    pub downs: Downloads,
    pub update: crate::update::Updates,
    pub track: crate::tracking::Tracking,
    /// Changes with every chapter opened and every page left: an answer about an earlier one is dropped.
    pub opening: u64,
    /// Episodes opened by themselves one after the other without being watched.
    pub unwatched: u32,
    pub watch: crate::watch::Watch,
    pub follow: crate::follow::Follow,
    pub find: crate::find::Find,
    pub moves: crate::migrate::Moves,
    pub filters: crate::filters::Filters,
    pub upscaling: i32,
    /// How large it makes the picture: one of `player::TARGETS`.
    pub target: usize,
    /// Name, maker and memory of the graphics card, once needed.
    pub card: Option<(String, u32, u64)>,
    /// Whether its upscaler really changes the picture; asked once per start.
    pub card_works: Option<bool>,
    pub card_checking: bool,
    pub card_window: Option<mpv::Hidden>,
    pub anime: bool,
    pub default_mode: Mode,
    pub zoom: f32,
    pub exts: HashMap<String, ExtFile>,
    pub sources: Vec<Source>,
    pub covers: Rc<RefCell<Covers>>,
    cover_busy: HashSet<String>,
    cover_failed: HashSet<String>,
    pub library: Vec<Manga>,
    library_query: String,
    library_grid: Rc<GridModel>,
    catalog_grid: Rc<GridModel>,
    catalog: Option<Catalog>,
    series: Option<Series>,
    chapters: Rc<VecModel<ChapterItem>>,
    pub available: Vec<Available>,
    available_at: Option<Instant>,
    /// Changes with the repositories: a list asked before that is asked again.
    repos_turn: u64,
    system_theme: Option<Timer>,
    pub glass: crate::glass::Glass,
    ext_loading: bool,
    ext_query: String,
    ext_rows: Rc<VecModel<ExtItem>>,
    pub icons: crate::icons::Icons,
    pub home: crate::home::Home,
    pub langs: crate::langs::Langs,
    installing: HashSet<String>,
    pending_repo: Option<crate::db::Repo>,
    /// The repository sheet in use: a slow answer for a closed one is ignored.
    repo_turn: u64,
    toast_timer: Timer,
    tiles_timer: Timer,
    reading_covers: Vec<String>,
    check: sitecheck::Window,
    checking: bool,
    /// The settings on screen.
    prefs: Option<Prefs>,
    prefs_turn: u64,
    /// Changes still on their way when their sheet was closed, with the extension to start again after them.
    prefs_leaving: HashMap<u64, String>,
    prefs_rows: Rc<VecModel<SettingItem>>,
}

impl App {
    pub fn new(ui: AppWindow, paths: Arc<Paths>, db: Db) -> App {
        let covers: Rc<RefCell<Covers>> = Default::default();
        App {
            pending_backup: None,
            shelves: Default::default(),
            auto: Default::default(),
            host: Host::new(paths.clone()),
            library_grid: GridModel::new(covers.clone()),
            catalog_grid: GridModel::new(covers.clone()),
            covers,
            ui,
            paths,
            db,
            net: Pool::new(6),
            prefs_net: Pool::new(1),
            cover_net: Pool::new(4),
            cover_cancel: Cancel::default(),
            cpu: Pool::new(std::thread::available_parallelism().map_or(2, |n| n.get() / 2).clamp(2, 4)),
            session: 0,
            reader: None,
            player: None,
            player_turn: 0,
            downs: Default::default(),
            update: Default::default(),
            track: Default::default(),
            opening: 0,
            unwatched: 0,
            watch: Default::default(),
            follow: Default::default(),
            find: Default::default(),
            moves: Default::default(),
            filters: Default::default(),
            upscaling: 0,
            target: 0,
            card: None,
            card_works: None,
            card_checking: false,
            card_window: None,
            anime: false,
            default_mode: Mode::Strip,
            zoom: 1.0,
            exts: HashMap::new(),
            sources: Vec::new(),
            cover_busy: HashSet::new(),
            cover_failed: HashSet::new(),
            library: Vec::new(),
            library_query: String::new(),
            catalog: None,
            series: None,
            chapters: Default::default(),
            available: Vec::new(),
            available_at: None,
            repos_turn: 0,
            system_theme: None,
            glass: Default::default(),
            ext_loading: false,
            ext_query: String::new(),
            ext_rows: Default::default(),
            icons: Default::default(),
            home: Default::default(),
            langs: Default::default(),
            installing: HashSet::new(),
            pending_repo: None,
            repo_turn: 0,
            toast_timer: Timer::default(),
            tiles_timer: Timer::default(),
            reading_covers: Vec::new(),
            check: Default::default(),
            checking: false,
            prefs: None,
            prefs_turn: 0,
            prefs_leaving: HashMap::new(),
            prefs_rows: Default::default(),
        }
    }

    pub(crate) fn b(&self) -> Backend<'_> {
        self.ui.global::<Backend>()
    }

    fn begin(&mut self) {
        self.load_theme();
        let b = self.b();
        b.set_version(crate::VERSION.into());
        b.set_library(ModelRc::from(self.library_grid.clone()));
        b.set_catalog(ModelRc::from(self.catalog_grid.clone()));
        b.set_chapters(ModelRc::from(self.chapters.clone()));
        b.set_extensions(ModelRc::from(self.ext_rows.clone()));
        b.set_settings(ModelRc::from(self.prefs_rows.clone()));
        let number = |k: &str| self.db.get(k).and_then(|v| v.parse::<i64>().ok());
        let mode = Mode::from_stored(number("mode").unwrap_or(3));
        b.set_default_mode(mode.index());
        self.upscaling = number("upscaling").unwrap_or(0).clamp(0, 3) as i32;
        self.target = number("upscaling-to").unwrap_or(0).clamp(0, crate::player::TARGETS.len() as i64 - 1) as usize;
        self.anime = self.db.get("kind").as_deref() == Some("anime");
        self.b().set_anime(self.anime);
        self.default_mode = mode;
        if let Some(s) = self.db.get("site-session").and_then(|s| serde_json::from_str(&s).ok()) {
            self.host.set_session(s);
        }
        self.watch = crate::watch::Watch::load(&self.db);
        self.connect();
        self.show_watch();
        self.begin_follow();
        self.begin_find();
        self.begin_moves();
        self.begin_icons();
        self.begin_home();
        self.begin_langs();
        self.begin_filters();
        self.begin_categories();
        self.begin_auto_backup();
        // The window told its sizes before anyone was listening.
        let (columns, cell) = (self.b().get_columns() as usize, self.b().get_cell() * self.ui.window().scale_factor());
        self.set_tiles(columns, cell.round() as u32);
        self.load_extensions();
        self.load_repos();
        self.ask_home();
        self.load_library();
        self.begin_downloads();
        self.begin_tracking();
        self.begin_updates();

        // Old files leave while nobody is waiting.
        let known: HashSet<String> = self.exts.values().map(|e| e.file.clone()).collect();
        let paths = self.paths.clone();
        let _ = self.db.clean();
        // Listed now: a session started meanwhile has folders of its own, which stay.
        let private = crate::reader::left_private(&paths.data);
        self.cpu.run(move || {
            for dir in private {
                let _ = std::fs::remove_dir_all(dir);
            }
            for f in std::fs::read_dir(paths.dir("extensions")).into_iter().flatten().flatten() {
                if !known.contains(&*f.file_name().to_string_lossy()) {
                    let _ = std::fs::remove_file(f.path());
                }
            }
            prune(&paths.dir("pages"), MAX_PAGES);
            prune(&paths.dir("covers"), MAX_COVERS);
            prune(&paths.dir("icons"), MAX_ICONS);
            prune(&paths.dir("host").join("dex2jar"), MAX_COVERS);
        });
    }

    fn connect(&self) {
        self.connect_backup();
        self.connect_player();
        let p = self.ui.global::<PlayerUi>();
        p.on_pick_upscaling(|i| with(move |a| a.pick_upscaling(i)));
        p.on_pick_target(|i| with(move |a| a.pick_target(i)));
        p.on_check_card(|| with(|a| a.check_card(true)));
        let b = self.b();
        b.on_pick_kind(|i| with(move |a| a.pick_kind(i == 1)));
        b.on_go_tab(|i| with(move |a| a.go_tab(i)));
        b.on_back(|| with(|a| a.back()));
        b.on_is_check(|m| sitecheck::is_check(&m));
        b.on_open_check(|m| with(move |a| a.open_check(m.to_string())));
        b.on_toggle_fullscreen(|| with(|a| a.toggle_fullscreen()));
        b.on_fullscreen_off(|| with(|a| a.set_fullscreen(false)));
        b.on_resume(|m, c| with(move |a| a.resume(m as i64, c as i64)));
        b.on_library_search(|t| {
            with(move |a| {
                a.b().set_library_searching(true);
                a.b().set_library_words(t.clone());
                a.library_query = t.to_lowercase();
                a.show_library();
            })
        });
        b.on_tiles(|n, px| with(move |a| a.set_tiles(n as usize, px as u32)));
        b.on_window_sized(|| with(|a| a.glass_sized()));
        b.on_open_manga(|id| with(move |a| a.open_series(id as i64)));
        b.on_open_source(|id| with(move |a| a.open_source(&id)));
        b.on_open_settings(|id| with(move |a| a.open_settings(&id)));
        b.on_close_settings(|| with(|a| a.close_settings()));
        b.on_setting_switch(|i, on| with(move |a| a.change_setting(i, json!(on))));
        b.on_setting_text(|i, t| with(move |a| a.change_setting(i, json!(t.as_str()))));
        b.on_setting_press(|i| with(move |a| a.change_setting(i, Value::Null)));
        b.on_setting_pick(|i, entry| {
            with(move |a| {
                let item = a.prefs.as_ref().and_then(|p| p.items.iter().find(|v| v["index"] == i));
                if let Some(v) = item.and_then(|v| settings::pick(v, entry as usize)) {
                    a.change_setting(i, v);
                }
            })
        });
        b.on_ext_refresh(|| {
            with(|a| {
                a.pause_find();
                a.refresh_available();
            })
        });
        b.on_find_seen(|| with(|a| a.resume_find()));
        b.on_show_nsfw(|on| {
            with(move |a| {
                let _ = a.db.set("ext-nsfw", if on { "1" } else { "0" });
                a.show_extensions();
            })
        });
        b.on_ext_search(|t| {
            with(move |a| {
                a.ext_query = t.trim().to_lowercase();
                a.show_extensions();
            })
        });
        b.on_install(|p| with(move |a| a.install(&p)));
        b.on_update_all(|| with(|a| a.update_all()));
        b.on_uninstall(|p| with(move |a| a.uninstall(&p)));
        b.on_repo_read(|u| with(move |a| a.read_repo(&u)));
        b.on_repo_add(|| with(|a| a.add_repo()));
        b.on_repo_remove(|u| {
            with(move |a| {
                let _ = a.db.remove_repo(&u);
                a.available_at = None;
                a.repos_turn += 1;
                a.available.clear();
                a.load_repos();
                a.show_extensions();
            })
        });
        b.on_catalog_pick(|i| {
            with(move |a| {
                a.drop_filters();
                a.new_list(i, String::new());
            })
        });
        b.on_mark_all(|on| {
            with(move |a| {
                if a.series_id().is_some_and(|m| a.db.set_read_all(m, on).unwrap_or(false)) {
                    a.track_series(on);
                }
                a.show_series();
                a.load_library();
            })
        });
        b.on_catalog_search(|t| {
            with(move |a| {
                let t = t.trim().to_string();
                let (mode, same) = a.catalog.as_ref().map_or((0, true), |c| (c.mode, c.query == t));
                if t.is_empty() && mode == 2 {
                    let mode = if a.filters.chosen().is_empty() { 0 } else { 2 };
                    a.new_list(mode, t);
                } else if !t.is_empty() && !same {
                    a.new_list(2, t);
                } else if !a.b().get_catalog_error().is_empty() {
                    a.next_page(); // the same words after an error: once more
                }
            })
        });
        b.on_catalog_next(|| with(|a| a.next_page()));
        b.on_catalog_open_item(|i| with(move |a| a.open_item(i as usize)));
        b.on_series_refresh(|| with(|a| a.refresh_series()));
        b.on_series_favorite(|| with(|a| a.toggle_favorite()));
        b.on_series_continue(|| {
            with(|a| {
                let Some(id) = a.series.as_ref().map(|s| s.manga.id) else { return };
                let next = a.db.next_to_read(id).ok().flatten().or_else(|| a.db.chapters(id).ok().and_then(|c| c.last().cloned()));
                if let Some(c) = next {
                    a.read(id, c.id);
                }
            })
        });
        b.on_open_chapter(|c| {
            with(move |a| {
                if let Some(id) = a.series.as_ref().map(|s| s.manga.id) {
                    a.read(id, c as i64);
                }
            })
        });
        b.on_mark_read(|c, on| {
            with(move |a| {
                if a.series_id().is_some_and(|m| a.db.set_read(m, c as i64, on).unwrap_or(false)) {
                    a.track_series(on);
                }
                a.show_series();
                a.load_library();
            })
        });
        b.on_mark_below(|c| {
            with(move |a| {
                if a.series_id().is_some_and(|m| a.db.set_read_below(m, c as i64).unwrap_or(false)) {
                    a.track_series(true);
                }
                a.show_series();
                a.load_library();
            })
        });
        self.connect_reader_options();
        b.on_reader_size(|w, h| with(move |a| a.reader_size(w, h)));
        b.on_reader_scroll(|x, y, c| with(move |a| a.reader_wheel(x, y, c)));
        b.on_reader_press(|x, y| with(move |a| a.reader_press(x, y)));
        b.on_reader_move(|x, y, p| with(move |a| a.reader_move(x, y, p)));
        b.on_reader_release(|x, y| with(move |a| a.reader_release(x, y)));
        b.on_reader_key(|k| APP.with(|c| c.try_borrow_mut().is_ok_and(|mut a| a.as_mut().is_some_and(|a| a.reader_key(&k)))));
        b.on_reader_seek(|p| {
            with(move |a| {
                a.seek(p as usize);
                a.show_bars(true);
            })
        });
        b.on_reader_pick_mode(|i| with(move |a| a.pick_mode(i)));
        b.on_reader_zoom_by(|s| {
            with(move |a| {
                a.zoom_by(s);
                a.show_bars(true);
            })
        });
        b.on_reader_retry(|p| with(move |a| a.retry(p)));
        b.on_reader_chapter_step(|s| with(move |a| a.step_chapter(s)));
        b.on_pick_theme(|i| {
            with(move |a| a.pick_theme(i));
        });
        b.on_pick_glass_style(|s| {
            with(move |a| {
                let _ = a.db.set("glass-style", &s.clamp(0, 1).to_string());
                a.load_theme();
            })
        });
        b.on_pick_follow(|on| {
            with(move |a| {
                a.follow_system(on);
                let _ = a.db.set("theme-follow", if on { "1" } else { "0" });
            })
        });
        b.on_pick_incognito(|on| {
            with(move |a| {
                if on == a.db.session().is_some() {
                    return;
                }
                let changed = a.db.set_incognito(on);
                if a.check(changed).is_none() {
                    return;
                }
                a.opening += 1; // discard a saved chapter still being looked up
                a.b().set_incognito(on);
                a.track_quiet(on);
                a.home_quiet(on);
                a.show_series();
                a.load_library();
                a.toast(if on { "Incognito is on until you turn it off or close Sumika" } else { "Incognito is off" });
            })
        });
        b.on_support(|| {
            if !crate::paths::open_site("https://ko-fi.com/cascodombra") {
                with(|a| a.toast("Windows could not open the browser"));
            }
        });
        b.on_pick_default_mode(|i| {
            with(move |a| {
                a.default_mode = Mode::from_stored(i.into());
                a.b().set_default_mode(a.default_mode.index());
                let _ = a.db.set("mode", &a.default_mode.stored().to_string());
            })
        });
        b.on_open_notices(|| {
            with(|a| {
                let failed = !crate::paths::open(&a.paths.notices);
                a.b().set_about_error(if failed { "The file THIRD-PARTY.txt could not be opened. It should be in the folder of Sumika." } else { "" }.into());
            })
        });
        b.on_clear_cache(|| {
            with(|a| {
                let dir = a.paths.dir("pages");
                a.cpu.run(move || {
                    prune(&dir, 0);
                    post(|a| {
                        a.measure_cache();
                        a.toast("Kept pages cleared");
                    });
                });
            })
        });
    }

    // The check some sites ask for

    fn open_check(&mut self, message: String) {
        let Some(check) = sitecheck::asked(&message) else { return };
        if self.checking {
            return self.toast("A check is already open in another window.");
        }
        self.checking = true;
        let (window, profile) = (self.check.clone(), self.paths.dir("browser"));
        // Its own thread: it lasts as long as the person needs.
        std::thread::spawn(move || {
            let got = window.open(&check, &profile);
            post(move |a| a.check_done(&message, &check, got));
        });
    }

    fn check_done(&mut self, message: &str, check: &sitecheck::Check, got: Result<Option<Value>, String>) {
        self.checking = false;
        let new = match got {
            Ok(Some(v)) => v,
            Ok(None) => return,
            Err(e) => return self.toast(&e),
        };
        let old: Value = self.db.get("site-session").and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
        // An extension with a name of its own keeps it; the others all share the browser's.
        let agent = if check.agent.is_empty() { &new["agent"] } else { &old["agent"] };
        let session = json!({ "agent": agent, "cookies": sitecheck::merge(&old["cookies"], &new["cookies"], sitecheck::now()) });
        let _ = self.db.set("site-session", &session.to_string());
        let (host, message) = (self.host.clone(), message.to_string());
        std::thread::spawn(move || {
            host.set_session(session);
            post(move |a| a.retry_after_check(&message));
        });
    }

    /// Whatever was waiting for the check goes on by itself.
    fn retry_after_check(&mut self, message: &str) {
        if self.b().get_catalog_error() == message {
            self.next_page();
        }
        if self.b().get_series_error() == message {
            self.refresh_series();
        }
        self.cover_failed.clear();
        self.retry_checked_downloads();
        self.retry_failed(message);
        if self.player.is_some() && self.ui.global::<PlayerUi>().get_error() == message {
            self.retry_video();
        }
    }

    // Getting around

    pub fn go_tab(&mut self, i: i32) {
        self.hide_moves();
        self.close_series();
        self.close_catalog();
        self.b().set_tab(i);
        if i != 0 {
            self.leave_home();
            self.b().set_reading(Default::default());
            self.reading_covers.clear();
        }
        if i != 1 {
            self.pause_find();
        }
        self.b().set_library_page(0);
        self.show_feed();
        self.show_downloads();
        self.track_look();
        match i {
            0 => {
                self.ask_home();
                self.load_library();
            }
            1 => {
                self.resume_find();
                self.icons_again();
                if self.b().get_explore_tab() == 1 {
                    self.refresh_available();
                }
            }
            3 => {
                self.measure_cache();
                self.show_upscaling();
            }
            _ => {}
        }
        self.close_library_search();
    }

    fn close_library_search(&mut self) {
        if self.b().get_library_searching() {
            self.b().set_library_searching(false);
            self.ui.invoke_take_focus();
            self.library_query.clear();
            self.b().set_library_words("".into());
            self.show_library();
        }
    }

    /// Manga or anime, in Home, Explore and Library.
    fn pick_kind(&mut self, anime: bool) {
        if anime == self.anime {
            return;
        }
        self.opening += 1;
        self.anime = anime;
        self.find("");
        let _ = self.db.set("kind", if anime { "anime" } else { "manga" });
        self.b().set_anime(anime);
        self.show_sources();
        self.show_extensions();
        self.leave_home();
        self.b().set_home_scroll(0.0);
        self.ask_home();
        self.load_library();
    }

    fn update_all(&mut self) {
        for e in self.b().get_extensions().iter().filter(|e| e.update && !e.busy).collect::<Vec<_>>() {
            self.install(&e.pkg);
        }
    }

    /// Goes on with a chapter; without its extension only the series can be shown.
    pub fn resume(&mut self, m: i64, c: i64) {
        if self.db.manga(m).ok().flatten().is_some_and(|s| self.ext_of(&s.source).is_none()) && self.saved(c).is_none() {
            self.open_series(m);
        } else {
            self.read(m, c);
        }
    }

    fn back(&mut self) {
        if self.on_screen() {
            self.leave_player();
        } else if self.reader.is_some() {
            self.close_reader();
        } else if self.b().get_moving() > 0 {
            self.moves_back();
        } else if self.series.is_some() {
            self.close_series();
            self.resume_find();
        } else if self.catalog.is_some() {
            self.close_catalog();
            self.resume_find();
        } else if self.b().get_library_page() > 0 {
            self.b().set_library_page(0);
            self.show_feed();
        } else if self.b().get_tab() == 2 && self.b().get_library_searching() {
            self.close_library_search();
        } else if self.b().get_tab() == 1 && !self.find.query.is_empty() {
            self.find("");
        }
    }

    fn close_series(&mut self) {
        self.opening += 1;
        self.track_close();
        if let Some(s) = self.series.take() {
            s.cancel.cancel();
        }
        self.b().set_series_open(false);
        self.chapters.set_vec(Vec::new());
        self.b().set_series(SeriesInfo::default());
        self.show_glass();
    }

    fn close_catalog(&mut self) {
        if let Some(c) = self.catalog.take() {
            c.cancel.cancel();
        }
        self.cover_cancel.cancel();
        self.cover_cancel = Cancel::default();
        self.b().set_catalog_open(false);
        self.catalog_grid.set(Vec::new());
    }

    pub fn toggle_fullscreen(&mut self) {
        let on = !self.ui.window().is_fullscreen();
        self.set_fullscreen(on);
    }

    pub fn set_fullscreen(&mut self, on: bool) {
        self.b().set_fullscreen(on);
        if self.ui.window().is_fullscreen() != on {
            self.ui.window().set_fullscreen(on);
        }
    }

    pub fn toast(&mut self, text: &str) {
        self.b().set_toast(text.into());
        self.toast_timer.start(TimerMode::SingleShot, Duration::from_secs(5), || {
            with(|a| {
                a.b().set_toast("".into());
                a.redraw();
            })
        });
        self.redraw();
    }

    /// Something of ours is over the player.
    pub fn showing_more(&self) -> bool {
        !self.b().get_toast().is_empty()
    }

    pub fn check<T>(&mut self, r: rusqlite::Result<T>) -> Option<T> {
        r.map_err(|e| self.toast(&format!("Your library could not be saved: {e}"))).ok()
    }

    fn save_window(&self) {
        let w = self.ui.window();
        let _ = self.db.set("maximized", if w.is_maximized() { "1" } else { "0" });
        if !w.is_maximized() && !w.is_fullscreen() {
            let s = w.size().to_logical(w.scale_factor());
            let _ = self.db.set("window", &format!("{:.0}x{:.0}", s.width, s.height));
        }
    }

    fn measure_cache(&self) {
        let dir = self.paths.dir("pages");
        self.cpu.run(move || {
            let mb = dir_size(&dir) as f64 / 1_048_576.0;
            post(move |a| a.b().set_cache_size(format!("{mb:.0} MB, at most 1024").into()));
        });
    }

    pub fn ext_of(&self, source: &str) -> Option<ExtFile> {
        let pkg = &self.sources.iter().find(|s| s.id == source)?.pkg;
        self.exts.get(pkg).cloned()
    }

    pub fn source_name(&self, id: &str) -> String {
        self.sources.iter().find(|s| s.id == id).map_or_else(|| "Extension not installed".into(), |s| s.name.clone())
    }

    // Covers

    fn set_tiles(&mut self, columns: usize, pixels: u32) {
        self.library_grid.set_columns(columns);
        self.catalog_grid.set_columns(columns);
        if self.covers.borrow().size == 0 {
            self.covers.borrow_mut().size = pixels;
        }
        if pixels > 0 && self.covers.borrow().size != pixels {
            // Covers of the old size stay up while the window is being dragged.
            self.tiles_timer.start(TimerMode::SingleShot, Duration::from_millis(150), move || {
                with(move |a| {
                    a.covers.borrow_mut().size = pixels;
                    a.catalog_grid.reset();
                    a.load_library();
                })
            });
        }
    }

    pub fn want_cover(&mut self, source: String, url: String) {
        if !url.split_once("://").is_some_and(|(scheme, _)| scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http")) {
            return;
        }
        let (ready, tile) = (self.covers.borrow().fresh(&url), self.covers.borrow().size);
        if let Some(i) = ready {
            return self.place_cover(&url, &i);
        }
        if self.cover_failed.contains(&url) || !self.cover_busy.insert(url.clone()) {
            return;
        }
        let k = self.ui.window().scale_factor();
        let sizes = [(tile, tile * 3 / 2), scaled(COVER_SMALL, k)];
        let file = self.paths.cover(&url);
        let (host, ext, net) = (self.host.clone(), self.ext_of(&source), self.cover_net.clone());
        let cancel = self.cover_cancel.clone();
        self.cpu.run(move || {
            let make = move |file: &std::path::Path| pictures::cover(file, &sizes, COVER_RADIUS * k).map(|p| (tile, p));
            if let Ok(p) = make(&file) {
                return post(move |a| a.got_cover(source, url, Ok(p)));
            }
            net.run(move || {
                let loose = source == crate::home::ANILIST;
                let got = if loose { repo::cover(&url).and_then(|b| std::fs::write(&file, b).map_err(|e| e.to_string())).and_then(|_| make(&file)) } else { ext.ok_or_else(|| "NO_SOURCE".to_string()).and_then(|ext| {
                    let _ = std::fs::remove_file(&file);
                    host.download(&ext, &source, "fetch", json!({ "url": url }), &file, &cancel)?;
                    make(&file).inspect_err(|_| {
                        let _ = std::fs::remove_file(&file);
                    })
                }) };
                post(move |a| a.got_cover(source, url, got));
            });
        });
    }

    fn got_cover(&mut self, source: String, url: String, got: Result<(u32, Vec<pictures::Pixels>), String>) {
        self.cover_busy.remove(&url);
        match got {
            Ok((size, p)) => {
                let mut p = p.into_iter().map(Image::from_rgba8);
                let i = Cover { size, tile: p.next().unwrap_or_default(), small: p.next().unwrap_or_default() };
                self.covers.borrow_mut().put(&url, i.clone());
                self.place_cover(&url, &i);
                if size != self.covers.borrow().size {
                    self.want_cover(source, url);
                }
            }
            // Left with its catalogue, but it may be needed elsewhere too.
            Err(e) if is_cancelled(&e) => {
                let needed = self.library.iter().any(|m| m.cover == url) || self.series.as_ref().is_some_and(|s| s.manga.cover == url);
                if needed || self.catalog.is_some() || self.home_waits(&url) {
                    self.want_cover(source, url);
                }
            }
            Err(_) => {
                self.cover_failed.insert(url);
            }
        }
    }

    fn place_cover(&mut self, url: &str, cover: &Cover) {
        let i = &cover.tile;
        self.catalog_grid.cover_ready(url, i);
        self.library_grid.cover_ready(url, i);
        self.feed_cover(url, &cover.small);
        self.found_cover(url, i);
        let b = self.b();
        self.home_cover(url, cover);
        for n in 0..b.get_reading().row_count() {
            let Some(mut c) = b.get_reading().row_data(n) else { continue };
            if self.reading_covers.get(n).is_some_and(|c| c == url) {
                (c.cover, c.large, c.ready) = (cover.small.clone(), cover.tile.clone(), true);
                b.get_reading().set_row_data(n, c);
            }
        }
        if self.series.as_ref().is_some_and(|s| s.manga.cover == url) {
            let mut s = b.get_series();
            if !s.has_backdrop {
                (s.cover, s.ready) = (i.clone(), true);
                b.set_series(s);
            }
            self.want_backdrop();
            self.show_glass();
        } else if self.glass.covers.iter().any(|c| c == url) {
            self.show_glass();
        }
    }

    // Home and library

    pub fn load_library(&mut self) {
        self.present_library(self.db.library().unwrap_or_default(), self.db.reading(self.anime, 4).unwrap_or_default());
    }

    pub(crate) fn present_library(&mut self, library: Vec<Manga>, recent: Vec<(Manga, Chapter)>) {
        self.library = library;
        self.show_library();
        self.show_feed();
        // What is being read gives Glass its colours; without it, what was added last.
        let mut added: Vec<&Manga> = self.library.iter().filter(|m| m.anime == self.anime).collect();
        added.sort_by_key(|m| -m.added);
        self.glass.covers = recent.iter().map(|r| &r.0).chain(added.into_iter().take(4)).map(|m| m.cover.clone()).filter(|c| !c.is_empty()).collect();
        self.show_glass();
        // The rest is for Home, which makes it when it opens.
        if !self.home_on() {
            return;
        }
        let covers = self.covers.clone();
        let image = |m: &Manga| {
            let covers = covers.borrow();
            if covers.fresh(&m.cover).is_none() {
                want(&m.source, &m.cover);
            }
            covers.get(&m.cover)
        };
        let mut reading_covers = Vec::new();
        let last: HashMap<i64, i64> = self.db.history(self.anime, 8).unwrap_or_default().iter().map(|f| (f.manga.id, f.at)).collect();
        let reading: Vec<ReadingCard> = recent
            .into_iter()
            .map(|(m, c)| {
                let i = image(&m);
                reading_covers.push(m.cover.clone());
                ReadingCard {
                    id: m.id as i32,
                    chapter: c.id as i32,
                    letter: letter(&m.title).into(),
                    title: m.title.into(),
                    info: if m.anime && c.pages > 0 && c.page > 0 { format!("{} · {} min left", c.name, (c.pages - c.page + 59) / 60) } else if c.pages > 0 && c.page > 0 { format!("{} · page {} of {}", c.name, c.page + 1, c.pages) } else { c.name }.into(),
                    progress: if c.pages > 0 && c.page > 0 { (c.page + 1) as f32 / c.pages as f32 } else { 0.0 },
                    when: crate::home::when(last.get(&m.id).copied().unwrap_or(0), m.anime).into(),
                    ready: i.is_some(),
                    large: i.as_ref().map(|c| c.tile.clone()).unwrap_or_default(),
                    cover: i.map(|c| c.small).unwrap_or_default(),
                }
            })
            .collect();
        self.reading_covers = reading_covers;
        let b = self.b();
        b.set_reading(ModelRc::new(VecModel::from(reading)));
        self.home_tastes();
        self.show_home();
    }

    pub fn show_library(&self) {
        let q = &self.library_query;
        let mut mine: Vec<Manga> = self.library.iter().filter(|m| m.anime == self.anime).cloned().collect();
        self.shelve(&mut mine);
        let shown: Vec<Entry> = crate::follow::arrange(mine, self.follow.filter, self.follow.sort, self.follow.up)
            .iter()
            .filter(|m| q.is_empty() || m.title.to_lowercase().contains(q.trim()) || m.author.to_lowercase().contains(q.trim()))
            .map(Entry::library)
            .collect();
        let b = self.b();
        b.set_library_size(self.library.iter().filter(|m| m.anime == self.anime).count() as i32);
        b.set_library_shown(shown.len() as i32);
        self.library_grid.set(shown);
    }

    /// The reader closed: what it changed must show everywhere.
    pub fn after_reading(&mut self) {
        let dir = self.paths.dir("pages");
        self.cpu.run(move || prune(&dir, MAX_PAGES));
        self.show_series();
        self.load_library();
    }

    // Extensions

    fn load_extensions(&mut self) {
        let all = self.db.extensions().unwrap_or_default();
        self.exts = all.into_iter().map(|e| (e.pkg.clone(), ExtFile { pkg: e.pkg, key: e.key, file: e.file })).collect();
        self.sources = self.db.sources().unwrap_or_default();
        self.show_sources();
        self.show_extensions();
    }

    /// Manga or anime, in the languages chosen, favourites first.
    pub fn shown_sources(&self) -> Vec<Source> {
        let (pinned, on) = (self.pinned(), self.spoken(false));
        let mut all: Vec<Source> = self.sources.iter().filter(|s| s.anime == self.anime && on.contains(crate::langs::code(&s.lang))).cloned().collect();
        all.sort_by_key(|s| !pinned.contains(&s.id));
        all
    }

    pub fn show_sources(&self) {
        let mut rows: Vec<SourceItem> = crate::langs::source_cards(&self.shown_sources(), &self.pinned(), &self.db);
        for row in &mut rows {
            (row.icon, row.has_icon) = self.icon(&row.pkg);
        }
        self.b().set_sources(ModelRc::new(VecModel::from(rows)));
        self.show_lang_buttons();
    }

    pub fn load_theme(&mut self) {
        let number = |k: &str| self.db.get(k).and_then(|v| v.parse::<i32>().ok());
        let known = |i: &i32| (0..=LAST_THEME).contains(i);
        let picked = number("theme").filter(known).unwrap_or(GLASS);
        let theme = self.ui.global::<Theme>();
        theme.set_picked(picked);
        theme.set_glass_style(number("glass-style").filter(|s| *s == 1).unwrap_or(0));
        theme.set_dark_pick(number("theme-dark").filter(|i| known(i) && !is_light(*i)).unwrap_or(if is_light(picked) { 0 } else { picked }));
        theme.set_light_pick(number("theme-light").filter(|i| is_light(*i)).unwrap_or(if is_light(picked) { picked } else { 3 }));
        let follow = number("theme-follow") == Some(1);
        self.follow_system(follow);
    }

    /// Always the one for its half of the day too, as on Android.
    fn pick_theme(&mut self, i: i32) {
        let i = i.clamp(0, LAST_THEME);
        // Glass was only what it starts with: picking a light theme leaves it for the night.
        if self.db.get("theme").is_none() && is_light(i) {
            let _ = self.db.set("theme-dark", &GLASS.to_string());
        }
        let _ = self.db.set("theme", &i.to_string());
        let _ = self.db.set(if is_light(i) { "theme-light" } else { "theme-dark" }, &i.to_string());
        self.load_theme();
    }

    /// Looks at what Windows says every few seconds, only while the theme follows it.
    fn follow_system(&mut self, on: bool) {
        let theme = self.ui.global::<Theme>();
        theme.set_follow(on);
        self.system_theme = on.then(|| {
            theme.set_system_dark(crate::paths::system_dark());
            let t = Timer::default();
            t.start(TimerMode::Repeated, Duration::from_secs(3), || {
                with(|a| {
                    a.ui.global::<Theme>().set_system_dark(crate::paths::system_dark());
                    a.show_glass();
                })
            });
            t
        });
        self.show_glass();
    }

    fn load_repos(&self) {
        let repos = self.db.repos().unwrap_or_default();
        let rows: Vec<RepoItem> = repos
            .iter()
            .map(|r| RepoItem {
                url: r.url.as_str().into(),
                name: r.name.as_str().into(),
                info: (if r.website.is_empty() { &r.url } else { &r.website }).as_str().into(),
            })
            .collect();
        let suggested: Vec<SuggestedRepo> = repo::SUGGESTED
            .iter()
            .map(|s| SuggestedRepo { name: s.name.into(), kind: s.kind.into(), url: s.url.into(), added: repos.iter().any(|r| s.is(&r.url)) })
            .collect();
        self.b().set_suggested_repos(ModelRc::new(VecModel::from(suggested)));
        self.b().set_repo_count(rows.len() as i32);
        self.b().set_repos(ModelRc::new(VecModel::from(rows)));
    }

    pub fn refresh_available(&mut self) {
        let fresh = self.available_at.is_some_and(|t| t.elapsed() < Duration::from_secs(600));
        let repos = self.db.repos().unwrap_or_default();
        if self.ext_loading || (fresh && self.b().get_ext_error().is_empty()) || repos.is_empty() {
            return;
        }
        self.ext_loading = true;
        self.b().set_ext_loading(true);
        self.b().set_ext_error("".into());
        let turn = self.repos_turn;
        self.net.run(move || {
            let mut all = Vec::new();
            let mut errors = Vec::new();
            for r in &repos {
                match repo::fetch_extensions(r) {
                    Ok(l) => all.extend(l),
                    Err(e) => errors.push(format!("{}: {}", r.name, friendly(&e))),
                }
            }
            post(move |a| {
                a.ext_loading = false;
                a.b().set_ext_loading(false);
                if turn != a.repos_turn {
                    return a.refresh_available();
                }
                a.b().set_ext_error(errors.join("\n").into());
                // A repository removed meanwhile must not come back with its list.
                let keys: HashSet<String> = a.db.repos().unwrap_or_default().into_iter().map(|r| r.key).collect();
                all.retain(|e: &Available| keys.contains(&e.key));
                if !all.is_empty() || errors.is_empty() {
                    a.available = all;
                    a.available_at = Some(Instant::now());
                }
                a.icons_known();
                a.show_extensions();
                if let Some(s) = &a.series {
                    if a.ext_of(&s.manga.source).is_none() {
                        a.b().set_series_error(repo::missing_extension(&a.available, &s.manga.source, s.manga.anime).into());
                    }
                }
            });
        });
    }

    pub fn show_extensions(&mut self) {
        let installed = self.db.extensions().unwrap_or_default();
        let mine: HashMap<&str, &Extension> = installed.iter().map(|e| (e.pkg.as_str(), e)).collect();
        // The best offer for each package: from the repository it was installed from, or the first.
        let mut offers: HashMap<&str, &Available> = HashMap::new();
        for a in self.available.iter().filter(|a| repo::is_anime(&a.pkg) == self.anime) {
            if mine.get(a.pkg.as_str()).is_some_and(|m| m.key != a.key) {
                continue;
            }
            offers.entry(&a.pkg).and_modify(|o| if a.key == o.key && a.code > o.code { *o = a }).or_insert(a);
        }

        let on = self.spoken(true);
        let q = &self.ext_query;
        let adults = self.db.get("ext-nsfw").as_deref() == Some("1");
        self.b().set_ext_nsfw(adults);
        let mut rows: Vec<(u8, String, ExtItem)> = Vec::new();
        for e in installed.iter().filter(|e| repo::is_anime(&e.pkg) == self.anime) {
            if !e.name.to_lowercase().contains(q) {
                continue;
            }
            let update = offers.get(e.pkg.as_str()).is_some_and(|o| o.code > e.code);
            let info = match offers.get(e.pkg.as_str()) {
                Some(o) if update => format!("{} → {}", e.version, o.version),
                _ => format!("Installed · {}", e.version),
            };
            rows.push((!update as u8, e.name.to_lowercase(), self.ext_row(&e.pkg, &e.name, info, true, update, e.nsfw)));
        }
        for o in offers.values().filter(|o| (adults || !o.nsfw) && !mine.contains_key(o.pkg.as_str())) {
            if !o.name.to_lowercase().contains(q) || !(o.langs.is_empty() || o.langs.iter().any(|l| on.contains(crate::langs::code(l)))) {
                continue;
            }
            let l = if o.langs.len() > 1 { format!("{} languages", o.langs.len()) } else { o.langs.first().map(|l| lang_name(l)).unwrap_or_default() };
            rows.push((2, o.name.to_lowercase(), self.ext_row(&o.pkg, &o.name, format!("{l} · {}", o.version), false, false, o.nsfw)));
        }
        rows.sort_by(|a, b| (a.0, &a.1, &a.2.pkg).cmp(&(b.0, &b.1, &b.2.pkg)));
        let rows: Vec<ExtItem> = rows.into_iter().map(|r| r.2).collect();
        self.b().set_ext_updates(rows.iter().filter(|r| r.update && !r.busy).count() as i32);
        // The same rows in the same order: change them in place, so the list does not move.
        let same = self.ext_rows.row_count() == rows.len() && self.ext_rows.iter().zip(&rows).all(|(a, b)| a.pkg == b.pkg);
        if same {
            for (i, r) in rows.into_iter().enumerate() {
                if self.ext_rows.row_data(i).as_ref() != Some(&r) {
                    self.ext_rows.set_row_data(i, r);
                }
            }
        } else {
            self.ext_rows.set_vec(rows);
        }
        self.show_lang_buttons();
    }

    fn ext_row(&self, pkg: &str, name: &str, info: String, installed: bool, update: bool, nsfw: bool) -> ExtItem {
        let (icon, has_icon) = self.icon(pkg);
        ExtItem {
            pkg: pkg.into(),
            name: name.into(),
            info: info.into(),
            icon,
            has_icon,
            installed,
            update,
            busy: self.installing.contains(pkg),
            nsfw,
        }
    }

    fn install(&mut self, pkg: &str) {
        let mine = self.db.extensions().unwrap_or_default().into_iter().find(|e| e.pkg == pkg);
        let offer = self
            .available
            .iter()
            .filter(|a| a.pkg == pkg && mine.as_ref().is_none_or(|m| m.key == a.key && a.code > m.code))
            .reduce(|a, b| if b.key == a.key && b.code > a.code { b } else { a });
        let Some(o) = offer.cloned() else { return };
        if !self.installing.insert(pkg.into()) {
            return;
        }
        self.show_extensions();
        let (host, dir) = (self.host.clone(), self.paths.dir("extensions"));
        self.net.run(move || {
            let mut file = String::new();
            let got = repo::download(&o.file_url).and_then(|bytes| {
                // Android packages carry their code in classes.dex and have to be translated: the host
                // tells them by the name. The time makes the name new: whatever still has to delete an
                // older file cannot take this one.
                let kind = if bytes.windows(11).any(|w| w == b"classes.dex") { "apk" } else { "jar" };
                file = format!("{}-{}-{:x}.{kind}", o.pkg, o.code, now());
                std::fs::write(dir.join(&file), bytes).map_err(|e| e.to_string())?;
                if mine.is_some() {
                    host.unload(&o.pkg);
                }
                host.try_load(&ExtFile { pkg: o.pkg.clone(), key: o.key.clone(), file: file.clone() })
            });
            post(move |a| a.installed(o, file, got));
        });
    }

    fn installed(&mut self, o: Available, file: String, got: Result<Value, String>) {
        self.installing.remove(&o.pkg);
        let old = self.exts.get(&o.pkg).cloned();
        let mine_before = old.is_some();
        let dir = self.paths.dir("extensions");
        let result = got.map_err(|e| friendly(&e)).and_then(|v| {
            let s = |v: &Value| v.as_str().unwrap_or_default().to_string();
            let sources: Vec<Source> = v["sources"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|x| Source {
                    id: x["id"].as_str().map(String::from).unwrap_or_else(|| x["id"].to_string()),
                    pkg: o.pkg.clone(),
                    name: s(&x["name"]),
                    lang: s(&x["lang"]),
                    latest: x["latest"].as_bool().unwrap_or(false),
                    settings: x["settings"].as_bool().unwrap_or(false),
                    anime: v["anime"].as_bool().unwrap_or(false),
                })
                .collect();
            if sources.is_empty() {
                return Err("it has no sources".to_string());
            }
            let e = Extension {
                pkg: o.pkg.clone(),
                name: o.name.clone(),
                key: o.key.clone(),
                version: o.version.clone(),
                code: o.code,
                file: file.clone(),
                nsfw: o.nsfw,
            };
            self.db.save_extension(&e, &sources).map_err(|e| e.to_string())
        });
        match result {
            Ok(()) => {
                if let Some(old) = old.filter(|f| f.file != file) {
                    let _ = std::fs::remove_file(dir.join(old.file));
                }
                if mine_before {
                    self.icon_changed(&o.pkg);
                }
                // Covers refused because the extension was missing deserve another try.
                self.cover_failed.clear();
                // What is open goes on with the new file.
                let ext = ExtFile { pkg: o.pkg.clone(), key: o.key.clone(), file: file.clone() };
                if let Some(r) = self.reader.as_mut().filter(|r| r.ext.pkg == o.pkg) {
                    r.ext = ext.clone();
                }
                if let Some(p) = self.player.as_mut().filter(|p| p.ext.pkg == o.pkg) {
                    p.ext = ext.clone();
                }
                if let Some(c) = self.catalog.as_mut().filter(|c| c.ext.pkg == o.pkg) {
                    c.ext = ext;
                }
                self.toast(&format!("{} is ready in Sources", o.name));
            }
            Err(e) => {
                self.toast(&format!("{} was not installed: {e}", o.name));
                let host = self.host.clone();
                self.net.run(move || {
                    host.unload(&o.pkg);
                    if !file.is_empty() {
                        let _ = std::fs::remove_file(dir.join(file));
                    }
                });
            }
        }
        self.load_extensions();
        self.load_library();
    }

    fn uninstall(&mut self, pkg: &str) {
        let Some(e) = self.exts.get(pkg).cloned() else { return };
        if self.installing.contains(pkg) {
            return;
        }
        // An address that expires, or the next episode, could not be asked for any more.
        if self.player.as_ref().is_some_and(|p| p.ext.pkg == pkg) {
            return self.toast("An episode of this extension is playing on the TV. Stop it, then uninstall.");
        }
        let r = self.db.remove_extension(pkg);
        if self.check(r).is_none() {
            return;
        }
        self.load_extensions();
        let (host, file) = (self.host.clone(), self.paths.dir("extensions").join(&e.file));
        // If the file is still in use it goes at the next start, with the other orphans.
        self.net.run(move || {
            if host.is_running() {
                host.unload(&e.pkg);
            }
            let _ = std::fs::remove_file(file);
        });
    }

    fn read_repo(&mut self, url: &str) {
        let b = self.b();
        if b.get_repo_busy() || url.trim().is_empty() {
            return;
        }
        b.set_repo_busy(true);
        b.set_repo_error("".into());
        self.repo_turn += 1;
        let (turn, url) = (self.repo_turn, url.to_string());
        self.net.run(move || {
            let got = repo::fetch_repo(&url);
            post(move |a| {
                let b = a.b();
                b.set_repo_busy(false);
                if turn != a.repo_turn || b.get_repo_sheet() != 1 {
                    return;
                }
                match got {
                    Ok(r) => {
                        b.set_repo_name(r.name.as_str().into());
                        b.set_repo_key(r.key.as_bytes().chunks(8).map(|c| String::from_utf8_lossy(c)).collect::<Vec<_>>().join(" ").into());
                        b.set_repo_sheet(2);
                        a.pending_repo = Some(r);
                    }
                    Err(e) => b.set_repo_error(friendly(&e).into()),
                }
            });
        });
    }

    fn add_repo(&mut self) {
        let Some(r) = self.pending_repo.take() else { return };
        let done = self.db.add_repo(&r);
        if self.check(done).is_none() {
            return;
        }
        let b = self.b();
        b.set_repo_sheet(0);
        b.set_explore_tab(1);
        self.available_at = None;
        self.repos_turn += 1;
        self.load_repos();
        self.go_tab(1);
    }

    // Settings of a source

    fn open_settings(&mut self, id: &str) {
        let Some(ext) = self.ext_of(id) else { return };
        self.close_settings();
        self.prefs_rows.set_vec(Vec::new());
        let b = self.b();
        b.set_settings_title(self.source_name(id).into());
        b.set_settings_open(-1);
        b.set_settings_sheet(true);
        self.prefs = Some(Prefs { source: id.into(), ext, items: Vec::new(), cancel: Cancel::default(), changed: false });
        self.ask_settings("settings", json!({}));
    }

    fn change_setting(&mut self, index: i32, value: Value) {
        if self.b().get_settings_busy() {
            return;
        }
        let Some(p) = &mut self.prefs else { return };
        let Some(id) = p.items.iter().find(|v| v["index"] == index).map(|v| v["what"].clone()) else { return };
        p.changed = true;
        self.ask_settings("setting", json!({ "index": index, "what": id, "value": value }));
    }

    fn ask_settings(&mut self, cmd: &'static str, params: Value) {
        let Some(p) = &self.prefs else { return };
        self.prefs_turn += 1;
        let (host, ext, source, cancel, turn) = (self.host.clone(), p.ext.clone(), p.source.clone(), p.cancel.clone(), self.prefs_turn);
        let b = self.b();
        b.set_settings_busy(true);
        b.set_settings_error("".into());
        b.set_settings_note("".into());
        self.prefs_net.queue(move || {
            let got = host.ask(&ext, &source, cmd, params, &cancel);
            post(move |a| a.got_settings(turn, got));
        });
    }

    fn got_settings(&mut self, turn: u64, got: Result<Value, String>) {
        if let Some(pkg) = self.prefs_leaving.remove(&turn) {
            // Closed while this change was on its way.
            let refused = got.as_ref().map_or_else(|e| friendly(e), |v| v["refused"].as_str().unwrap_or_default().into());
            if !refused.is_empty() {
                self.toast(&format!("The last change was not saved: {refused}"));
            }
            return self.start_again(pkg);
        }
        let Some(p) = self.prefs.as_mut().filter(|_| turn == self.prefs_turn) else { return };
        let b = self.ui.global::<Backend>();
        b.set_settings_busy(false);
        match got {
            Ok(v) => {
                p.items = v["items"].as_array().cloned().unwrap_or_default();
                let rows: Vec<SettingItem> = p.items.iter().map(settings::item).collect();
                // In place, so the list does not move under the mouse.
                let same = rows.len() == self.prefs_rows.row_count() && rows.iter().zip(self.prefs_rows.iter()).all(|(a, b)| a.index == b.index && a.kind == b.kind);
                if same {
                    rows.into_iter().enumerate().for_each(|(i, r)| self.prefs_rows.set_row_data(i, r));
                } else {
                    self.prefs_rows.set_vec(rows);
                }
                b.set_settings_error(v["refused"].as_str().unwrap_or_default().into());
                b.set_settings_note(settings::note(v["message"].as_str().unwrap_or_default()).into());
            }
            Err(e) if is_cancelled(&e) => {}
            Err(e) => b.set_settings_error(friendly(&e).into()),
        }
    }

    fn close_settings(&mut self) {
        let Some(p) = self.prefs.take() else { return };
        let turn = self.prefs_turn;
        self.prefs_turn += 1;
        let b = self.b();
        let busy = b.get_settings_busy();
        b.set_settings_sheet(false);
        b.set_settings_busy(false);
        self.ui.invoke_take_focus();
        if !p.changed {
            p.cancel.cancel();
        } else if busy {
            self.prefs_leaving.insert(turn, p.ext.pkg);
        } else {
            self.start_again(p.ext.pkg);
        }
    }

    /// After its settings changed.
    fn start_again(&mut self, pkg: String) {
        // Many extensions read their settings only when they start: from here on it is a new one.
        self.cover_failed.clear();
        let host = self.host.clone();
        self.prefs_net.queue(move || {
            host.unload(&pkg);
            post(move |a| {
                if let Some(c) = a.catalog.as_ref().filter(|c| c.ext.pkg == pkg) {
                    let (mode, query) = (c.mode, c.query.clone());
                    a.new_list(mode, query);
                }
            });
        });
    }

    // Catalogue

    /// A source, already looking for something.
    pub fn open_source_with(&mut self, id: &str, words: &str) {
        self.open_source(id);
        if self.catalog.is_some() {
            self.b().set_catalog_query(words.into());
            self.new_list(2, words.into());
        }
    }

    pub fn open_source(&mut self, id: &str) {
        let Some(source) = self.sources.iter().find(|s| s.id == id).cloned() else { return };
        let Some(ext) = self.ext_of(id) else { return };
        self.remember_language(&source);
        let b = self.b();
        b.set_catalog_title(source.name.as_str().into());
        b.set_catalog_latest(source.latest);
        b.set_catalog_source(if source.settings { id.into() } else { "".into() });
        b.set_catalog_query("".into());
        b.set_catalog_open(true);
        self.pause_find();
        self.cover_failed.clear();
        self.drop_filters();
        self.catalog = Some(Catalog {
            source,
            ext,
            mode: 0,
            query: String::new(),
            filters: Vec::new(),
            page: 0,
            more: true,
            busy: false,
            items: Vec::new(),
            seen: HashSet::new(),
            turn: self.session,
            cancel: Cancel::default(),
        });
        self.new_list(0, String::new());
    }

    pub fn catalog_source(&self) -> Option<(ExtFile, String)> {
        self.catalog.as_ref().map(|c| (c.ext.clone(), c.source.id.clone()))
    }

    pub fn new_list(&mut self, mode: i32, query: String) {
        self.session += 1;
        let turn = self.session;
        let chosen = if mode == 2 { self.filters.chosen() } else { Vec::new() };
        self.b().set_filter_count(chosen.len() as i32);
        let Some(c) = &mut self.catalog else { return };
        c.filters = chosen;
        c.cancel.cancel();
        c.cancel = Cancel::default();
        (c.mode, c.query, c.page, c.more, c.busy, c.turn) = (mode, query, 0, true, false, turn);
        c.items.clear();
        c.seen.clear();
        self.catalog_grid.set(Vec::new());
        let b = self.b();
        b.set_catalog_mode(mode);
        b.set_catalog_empty(true);
        b.set_catalog_scroll(0.0);
        self.next_page();
    }

    fn next_page(&mut self) {
        let host = self.host.clone();
        let net = self.net.clone();
        let Some(c) = &mut self.catalog else { return };
        if c.busy || !c.more {
            return;
        }
        c.busy = true;
        let (ext, source, cancel, turn) = (c.ext.clone(), c.source.id.clone(), c.cancel.clone(), c.turn);
        let cmd = ["popular", "latest", "search"][c.mode.clamp(0, 2) as usize];
        let ask = json!({ "page": c.page + 1, "query": c.query, "filters": c.filters });
        let b = self.b();
        b.set_catalog_busy(true);
        b.set_catalog_error("".into());
        net.run(move || {
            let got = host.ask(&ext, &source, cmd, ask, &cancel);
            post(move |a| a.got_items(turn, got));
        });
    }

    fn got_items(&mut self, turn: u64, got: Result<Value, String>) {
        let Some(c) = self.catalog.as_mut().filter(|c| c.turn == turn) else { return };
        c.busy = false;
        let mut error = String::new();
        let mut more = Vec::new();
        match got {
            Ok(v) => {
                c.page += 1;
                let kept: HashSet<&str> = self.library.iter().filter(|m| m.source == c.source.id).map(|m| m.url.as_str()).collect();
                for item in v["items"].as_array().into_iter().flatten() {
                    let url = item["url"].as_str().unwrap_or_default();
                    if url.is_empty() || !c.seen.insert(url.into()) {
                        continue;
                    }
                    more.push(Entry {
                        id: c.items.len() as i32,
                        title: item["title"].as_str().unwrap_or_default().into(),
                        source: c.source.id.clone(),
                        cover: item["thumbnail"].as_str().unwrap_or_default().into(),
                        kept: kept.contains(url),
                        ..Default::default()
                    });
                    c.items.push(item.clone());
                }
                // A site that keeps sending the same page has nothing more to say.
                c.more = v["hasNext"].as_bool().unwrap_or(false) && !more.is_empty();
            }
            Err(e) if is_cancelled(&e) => return,
            Err(e) => error = friendly(&e),
        }
        let (has_more, empty) = (c.more, c.items.is_empty());
        self.catalog_grid.append(more);
        let b = self.b();
        b.set_catalog_empty(empty);
        b.set_catalog_error(error.into());
        b.set_catalog_more(has_more);
        b.set_catalog_busy(false);
    }

    fn open_item(&mut self, i: usize) {
        let Some((source, item)) = self.catalog.as_ref().and_then(|c| Some((c.source.clone(), c.items.get(i)?.clone()))) else { return };
        let r = self.db.open_manga(&source.id, source.anime, &item);
        if let Some(m) = self.check(r) {
            self.open_series(m.id);
        }
    }

    // Series

    pub fn open_series(&mut self, id: i64) {
        let Ok(Some(manga)) = self.db.manga(id) else { return };
        self.close_series();
        let stale = now() - manga.fetched > STALE || self.ext_of(&manga.source).is_none();
        let b = self.b();
        b.set_series_error("".into());
        b.set_series_busy(false);
        b.set_chapters_scroll(0.0);
        self.series = Some(Series { manga, cancel: Cancel::default(), busy: false });
        self.show_series();
        b_open(&self.ui);
        self.show_glass();
        self.pause_find();
        if stale {
            self.refresh_series();
        }
    }

    pub fn series_cover(&self) -> Option<String> {
        self.series.as_ref().map(|s| s.manga.cover.clone())
    }

    pub fn series_id(&self) -> Option<i64> {
        self.series.as_ref().map(|s| s.manga.id)
    }

    pub fn show_series(&mut self) {
        let Some(id) = self.series.as_ref().map(|s| s.manga.id) else { return };
        let Ok(Some(m)) = self.db.manga(id) else { return };
        let all = self.db.chapters(id).unwrap_or_default();
        let marks = self.download_marks(id);
        let left = all.iter().filter(|c| !c.read).count();
        let next = self.db.next_to_read(id).ok().flatten();
        let started = all.iter().any(|c| c.read || c.page > 0);
        let action = match &next {
            _ if all.is_empty() => String::new(),
            Some(_) if !started => if m.anime { "Start watching" } else { "Start reading" }.into(),
            Some(_) => "Continue".into(),
            None => if m.anime { "Watch again" } else { "Read again" }.into(),
        };
        let cover = self.covers.borrow().get(&m.cover).map(|c| c.tile);
        if cover.is_none() {
            want(&m.source, &m.cover);
        }
        let b = self.b();
        let old = b.get_series();
        let same = self.series.as_ref().is_some_and(|s| s.manga.cover == m.cover) && old.has_backdrop;
        let people = if m.artist.is_empty() || m.artist == m.author { m.author.clone() } else { format!("{}, {}", m.author, m.artist) };
        b.set_series(SeriesInfo {
            title: m.title.as_str().into(),
            author: people.trim_start_matches(", ").into(),
            status: ["", "Ongoing", "Completed", "Licensed", "Publishing finished", "Cancelled", "On hiatus"].get(m.status as usize).copied().unwrap_or("").into(),
            source: self.source_name(&m.source).into(),
            description: plain(m.description.trim()).into(),
            letter: letter(&m.title).into(),
            tags: ModelRc::new(VecModel::from(m.genres.iter().map(|g| g.trim().into()).collect::<Vec<SharedString>>())),
            ready: same || cover.is_some(),
            cover: if same { old.cover } else { cover.unwrap_or_default() },
            has_backdrop: same,
            backdrop: if same { old.backdrop } else { Image::default() },
            favorite: m.favorite,
            anime: m.anime,
            action: action.into(),
            upcoming: next.filter(|_| started).map(|c| c.name.trim().into()).unwrap_or_default(),
            unread: if all.is_empty() { String::new() } else if left == 0 { if m.anime { "All seen" } else { "All read" }.into() } else { format!("{left} to {}", if m.anime { "watch" } else { "read" }) }.into(),
        });
        b.set_chapter_count(all.len() as i32);
        b.set_series_saved(marks.values().filter(|m| m.0 == 3).count() as i32);
        let rows: Vec<ChapterItem> = all.iter().map(|c| chapter_row(c, m.anime, marks.get(&c.id).copied().unwrap_or_default())).collect();
        let kept = self.chapters.row_count() == rows.len() && self.chapters.iter().zip(&rows).all(|(a, b)| a.id == b.id);
        if kept {
            for (i, r) in rows.into_iter().enumerate() {
                if self.chapters.row_data(i).as_ref() != Some(&r) {
                    self.chapters.set_row_data(i, r);
                }
            }
        } else {
            self.chapters.set_vec(rows);
        }
        if let Some(s) = &mut self.series {
            s.manga = m;
        }
        self.want_backdrop();
    }

    fn want_backdrop(&mut self) {
        let Some(url) = self.series.as_ref().map(|s| s.manga.cover.clone()) else { return };
        let s = self.b().get_series();
        if s.has_backdrop || !s.ready {
            return;
        }
        let file = self.paths.cover(&url);
        let (w, k) = (self.ui.window().size(), self.ui.window().scale_factor());
        let size = (w.width, ((360.0 * k) as u32).min(w.height / 2));
        self.cpu.run(move || {
            let made = pictures::cover(&file, &[scaled(COVER, k)], COVER_RADIUS * k);
            if let (Ok(p), Ok(mut c)) = (pictures::backdrop(&file, size), made) {
                post(move |a| {
                    if a.series.as_ref().is_some_and(|s| s.manga.cover == url) {
                        let mut s = a.b().get_series();
                        (s.backdrop, s.has_backdrop) = (Image::from_rgba8(p), true);
                        s.cover = Image::from_rgba8(c.remove(0));
                        a.b().set_series(s);
                    }
                });
            }
        });
    }

    fn refresh_series(&mut self) {
        let Some(s) = &mut self.series else { return };
        if s.busy {
            return;
        }
        let (m, cancel) = (s.manga.clone(), s.cancel.clone());
        let Some(ext) = self.ext_of(&m.source) else {
            self.b().set_series_error(repo::missing_extension(&self.available, &m.source, m.anime).into());
            return self.refresh_available();
        };
        if let Some(s) = &mut self.series {
            s.busy = true;
        }
        let b = self.b();
        b.set_series_busy(true);
        b.set_series_error("".into());
        let host = self.host.clone();
        self.net.run(move || {
            let memo: Value = serde_json::from_str(&m.memo).unwrap_or(json!({}));
            let got = host.ask(&ext, &m.source, "manga", json!({ "url": m.url, "title": m.title, "thumbnail": m.cover, "memo": memo }), &cancel);
            post(move |a| a.got_series(m.id, cancel, got));
        });
    }

    /// What a source answered about a series, with the chapters an account says were read.
    pub fn store_series(&mut self, id: i64, v: &Value) -> Result<(), String> {
        let chapters = v["chapters"].as_array().cloned().unwrap_or_default();
        let last = last_chapter(self.db.raw(), id);
        self.db
            .update_manga(id, &v["manga"], &chapters)
            .and_then(|_| reached(self.db.raw(), id, last))
            .map(|_| ())
            .map_err(|e| format!("Your library could not be saved: {e}"))
    }

    fn got_series(&mut self, id: i64, cancel: Cancel, got: Result<Value, String>) {
        let saved = got.and_then(|v| self.store_series(id, &v));
        // Another series may be on screen by now.
        if cancel.is_cancelled() || self.series.as_ref().is_none_or(|s| s.manga.id != id) {
            return;
        }
        if let Some(s) = &mut self.series {
            s.busy = false;
        }
        let b = self.b();
        b.set_series_busy(false);
        match saved {
            Ok(_) => {
                self.show_series();
                self.load_library();
            }
            Err(e) => b.set_series_error(friendly(&e).into()),
        }
    }

    /// The heart of a series wherever it is listed.
    pub fn show_kept(&self, m: &Manga, kept: bool) {
        if let Some(c) = &self.catalog {
            if let Some(i) = c.items.iter().position(|i| i["url"].as_str() == Some(&m.url)) {
                self.catalog_grid.set_kept(&m.source, |e| e.id == i as i32, kept);
            }
        }
        self.found_kept(&m.source, &m.url, kept);
    }

    fn toggle_favorite(&mut self) {
        let Some(m) = self.series.as_ref().map(|s| s.manga.clone()) else { return };
        let r = self.db.set_favorite(m.id, !m.favorite);
        if self.check(r).is_none() {
            return;
        }
        self.show_series();
        self.load_library();
        self.show_kept(&m, !m.favorite);
        self.toast(if m.favorite { "Removed from your library" } else { "Added to your library" });
        if !m.favorite {
            self.offer_shelves(m.anime);
        }
    }
}

#[cfg(feature = "testkit")]
impl App {
    /// A series made up on the spot, and opened: {"title", "anime", "chapters": [names, newest first]}.
    pub fn seed(&mut self, v: &Value) {
        let title = v["title"].as_str().unwrap_or("Test");
        let anime = v["anime"] == true;
        let m = self.db.open_manga("1", anime, &json!({ "url": format!("/{title}"), "title": title })).unwrap();
        let list: Vec<Value> = v["chapters"].as_array().into_iter().flatten().enumerate().map(|(i, c)| json!({ "url": format!("/{title}/{i}"), "name": c })).collect();
        self.db.update_manga(m.id, &json!({ "title": title }), &list).unwrap();
        let _ = self.db.set_favorite(m.id, true);
        self.load_library();
        self.open_series(m.id);
    }
}

/// The themes, in the order of `theme.slint`: three dark ones, three light ones and Glass.
const GLASS: i32 = 6;
// Dusk, the last one in theme.slint.
const LAST_THEME: i32 = 7;

fn is_light(theme: i32) -> bool {
    (3..=5).contains(&theme)
}

fn b_open(ui: &AppWindow) {
    ui.global::<Backend>().set_series_open(true);
}

fn scaled(size: (f32, f32), k: f32) -> (u32, u32) {
    ((size.0 * k).round() as u32, (size.1 * k).round() as u32)
}

fn chapter_row(c: &Chapter, anime: bool, (down, part): (i32, f32)) -> ChapterItem {
    let info: Vec<String> = [day(c.date), c.scanlator.clone()].into_iter().filter(|s| !s.is_empty() && s != "Unknown").collect();
    ChapterItem {
        id: c.id as i32,
        name: if c.name.trim().is_empty() { if anime { "Episode" } else { "Chapter" }.into() } else { c.name.trim().into() },
        info: info.join(" · ").into(),
        read: c.read,
        down,
        part,
        progress: if anime && !c.read && c.page > 0 && c.pages > 0 {
            format!("{} min left", (c.pages - c.page + 59) / 60)
        } else if !c.read && c.page > 0 && c.pages > 0 { format!("Page {} of {}", c.page + 1, c.pages) } else { String::new() }.into(),
    }
}

/// Descriptions may carry Markdown links: only their words are kept.
fn plain(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(open) = rest.find('[') {
        let link = rest[open..].find("](").and_then(|mid| Some((open + mid, open + mid + rest[open + mid..].find(')')?)));
        let Some((mid, end)) = link.filter(|(mid, _)| !rest[open + 1..*mid].contains(['[', '\n'])) else {
            out.push_str(&rest[..=open]);
            rest = &rest[open + 1..];
            continue;
        };
        out.push_str(&rest[..open]);
        out.push_str(&rest[open + 1..mid]);
        rest = &rest[end + 1..];
    }
    out + rest
}

/// "3 Dec 2026" from milliseconds since 1970; empty when the source gave no date.
pub fn day(ms: i64) -> String {
    if ms <= 0 {
        return String::new();
    }
    // Days to year, month and day (Howard Hinnant's algorithm).
    let z = ms / 86_400_000 + 719_468;
    let era = z / 146_097;
    let doe = z % 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + (m <= 2) as i64;
    calendar_day(d, m, y)
}

pub(crate) fn calendar_day(d: i64, m: i64, y: i64) -> String {
    const MONTHS: [&str; 12] = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
    format!("{d} {} {y}", MONTHS[(m - 1) as usize])
}

pub fn lang_name(code: &str) -> String {
    let base = code.split(['-', '_']).next().unwrap_or(code);
    let name = match base {
        "all" | "" | "multi" | "mul" => return "Many languages".into(),
        "ar" => "Arabic",
        "bg" => "Bulgarian",
        "ca" => "Catalan",
        "cs" => "Czech",
        "de" => "German",
        "el" => "Greek",
        "en" => "English",
        "es" => "Spanish",
        "fa" => "Persian",
        "fr" => "French",
        "he" => "Hebrew",
        "hi" => "Hindi",
        "hu" => "Hungarian",
        "id" => "Indonesian",
        "it" => "Italian",
        "ja" => "Japanese",
        "ko" => "Korean",
        "ms" => "Malay",
        "nl" => "Dutch",
        "pl" => "Polish",
        "pt" => "Portuguese",
        "ro" => "Romanian",
        "ru" => "Russian",
        "sr" => "Serbian",
        "th" => "Thai",
        "tr" => "Turkish",
        "uk" => "Ukrainian",
        "vi" => "Vietnamese",
        "zh" => "Chinese",
        _ => return crate::paths::locale_name(code, false).unwrap_or_else(|| code.to_uppercase()),
    };
    if base == code { name.into() } else { format!("{name} ({})", &code[base.len() + 1..]) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn days() {
        assert_eq!(day(0), "");
        assert_eq!(day(1), "1 Jan 1970");
        assert_eq!(day(951_782_400_000), "29 Feb 2000");
        assert_eq!(day(1_798_070_400_000), "24 Dec 2026");
    }

    #[test]
    fn links_in_descriptions() {
        assert_eq!(plain("- [Wanted!](https://a.b/c) (Alternate)"), "- Wanted! (Alternate)");
        assert_eq!(plain("[a] [b](x) è [c](y"), "[a] b è [c](y");
        assert_eq!(plain("no links ["), "no links [");
    }

    #[test]
    fn languages() {
        assert_eq!(lang_name("en"), "English");
        assert_eq!(lang_name("pt-BR"), "Portuguese (BR)");
        assert_eq!(lang_name("xx"), "XX");
        assert_eq!(lang_name("all"), "Many languages");
    }
}
