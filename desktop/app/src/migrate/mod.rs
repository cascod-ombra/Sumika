//! Moving series to another source: one from its page, or many together from the library. Everything is looked for
//! first, and shown; a series is moved only after its new chapters have arrived, all of it or nothing.

pub mod rules;

use crate::app::{App, post, with};
use crate::db::{Manga, Source};
use crate::find::Find;
use crate::host::{Cancel, ExtFile, Host, friendly, is_cancelled};
use crate::{Backend, MigrateUi, MoveRow, MoveSource};
use rules::{Carry, EMPTY, Hit, best, close, count, words};
use serde_json::{Value, json};
use slint::{ComponentHandle, Model, ModelRc, VecModel};
use std::collections::{HashMap, HashSet, VecDeque};
use std::rc::Rc;
use std::sync::Arc;

/// Requests at the same time while looking for many series: fast enough, and gentle with the sites.
const TOGETHER: usize = 3;
/// A source that fails this many times in a row is not asked again.
const TIRED: u32 = 3;

const SERIES: i32 = 1;
const SOURCES: i32 = 2;
const MATCHES: i32 = 3;
const RUNNING: i32 = 4;
const DONE: i32 = 5;

/// A series that could be moved.
struct One {
    manga: Manga,
    on: bool,
    missing: bool,
    /// How many chapters it has now.
    has: usize,
    /// Sources that have not answered yet.
    left: usize,
    silent: usize,
    hits: Vec<Hit>,
    pick: Option<usize>,
}

#[derive(Default)]
struct Bulk {
    anime: bool,
    step: i32,
    all: Vec<One>,
    sources: Vec<(Source, ExtFile)>,
    /// Those to look in, as places in `sources`.
    order: Vec<usize>,
    /// The first source that has it, instead of the one with the most chapters.
    first: bool,
    /// What is left to look for: a series, and a place in `order`.
    tasks: VecDeque<(usize, usize)>,
    running: usize,
    failing: HashMap<usize, u32>,
    editing: Option<usize>,
    queue: VecDeque<usize>,
    total: usize,
    carry: Carry,
    moved: usize,
    failed: Vec<(String, String)>,
}

#[derive(Default)]
pub struct Moves {
    pub find: Find,
    from: Option<Manga>,
    /// What was picked for it.
    picked: Option<(Source, Value)>,
    bulk: Option<Bulk>,
    rows: Rc<VecModel<MoveRow>>,
    cancel: Cancel,
    /// Changes when what is on its way is no longer wanted.
    turn: u64,
}

fn many(n: usize, anime: bool) -> String {
    format!("{n} {}{}", if anime { "episode" } else { "chapter" }, if n == 1 { "" } else { "s" })
}

fn ask(host: &Host, ext: &ExtFile, source: &str, cmd: &'static str, mut what: Value, cancel: &Cancel) -> Result<Value, String> {
    what["source"] = source.into();
    #[cfg(feature = "testkit")]
    if let Some(got) = crate::testkit::pretend(cmd, &what, None) {
        return got;
    }
    host.ask(ext, source, cmd, what, cancel)
}

fn asked(item: &Value) -> Value {
    json!({ "url": item["url"], "title": item["title"], "thumbnail": item["thumbnail"], "memo": if item["memo"].is_object() { item["memo"].clone() } else { json!({}) } })
}

/// Looks for a series in one source: the closest titles, and how many chapters each has.
fn look(host: &Host, ext: &ExtFile, source: &str, place: usize, title: &str, cancel: &Cancel) -> Result<Vec<Hit>, String> {
    let got = ask(host, ext, source, "search", json!({ "page": 1, "query": words(title) }), cancel)?;
    let mut seen = HashSet::new();
    let items: Vec<&Value> = got["items"].as_array().into_iter().flatten().filter(|i| i["url"].as_str().is_some_and(|u| !u.is_empty() && seen.insert(u))).collect();
    let titles: Vec<String> = items.iter().map(|i| i["title"].as_str().unwrap_or_default().trim().to_string()).collect();
    let (mut hits, mut wrong) = (Vec::new(), None);
    for (i, likeness) in close(title, &titles) {
        match ask(host, ext, source, "manga", asked(items[i]), cancel) {
            Ok(v) => {
                let number = |c: &Value| c["number"].as_f64().filter(|n| *n >= 0.0).unwrap_or_else(|| rules::number(c["name"].as_str().unwrap_or_default()));
                let numbers: Vec<f64> = v["chapters"].as_array().into_iter().flatten().map(number).collect();
                hits.push(Hit { source: place, item: items[i].clone(), title: titles[i].clone(), likeness, count: count(&numbers) });
            }
            Err(e) if is_cancelled(&e) => return Err(e),
            Err(e) => wrong = Some(e),
        }
    }
    match wrong {
        Some(e) if hits.is_empty() => Err(e),
        _ => Ok(hits),
    }
}

impl App {
    fn m(&self) -> MigrateUi<'_> {
        self.ui.global::<MigrateUi>()
    }

    pub fn begin_moves(&mut self) {
        let m = self.m();
        m.set_found(ModelRc::from(self.moves.find.rows.clone()));
        m.set_rows(ModelRc::from(self.moves.rows.clone()));
        m.on_one(|| with(App::move_one));
        m.on_many(|| with(App::move_many));
        m.on_search(|t| with(move |a| a.search_target(&t)));
        m.on_open(|row, i| with(move |a| a.pick_result(row as usize, i as usize)));
        m.on_start(|| with(App::start_move));
        m.on_cancel(|| with(App::drop_target));
        m.on_toggle(|id| with(move |a| a.toggle_move(id as usize)));
        m.on_toggle_source(|i| with(move |a| a.toggle_target(i as usize)));
        m.on_pick_first(|first| {
            with(move |a| {
                if let Some(b) = &mut a.moves.bulk {
                    b.first = first;
                }
                a.show_moves();
            })
        });
        m.on_edit(|id| with(move |a| a.edit_match(Some(id as usize))));
        m.on_choose(|i| with(move |a| a.choose_match(i)));
        m.on_next(|| with(App::moves_next));
        m.on_stop(|| with(App::stop_moves));
    }

    /// Where a series can go: every other source shown in Explore. A series of the other kind (they open from
    /// Downloads) has no languages chosen on screen: all of its sources.
    fn targets(&self, anime: bool, except: &str) -> Vec<Source> {
        let all = if anime == self.anime { self.shown_sources() } else { self.sources.iter().filter(|s| s.anime == anime).cloned().collect() };
        all.into_iter().filter(|s| s.id != except && self.asks(&s.id).is_some()).collect()
    }

    fn new_carry(&self) {
        let (m, c) = (self.m(), Carry::default());
        m.set_progress(c.progress);
        m.set_categories(c.categories);
        m.set_keep(c.keep);
    }

    fn carry(&self) -> Carry {
        let m = self.m();
        Carry { progress: m.get_progress(), categories: m.get_categories(), keep: m.get_keep() }
    }

    fn forget_moves(&mut self) {
        self.moves.cancel.cancel();
        self.moves.cancel = Cancel::default();
        self.moves.turn += 1;
    }

    /// Out of sight. What is being looked for is dropped; many series being moved go on, and are there coming back.
    pub fn hide_moves(&mut self) {
        let b = self.ui.global::<Backend>();
        if b.get_moving() == 0 {
            return;
        }
        b.set_moving(0);
        if self.moves.bulk.as_ref().is_some_and(|b| b.step == RUNNING) {
            return;
        }
        self.forget_moves();
        (self.moves.from, self.moves.picked, self.moves.bulk) = (None, None, None);
        self.start_find(true, "", Vec::new());
        self.moves.rows.set_vec(Vec::new());
        self.m().set_asking(false);
        self.m().set_busy(false);
        self.m().set_sources(ModelRc::default());
        self.m().set_choices(ModelRc::default());
    }

    pub fn moves_back(&mut self) {
        if self.m().get_asking() {
            return self.drop_target();
        }
        let Some(b) = &mut self.moves.bulk else { return self.hide_moves() };
        match b.step {
            _ if b.editing.is_some() => return self.edit_match(None),
            SOURCES => b.step = SERIES,
            MATCHES => {
                b.step = SOURCES;
                b.tasks.clear();
                b.running = 0;
                self.forget_moves();
            }
            _ => return self.hide_moves(),
        }
        self.show_moves();
    }

    // One series

    fn move_one(&mut self) {
        let Some(m) = self.series_id().and_then(|id| self.db.manga(id).ok().flatten()) else { return };
        if self.moves.bulk.as_ref().is_some_and(|b| b.step == RUNNING) {
            return self.toast("Wait until the other series have been moved.");
        }
        self.moves.bulk = None;
        self.forget_moves();
        self.new_carry();
        let ui = self.m();
        let here = self.sources.iter().any(|s| s.id == m.source);
        ui.set_from(if here { format!("From {}", self.source_name(&m.source)) } else { "Its extension is not installed".into() }.into());
        ui.set_words(words(&m.title).into());
        ui.set_anime(m.anime);
        ui.set_asking(false);
        let title = words(&m.title).to_string();
        self.moves.from = Some(m);
        self.ui.global::<Backend>().set_moving(1);
        self.search_target(&title);
    }

    fn search_target(&mut self, text: &str) {
        let Some((anime, source)) = self.moves.from.as_ref().map(|m| (m.anime, m.source.clone())) else { return };
        let sources = self.targets(anime, &source);
        self.m().set_none(sources.is_empty());
        if !text.trim().is_empty() {
            self.start_find(true, text.trim(), sources);
        }
    }

    fn pick_result(&mut self, row: usize, i: usize) {
        if self.moves.from.is_none() {
            return;
        }
        let Some((source, item)) = self.moves.find.result(row, i) else { return };
        let ui = self.m();
        ui.set_target(item["title"].as_str().unwrap_or_default().into());
        ui.set_target_source(format!("{} · {}", source.name, crate::app::lang_name(&source.lang)).into());
        ui.set_error("".into());
        ui.set_busy(false);
        ui.set_asking(true);
        self.moves.picked = Some((source, item));
    }

    /// Nothing has changed until the new source has answered: until then it can be left.
    fn drop_target(&mut self) {
        self.forget_moves();
        self.moves.picked = None;
        self.m().set_asking(false);
        self.m().set_busy(false);
    }

    fn start_move(&mut self) {
        if self.m().get_busy() {
            return;
        }
        let (Some(from), Some((source, item))) = (self.moves.from.clone(), self.moves.picked.clone()) else { return };
        self.m().set_busy(true);
        self.m().set_error("".into());
        let carry = self.carry();
        self.fetch_target(source, item, move |a, source, got| {
            let got = got.and_then(|(to, v)| a.move_to(&from, to, &v, carry));
            a.m().set_busy(false);
            match got {
                Ok(to) => {
                    a.hide_moves();
                    a.open_series(to);
                    a.toast(&format!("Moved to {}", source.name));
                }
                Err(e) if e == EMPTY => {
                    let text = format!("This series has nothing to read or watch on {}, so nothing was moved. Pick another result or source.", source.name);
                    a.m().set_error(text.into());
                }
                Err(e) => a.m().set_error(friendly(&e).into()),
            }
        });
    }

    /// Asks a source for the series picked there. Its page here is made only when the answer comes.
    fn fetch_target(&mut self, source: Source, item: Value, then: impl FnOnce(&mut App, Source, Result<(i64, Value), String>) + Send + 'static) {
        let Some(ext) = self.asks(&source.id) else { return then(self, source, Err("NO_SOURCE".into())) };
        let (host, cancel, turn): (Arc<Host>, _, _) = (self.host.clone(), self.moves.cancel.clone(), self.moves.turn);
        self.net.run(move || {
            let got = ask(&host, &ext, &source.id, "manga", asked(&item), &cancel);
            post(move |a| {
                if turn != a.moves.turn {
                    return;
                }
                let got = got.and_then(|v| {
                    let made = a.db.open_manga(&source.id, source.anime, &item);
                    made.map(|m| (m.id, v)).map_err(|e| format!("Your library could not be saved: {e}"))
                });
                then(a, source, got);
            });
        });
    }

    fn move_to(&mut self, from: &Manga, to: i64, v: &Value, carry: Carry) -> Result<i64, String> {
        // What is read meanwhile would be written to the series that leaves, or over what the other one receives.
        let open = |id: i64| id == from.id || id == to;
        if self.reader.as_ref().is_some_and(|r| open(r.manga.id)) || self.player.as_ref().is_some_and(|p| open(p.manga.id)) {
            let on_tv = self.player.is_some() && !self.on_screen();
            return Err(if on_tv { "It is playing on the TV. Stop it, then move it again." } else { "It was open. Close it, then move it again." }.into());
        }
        if self.ui.global::<crate::BackupUi>().get_busy() {
            return Err("A backup was being made or restored. Move it again when it is done.".into());
        }
        // Chapters known from another time stay when the answer is empty: they do not say that the source has them.
        if v["chapters"].as_array().is_none_or(|c| c.is_empty()) && self.db.any_chapter(from.id) {
            return Err(EMPTY.into());
        }
        self.store_series(to, v)?;
        self.db.move_series(from.id, to, carry)?;
        // The account may be further on than the old source was.
        if carry.progress {
            let r = crate::tracking::store::reached(self.db.raw(), to, -1);
            self.check(r);
        }
        if !carry.keep {
            self.show_kept(from, false);
        }
        if let Ok(Some(m)) = self.db.manga(to) {
            self.show_kept(&m, true);
        }
        self.track_finished(to);
        // Its page, if it is on screen, must not go on with the one that left.
        if !carry.keep && self.series_id() == Some(from.id) {
            self.open_series(to);
        }
        self.load_library();
        Ok(to)
    }

    // Many together

    fn move_many(&mut self) {
        let anime = self.anime;
        if self.moves.bulk.is_none() {
            let installed = |m: &Manga| self.ext_of(&m.source).is_some();
            let mut all: Vec<One> = self
                .library
                .iter()
                .filter(|m| m.anime == anime)
                .map(|m| {
                    // Series left without their extension are the usual reason to move: they start chosen.
                    let missing = !installed(m);
                    One { manga: m.clone(), on: missing, missing, has: 0, left: 0, silent: 0, hits: Vec::new(), pick: None }
                })
                .collect();
            // By source, those without it first; by title inside each, as the library gives them.
            all.sort_by_cached_key(|o| (!o.missing, self.source_name(&o.manga.source).to_lowercase(), o.manga.source.clone()));
            let sources = self.targets(anime, "").into_iter().filter_map(|s| Some((s.clone(), self.asks(&s.id)?))).collect();
            self.forget_moves();
            self.new_carry();
            self.moves.bulk = Some(Bulk { anime, step: SERIES, all, sources, ..Default::default() });
        }
        self.ui.global::<Backend>().set_moving(2);
        self.show_moves();
    }

    /// A series, or all those of a source, by its row.
    fn toggle_move(&mut self, id: usize) {
        let Some(b) = self.moves.bulk.as_mut().filter(|b| b.step == SERIES) else { return };
        // The rows are: for each source its name, then its series.
        let mut row = 0;
        let mut at = 0;
        while at < b.all.len() {
            let source = b.all[at].manga.source.clone();
            let n = b.all[at..].iter().take_while(|o| o.manga.source == source).count();
            if id == row {
                let on = !b.all[at..at + n].iter().all(|o| o.on);
                b.all[at..at + n].iter_mut().for_each(|o| o.on = on);
                break;
            }
            if id <= row + n {
                let o = &mut b.all[at + id - row - 1];
                o.on = !o.on;
                break;
            }
            (row, at) = (row + n + 1, at + n);
        }
        self.show_moves();
    }

    fn toggle_target(&mut self, i: usize) {
        let Some(b) = self.moves.bulk.as_mut().filter(|b| b.step == SOURCES && i < b.sources.len()) else { return };
        match b.order.iter().position(|o| *o == i) {
            Some(at) => drop(b.order.remove(at)),
            None => b.order.push(i),
        }
        self.show_moves();
    }

    fn moves_next(&mut self) {
        let Some(b) = &mut self.moves.bulk else { return };
        match b.step {
            SERIES if b.all.iter().any(|o| o.on) => b.step = SOURCES,
            SOURCES if !b.order.is_empty() => return self.look_for_all(),
            MATCHES if b.all.iter().all(|o| o.left == 0) => {
                b.queue = (0..b.all.len()).filter(|i| b.all[*i].on && b.all[*i].pick.is_some()).collect();
                if b.queue.is_empty() {
                    return;
                }
                (b.total, b.step, b.moved) = (b.queue.len(), RUNNING, 0);
                b.failed.clear();
                b.carry = Carry::default();
                let carry = self.carry();
                if let Some(b) = &mut self.moves.bulk {
                    b.carry = carry;
                }
                return self.move_next();
            }
            DONE => return self.hide_moves(),
            _ => return,
        }
        self.show_moves();
    }

    fn look_for_all(&mut self) {
        self.forget_moves();
        let db = &self.db;
        let Some(b) = &mut self.moves.bulk else { return };
        (b.step, b.running, b.editing) = (MATCHES, 0, None);
        b.failing.clear();
        b.tasks.clear();
        for (i, o) in b.all.iter_mut().enumerate() {
            (o.silent, o.pick, o.left) = (0, None, 0);
            o.hits.clear();
            if !o.on {
                continue;
            }
            // Never the source it is already on.
            let places: Vec<usize> = (0..b.order.len()).filter(|p| b.sources[b.order[*p]].0.id != o.manga.source).collect();
            o.left = places.len();
            o.has = db.listed(o.manga.id);
            b.tasks.extend(places.into_iter().take(if b.first { 1 } else { usize::MAX }).map(|p| (i, p)));
        }
        self.go_on_looking();
    }

    fn go_on_looking(&mut self) {
        let (host, cancel, turn) = (self.host.clone(), self.moves.cancel.clone(), self.moves.turn);
        let mut given_up = Vec::new();
        if let Some(b) = &mut self.moves.bulk {
            while b.running < TOGETHER {
                let Some((i, place)) = b.tasks.pop_front() else { break };
                if b.failing.get(&place).is_some_and(|n| *n >= TIRED) {
                    given_up.push((i, place));
                    continue;
                }
                b.running += 1;
                let ((source, ext), title) = (b.sources[b.order[place]].clone(), b.all[i].manga.title.clone());
                let (host, cancel) = (host.clone(), cancel.clone());
                self.net.run(move || {
                    let got = look(&host, &ext, &source.id, place, &title, &cancel);
                    post(move |a| {
                        if turn != a.moves.turn {
                            return;
                        }
                        if let Some(b) = &mut a.moves.bulk {
                            b.running -= 1;
                            let bad = b.failing.entry(place).or_default();
                            *bad = if got.is_err() { *bad + 1 } else { 0 };
                        }
                        a.looked(i, place, got);
                        a.go_on_looking();
                    });
                });
            }
        }
        if given_up.is_empty() {
            return self.show_moves();
        }
        for (i, place) in given_up {
            self.looked(i, place, Err(String::new()));
        }
        self.go_on_looking();
    }

    fn looked(&mut self, i: usize, place: usize, got: Result<Vec<Hit>, String>) {
        let Some(b) = &mut self.moves.bulk else { return };
        let o = &mut b.all[i];
        o.left -= 1;
        match got {
            Ok(hits) => o.hits.extend(hits),
            Err(_) => o.silent += 1,
        }
        if b.first && o.left > 0 {
            if best(&o.hits, true).is_some() {
                o.left = 0;
            } else if let Some(next) = (place + 1..b.order.len()).find(|p| b.sources[b.order[*p]].0.id != o.manga.source) {
                b.tasks.push_front((i, next));
            }
        }
        if o.left == 0 {
            o.pick = best(&o.hits, b.first);
        }
    }

    fn edit_match(&mut self, id: Option<usize>) {
        if let Some(b) = self.moves.bulk.as_mut().filter(|b| b.step == MATCHES) {
            b.editing = id.filter(|i| b.all.get(*i).is_some_and(|o| o.left == 0 && !o.hits.is_empty()));
        }
        self.show_moves();
    }

    /// Below zero: it stays where it is.
    fn choose_match(&mut self, i: i32) {
        if let Some(b) = &mut self.moves.bulk
            && let Some(o) = b.editing.take().and_then(|e| b.all.get_mut(e))
        {
            o.pick = usize::try_from(i).ok().filter(|i| o.hits.get(*i).is_some_and(|h| h.count > 0));
        }
        self.show_moves();
    }

    fn move_next(&mut self) {
        let Some(b) = &mut self.moves.bulk else { return };
        let Some(i) = b.queue.pop_front() else {
            b.step = DONE;
            let (moved, failed) = (b.moved, b.failed.len());
            if self.ui.global::<Backend>().get_moving() != 2 {
                let left = if failed > 0 { format!(", {failed} could not be migrated") } else { String::new() };
                self.toast(&format!("{moved} series migrated{left}"));
                if failed == 0 {
                    self.moves.bulk = None;
                }
            }
            return self.show_moves();
        };
        let (o, carry) = (&b.all[i], b.carry);
        let Some(hit) = o.pick.and_then(|p| o.hits.get(p)).cloned() else { return self.move_next() };
        let (from, source) = (o.manga.clone(), b.sources[b.order[hit.source]].0.clone());
        self.show_moves();
        self.fetch_target(source, hit.item, move |a, _, got| {
            let got = got.and_then(|(to, v)| a.move_to(&from, to, &v, carry));
            if let Some(b) = &mut a.moves.bulk {
                match got {
                    Ok(_) => b.moved += 1,
                    Err(e) => {
                        let why = if e == EMPTY { "The chosen result has nothing to read or watch, so nothing was moved.".into() } else { friendly(&e) };
                        b.failed.push((from.title, why));
                    }
                }
            }
            a.move_next();
        });
    }

    /// After the one being moved now.
    fn stop_moves(&mut self) {
        if let Some(b) = &mut self.moves.bulk {
            b.queue.clear();
        }
        self.show_moves();
    }

    fn show_moves(&mut self) {
        let Some(b) = &self.moves.bulk else { return };
        if self.ui.global::<Backend>().get_moving() != 2 {
            return;
        }
        let ui = self.m();
        ui.set_step(b.step);
        ui.set_anime(b.anime);
        ui.set_first(b.first);
        let chosen = b.all.iter().filter(|o| o.on).count();
        let ready = b.all.iter().filter(|o| o.on && o.pick.is_some()).count();
        let row = |id: usize, title: &str, note: String| MoveRow { id: id as i32, title: title.into(), note: note.into(), can: true, ..Default::default() };
        let (mut rows, mut choices) = (Vec::new(), Vec::new());
        let (mut next, mut can) = (String::new(), true);
        match b.step {
            SERIES => {
                let mut at = 0;
                while at < b.all.len() {
                    let source = &b.all[at].manga.source;
                    let group: Vec<&One> = b.all[at..].iter().take_while(|o| o.manga.source == *source).collect();
                    // Two sources of one extension often differ only by their language.
                    let lang = self.sources.iter().find(|s| s.id == *source).map_or(String::new(), |s| format!("{} · ", crate::app::lang_name(&s.lang)));
                    let mut head = row(rows.len(), &self.source_name(source), format!("{lang}{} series", group.len()));
                    (head.head, head.on) = (true, group.iter().all(|o| o.on));
                    rows.push(head);
                    for o in &group {
                        rows.push(MoveRow { on: o.on, ..row(rows.len(), &o.manga.title, String::new()) });
                    }
                    at += group.len();
                }
                (next, can) = (format!("Next · {chosen} series"), chosen > 0);
            }
            SOURCES => {
                let list: Vec<MoveSource> = b
                    .sources
                    .iter()
                    .enumerate()
                    .map(|(i, (s, _))| {
                        let (icon, has_icon) = self.icon(&s.pkg);
                        let place = b.order.iter().position(|o| *o == i).map_or(0, |p| p as i32 + 1);
                        MoveSource { pkg: s.pkg.as_str().into(), name: s.name.as_str().into(), info: crate::app::lang_name(&s.lang).into(), icon, has_icon, place }
                    })
                    .collect();
                ui.set_none(list.is_empty());
                ui.set_sources(ModelRc::new(VecModel::from(list)));
                (next, can) = ("Find the series".into(), !b.order.is_empty());
            }
            MATCHES => {
                let name = |h: &Hit| b.sources[b.order[h.source]].0.name.as_str();
                for (i, o) in b.all.iter().enumerate().filter(|(_, o)| o.on) {
                    let mut line = match o.pick.and_then(|p| o.hits.get(p)) {
                        _ if o.left > 0 => "Searching…".into(),
                        // Far fewer is often another series with the same title.
                        Some(h) if h.count < o.has => format!("{} · {} · {}, fewer than the {} you have now", name(h), h.title, many(h.count, b.anime), o.has),
                        Some(h) => format!("{} · {} · {}", name(h), h.title, many(h.count, b.anime)),
                        None if o.hits.is_empty() => "Not found on the chosen sources".into(),
                        None if o.hits.iter().all(|h| h.count == 0) => "Found, but with nothing to read or watch".into(),
                        None => "Left where it is".to_string(),
                    };
                    if o.left == 0 && o.silent > 0 {
                        line += &format!(" · {} {} not answer", o.silent, if o.silent == 1 { "source did" } else { "sources did" });
                    }
                    rows.push(MoveRow { on: o.pick.is_some(), bad: o.left == 0 && o.pick.is_none(), can: o.left == 0 && !o.hits.is_empty(), ..row(i, &o.manga.title, line) });
                }
                if let Some(o) = b.editing.and_then(|e| b.all.get(e)) {
                    let mut order: Vec<usize> = (0..o.hits.len()).collect();
                    order.sort_by_key(|i| std::cmp::Reverse(o.hits[*i].count));
                    for i in order {
                        let h = &o.hits[i];
                        choices.push(MoveRow { on: o.pick == Some(i), can: h.count > 0, ..row(i, &format!("{} · {}", name(h), many(h.count, b.anime)), format!("{} · {}", h.title, crate::app::lang_name(&b.sources[b.order[h.source]].0.lang))) });
                    }
                    choices.push(MoveRow { id: -1, on: o.pick.is_none(), ..row(0, "Don't migrate", String::new()) });
                    ui.set_target(o.manga.title.as_str().into());
                }
                let done = b.all.iter().filter(|o| o.on && o.left == 0).count();
                (next, can) = if done < chosen { (format!("Searching… {done} of {chosen}"), false) } else { (format!("Migrate {ready} series"), ready > 0) };
            }
            _ => {
                rows.extend(b.failed.iter().enumerate().map(|(i, (t, e))| row(i, t, e.clone())));
                let done = b.moved + b.failed.len();
                ui.set_part(done as f32 / b.total.max(1) as f32);
                ui.set_result(if b.step == DONE { format!("{} series migrated", b.moved) } else { format!("Migrating… {done} of {}", b.total) }.into());
                ui.set_result_bad(if b.failed.is_empty() { String::new() } else { format!("{} could not be migrated", b.failed.len()) }.into());
                ui.set_stopping(b.step == RUNNING && b.queue.is_empty() && done + 1 < b.total);
                if b.step == DONE {
                    next = "Close".into();
                }
            }
        }
        ui.set_editing(!choices.is_empty());
        ui.set_choices(ModelRc::new(VecModel::from(choices)));
        ui.set_next_text(next.into());
        ui.set_next_can(can);
        // Only what changed: the list stays where it was scrolled.
        let model = &self.moves.rows;
        if model.row_count() != rows.len() {
            return model.set_vec(rows);
        }
        for (i, r) in rows.into_iter().enumerate().filter(|(i, r)| model.row_data(*i).as_ref() != Some(r)) {
            model.set_row_data(i, r);
        }
    }
}

#[cfg(feature = "testkit")]
pub fn testkit(ui: &crate::AppWindow, cmd: &str, rest: &str) -> Option<String> {
    let g = ui.global::<MigrateUi>();
    let n: Vec<i32> = rest.split(' ').filter_map(|v| v.parse().ok()).collect();
    let at = |i: usize| n.get(i).copied().unwrap_or(0);
    match cmd {
        "move-one" => g.invoke_one(),
        "move-many" => g.invoke_many(),
        "move-search" => g.invoke_search(rest.into()),
        "move-open" => g.invoke_open(at(0), at(1)),
        "move-carry" => {
            g.set_progress(at(0) == 1);
            g.set_categories(at(1) == 1);
            g.set_keep(at(2) == 1);
        }
        "move-start" => g.invoke_start(),
        "move-toggle" => g.invoke_toggle(at(0)),
        "move-source" => g.invoke_toggle_source(at(0)),
        "move-first" => g.invoke_pick_first(at(0) == 1),
        "move-edit" => g.invoke_edit(at(0)),
        "move-choose" => g.invoke_choose(at(0)),
        "move-next" => g.invoke_next(),
        "move-stop" => g.invoke_stop(),
        _ => return None,
    }
    Some("ok".into())
}

#[cfg(feature = "testkit")]
pub fn state(ui: &crate::AppWindow) -> Value {
    let g = ui.global::<MigrateUi>();
    let rows = |m: ModelRc<MoveRow>| m.iter().map(|r| json!([r.id, r.title.as_str(), r.note.as_str(), r.on, r.head, r.bad, r.can])).collect::<Vec<_>>();
    json!({
        "page": ui.global::<Backend>().get_moving(), "step": g.get_step(), "asking": g.get_asking(), "busy": g.get_busy(), "error": g.get_error().as_str(),
        "from": g.get_from().as_str(), "target": [g.get_target().as_str(), g.get_target_source().as_str()], "none": g.get_none(),
        "found": g.get_found().iter().map(|r| json!([r.name.as_str(), r.note.as_str(), r.busy, r.cards.iter().map(|c| c.title.to_string()).collect::<Vec<_>>()])).collect::<Vec<_>>(),
        "rows": rows(g.get_rows()), "choices": rows(g.get_choices()), "editing": g.get_editing(),
        "sources": g.get_sources().iter().map(|s| json!([s.name.as_str(), s.place])).collect::<Vec<_>>(),
        "next": [g.get_next_text().as_str(), &g.get_next_can().to_string()], "result": [g.get_result().as_str(), g.get_result_bad().as_str()],
    })
}
