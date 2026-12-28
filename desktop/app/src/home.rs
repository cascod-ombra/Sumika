//! Home: the same rows as on the phone, in the same order. They exist only while Home is on screen, and a
//! cover is asked for when its row, and its place in the row, come into view.

use crate::app::{App, post, with};
use crate::db::{Feed, Manga};
use crate::discover::{self, Lists, Near, Title};
use crate::follow::ago;
use crate::grid::{Cover, Entry, card, want};
use crate::host::{Cancel, friendly};
use crate::{Backend, HomeCard, HomeSection};
use serde_json::{Value, json};
use slint::{ComponentHandle, Image, Model, ModelRc, VecModel};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::time::{Duration, Instant};

/// Lists from the network are asked again after this, or when the user says so.
const FRESH: Duration = Duration::from_secs(30 * 60);
const DAY: i64 = 86_400_000;
/// Series left for this long are "unfinished".
const LEFT: i64 = 14 * DAY;
/// Covers from AniList do not belong to any source.
pub const ANILIST: &str = "@anilist";

#[derive(Default)]
pub struct Home {
    rows: Vec<Row>,
    model: Rc<VecModel<HomeSection>>,
    popular: HashMap<String, (Instant, Vec<Value>)>,
    /// The orders each source has of its own: where its filter is, and the names.
    orders: HashMap<String, Orders>,
    asking: HashSet<String>,
    failed: HashMap<String, String>,
    lists: [Option<(Instant, Lists)>; 2],
    /// With the series they come from: after another one is read they no longer fit.
    near: [Option<(Instant, Vec<Number>, Vec<Near>)>; 2],
    cancel: Cancel,
    /// What starts from the series of the person: incognito stops it alone.
    near_cancel: Cancel,
}

/// A series on AniList and on MyAnimeList.
type Number = (Option<i64>, Option<i64>);

fn numbers(seeds: &[discover::Interest]) -> Vec<Number> {
    seeds.iter().map(|s| (s.anilist, s.mal)).collect()
}

#[derive(Clone, Default)]
struct Orders {
    at: usize,
    name: String,
    values: Vec<String>,
}

#[derive(Clone)]
enum Go {
    Series(i64),
    Chapter(i64, i64),
    Item(String, Value),
    Search(String),
}

struct Tile {
    entry: Entry,
    sub: String,
    go: Go,
}

struct Row {
    key: String,
    tiles: Vec<Tile>,
    cards: Rc<VecModel<HomeCard>>,
    /// How many covers from the left have been in view.
    seen: usize,
}

struct Section {
    key: String,
    title: String,
    all: bool,
    chips: Vec<String>,
    chip: usize,
    busy: bool,
    note: String,
    tiles: Vec<Tile>,
}

impl Section {
    fn new(key: &str, title: impl Into<String>, all: bool, tiles: Vec<Tile>) -> Section {
        Section { key: key.into(), title: title.into(), all, tiles, chips: Vec::new(), chip: 0, busy: false, note: String::new() }
    }
}

fn series(m: &Manga, sub: String) -> Tile {
    Tile { entry: Entry { id: m.id as i32, title: m.title.clone(), source: m.source.clone(), cover: m.cover.clone(), ..Default::default() }, sub, go: Go::Series(m.id) }
}

fn title(t: &Title) -> Tile {
    Tile { entry: Entry { id: t.id as i32, title: t.name.clone(), source: ANILIST.into(), cover: t.cover.clone(), ..Default::default() }, sub: String::new(), go: Go::Search(t.name.clone()) }
}

/// Started and then left, the last ones first.
fn unfinished(library: &[Manga], now: i64) -> Vec<&Manga> {
    let mut left: Vec<&Manga> = library.iter().filter(|m| m.last_read > 0 && m.last_read < now - LEFT && m.unread > 0).collect();
    left.sort_by_key(|m| -m.last_read);
    left
}

/// Twelve of the library, the same all day and others tomorrow. Not for a library that is seen at a glance.
fn of_the_day(library: &[Manga], day: i64) -> Vec<&Manga> {
    if library.len() < 6 {
        return Vec::new();
    }
    let place = |m: &Manga| {
        // SplitMix64: neighbours end up far from each other.
        let mut z = (m.id as u64 ^ (day as u64) << 32).wrapping_add(0x9e37_79b9_7f4a_7c15);
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        z ^ (z >> 31)
    };
    let mut all: Vec<&Manga> = library.iter().collect();
    all.sort_by_key(|m| place(m));
    all.truncate(12);
    all
}

/// Names go from A to Z, everything else (dates, numbers, scores) from the most.
fn upwards(name: &str) -> bool {
    let name = name.to_lowercase();
    ["alpha", "title", "name", "a-z", "a–z"].iter().any(|w| name.contains(w))
}

/// The first filter that orders, among those of a source.
fn orders(filters: &Value) -> Orders {
    let all = filters.as_array().into_iter().flatten().enumerate();
    all.filter(|(_, f)| f["kind"] == "sort")
        .map(|(at, f)| Orders { at, name: f["name"].as_str().unwrap_or_default().into(), values: f["values"].as_array().into_iter().flatten().map(|v| v.as_str().unwrap_or_default().trim().to_string()).collect() })
        .next()
        .unwrap_or_default()
}

/// What a source is asked for an order: "popular", "latest" or "sort:N", the N-th of its own.
fn request(order: &str, own: &Orders) -> (&'static str, Value) {
    let own = order.strip_prefix("sort:").and_then(|n| n.parse::<usize>().ok()).and_then(|i| Some((i, own.values.get(i)?, own)));
    match own {
        Some((i, name, o)) => ("search", json!({ "page": 1, "query": "", "filters": [{ "at": [o.at], "name": o.name, "value": i * 2 + usize::from(upwards(name)) }] })),
        None => (if order == "latest" { "latest" } else { "popular" }, json!({ "page": 1 })),
    }
}

impl App {
    fn hb(&self) -> Backend<'_> {
        self.ui.global::<Backend>()
    }

    pub fn begin_home(&mut self) {
        let b = self.ui.global::<Backend>();
        b.set_home(ModelRc::from(self.home.model.clone()));
        b.on_home_seen(|row, upto| with(move |a| a.home_seen(row as usize, upto as usize)));
        b.on_home_open(|row, i| with(move |a| a.home_open(row as usize, i as usize)));
        b.on_home_order(|row, i| with(move |a| a.home_order(row as usize, i as usize)));
        b.on_home_again(|row| with(move |a| a.home_again(row as usize)));
        b.on_home_all(|row| with(move |a| a.home_all(row as usize)));
        b.on_home_refresh(|| with(|a| a.home_refresh()));
    }

    pub fn home_on(&self) -> bool {
        self.hb().get_tab() == 0
    }

    /// Home left: its rows and what it was waiting for go away. The lists stay, for when it comes back.
    pub fn leave_home(&mut self) {
        for c in [&mut self.home.cancel, &mut self.home.near_cancel] {
            std::mem::take(c).cancel();
        }
        self.home.asking.clear();
        self.home.failed.clear();
        self.home.rows.clear();
        self.home.model.set_vec(Vec::new());
        self.hb().set_home_turn(self.hb().get_home_turn() + 1);
    }

    /// Incognito: what starts from the series of the person stops now, and is asked again after.
    pub fn home_quiet(&mut self, on: bool) {
        if on {
            std::mem::take(&mut self.home.near_cancel).cancel();
            self.home.asking.retain(|k| !k.starts_with("near-"));
        } else {
            self.ask_home();
        }
        self.show_home();
    }

    fn favourites(&self) -> Vec<crate::db::Source> {
        let pinned = self.pinned();
        self.sources.iter().filter(|s| s.anime == self.anime && pinned.contains(&s.id)).cloned().collect()
    }

    fn home_choice(&self, source: &str) -> String {
        self.db.get(&format!("home-order-{source}")).unwrap_or_else(|| "popular".into())
    }

    /// The rows as they are now. What did not change keeps its place on screen.
    pub fn show_home(&mut self) {
        if !self.home_on() {
            return;
        }
        let anime = self.anime;
        let say = |manga: &'static str, watched: &'static str| if anime { watched } else { manga };
        let mine: Vec<Manga> = self.library.iter().filter(|m| m.anime == anime).cloned().collect();
        let mut all: Vec<Section> = Vec::new();

        let history: Vec<Tile> = self.db.history(anime, 30).unwrap_or_default().iter().map(|f| series(&f.manga, ago(f.at))).collect();
        let nothing_read = history.is_empty();
        all.push(Section::new("history", say("Recently read", "Recently watched"), true, history));

        let news: Vec<Tile> = self
            .db
            .updates(anime, 20)
            .unwrap_or_default()
            .iter()
            .map(|Feed { manga: m, chapter: c, .. }| {
                let mut t = series(m, c.name.clone());
                (t.entry.badge, t.go) = (if c.date > 0 { ago(c.date) } else { String::new() }, Go::Chapter(m.id, c.id));
                t
            })
            .collect();
        let nothing_new = news.is_empty();
        all.push(Section::new("news", say("New chapters", "New episodes"), true, news));

        let favourites = self.favourites();
        for s in &favourites {
            let order = self.home_choice(&s.id);
            let key = format!("{}|{order}", s.id);
            let own = self.home.orders.get(&s.id).cloned().unwrap_or_default();
            let mut names = vec![("popular".to_string(), "Popular".to_string())];
            if s.latest {
                names.push(("latest".into(), "Latest".into()));
            }
            names.extend(own.values.iter().enumerate().filter(|(_, v)| !v.is_empty()).map(|(i, v)| (format!("sort:{i}"), v.clone())));
            let items = self.home.popular.get(&key).map(|p| p.1.as_slice()).unwrap_or_default();
            let tiles: Vec<Tile> = items
                .iter()
                .map(|v| {
                    let of = |k: &str| v[k].as_str().unwrap_or_default().to_string();
                    let kept = mine.iter().any(|m| m.source == s.id && m.url == of("url"));
                    Tile { entry: Entry { title: of("title"), source: s.id.clone(), cover: of("thumbnail"), kept, ..Default::default() }, sub: String::new(), go: Go::Item(s.id.clone(), v.clone()) }
                })
                .collect();
            all.push(Section {
                chip: names.iter().position(|n| n.0 == order).unwrap_or(0),
                chips: if names.len() > 1 { names.into_iter().map(|n| n.1).collect() } else { Vec::new() },
                busy: tiles.is_empty() && self.home.asking.contains(&key),
                note: if tiles.is_empty() { self.home.failed.get(&key).cloned().unwrap_or_default() } else { String::new() },
                ..Section::new(&format!("popular-{}", s.id), format!("Popular on {}", s.name), true, tiles)
            });
        }

        let side = usize::from(anime);
        if let Some((_, lists)) = &self.home.lists[side] {
            if self.db.quiet {
                all.push(Section::new("trending", say("Trending manga", "Trending anime"), false, lists.trending.iter().take(20).map(title).collect()));
            } else {
                let taste = self.db.interests(anime).unwrap_or_default();
                let seeds = discover::seeds(&taste);
                let near = self.home.near[side].as_ref().filter(|n| n.1 == numbers(&seeds)).map(|n| n.2.as_slice()).unwrap_or_default();
                let i = discover::ideas(&taste, &seeds, near, lists);
                all.push(Section::new("because", format!("Because you {} {}", say("read", "watched"), i.of), false, i.because.iter().map(title).collect()));
                all.push(Section::new("recommended", "Recommended for you", false, i.recommended.iter().map(title).collect()));
                all.push(Section::new("trending", say("Trending manga", "Trending anime"), false, i.trending.iter().map(title).collect()));
            }
        }
        let now = crate::db::now();
        all.push(Section::new("unfinished", "Left unfinished", false, unfinished(&mine, now).into_iter().map(|m| series(m, format!("{} left · {}", m.unread, ago(m.last_read)))).collect()));
        all.push(Section::new("library", "From your library", false, of_the_day(&mine, now / DAY).into_iter().map(|m| series(m, String::new())).collect()));

        // A row is there only when it has something in it.
        all.retain(|s| !s.tiles.is_empty() || !s.chips.is_empty() || s.busy || !s.note.is_empty());
        let nothing = nothing_read && nothing_new && mine.is_empty();
        let b = self.hb();
        b.set_home_empty(nothing);
        b.set_home_hint(!nothing && favourites.is_empty() && self.sources.iter().any(|s| s.anime == anime));
        self.place_home(all);
        self.show_home_busy();
    }

    fn show_home_busy(&self) {
        self.hb().set_home_busy(!self.home.asking.is_empty());
    }

    fn place_home(&mut self, all: Vec<Section>) {
        let mut old: HashMap<String, Row> = std::mem::take(&mut self.home.rows).into_iter().map(|r| (r.key.clone(), r)).collect();
        let mut shown = Vec::new();
        for s in all {
            let (cards, seen) = old.remove(&s.key).map(|r| (r.cards, r.seen)).unwrap_or_default();
            let covers = self.covers.borrow();
            let made: Vec<HomeCard> = s
                .tiles
                .iter()
                .enumerate()
                .map(|(i, t)| {
                    if i < seen && covers.fresh(&t.entry.cover).is_none() {
                        want(&t.entry.source, &t.entry.cover);
                    }
                    HomeCard { card: card(&t.entry, covers.get(&t.entry.cover).map(|c| c.tile)), sub: t.sub.as_str().into() }
                })
                .collect();
            drop(covers);
            if cards.row_count() == made.len() {
                for (i, c) in made.into_iter().enumerate() {
                    if cards.row_data(i).as_ref() != Some(&c) {
                        cards.set_row_data(i, c);
                    }
                }
            } else {
                cards.set_vec(made);
            }
            shown.push(HomeSection {
                key: s.key.as_str().into(),
                title: s.title.into(),
                all: s.all,
                chips: ModelRc::new(VecModel::from(s.chips.into_iter().map(Into::into).collect::<Vec<slint::SharedString>>())),
                chip: s.chip as i32,
                busy: s.busy,
                note: s.note.into(),
                subs: s.tiles.iter().any(|t| !t.sub.is_empty()),
                cards: ModelRc::from(cards.clone()),
            });
            self.home.rows.push(Row { key: s.key, tiles: s.tiles, cards, seen });
        }
        let model = &self.home.model;
        let same = model.row_count() == shown.len() && model.iter().zip(&shown).all(|(a, b)| a.key == b.key);
        if !same {
            return model.set_vec(shown);
        }
        for (i, mut s) in shown.into_iter().enumerate() {
            let Some(was) = model.row_data(i) else { continue };
            if was.chips.iter().eq(s.chips.iter()) {
                s.chips = was.chips.clone();
            }
            if was != s {
                model.set_row_data(i, s);
            }
        }
    }

    fn home_seen(&mut self, row: usize, upto: usize) {
        let Some(r) = self.home.rows.get_mut(row).filter(|r| r.seen < upto) else { return };
        let covers = self.covers.borrow();
        for t in r.tiles.iter().take(upto).skip(r.seen).filter(|t| covers.fresh(&t.entry.cover).is_none()) {
            want(&t.entry.source, &t.entry.cover);
        }
        r.seen = upto;
    }

    pub fn home_cover(&self, url: &str, cover: &Cover) {
        for r in &self.home.rows {
            for i in r.tiles.iter().enumerate().filter(|(_, t)| t.entry.cover == url).map(|(i, _)| i) {
                if let Some(mut c) = r.cards.row_data(i) {
                    (c.card.cover, c.card.ready) = (cover.tile.clone(), true);
                    r.cards.set_row_data(i, c);
                }
            }
        }
    }

    /// Whether a cover of Home is still expected on screen.
    pub fn home_waits(&self, url: &str) -> bool {
        self.home.rows.iter().any(|r| r.tiles.iter().take(r.seen).any(|t| t.entry.cover == url))
    }

    /// Asks the network for the rows that come from there and are missing or old.
    pub fn ask_home(&mut self) {
        if !self.home_on() {
            return;
        }
        for s in self.favourites() {
            let Some(ext) = self.asks(&s.id) else { continue };
            let order = self.home_choice(&s.id);
            let key = format!("{}|{order}", s.id);
            let fresh = self.home.popular.get(&key).is_some_and(|p| p.0.elapsed() < FRESH);
            if fresh || self.home.failed.contains_key(&key) || !self.home.asking.insert(key.clone()) {
                continue;
            }
            let (host, cancel, known) = (self.host.clone(), self.home.cancel.clone(), self.home.orders.get(&s.id).cloned());
            self.net.run(move || {
                #[cfg(feature = "testkit")]
                if let Some(got) = crate::testkit::pretend("search", &json!({ "source": s.id }), None) {
                    return post(move |a| a.got_popular(key, s.id, None, got, &cancel));
                }
                // Only a source that has orders of its own answers here with something; without them the row works anyway.
                let own = known.or_else(|| host.ask(&ext, &s.id, "filters", json!({}), &cancel).ok().map(|f| orders(&f)));
                let (cmd, what) = request(&order, own.as_ref().unwrap_or(&Orders::default()));
                let got = host.ask(&ext, &s.id, cmd, what, &cancel);
                post(move |a| a.got_popular(key, s.id, own, got, &cancel));
            });
        }
        let side = usize::from(self.anime);
        if self.home.lists[side].as_ref().is_none_or(|l| l.0.elapsed() >= FRESH) {
            self.ask_lists(side);
        } else {
            self.ask_near(side);
        }
        self.show_home_busy();
    }

    fn got_popular(&mut self, key: String, source: String, own: Option<Orders>, got: Result<Value, String>, asked: &Cancel) {
        // Home was left meanwhile: something newer may be there already.
        if asked.is_cancelled() {
            return;
        }
        self.home.asking.remove(&key);
        if let Some(o) = own {
            self.home.orders.insert(source, o);
        }
        match got {
            Ok(v) => {
                let mut seen = HashSet::new();
                let items: Vec<Value> = v["items"].as_array().into_iter().flatten().filter(|i| i["url"].as_str().is_some_and(|u| !u.is_empty() && seen.insert(u.to_string()))).take(20).cloned().collect();
                if items.is_empty() {
                    self.home.failed.insert(key, "No titles found".into());
                } else {
                    self.home.popular.insert(key, (Instant::now(), items));
                }
            }
            Err(e) => drop(self.home.failed.insert(key, friendly(&e))),
        }
        self.show_home();
    }

    fn ask_lists(&mut self, side: usize) {
        let key = format!("lists-{side}");
        if self.home.failed.contains_key(&key) || !self.home.asking.insert(key.clone()) {
            return;
        }
        let cancel = self.home.cancel.clone();
        self.net.run(move || {
            let got = if cancel.is_cancelled() { Err(String::new()) } else { discover::lists(side == 1) };
            post(move |a| {
                if cancel.is_cancelled() {
                    return;
                }
                a.home.asking.remove(&key);
                match got {
                    Ok(l) => a.home.lists[side] = Some((Instant::now(), l)),
                    // Without AniList the rows it fills are simply not there; the button at the top asks again.
                    Err(_) => drop(a.home.failed.insert(key, String::new())),
                }
                a.show_home();
                a.ask_near(side);
                a.show_home_busy();
            });
        });
    }

    /// Something was read or watched meanwhile: the suggestions may have to start from other series.
    pub fn home_tastes(&mut self) {
        let side = usize::from(self.anime);
        if self.home_on() && self.home.lists[side].is_some() {
            self.ask_near(side);
        }
    }

    fn ask_near(&mut self, side: usize) {
        if self.db.quiet {
            return;
        }
        let seeds = discover::seeds(&self.db.interests(side == 1).unwrap_or_default());
        let ids = numbers(&seeds);
        // Others may be asked for while these are on their way: one at a time, and an error is of these alone.
        let (key, bad) = (format!("near-{side}"), format!("near-{side}-{ids:?}"));
        let fresh = self.home.near[side].as_ref().is_some_and(|n| n.1 == ids && n.0.elapsed() < FRESH);
        if seeds.is_empty() || fresh || self.home.failed.contains_key(&bad) || !self.home.asking.insert(key.clone()) {
            return;
        }
        let cancel = self.home.near_cancel.clone();
        self.net.run(move || {
            let got = if cancel.is_cancelled() { Err(String::new()) } else { discover::near(side == 1, &seeds) };
            post(move |a| {
                if cancel.is_cancelled() {
                    return;
                }
                a.home.asking.remove(&key);
                match got {
                    Ok(n) => a.home.near[side] = Some((Instant::now(), ids, n)),
                    Err(_) => drop(a.home.failed.insert(bad, String::new())),
                }
                a.home_tastes();
                a.show_home();
            });
        });
    }

    /// The button at the top: what is on screen stays until something new comes.
    fn home_refresh(&mut self) {
        if !self.home.asking.is_empty() {
            return;
        }
        self.home.failed.clear();
        if let Some(old) = Instant::now().checked_sub(FRESH) {
            self.home.popular.values_mut().for_each(|p| p.0 = old);
            self.home.lists.iter_mut().flatten().for_each(|l| l.0 = old);
            self.home.near.iter_mut().flatten().for_each(|n| n.0 = old);
        }
        self.ask_home();
        self.show_home();
    }

    fn source_of(&self, row: usize) -> Option<String> {
        self.home.rows.get(row)?.key.strip_prefix("popular-").map(Into::into)
    }

    fn home_order(&mut self, row: usize, i: usize) {
        let Some(id) = self.source_of(row) else { return };
        let latest = self.sources.iter().any(|s| s.id == id && s.latest);
        let own: Vec<usize> = self.home.orders.get(&id).map(|o| o.values.iter().enumerate().filter(|(_, v)| !v.is_empty()).map(|(i, _)| i).collect()).unwrap_or_default();
        let mut all = vec!["popular".to_string()];
        all.extend(latest.then(|| "latest".into()));
        all.extend(own.iter().map(|i| format!("sort:{i}")));
        let Some(order) = all.get(i) else { return };
        // The row starts again from the left, and says by itself how much of it is in view.
        if self.home_choice(&id) != *order && let Some(r) = self.home.rows.get_mut(row) {
            r.seen = 0;
        }
        let r = self.db.set(&format!("home-order-{id}"), order);
        self.check(r);
        self.ask_home();
        self.show_home();
    }

    fn home_again(&mut self, row: usize) {
        let Some(id) = self.source_of(row) else { return };
        self.home.failed.remove(&format!("{id}|{}", self.home_choice(&id)));
        self.ask_home();
        self.show_home();
    }

    fn home_all(&mut self, row: usize) {
        match self.home.rows.get(row).map(|r| r.key.as_str()) {
            Some("history") => self.library_page(2),
            Some("news") => self.library_page(1),
            Some(_) => {
                if let Some(id) = self.source_of(row) {
                    self.open_source(&id);
                }
            }
            None => {}
        }
    }

    fn library_page(&mut self, page: i32) {
        self.go_tab(2);
        self.open_library_page(page);
    }

    fn home_open(&mut self, row: usize, i: usize) {
        let Some(go) = self.home.rows.get(row).and_then(|r| r.tiles.get(i)).map(|t| t.go.clone()) else { return };
        match go {
            Go::Series(id) => self.open_series(id),
            Go::Chapter(m, c) => self.resume(m, c),
            Go::Item(source, item) => {
                let r = self.db.open_manga(&source, self.anime, &item);
                if let Some(m) = self.check(r) {
                    self.open_series(m.id);
                }
            }
            Go::Search(words) => {
                self.go_tab(1);
                self.hb().set_explore_tab(0);
                self.find(&words);
            }
        }
    }
}

/// The colour a cover is remembered by: what is vivid counts more than what is grey. None for a grey one.
pub fn colour_of(cover: &Image) -> Option<slint::Color> {
    let p = cover.to_rgba8()?;
    let (mut sum, mut all) = ([0f32; 3], 0f32);
    for c in p.as_slice().iter().step_by(7).filter(|c| c.a > 200) {
        let (high, low) = (c.r.max(c.g).max(c.b) as f32, c.r.min(c.g).min(c.b) as f32);
        let weight = (high - low) / 255.0 * (high / 255.0);
        for (s, v) in sum.iter_mut().zip([c.r, c.g, c.b]) {
            *s += v as f32 * weight;
        }
        all += weight;
    }
    (all > 1.0).then(|| slint::Color::from_rgb_u8((sum[0] / all) as u8, (sum[1] / all) as u8, (sum[2] / all) as u8))
}

/// How long ago something was read, for the cards of "Continue".
pub fn when(at: i64, anime: bool) -> String {
    if at <= 0 { String::new() } else { format!("{} {}", if anime { "Watched" } else { "Read" }, ago(at)) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rows_of_the_library() {
        let now = 100 * DAY;
        let m = |id, last_read, unread| Manga { id, last_read, unread, ..Default::default() };
        let all = vec![m(1, now - LEFT - 1, 3), m(2, now - LEFT + 1, 3), m(3, 0, 3), m(4, now - 90 * DAY, 1), m(5, now - 80 * DAY, 0)];
        assert_eq!(unfinished(&all, now).iter().map(|m| m.id).collect::<Vec<_>>(), [1, 4]);
        assert!(of_the_day(&all, 7).is_empty());
        let many: Vec<Manga> = (0..40).map(|i| m(i, 0, 0)).collect();
        let pick = |day| of_the_day(&many, day).iter().map(|m| m.id).collect::<Vec<_>>();
        assert_eq!((pick(7).len(), pick(7) == pick(7), pick(7) == pick(8)), (12, true, false));
    }

    #[test]
    fn orders_of_a_source() {
        let o = orders(&json!([{"kind": "text", "name": "Author"}, {"kind": "sort", "name": "Order", "values": ["Title", " Views "]}, {"kind": "sort", "name": "Second", "values": ["x"]}]));
        assert_eq!((o.at, o.name.as_str(), o.values.clone()), (1, "Order", vec!["Title".to_string(), "Views".into()]));
        assert_eq!(request("sort:0", &o).1["filters"], json!([{"at": [1], "name": "Order", "value": 1}]));
        assert_eq!(request("sort:1", &o).1["filters"][0]["value"], 2);
        assert_eq!([request("popular", &o).0, request("latest", &o).0, request("sort:1", &o).0], ["popular", "latest", "search"]);
        // An order the source no longer has.
        assert_eq!((request("sort:9", &o).0, request("sort:0", &orders(&Value::Null)).0), ("popular", "popular"));
    }

    #[test]
    fn colour_of_a_cover() {
        let paint = |f: fn(usize) -> [u8; 4]| {
            let mut p = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::new(30, 30);
            p.make_mut_slice().iter_mut().enumerate().for_each(|(i, c)| *c = f(i).into());
            Image::from_rgba8(p)
        };
        assert!(colour_of(&paint(|_| [120, 120, 120, 255])).is_none() && colour_of(&paint(|_| [255, 0, 0, 0])).is_none() && colour_of(&Image::default()).is_none());
        let c = colour_of(&paint(|i| if i % 2 == 0 { [200, 20, 20, 255] } else { [90, 90, 90, 255] })).unwrap();
        assert!(c.red() > 180 && c.green() < 40, "{c:?}");
    }
}
