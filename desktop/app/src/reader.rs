//! The reader: which pages to download, decode and keep, and what the mouse and keys do.
//! It lives on the window's thread; downloads and pictures are made by the pools.

use crate::app::{App, post, with};
use crate::db::{Chapter, Manga};
use crate::downloads::Found;
use crate::host::{Cancel, ExtFile, friendly, is_cancelled};
use crate::layout::{Layout, Mode, Rect, single, strip};
use crate::{Backend, ReaderItem, pictures};
use serde_json::{Value, json};
use slint::{ComponentHandle, Image, Model, ModelRc, Timer, TimerMode, VecModel};
use std::path::PathBuf;
use std::rc::Rc;
use std::time::{Duration, Instant};

/// Pages asked ahead of the one being read, and how many come down together.
const AHEAD: usize = 6;
const TOGETHER: usize = 3;
/// Height, in physical pixels, of the pieces a long page is cut into.
const PIECE: u32 = 2048;
const BARS: Duration = Duration::from_millis(2500);

#[derive(Default)]
enum Fetch {
    #[default]
    Waiting,
    Running,
    Here(u32, u32),
    Failed(String),
}

#[derive(Default)]
struct Page {
    url: String,
    image_url: String,
    fetch: Fetch,
    /// Decoded pieces and the size they were made for.
    pics: Vec<Image>,
    made_for: (u32, u32),
    decoding: Option<(u32, u32)>,
}

const NOT_THERE: &str = "This page is no longer on the disk, or cannot be read. Delete the chapter and download it again.";

impl Page {
    fn size(&self) -> Option<(u32, u32)> {
        if let Fetch::Here(w, h) = self.fetch { Some((w, h)) } else { None }
    }
}

pub struct Reader {
    /// Changes with every chapter opened: late answers of an older one are recognised and dropped.
    pub session: u64,
    pub manga: Manga,
    pub chapter: Chapter,
    pub ext: ExtFile,
    next: Option<Chapter>,
    previous: Option<Chapter>,
    pub mode: Mode,
    zoom: f32,
    view: (f32, f32),
    scale: f32,
    pages: Vec<Page>,
    layout: Layout,
    /// Page shown in the page-by-page modes; `pages.len()` is the end card.
    current: usize,
    scroll: (f32, f32),
    target: (f32, f32),
    dir: PathBuf,
    /// The pages, when the chapter is saved on this PC: nothing is asked to the source.
    own: Option<Vec<PathBuf>>,
    cancel: Cancel,
    items: Rc<VecModel<ReaderItem>>,
    /// (page, piece) of each row of `items`, in order.
    keys: Vec<(usize, usize)>,
    glide: Timer,
    settle: Timer,
    bars_timer: Timer,
    last_tick: Instant,
    last_turn: Instant,
    wheel: f32,
    press: Option<((f32, f32), (f32, f32), bool)>,
    saved: Option<(usize, bool)>,
}

impl Drop for Reader {
    fn drop(&mut self) {
        self.cancel.cancel();
    }
}

/// Where the pages come from, without what follows "?": often a key that changes every time.
pub fn addresses(list: &Value) -> Vec<String> {
    let path = |v: &Value| v.as_str().unwrap_or_default().split('?').next().unwrap_or_default().to_string();
    list.as_array().into_iter().flatten().map(|p| path(&p["url"]) + " " + &path(&p["imageUrl"])).collect()
}

/// The chapters around `id` in a list that goes from the newest to the oldest. Other versions of
/// the same chapter (same name, other group) are skipped.
pub fn around(all: &[Chapter], id: i64) -> (Option<Chapter>, Option<Chapter>) {
    let Some(i) = all.iter().position(|c| c.id == id) else { return (None, None) };
    let me = &all[i];
    let pick = |mut it: Box<dyn Iterator<Item = &Chapter> + '_>| -> Option<Chapter> {
        let first = it.find(|c| c.name != me.name)?;
        // Several groups may have it: stay with the one being read.
        all.iter().find(|c| c.name == first.name && c.scanlator == me.scanlator).or(Some(first)).cloned()
    };
    (pick(Box::new(all[..i].iter().rev())), pick(Box::new(all[i + 1..].iter())))
}

impl App {
    pub fn read(&mut self, manga: i64, chapter: i64) {
        let (Ok(Some(m)), Ok(Some(c)), Ok(all)) = (self.db.manga(manga), self.db.chapter(chapter), self.db.chapters(manga)) else { return };
        if c.manga != manga {
            return;
        }
        self.opening += 1;
        match self.saved(chapter) {
            Some(d) => self.find_saved(d, move |a, files| a.open_chapter(m, c, all, files)),
            None => self.open_chapter(m, c, all, Found::Missing),
        }
    }

    fn open_chapter(&mut self, m: Manga, c: Chapter, all: Vec<Chapter>, files: Found) {
        let own = match files {
            Found::Video(v) => return self.watch(m, c, &all, Some(*v)),
            _ if m.anime => return self.watch(m, c, &all, None),
            Found::Pages(p) => Some(p),
            Found::Missing => None,
        };
        let chapter = c.id;
        let Some(ext) = self.ext_of(&m.source).or_else(|| own.is_some().then(ExtFile::default)) else {
            // Otherwise it was already said that its files are missing.
            if self.saved(chapter).is_none() {
                self.toast(&friendly("NO_SOURCE"));
            }
            return;
        };
        let (next, previous) = around(&all, chapter);
        self.session += 1;
        let mode = Mode::from_stored(m.mode.unwrap_or(self.default_mode.stored()));
        let old = self.reader.take();
        self.left(old.as_ref().filter(|o| o.chapter.id != chapter));
        let b = self.ui.global::<Backend>();
        let r = Reader {
            own,
            session: self.session,
            dir: self.paths.chapter(&m.source, &c.url),
            manga: m,
            chapter: c,
            ext,
            next,
            previous,
            mode,
            zoom: self.zoom,
            view: old.as_ref().map_or((1200.0, 800.0), |o| o.view),
            scale: self.ui.window().scale_factor(),
            pages: Vec::new(),
            layout: Layout::default(),
            current: 0,
            scroll: (0.0, 0.0),
            target: (0.0, 0.0),
            cancel: Cancel::default(),
            items: Rc::new(VecModel::default()),
            keys: Vec::new(),
            glide: Timer::default(),
            settle: Timer::default(),
            bars_timer: Timer::default(),
            last_tick: Instant::now(),
            last_turn: Instant::now(),
            wheel: 0.0,
            press: None,
            saved: None,
        };
        b.set_reader_items(ModelRc::from(r.items.clone()));
        b.set_reader_title(r.manga.title.as_str().into());
        b.set_reader_chapter(r.chapter.name.as_str().into());
        b.set_reader_has_next(r.next.is_some());
        b.set_reader_has_previous(r.previous.is_some());
        b.set_reader_next(r.next.as_ref().map(|c| c.name.as_str()).unwrap_or_default().into());
        b.set_reader_mode(mode.index());
        b.set_reader_page(0);
        b.set_reader_pages(0);
        b.set_reader_open(true);
        self.reader = Some(r);
        self.show_bars(true);
        self.show_zoom();
        self.ask_pages();
    }

    fn ask_pages(&mut self) {
        let b = self.ui.global::<Backend>();
        b.set_reader_error("".into());
        b.set_reader_busy(true);
        let Some(r) = &self.reader else { return };
        if let Some(own) = &r.own {
            let (session, list) = (r.session, own.iter().map(|_| json!({})).collect());
            return self.got_pages(session, Ok(Value::Array(list)));
        }
        let (host, ext, cancel, session) = (self.host.clone(), r.ext.clone(), r.cancel.clone(), r.session);
        let source = r.manga.source.clone();
        let list = r.dir.join("pages.json");
        let memo: Value = serde_json::from_str(&r.chapter.memo).unwrap_or(json!({}));
        let ask = json!({ "chapter": r.chapter.url, "name": r.chapter.name, "memo": memo });
        self.net.run(move || {
            let got = host.ask(&ext, &source, "pages", ask, &cancel);
            if let Ok(v) = &got {
                let dir = list.parent().unwrap_or(&list);
                // Pages are kept by number: if the site changed them, the kept ones are of no use.
                let old = std::fs::read(&list).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok());
                if old.is_some_and(|old| addresses(&old) != addresses(v)) {
                    let _ = std::fs::remove_dir_all(dir);
                }
                let _ = std::fs::create_dir_all(dir);
                let _ = std::fs::write(&list, v.to_string());
            }
            // Without the site, a chapter already on disk can still be read.
            let got = got.or_else(|e| match std::fs::read(&list).ok().and_then(|b| serde_json::from_slice(&b).ok()) {
                Some(v) if !is_cancelled(&e) => Ok(v),
                _ => Err(e),
            });
            post(move |app| app.got_pages(session, got));
        });
    }

    fn got_pages(&mut self, session: u64, got: Result<Value, String>) {
        let Some(r) = self.reader.as_mut().filter(|r| r.session == session) else { return };
        let b = self.ui.global::<Backend>();
        b.set_reader_busy(false);
        let list = match got {
            Ok(v) => v.as_array().cloned().unwrap_or_default(),
            Err(e) => {
                b.set_reader_error(friendly(&e).into());
                return;
            }
        };
        if list.is_empty() {
            b.set_reader_error("This chapter has no pages.".into());
            return;
        }
        let s = |v: &Value| v.as_str().unwrap_or_default().to_string();
        r.pages = list.iter().map(|p| Page { url: s(&p["url"]), image_url: s(&p["imageUrl"]), ..Default::default() }).collect();
        b.set_reader_pages(r.pages.len() as i32);
        let start = if r.chapter.read { 0 } else { (r.chapter.page.max(0) as usize).min(r.pages.len() - 1) };
        r.current = start;
        r.relayout();
        self.seek(start);
    }

    /// Goes to a page at once.
    pub fn seek(&mut self, page: usize) {
        let Some(r) = &mut self.reader else { return };
        if r.pages.is_empty() {
            return;
        }
        r.glide.stop();
        r.current = page.min(r.pages.len());
        if r.mode == Mode::Strip {
            r.scroll = (r.scroll.0, r.layout.scroll_to(r.current, r.view.1));
        } else {
            r.relayout();
            r.scroll = (r.layout.max_scroll(r.view).0 / 2.0, 0.0);
        }
        r.clamp();
        r.target = r.scroll;
        self.pump();
    }

    /// Brings screen, downloads and pictures in line with where the reader is.
    pub fn pump(&mut self) {
        let Some(r) = &mut self.reader else { return };
        if r.pages.is_empty() {
            return;
        }
        let b = self.ui.global::<Backend>();
        let n = r.pages.len();
        let (current, finished) = match r.mode {
            Mode::Strip => r.layout.current(r.scroll.1, r.view.1),
            _ => (r.current.min(n - 1), r.current + 1 >= n),
        };
        b.set_reader_x(r.scroll.0);
        b.set_reader_y(r.scroll.1);
        b.set_reader_page(current as i32);
        // A last page still unknown does not count as read.
        let finished = finished && r.pages[n - 1].size().is_some();
        let state = (current, finished);
        if r.pages[current].size().is_some() && r.saved != Some(state) {
            r.saved = Some(state);
            let written = self.db.progress(r.manga.id, r.chapter.id, current as i64, n as i64, finished).unwrap_or(false);
            // Only what was not read yet is news for the accounts.
            if written && finished && !r.chapter.read {
                r.chapter.read = true;
                let manga = r.manga.id;
                self.track_finished(manga);
                return self.pump();
            }
        }

        // Downloads: what is on screen, then ahead, then one behind.
        let session = r.session;
        let mut running = r.pages.iter().filter(|p| matches!(p.fetch, Fetch::Running)).count();
        let wanted = (current..n.min(current + AHEAD + 1)).chain(current.checked_sub(1));
        for i in wanted.collect::<Vec<_>>() {
            if running >= TOGETHER {
                break;
            }
            if !matches!(r.pages[i].fetch, Fetch::Waiting) {
                continue;
            }
            let file = r.file(i);
            if r.own.is_some() {
                // Wherever the person chose: it may be slow.
                running += 1;
                r.pages[i].fetch = Fetch::Running;
                self.net.run(move || {
                    let got = pictures::size_of(&file).ok_or_else(|| NOT_THERE.to_string());
                    post(move |app| app.got_page(session, i, got));
                });
                continue;
            }
            if let Some((w, h)) = pictures::size_of(&file) {
                r.pages[i].fetch = Fetch::Here(w, h);
                r.known(i);
                continue;
            }
            running += 1;
            r.pages[i].fetch = Fetch::Running;
            let (host, ext, cancel, source) = (self.host.clone(), r.ext.clone(), r.cancel.clone(), r.manga.source.clone());
            let ask = json!({ "chapter": r.chapter.url, "index": i, "url": r.pages[i].url, "imageUrl": r.pages[i].image_url });
            self.net.run(move || {
                let got = host.download(&ext, &source, "image", ask, &file, &cancel).and_then(|_| {
                    pictures::size_of(&file).ok_or_else(|| {
                        let _ = std::fs::remove_file(&file);
                        "The site did not send a picture that can be shown.".to_string()
                    })
                });
                post(move |app| app.got_page(session, i, got));
            });
        }

        // Pictures: a window and a half around what is seen; far ones are let go.
        let near = r.near(1.0);
        let keep = r.near(2.5);
        for i in 0..n {
            if !keep.contains(&i) {
                r.pages[i].pics.clear();
                r.pages[i].made_for = (0, 0);
            }
        }
        // While the size is still changing the old picture is stretched: decoding waits for `settle`.
        if !r.settle.running() {
            for i in near.clone() {
                let Some(to) = r.pixels(i) else { continue };
                let p = &mut r.pages[i];
                if p.made_for == to || p.decoding == Some(to) {
                    continue;
                }
                p.decoding = Some(to);
                let file = r.file(i);
                self.cpu.run(move || {
                    let got = pictures::page(&file, to, PIECE);
                    post(move |app| app.got_picture(session, i, to, got));
                });
            }
        }
        r.show(near);
    }

    fn got_page(&mut self, session: u64, i: usize, got: Result<(u32, u32), String>) {
        let Some(r) = self.reader.as_mut().filter(|r| r.session == session) else { return };
        match got {
            Ok((w, h)) => {
                r.pages[i].fetch = Fetch::Here(w, h);
                r.known(i);
            }
            Err(e) if is_cancelled(&e) => r.pages[i].fetch = Fetch::Waiting,
            Err(e) => r.pages[i].fetch = Fetch::Failed(friendly(&e)),
        }
        self.pump();
    }

    fn got_picture(&mut self, session: u64, i: usize, to: (u32, u32), got: Result<Vec<pictures::Pixels>, String>) {
        let Some(r) = self.reader.as_mut().filter(|r| r.session == session) else { return };
        let wanted = r.pixels(i);
        let p = &mut r.pages[i];
        if p.decoding == Some(to) {
            p.decoding = None;
        }
        match got {
            Ok(pics) if wanted == Some(to) || p.pics.is_empty() => {
                p.pics = pics.into_iter().map(Image::from_rgba8).collect();
                p.made_for = to;
            }
            Ok(_) => {}
            Err(e) => {
                // A damaged file: out of the way, so "Try again" downloads it anew.
                if r.own.is_none() {
                    let _ = std::fs::remove_file(r.dir.join(format!("{i:04}")));
                }
                p.fetch = Fetch::Failed(e);
            }
        }
        self.pump();
    }

    /// Asks again for whatever failed with this message.
    pub fn retry_failed(&mut self, message: &str) {
        if self.ui.global::<Backend>().get_reader_error() == message {
            self.ask_pages();
        }
        for p in self.reader.iter_mut().flat_map(|r| r.pages.iter_mut()) {
            if matches!(&p.fetch, Fetch::Failed(m) if m == message) {
                p.fetch = Fetch::Waiting;
            }
        }
        self.pump();
    }

    pub fn retry(&mut self, page: i32) {
        if page < 0 {
            self.ask_pages();
        } else if let Some(p) = self.reader.as_mut().and_then(|r| r.pages.get_mut(page as usize)) {
            p.fetch = Fetch::Waiting;
            self.pump();
        }
    }

    // Size, mode, zoom

    pub fn reader_size(&mut self, w: f32, h: f32) {
        let scale = self.ui.window().scale_factor();
        let Some(r) = &mut self.reader else { return };
        if w < 1.0 || h < 1.0 || ((w, h) == r.view && scale == r.scale) {
            return;
        }
        r.scale = scale;
        r.resized(|r| r.view = (w, h));
        self.pump();
    }

    pub fn pick_mode(&mut self, i: i32) {
        let mode = [Mode::RightToLeft, Mode::LeftToRight, Mode::Strip][i.clamp(0, 2) as usize];
        let Some(r) = &mut self.reader else { return };
        if r.mode == mode {
            return;
        }
        let at = if r.pages.is_empty() { 0 } else if r.mode == Mode::Strip { r.layout.current(r.scroll.1, r.view.1).0 } else { r.current };
        r.mode = mode;
        r.items.clear();
        r.keys.clear();
        r.relayout();
        let _ = self.db.set_mode(r.manga.id, mode.stored());
        self.ui.global::<Backend>().set_reader_mode(mode.index());
        self.seek(at);
    }

    /// One step larger or smaller; 0 goes back to 100%.
    pub fn zoom_by(&mut self, step: i32) {
        const STEPS: [f32; 11] = [0.5, 0.6, 0.7, 0.8, 0.9, 1.0, 1.15, 1.3, 1.5, 2.0, 3.0];
        let Some(r) = &mut self.reader else { return };
        let at = STEPS.iter().position(|z| (z - r.zoom).abs() < 0.01).unwrap_or(5) as i32;
        let zoom = if step == 0 { 1.0 } else { STEPS[(at + step).clamp(0, 10) as usize] };
        self.zoom = zoom;
        r.resized(|r| r.zoom = zoom);
        self.show_zoom();
        self.pump();
    }

    fn show_zoom(&self) {
        self.ui.global::<Backend>().set_reader_zoom(format!("{:.0}%", self.zoom * 100.0).into());
    }

    // Moving

    fn glide_by(&mut self, dx: f32, dy: f32) {
        let Some(r) = &mut self.reader else { return };
        let max = r.layout.max_scroll(r.view);
        r.target = ((r.target.0 + dx).clamp(0.0, max.0), (r.target.1 + dy).clamp(0.0, max.1));
        if r.target == r.scroll || r.glide.running() {
            return;
        }
        r.last_tick = Instant::now();
        r.glide.start(TimerMode::Repeated, Duration::from_millis(7), || with(|app| app.glide_tick()));
    }

    fn glide_tick(&mut self) {
        let Some(r) = &mut self.reader else { return };
        // By the clock and not by the frame: same speed on every monitor.
        let k = 1.0 - (-r.last_tick.elapsed().as_secs_f32() * 20.0).exp();
        r.last_tick = Instant::now();
        let near = |a: f32, b: f32| (a - b).abs() < 0.5;
        r.scroll.0 += (r.target.0 - r.scroll.0) * k;
        r.scroll.1 += (r.target.1 - r.scroll.1) * k;
        if near(r.scroll.0, r.target.0) && near(r.scroll.1, r.target.1) {
            r.scroll = r.target;
            r.glide.stop();
        }
        self.pump();
    }

    /// Turns the page: 1 forward in the story, -1 back, whatever the direction of reading.
    fn turn(&mut self, step: i32) {
        let Some(r) = &mut self.reader else { return };
        if r.pages.is_empty() {
            return;
        }
        r.last_turn = Instant::now();
        r.wheel = 0.0;
        if step > 0 && r.current >= r.pages.len() {
            return self.step_chapter(1);
        }
        let to = if step > 0 { r.current + 1 } else { r.current.saturating_sub(1) };
        if to != r.current {
            self.seek(to);
        }
    }

    pub fn step_chapter(&mut self, step: i32) {
        let Some(r) = &self.reader else { return };
        let to = if step > 0 { &r.next } else { &r.previous };
        if let Some(c) = to {
            let (m, c) = (r.manga.id, c.id);
            self.read(m, c);
        }
    }

    pub fn reader_wheel(&mut self, dx: f32, dy: f32, ctrl: bool) {
        let Some(r) = &mut self.reader else { return };
        if ctrl {
            r.wheel += dy;
            if r.wheel.abs() >= 50.0 {
                let step = r.wheel.signum() as i32;
                r.wheel = 0.0;
                self.zoom_by(step);
            }
            return;
        }
        if r.mode == Mode::Strip {
            return self.glide_by(-dx * 1.6, -dy * 1.6);
        }
        // Page by page: a zoomed page scrolls first and turns at its edge.
        let max = r.layout.max_scroll(r.view).1;
        let room = if dy < 0.0 { max - r.target.1 } else { r.target.1 };
        if room > 1.0 {
            return self.glide_by(-dx * 1.6, -dy * 1.6);
        }
        r.wheel += dy;
        if r.wheel.abs() >= 50.0 && r.last_turn.elapsed() > Duration::from_millis(160) {
            let step = if r.wheel < 0.0 { 1 } else { -1 };
            self.turn(step);
        }
    }

    pub fn reader_press(&mut self, x: f32, y: f32) {
        if let Some(r) = &mut self.reader {
            r.glide.stop();
            r.target = r.scroll;
            r.press = Some(((x, y), r.scroll, false));
        }
    }

    pub fn reader_move(&mut self, x: f32, y: f32, pressed: bool) {
        let Some(r) = &mut self.reader else { return };
        if pressed {
            let Some((from, scroll, dragged)) = &mut r.press else { return };
            let (dx, dy) = (x - from.0, y - from.1);
            if *dragged || dx.abs() + dy.abs() > 8.0 {
                *dragged = true;
                r.scroll = (scroll.0 - dx, scroll.1 - dy);
                r.clamp();
                r.target = r.scroll;
                self.pump();
            }
        } else if y < 70.0 || y > r.view.1 - 70.0 {
            self.show_bars(true);
        }
    }

    pub fn reader_release(&mut self, x: f32, _y: f32) {
        let Some(r) = &mut self.reader else { return };
        let Some((_, _, false)) = r.press.take() else { return };
        // A click: the sides move, the middle shows the bars.
        let side = x / r.view.0;
        if (0.33..=0.67).contains(&side) {
            let on = !self.ui.global::<Backend>().get_reader_bars();
            return self.show_bars(on);
        }
        let right = side > 0.5;
        match r.mode {
            Mode::Strip => {
                let page = r.view.1 * 0.85;
                self.glide_by(0.0, if right { page } else { -page });
            }
            Mode::LeftToRight => self.turn(if right { 1 } else { -1 }),
            Mode::RightToLeft => self.turn(if right { -1 } else { 1 }),
        }
    }

    pub fn reader_key(&mut self, key: &str) -> bool {
        let Some(r) = &self.reader else { return false };
        let (mode, view, last) = (r.mode, r.view, r.pages.len().saturating_sub(1));
        let tall = r.layout.max_scroll(r.view).1 > 1.0;
        match key {
            "f" | "F" => with_fullscreen(self),
            "n" | "N" => self.step_chapter(1),
            "p" | "P" => self.step_chapter(-1),
            "+" | "=" => self.zoom_by(1),
            "-" => self.zoom_by(-1),
            "0" => self.zoom_by(0),
            "home" => self.seek(0),
            "end" => self.seek(last),
            "up" if tall => self.glide_by(0.0, -130.0),
            "down" if tall => self.glide_by(0.0, 130.0),
            "pageup" if mode == Mode::Strip => self.glide_by(0.0, -view.1 * 0.9),
            "pagedown" if mode == Mode::Strip => {
                let at_end = self.reader.as_ref().is_some_and(|r| r.target.1 >= r.layout.max_scroll(r.view).1 - 1.0 && !r.pages.is_empty());
                if at_end { self.step_chapter(1) } else { self.glide_by(0.0, view.1 * 0.9) }
            }
            "left" if mode == Mode::Strip => self.glide_by(-130.0, 0.0),
            "right" if mode == Mode::Strip => self.glide_by(130.0, 0.0),
            "left" => self.turn(if mode == Mode::RightToLeft { 1 } else { -1 }),
            "right" => self.turn(if mode == Mode::RightToLeft { -1 } else { 1 }),
            "pagedown" | "down" => self.turn(1),
            "pageup" | "up" => self.turn(-1),
            _ => return false,
        }
        true
    }

    /// Shows the bars for a while, or hides them.
    pub fn show_bars(&mut self, on: bool) {
        self.ui.global::<Backend>().set_reader_bars(on);
        let Some(r) = &self.reader else { return };
        if on {
            r.bars_timer.start(TimerMode::SingleShot, BARS, || {
                with(|app| {
                    // They stay while the mouse is on them.
                    let held = app.ui.global::<Backend>().get_reader_held();
                    app.show_bars(held);
                })
            });
        } else {
            r.bars_timer.stop();
        }
    }

    /// A chapter is left behind for another one, or for good.
    fn left(&mut self, r: Option<&Reader>) {
        if let Some(r) = r.filter(|r| r.own.is_some() && r.saved.is_some_and(|s| s.1)) {
            self.after_saved(r.manga.id, r.chapter.id);
        }
    }

    pub fn close_reader(&mut self) {
        self.opening += 1;
        let Some(r) = self.reader.take() else { return };
        let b = self.ui.global::<Backend>();
        b.set_reader_open(false);
        b.set_reader_items(ModelRc::default());
        self.left(Some(&r));
        drop(r);
        self.set_fullscreen(false);
        self.after_reading();
    }
}

fn with_fullscreen(app: &mut App) {
    app.toggle_fullscreen();
}

impl Reader {
    fn file(&self, i: usize) -> PathBuf {
        match &self.own {
            Some(own) => own.get(i).cloned().unwrap_or_default(),
            None => self.dir.join(format!("{i:04}")),
        }
    }

    fn relayout(&mut self) {
        self.layout = if self.mode == Mode::Strip {
            let sizes: Vec<_> = self.pages.iter().map(Page::size).collect();
            strip(&sizes, self.view, self.zoom, self.scale)
        } else {
            single(self.pages.get(self.current).and_then(Page::size), self.view, self.zoom, self.scale)
        };
    }

    fn clamp(&mut self) {
        let max = self.layout.max_scroll(self.view);
        self.scroll = (self.scroll.0.clamp(0.0, max.0), self.scroll.1.clamp(0.0, max.1));
    }

    /// Changes window, zoom or sizes keeping still what is being read.
    fn resized(&mut self, change: impl FnOnce(&mut Reader)) {
        let strip = self.mode == Mode::Strip && !self.pages.is_empty();
        let ahead = (self.target.0 - self.scroll.0, self.target.1 - self.scroll.1);
        let middle = |r: &Reader| r.scroll.1 + r.view.1 * 0.4;
        let anchor = strip.then(|| {
            let i = self.layout.rects.partition_point(|q| q.y + q.h <= middle(self)).min(self.layout.rects.len() - 1);
            let q = self.layout.rects[i];
            (i, (middle(self) - q.y) / q.h)
        });
        let at_top = self.scroll.1 <= 0.5;
        let before = (self.view, self.zoom);
        change(self);
        self.relayout();
        if let Some((i, part)) = anchor {
            let q = self.layout.rects[i];
            self.scroll.1 = if at_top { 0.0 } else { q.y + q.h * part - self.view.1 * 0.4 };
        }
        if before != (self.view, self.zoom) {
            self.scroll.0 = self.layout.max_scroll(self.view).0 / 2.0;
            self.settle.start(TimerMode::SingleShot, Duration::from_millis(180), || with(|app| app.pump()));
        }
        self.clamp();
        self.target = (self.scroll.0 + ahead.0, self.scroll.1 + ahead.1);
    }

    /// The true size of a page is now known: the strip must not jump under the reader's eyes.
    fn known(&mut self, i: usize) {
        if self.mode == Mode::Strip {
            let Some(old) = self.layout.rects.get(i).copied() else { return };
            let top = self.scroll.1;
            let started = old.y < top;
            let (size, ahead) = (self.pages[i].size(), self.target.1 - top);
            debug_assert!(size.is_some());
            self.relayout();
            let new = self.layout.rects[i];
            if old.y + old.h <= top {
                self.scroll.1 += new.h - old.h;
            } else if started {
                self.scroll.1 = new.y + (top - old.y) / old.h * new.h;
            }
            self.clamp();
            self.target.1 = self.scroll.1 + ahead;
        } else if i == self.current {
            self.relayout();
            self.clamp();
        }
    }

    /// Pages within `far` windows of what is seen.
    fn near(&self, far: f32) -> std::ops::Range<usize> {
        let n = self.pages.len();
        if self.mode == Mode::Strip {
            let h = self.view.1;
            return self.layout.between(self.scroll.1 - h * far * 0.6, self.scroll.1 + h * (1.0 + far));
        }
        let k = far.ceil() as usize;
        self.current.saturating_sub(k)..(self.current + k + 1).min(n)
    }

    fn rect_of(&self, i: usize) -> Rect {
        if self.mode == Mode::Strip {
            self.layout.rects[i]
        } else if i == self.current {
            self.layout.rects[0]
        } else {
            single(self.pages[i].size(), self.view, self.zoom, self.scale).rects[0]
        }
    }

    /// Physical pixels page `i` takes on screen, never more than it has.
    fn pixels(&self, i: usize) -> Option<(u32, u32)> {
        let (pw, ph) = self.pages[i].size()?;
        let r = self.rect_of(i);
        let to = ((r.w * self.scale).round() as u32, (r.h * self.scale).round() as u32);
        Some(if to.0 >= pw || to.1 >= ph { (pw, ph) } else { (to.0.max(1), to.1.max(1)) })
    }

    /// Updates the rows of the screen, touching only those that changed: a row that stays keeps its
    /// picture on the graphics card.
    fn show(&mut self, near: std::ops::Range<usize>) {
        let n = self.pages.len();
        let mut rows: Vec<((usize, usize), ReaderItem)> = Vec::new();
        let visible = if self.mode == Mode::Strip { near } else if self.current < n { self.current..self.current + 1 } else { 0..0 };
        for i in visible {
            let (r, p) = (self.rect_of(i), &self.pages[i]);
            let base = ReaderItem { page: i as i32, x: r.x, y: r.y, w: r.w, h: r.h, ..Default::default() };
            if p.pics.is_empty() {
                let error = if let Fetch::Failed(e) = &p.fetch { e.as_str() } else { "" };
                rows.push(((i, usize::MAX), ReaderItem { error: error.into(), ..base }));
                continue;
            }
            let total: u32 = p.pics.iter().map(|q| q.size().height).sum();
            let mut done = 0;
            for (k, pic) in p.pics.iter().enumerate() {
                // Both edges are rounded the same way, so pieces always touch.
                let edge = |px: u32| r.y + (r.h * px as f32 / total as f32 * self.scale).round() / self.scale;
                let (top, bottom) = (edge(done), edge(done + pic.size().height));
                done += pic.size().height;
                rows.push(((i, k), ReaderItem { y: top, h: bottom - top, img: pic.clone(), ready: true, ..base.clone() }));
            }
        }
        let end = match self.mode {
            Mode::Strip => Some(self.layout.rects[n]).filter(|r| r.y < self.scroll.1 + self.view.1 * 2.0),
            _ => (self.current >= n).then_some(Rect { x: 0.0, y: 0.0, w: self.view.0, h: self.view.1 }),
        };
        if let Some(r) = end {
            rows.push(((n, 0), ReaderItem { page: n as i32, x: r.x, y: r.y, w: r.w, h: r.h, end: true, ..Default::default() }));
        }

        let mut at = 0;
        while at < self.keys.len() {
            if rows.binary_search_by(|(k, _)| k.cmp(&self.keys[at])).is_err() {
                self.keys.remove(at);
                self.items.remove(at);
            } else {
                at += 1;
            }
        }
        for (at, (key, row)) in rows.into_iter().enumerate() {
            if self.keys.get(at) != Some(&key) {
                self.keys.insert(at, key);
                self.items.insert(at, row);
            } else if self.items.row_data(at).as_ref() != Some(&row) {
                self.items.set_row_data(at, row);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn next_and_previous_skip_other_versions_of_the_same_chapter() {
        let c = |id: i64, name: &str, group: &str| Chapter { id, name: name.into(), scanlator: group.into(), ..Default::default() };
        let all = [c(1, "3", "B"), c(2, "2", "A"), c(3, "2", "B"), c(4, "1", "A"), c(5, "1", "B")];
        let ids = |id| {
            let (n, p) = around(&all, id);
            (n.map(|c| c.id), p.map(|c| c.id))
        };
        assert_eq!(ids(5), (Some(3), None));
        assert_eq!(ids(4), (Some(2), None));
        assert_eq!(ids(3), (Some(1), Some(5)));
        assert_eq!(ids(1), (None, Some(3)));
        assert_eq!(ids(99), (None, None));
    }
}
