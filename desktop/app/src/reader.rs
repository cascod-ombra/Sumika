//! The reader: which pages to download, decode and keep, and what the mouse and keys do.
//! It lives on the window's thread; downloads and pictures are made by the pools.

mod export;
mod options;
mod render;

use crate::app::{App, post, with};
use crate::db::{Chapter, Manga};
use crate::downloads::Found;
use crate::host::{Cancel, ExtFile, friendly, is_cancelled};
use crate::layout::{Layout, Mode, Rect, paged, spread, strip};
use crate::{Backend, ReaderItem, ReaderOptions, pictures};
use serde_json::{Value, json};
use slint::{ComponentHandle, Image, Model, ModelRc, Timer, TimerMode, VecModel};
use std::ops::Range;
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::Arc;
use std::time::{Duration, Instant};

/// Pages asked ahead of the one being read, and how many come down together.
const AHEAD: usize = 6;
const TOGETHER: usize = 3;
/// Height, in physical pixels, of the pieces a long page is cut into.
const PIECE: u32 = 2048;
const BARS: Duration = Duration::from_millis(2500);
/// The least time between two page turns by the wheel or a held arrow.
const TURN: Duration = Duration::from_millis(160);

#[derive(Default)]
enum Fetch {
    #[default]
    Waiting,
    Running,
    Here(u32, u32),
    Failed(String),
}

#[derive(Clone, Copy, PartialEq, Default)]
struct Picture {
    to: (u32, u32),
    crop: bool,
    grey: bool,
    invert: bool,
}

struct Decoded {
    picture: Picture,
    area: render::Area,
    pieces: Vec<pictures::Pixels>,
}

#[derive(Default)]
struct Page {
    url: String,
    image_url: String,
    fetch: Fetch,
    /// Decoded pieces and the size they were made for.
    pics: Vec<Image>,
    made_for: Picture,
    decoding: bool,
    area: Option<render::Area>,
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
    incognito: Option<u64>,
    /// Also held by pending downloads, so they cannot recreate a discarded directory.
    temporary: Option<Arc<tempfile::TempDir>>,
    pub manga: Manga,
    pub chapter: Chapter,
    pub ext: ExtFile,
    next: Option<Chapter>,
    previous: Option<Chapter>,
    pub mode: Mode,
    options: ReaderOptions,
    chapters: Vec<i64>,
    spread: Range<usize>,
    /// Whether the sizes of the pages on disk were asked for, to put them two by two.
    scanned: bool,
    auto: Timer,
    auto_tick: Instant,
    zoom: f32,
    view: (f32, f32),
    scale: f32,
    pages: Vec<Page>,
    layout: Layout,
    /// Page to keep in view when pairs change; `pages.len()` is the end card.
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

/// The folders of private chapters still on disk: the app was closed while their pages were coming.
pub fn left_private(data: &std::path::Path) -> Vec<PathBuf> {
    let private = |e: &std::fs::DirEntry| e.file_name().to_string_lossy().starts_with("private-reader-");
    std::fs::read_dir(data).into_iter().flatten().flatten().filter(private).map(|e| e.path()).collect()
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

fn still_wanted(request: (u64, u64), current: Option<(u64, u64)>) -> bool {
    current == Some(request)
}

impl App {
    pub fn read(&mut self, manga: i64, chapter: i64) {
        let (Ok(Some(m)), Ok(Some(c)), Ok(all)) = (self.db.manga(manga), self.db.chapter(chapter), self.db.chapters(manga)) else { return };
        if c.manga != manga || self.same_episode(chapter) {
            return;
        }
        self.opening += 1;
        let turn = self.opening;
        match self.saved(chapter) {
            // Unless something else was opened, or this was closed.
            Some(d) => self.find_saved(d, move |a| a.opening == turn, move |a, files| a.open_chapter(m, c, all, files, false)),
            None => self.open_chapter(m, c, all, Found::Missing, false),
        }
    }

    /// The next episode, by itself: it comes as long as the player is there, whatever is opened in the pages.
    /// It goes on in the session of that player.
    pub fn read_next(&mut self, manga: i64, chapter: i64) {
        let session = self.player.as_ref().and_then(|p| p.incognito);
        let (Ok(Some(m)), Ok(Some(c)), Ok(all)) = (self.db.manga(manga), self.db.chapter_for_session(chapter, session), self.db.chapters(manga)) else { return self.nothing_follows() };
        // Replay keeps the same player but starts a new attempt.
        let Some(request) = self.playback_request() else { return };
        match self.saved(chapter) {
            Some(d) => self.find_saved(d, move |a| still_wanted(request, a.playback_request()), move |a, files| a.open_chapter(m, c, all, files, true)),
            None => self.open_chapter(m, c, all, Found::Missing, true),
        }
    }

    fn open_chapter(&mut self, m: Manga, c: Chapter, all: Vec<Chapter>, files: Found, follow: bool) {
        let own = match files {
            Found::Video(v) => return self.watch(m, c, &all, Some(*v), follow),
            _ if m.anime => return self.watch(m, c, &all, None, follow),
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
        let incognito = self.db.session();
        let temporary = if incognito.is_some() && own.is_none() {
            match tempfile::Builder::new().prefix("private-reader-").tempdir_in(&self.paths.data) {
                Ok(dir) => Some(Arc::new(dir)),
                Err(_) => return self.toast("Could not open a temporary folder for this chapter."),
            }
        } else {
            None
        };
        self.session += 1;
        let mode = Mode::from_stored(m.mode.unwrap_or(self.default_mode.stored()));
        let old = self.reader.take();
        self.left(old.as_ref().filter(|o| o.chapter.id != chapter));
        let b = self.ui.global::<Backend>();
        let names = all
            .iter()
            .map(|c| if c.scanlator.is_empty() { c.name.clone() } else { format!("{} · {}", c.name, c.scanlator) }.into())
            .collect::<Vec<slint::SharedString>>();
        b.set_reader_chapters(ModelRc::new(VecModel::from(names)));
        b.set_reader_index(all.iter().position(|c| c.id == chapter).unwrap_or_default() as i32);
        b.set_reader_panel(0);
        b.set_reader_auto(false);
        b.set_reader_first(0);
        let r = Reader {
            chapters: all.iter().map(|c| c.id).collect(),
            options: b.get_reader_options(),
            spread: 0..0,
            scanned: false,
            auto: Timer::default(),
            auto_tick: Instant::now(),
            own,
            session: self.session,
            dir: temporary.as_ref().map_or_else(|| self.paths.chapter(&m.source, &c.url), |dir| dir.path().to_owned()),
            incognito,
            temporary,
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
        let private = r.incognito.is_some();
        let memo: Value = serde_json::from_str(&r.chapter.memo).unwrap_or(json!({}));
        let ask = json!({ "chapter": r.chapter.url, "name": r.chapter.name, "memo": memo });
        self.net.run(move || {
            let got = host.ask(&ext, &source, "pages", ask, &cancel);
            if private {
                return post(move |app| app.got_pages(session, got));
            }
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
        let start = if r.chapter.read { 0 } else { begin(r.chapter.page, r.chapter.pages, list.len()) };
        if r.mode.pairs(r.options.layout, r.view) {
            // A wide page anywhere before can change which two go together: look before showing them.
            r.scanned = true;
            let (files, cancel) = ((0..list.len()).map(|i| r.file(i)).collect::<Vec<_>>(), r.cancel.clone());
            b.set_reader_busy(true);
            self.net.run(move || {
                let sizes = headers(&files, &cancel);
                post(move |app| app.start_pages(session, list, start, sizes));
            });
        } else {
            r.scanned = false;
            self.start_pages(session, list, start, Vec::new());
        }
    }

    fn start_pages(&mut self, session: u64, list: Vec<Value>, start: usize, sizes: Vec<(usize, u32, u32)>) {
        let Some(r) = self.reader.as_mut().filter(|r| r.session == session) else { return };
        let b = self.ui.global::<Backend>();
        b.set_reader_busy(false);
        let s = |v: &Value| v.as_str().unwrap_or_default().to_string();
        r.pages = list.iter().map(|p| Page { url: s(&p["url"]), image_url: s(&p["imageUrl"]), ..Default::default() }).collect();
        for (i, w, h) in sizes {
            r.pages[i].fetch = Fetch::Here(w, h);
        }
        b.set_reader_pages(r.pages.len() as i32);
        r.current = start;
        r.spread = r.spread_at(start);
        r.relayout();
        self.seek(start);
    }

    /// The sizes read while the chapter was already open.
    fn got_sizes(&mut self, session: u64, sizes: Vec<(usize, u32, u32)>) {
        let Some(r) = self.reader.as_mut().filter(|r| r.session == session) else { return };
        for (i, w, h) in sizes {
            if let Some(p) = r.pages.get_mut(i)
                && matches!(p.fetch, Fetch::Waiting)
            {
                p.fetch = Fetch::Here(w, h);
                r.known(i);
            }
        }
        // All that is on disk is known now: the pair on screen is chosen again, once.
        let pair = r.spread_at(r.current);
        if r.mode != Mode::Strip && pair != r.spread {
            r.spread = pair;
            r.relayout();
            r.scroll = (r.start_x(), 0.0);
            r.clamp();
            r.target = r.scroll;
        }
        self.pump();
    }

    /// Goes to a page at once.
    pub fn seek(&mut self, page: usize) {
        let Some(r) = &self.reader else { return };
        if r.pages.is_empty() {
            return;
        }
        let page = page.min(r.pages.len());
        let pair = r.spread_at(page);
        self.go(page, pair);
    }

    /// Shows `page`, with `pair` on screen in the modes that turn pages.
    fn go(&mut self, page: usize, pair: Range<usize>) {
        let Some(r) = &mut self.reader else { return };
        r.glide.stop();
        r.current = page;
        r.spread = pair;
        if r.mode == Mode::Strip {
            r.scroll = (r.scroll.0, r.layout.scroll_to(r.current, r.view.1));
        } else {
            r.relayout();
            r.scroll = (r.start_x(), 0.0);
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
        // Two pages came into use while reading: the sizes on disk are read off the window's thread.
        if !r.scanned && r.mode.pairs(r.options.layout, r.view) {
            r.scanned = true;
            let (session, cancel) = (r.session, r.cancel.clone());
            let files = (0..n).map(|i| r.file(i)).collect::<Vec<_>>();
            self.net.run(move || {
                let sizes = headers(&files, &cancel);
                post(move |app| app.got_sizes(session, sizes));
            });
        }
        let current = r.position().0;
        // Downloads: what is on screen, then ahead, then one behind.
        let session = r.session;
        let mut running = r.pages.iter().filter(|p| matches!(p.fetch, Fetch::Running)).count();
        let first = if r.mode == Mode::Strip { r.near(1.0).start.min(current) } else { r.spread.start.min(current) };
        let until = if r.mode == Mode::Strip { r.near(1.0).end } else { r.spread.end };
        // Behind: the pair before in full, or one page of a long strip.
        let back = if r.mode == Mode::Strip { first.saturating_sub(1) } else { r.near(1.0).start };
        let wanted = (first..n.min((current + AHEAD + 1).max(until))).chain((back..first).rev());
        for i in wanted {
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
            let temporary = r.temporary.clone();
            self.net.run(move || {
                let _keep = temporary;
                let got = host.download(&ext, &source, "image", ask, &file, &cancel).and_then(|_| {
                    pictures::size_of(&file).ok_or_else(|| {
                        let _ = std::fs::remove_file(&file);
                        "The site did not send a picture that can be shown.".to_string()
                    })
                });
                post(move |app| app.got_page(session, i, got));
            });
        }

        // Cached headers may have changed the spread or the strip.
        let (current, finished) = r.position();
        let first = if r.mode == Mode::Strip { current } else { r.spread.start.min(current) };
        b.set_reader_x(r.scroll.0);
        b.set_reader_y(r.scroll.1);
        b.set_reader_first(first as i32);
        b.set_reader_page(current as i32);
        // A last page still unknown does not count as read.
        let finished = finished && r.pages[n - 1].size().is_some();
        let state = (current, finished);
        if r.pages[first..=current].iter().all(|p| p.size().is_some()) && r.saved != Some(state) {
            r.saved = Some(state);
            let written = self.db.progress(r.manga.id, r.chapter.id, current as i64, n as i64, finished, r.incognito).unwrap_or(false);
            // Only what was not read yet is news for the accounts.
            if written && finished && !r.chapter.read {
                r.chapter.read = true;
                let manga = r.manga.id;
                self.track_finished(manga);
                return self.pump();
            }
        }

        // Pictures: a window and a half around what is seen; far ones are let go.
        let near = r.near(1.0);
        let keep = r.near(2.5);
        for i in 0..n {
            if !keep.contains(&i) {
                r.pages[i].pics.clear();
                r.pages[i].made_for = Picture::default();
            }
        }
        // While the size is still changing the old picture is stretched: decoding waits for `settle`.
        if !r.settle.running() {
            // The last job goes first: what is on screen is asked for last.
            let shown = if r.mode == Mode::Strip { 0..0 } else { r.spread.clone() };
            for i in near.clone().filter(|i| !shown.contains(i)).chain(shown.clone()) {
                let Some(picture) = r.picture(i) else { continue };
                let p = &mut r.pages[i];
                if p.made_for == picture || p.decoding {
                    continue;
                }
                p.decoding = true;
                let area = p.area;
                let plan = (picture.crop && area.is_none()).then(|| r.plan(i));
                let file = r.file(i);
                self.cpu.run(move || {
                    let got = render::guarded(|| {
                        pictures::with_page(&file, |src| {
                            let mut picture = picture;
                            let area =
                                if picture.crop { area.unwrap_or_else(|| render::borders(src)) } else { (0, 0, src.width(), src.height()) };
                            if let Some(plan) = plan {
                                picture.to = plan((area.2, area.3));
                            }
                            let mut pieces = pictures::pieces(src, area, picture.to, PIECE)?;
                            render::colours(&mut pieces, picture.grey, picture.invert);
                            Ok(Decoded { picture, area, pieces })
                        })
                    });
                    post(move |app| app.got_picture(session, i, got));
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

    fn got_picture(&mut self, session: u64, i: usize, got: Result<Decoded, String>) {
        let Some(r) = self.reader.as_mut().filter(|r| r.session == session) else { return };
        r.pages[i].decoding = false;
        match got {
            Ok(Decoded { picture, area, pieces }) => {
                if picture.crop && r.pages[i].area.is_none() {
                    r.pages[i].area = Some(area);
                    if r.options.crop {
                        r.known(i);
                    }
                }
                if r.picture(i) == Some(picture) || r.pages[i].pics.is_empty() {
                    let p = &mut r.pages[i];
                    p.pics = pieces.into_iter().map(Image::from_rgba8).collect();
                    p.made_for = picture;
                }
            }
            Err(e) => {
                if r.own.is_none() {
                    let _ = std::fs::remove_file(r.dir.join(format!("{i:04}")));
                }
                let p = &mut r.pages[i];
                p.fetch = Fetch::Failed(e);
                p.pics.clear();
                p.area = None;
                p.made_for = Picture::default();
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
        let mode = Mode::from_stored(i.into());
        let Some(r) = &mut self.reader else { return };
        if r.mode == mode {
            return;
        }
        let at = if r.pages.is_empty() {
            0
        } else if r.mode == Mode::Strip {
            r.layout.current(r.scroll.1, r.view.1).0
        } else {
            r.current
        };
        r.mode = mode;
        r.items.clear();
        r.keys.clear();
        r.relayout();
        if r.incognito.is_none() {
            let _ = self.db.set_mode(r.manga.id, mode.stored());
        }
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
        let to = if step > 0 { Some(r.spread.end) } else { r.spread.start.checked_sub(1) };
        if let Some(to) = to
            && to != r.current
        {
            let pair = r.range_of(to);
            self.go(to, pair);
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
        if r.mode == Mode::Strip || dy == 0.0 {
            return self.glide_by(-dx * 1.6, -dy * 1.6);
        }
        // Page by page: a zoomed page scrolls first and turns at its edge.
        let max = r.layout.max_scroll(r.view).1;
        let room = if dy < 0.0 { max - r.target.1 } else { r.target.1 };
        if room > 1.0 {
            return self.glide_by(-dx * 1.6, -dy * 1.6);
        }
        r.wheel += dy;
        if r.wheel.abs() >= 50.0 && r.last_turn.elapsed() > TURN {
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

    pub fn reader_release(&mut self, x: f32, y: f32) {
        let Some(r) = &mut self.reader else { return };
        let Some((_, _, false)) = r.press.take() else { return };
        // A click: the sides move, the middle shows the bars.
        let side = if r.mode == Mode::Vertical { y / r.view.1 } else { x / r.view.0 };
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
            Mode::LeftToRight | Mode::Vertical => self.turn(if right { 1 } else { -1 }),
            Mode::RightToLeft => self.turn(if right { -1 } else { 1 }),
        }
    }

    pub fn reader_key(&mut self, key: &str) -> bool {
        let Some(r) = &self.reader else { return false };
        let (mode, view, last) = (r.mode, r.view, r.pages.len().saturating_sub(1));
        let max_y = r.layout.max_scroll(view).1;
        let up = mode == Mode::Strip || r.target.1 > 1.0;
        let down = mode == Mode::Strip || r.target.1 < max_y - 1.0;
        let just_turned = r.last_turn.elapsed() <= TURN;
        match key {
            "f" | "F" => with_fullscreen(self),
            "n" | "N" => self.step_chapter(1),
            "p" | "P" => self.step_chapter(-1),
            "+" | "=" => self.zoom_by(1),
            "-" => self.zoom_by(-1),
            "0" => self.zoom_by(0),
            "home" => self.seek(0),
            "end" => self.seek(last),
            "up" if up => self.glide_by(0.0, -130.0),
            "down" if down => self.glide_by(0.0, 130.0),
            "pageup" if mode == Mode::Strip => self.glide_by(0.0, -view.1 * 0.9),
            "pagedown" if mode == Mode::Strip => {
                let at_end = self.reader.as_ref().is_some_and(|r| r.target.1 >= r.layout.max_scroll(r.view).1 - 1.0 && !r.pages.is_empty());
                if at_end { self.step_chapter(1) } else { self.glide_by(0.0, view.1 * 0.9) }
            }
            "left" if mode == Mode::Strip => self.glide_by(-130.0, 0.0),
            "right" if mode == Mode::Strip => self.glide_by(130.0, 0.0),
            // A held arrow must not run through the pages.
            "up" | "down" if just_turned => {}
            "left" => self.turn(if mode == Mode::RightToLeft { 1 } else { -1 }),
            "right" => self.turn(if mode == Mode::RightToLeft { -1 } else { 1 }),
            "pagedown" | "down" => self.turn(1),
            "pageup" | "up" => self.turn(-1),
            _ => return false,
        }
        true
    }

    fn advance(&mut self, on: bool) {
        let Some(r) = &mut self.reader else { return };
        let b = self.ui.global::<Backend>();
        r.auto.stop();
        b.set_reader_auto(false);
        if !on || r.pages.is_empty() || (r.mode != Mode::Strip && r.spread.is_empty()) {
            return;
        }
        r.glide.stop();
        r.target = r.scroll;
        r.auto_tick = Instant::now();
        let period = if r.mode == Mode::Strip { Duration::from_millis(16) } else { Duration::from_secs(r.options.seconds as u64) };
        let session = r.session;
        r.auto.start(TimerMode::Repeated, period, move || with(move |a| a.advance_tick(session)));
        b.set_reader_panel(0);
        b.set_reader_auto(true);
        self.show_bars(false);
    }

    fn advance_tick(&mut self, session: u64) {
        let Some(r) = self.reader.as_mut().filter(|r| r.session == session && r.auto.running()) else { return };
        let dt = r.auto_tick.elapsed().as_secs_f32().min(0.1);
        r.auto_tick = Instant::now();
        let visible = if r.mode == Mode::Strip { r.layout.between(r.scroll.1, r.scroll.1 + r.view.1) } else { r.spread.clone() };
        if visible.clone().any(|i| matches!(r.pages[i].fetch, Fetch::Failed(_))) {
            return self.advance(false);
        }
        if visible.clone().any(|i| r.pages[i].pics.is_empty()) {
            return;
        }
        if r.mode != Mode::Strip {
            if r.spread.end == r.pages.len() {
                return self.advance(false);
            }
            return self.turn(1);
        }
        let max = r.layout.max_scroll(r.view).1;
        r.scroll.1 = (r.scroll.1 + dt * r.options.speed as f32).min(max);
        r.target = r.scroll;
        if r.scroll.1 >= max {
            self.advance(false);
        }
        self.pump();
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
            self.after_saved(r.manga.id, r.chapter.id, r.incognito);
        }
    }

    pub fn close_reader(&mut self) {
        self.opening += 1;
        let Some(r) = self.reader.take() else { return };
        let b = self.ui.global::<Backend>();
        b.set_reader_open(false);
        b.set_reader_auto(false);
        b.set_reader_panel(0);
        b.set_reader_chapters(ModelRc::default());
        b.set_reader_items(ModelRc::default());
        self.left(Some(&r));
        drop(r);
        self.set_fullscreen(false);
        self.after_reading();
    }
}

/// Sizes of the pages already on disk, from their first bytes. Nothing is downloaded.
fn headers(files: &[PathBuf], cancel: &Cancel) -> Vec<(usize, u32, u32)> {
    let read = files.iter().enumerate().take_while(|_| !cancel.is_cancelled());
    read.filter_map(|(i, f)| pictures::size_of(f).map(|(w, h)| (i, w, h))).collect()
}

fn with_fullscreen(app: &mut App) {
    app.toggle_fullscreen();
}

fn pixels((pw, ph): (u32, u32), r: Rect, scale: f32) -> (u32, u32) {
    let to = ((r.w * scale).round() as u32, (r.h * scale).round() as u32);
    if to.0 >= pw || to.1 >= ph { (pw, ph) } else { (to.0.max(1), to.1.max(1)) }
}

impl Reader {
    fn file(&self, i: usize) -> PathBuf {
        match &self.own {
            Some(own) => own.get(i).cloned().unwrap_or_default(),
            None => self.dir.join(format!("{i:04}")),
        }
    }

    fn size(&self, i: usize) -> Option<(u32, u32)> {
        let p = &self.pages[i];
        if self.options.crop
            && let Some((_, _, w, h)) = p.area
        {
            return Some((w, h));
        }
        p.size()
    }

    fn spread_at(&self, i: usize) -> Range<usize> {
        spread(i, self.pages.len(), self.mode.pairs(self.options.layout, self.view), self.options.cover, |j| {
            self.pages[j].size().is_some_and(|(w, h)| w > h)
        })
    }

    /// What goes on screen with page `i`, taking nothing from the pair already there: turning never
    /// shows a page twice and never jumps one, also after a late size moved the pairing.
    fn range_of(&self, i: usize) -> Range<usize> {
        if self.spread.contains(&i) {
            return self.spread.clone();
        }
        let pair = self.spread_at(i);
        if i >= self.spread.end { pair.start.max(self.spread.end)..pair.end } else { pair.start..pair.end.min(self.spread.start) }
    }

    fn reversed(&self) -> bool {
        (self.mode == Mode::RightToLeft) != self.options.swap
    }

    fn start_x(&self) -> f32 {
        let max = self.layout.max_scroll(self.view).0;
        match self.spread.len() {
            _ if self.mode == Mode::Strip => max / 2.0,
            2 if self.reversed() => max,
            1 if self.mode == Mode::RightToLeft => max,
            _ => 0.0,
        }
    }

    fn position(&self) -> (usize, bool) {
        if self.mode == Mode::Strip {
            self.layout.current(self.scroll.1, self.view.1)
        } else {
            (self.spread.end.saturating_sub(1), self.spread.end == self.pages.len())
        }
    }

    fn paged(&self, range: Range<usize>) -> Layout {
        let sizes: Vec<_> = range.map(|i| self.size(i)).collect();
        paged(&sizes, self.view, self.zoom, self.scale, self.options.fit, self.reversed())
    }

    fn relayout(&mut self) {
        self.layout = if self.mode == Mode::Strip {
            let sizes: Vec<_> = (0..self.pages.len()).map(|i| self.size(i)).collect();
            strip(&sizes, self.view, self.zoom, self.scale, self.options.gap, self.options.margin)
        } else {
            self.paged(self.spread.clone())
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
        let before = (self.view, self.zoom, self.options.fit, self.options.swap, self.layout.width, self.spread.clone());
        // The middle of the window, as a share of the whole page or pair.
        let (w, h) = (self.layout.width, self.layout.height);
        let centre = ((self.scroll.0 + self.view.0 / 2.0) / w, (self.scroll.1 + self.view.1 / 2.0) / h);
        let rules = |r: &Reader| (r.mode.pairs(r.options.layout, r.view), r.options.cover);
        let was = rules(self);
        change(self);
        if rules(self) != was {
            self.spread = self.spread_at(self.current);
        }
        self.relayout();
        if let Some((i, part)) = anchor {
            let q = self.layout.rects[i];
            self.scroll.1 = if at_top { 0.0 } else { q.y + q.h * part - self.view.1 * 0.4 };
        }
        if before != (self.view, self.zoom, self.options.fit, self.options.swap, self.layout.width, self.spread.clone()) {
            // Other pages start at their side; the same ones keep their middle where it was.
            if w <= 0.0 || (self.mode != Mode::Strip && before.5 != self.spread) {
                self.scroll.0 = self.start_x();
            } else {
                self.scroll.0 = centre.0 * self.layout.width - self.view.0 / 2.0;
                if self.mode != Mode::Strip && !at_top {
                    self.scroll.1 = centre.1 * self.layout.height - self.view.1 / 2.0;
                }
            }
            self.settle.start(TimerMode::SingleShot, Duration::from_millis(180), || with(|app| app.pump()));
        }
        self.clamp();
        let max = self.layout.max_scroll(self.view);
        self.target = ((self.scroll.0 + ahead.0).clamp(0.0, max.0), (self.scroll.1 + ahead.1).clamp(0.0, max.1));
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
            self.target.1 = (self.scroll.1 + ahead).clamp(0.0, self.layout.max_scroll(self.view).1);
        } else if self.spread.contains(&i) {
            // The pair on screen stays. Only a wide page in it splits it, and the first one remains.
            let start = self.scroll.0 == self.start_x();
            let split = self.spread.len() == 2 && self.pages[i].size().is_some_and(|(w, h)| w > h);
            if split {
                self.spread.end = self.spread.start + 1;
                self.current = self.spread.start;
            }
            self.relayout();
            if start || split {
                self.scroll.0 = self.start_x();
            }
            self.clamp();
            self.target = self.scroll;
        }
    }

    /// Pages within `far` windows of what is seen.
    fn near(&self, far: f32) -> Range<usize> {
        let n = self.pages.len();
        if self.mode == Mode::Strip {
            let h = self.view.1;
            return self.layout.between(self.scroll.1 - h * far * 0.6, self.scroll.1 + h * (1.0 + far));
        }
        // Ready: the whole pair before and the whole pair after. Kept in memory: a few more.
        if far <= 1.0 {
            return self.range_of(self.spread.start.saturating_sub(1)).start..self.range_of(self.spread.end).end;
        }
        let k = far.ceil() as usize;
        self.spread.start.saturating_sub(k)..(self.spread.end + k).min(n)
    }

    fn rect_of(&self, i: usize) -> Rect {
        if self.mode == Mode::Strip {
            self.layout.rects[i]
        } else if self.spread.contains(&i) {
            self.layout.rects[i - self.spread.start]
        } else {
            let range = self.range_of(i);
            let at = i - range.start;
            self.paged(range).rects[at]
        }
    }

    fn picture(&self, i: usize) -> Option<Picture> {
        let size = self.size(i)?;
        Some(Picture {
            to: pixels(size, self.rect_of(i), self.scale),
            crop: self.options.crop && self.incognito.is_none(),
            grey: self.options.grey,
            invert: self.options.invert,
        })
    }

    /// The decoder can size a newly cropped page without opening the file twice.
    fn plan(&self, i: usize) -> impl FnOnce((u32, u32)) -> (u32, u32) + Send + use<> {
        let (view, zoom, scale, fit) = (self.view, self.zoom, self.scale, self.options.fit);
        let width = (self.mode == Mode::Strip).then(|| self.layout.rects[i].w);
        let range = self.range_of(i);
        let at = i - range.start;
        let mut sizes: Vec<_> = range.map(|j| self.size(j)).collect();
        move |size| {
            let rect = if let Some(w) = width {
                Rect { w, h: w * size.1 as f32 / size.0 as f32, ..Default::default() }
            } else {
                sizes[at] = Some(size);
                paged(&sizes, view, zoom, scale, fit, false).rects[at]
            };
            pixels(size, rect, scale)
        }
    }

    /// Updates the rows of the screen, touching only those that changed: a row that stays keeps its
    /// picture on the graphics card.
    fn show(&mut self, near: Range<usize>) {
        let n = self.pages.len();
        let mut rows: Vec<((usize, usize), ReaderItem)> = Vec::new();
        let visible = if self.mode == Mode::Strip { near } else { self.spread.clone() };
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

/// The page a chapter goes on from. When it was left in a version with another number of pages, the same point of this
/// one; never its last page if there was more to read, or opening it would count as finishing it.
fn begin(page: i64, pages: i64, now: usize) -> usize {
    let (page, last) = (page.max(0) as usize, now.saturating_sub(1));
    match usize::try_from(pages) {
        Ok(then) if then > 0 && then != now => {
            let same = page.saturating_mul(now) / then;
            same.min(if page + 1 < then { last.saturating_sub(1) } else { last })
        }
        _ => page.min(last),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn regression_replay_supersedes_saved_next() {
        let pending = (7, 2);
        assert!(still_wanted(pending, Some(pending)));
        assert!(!still_wanted(pending, None));
        assert!(!still_wanted(pending, Some((8, 2))));
        assert!(!still_wanted(pending, Some((7, 3))));
    }

    #[test]
    fn only_private_folders_are_left_over() {
        let data = tempfile::tempdir().unwrap();
        for name in ["private-reader-a1", "pages", "covers"] {
            std::fs::create_dir(data.path().join(name)).unwrap();
        }
        assert_eq!(left_private(data.path()), [data.path().join("private-reader-a1")]);
        assert!(left_private(&data.path().join("missing")).is_empty());
    }

    #[test]
    fn a_shorter_version_is_not_finished_by_opening_it() {
        assert_eq!([begin(20, 40, 15), begin(38, 40, 15), begin(39, 40, 15), begin(7, 15, 15), begin(14, 15, 15)], [7, 13, 14, 7, 14]);
        assert_eq!([begin(5, 10, 40), begin(3, 0, 10), begin(30, 0, 10), begin(-1, 0, 10), begin(4, 10, 1), begin(0, 0, 0)], [20, 3, 9, 0, 0, 0]);
    }

    #[test]
    fn resume_after_a_distant_wide_page_keeps_the_pair() {
        let dir = tempfile::tempdir().unwrap();
        let files: Vec<_> = (0..10).map(|i| dir.path().join(format!("{i:04}"))).collect();
        // Page 4 is not on disk yet; 0 and 3 are wide.
        for (i, f) in files.iter().enumerate().filter(|(i, _)| *i != 4) {
            let (w, h) = if i == 0 || i == 3 { (32, 18) } else { (16, 24) };
            image::RgbImage::new(w, h).save_with_format(f, image::ImageFormat::Png).unwrap();
        }
        let cancel = Cancel::default();
        let sizes = headers(&files, &cancel);
        assert_eq!(sizes.len(), 9);
        assert_eq!(spread(9, 12, true, true, |i| sizes.iter().any(|&(p, w, h)| p == i && w > h)), 8..10);
        cancel.cancel();
        assert!(headers(&files, &cancel).is_empty());
    }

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
