//! The same words asked to every source at once, and the sources kept at the top.

use crate::app::{App, post, with};
use crate::db::Source;
use crate::grid::{Entry, card, want};
use crate::host::{Cancel, ExtFile, friendly, is_cancelled};
use crate::{Backend, Card, FindRow};
use serde_json::{Value, json};
use slint::{ComponentHandle, Image, Model, ModelRc, VecModel};
use std::collections::HashSet;
use std::rc::Rc;

/// Sources asked at the same time.
const TOGETHER: usize = 4;
/// Titles shown for each: the rest is in the source, one click away.
const SHOWN: usize = 10;

#[derive(Default)]
pub struct Find {
    pub query: String,
    found: Vec<Found>,
    rows: Rc<VecModel<FindRow>>,
    next: usize,
    running: usize,
    cancel: Cancel,
    turn: u64,
}

struct Found {
    source: Source,
    ext: ExtFile,
    items: Vec<Value>,
    cards: Rc<VecModel<Card>>,
}

impl App {
    pub fn begin_find(&mut self) {
        let b = self.ui.global::<Backend>();
        b.set_find_rows(ModelRc::from(self.find.rows.clone()));
        b.on_find(|t| with(move |a| a.find(&t)));
        b.on_find_open(|row, i| with(move |a| a.open_found(row as usize, i as usize)));
        b.on_find_more(|row| {
            with(move |a| {
                let Some(id) = a.find.found.get(row as usize).map(|f| f.source.id.clone()) else { return };
                let words = a.find.query.clone();
                a.open_source_with(&id, &words);
            })
        });
        b.on_pin_source(|id| with(move |a| a.pin(&id)));
    }

    /// Those chosen as favourites, in no order.
    pub fn pinned(&self) -> HashSet<String> {
        self.db.get("pinned").and_then(|v| serde_json::from_str(&v).ok()).unwrap_or_default()
    }

    fn pin(&mut self, id: &str) {
        let mut all = self.pinned();
        if !all.remove(id) {
            all.insert(id.into());
        }
        let r = self.db.set("pinned", &json!(all).to_string());
        self.check(r);
        self.show_sources();
    }

    /// Asks everyone, favourites first. No words: back to the list of sources.
    pub fn find(&mut self, words: &str) {
        let words = words.trim();
        self.find.cancel.cancel();
        self.find.turn += 1;
        (self.find.cancel, self.find.next, self.find.running) = (Cancel::default(), 0, 0);
        self.find.query = words.into();
        self.find.found.clear();
        self.find.rows.set_vec(Vec::new());
        self.ui.global::<Backend>().set_find_words(words.into());
        if words.is_empty() {
            return;
        }
        self.find.found = self
            .shown_sources()
            .into_iter()
            .filter_map(|s| Some(Found { ext: self.asks(&s.id)?, source: s, items: Vec::new(), cards: Default::default() }))
            .collect();
        let rows: Vec<FindRow> = self
            .find
            .found
            .iter()
            .map(|f| {
                let (icon, has_icon) = self.icon(&f.source.pkg);
                FindRow { pkg: f.source.pkg.as_str().into(), name: f.source.name.as_str().into(), info: crate::app::lang_name(&f.source.lang).into(), busy: true, note: "".into(), cards: ModelRc::from(f.cards.clone()), icon, has_icon }
            })
            .collect();
        self.find.rows.set_vec(rows);
        self.go_on_finding();
    }

    fn go_on_finding(&mut self) {
        while self.find.running < TOGETHER {
            let row = self.find.next;
            let Some(f) = self.find.found.get(row) else { return };
            let (ext, source) = (f.ext.clone(), f.source.id.clone());
            self.find.next += 1;
            self.find.running += 1;
            let (host, cancel, turn) = (self.host.clone(), self.find.cancel.clone(), self.find.turn);
            let ask = json!({ "page": 1, "query": self.find.query });
            self.net.run(move || {
                #[cfg(feature = "testkit")]
                if let Some(got) = crate::testkit::pretend("search", &json!({ "source": source }), None) {
                    return post(move |a| a.got_found(turn, row, got));
                }
                let got = host.ask(&ext, &source, "search", ask, &cancel);
                post(move |a| a.got_found(turn, row, got));
            });
        }
    }

    fn got_found(&mut self, turn: u64, row: usize, got: Result<Value, String>) {
        if turn != self.find.turn {
            return;
        }
        self.find.running -= 1;
        if let (Some(f), Some(mut r)) = (self.find.found.get_mut(row), self.find.rows.row_data(row)) {
            r.busy = false;
            match got {
                Ok(v) => {
                    let mut seen = HashSet::new();
                    let all = v["items"].as_array().into_iter().flatten();
                    f.items = all.filter(|i| i["url"].as_str().is_some_and(|u| !u.is_empty() && seen.insert(u))).take(SHOWN).cloned().collect();
                    let kept: HashSet<&str> = self.library.iter().filter(|m| m.source == f.source.id).map(|m| m.url.as_str()).collect();
                    let covers = self.covers.borrow();
                    let cards: Vec<Card> = f
                        .items
                        .iter()
                        .enumerate()
                        .map(|(i, v)| {
                            let s = |k: &str| v[k].as_str().unwrap_or_default().to_string();
                            let e = Entry { id: i as i32, title: s("title"), source: f.source.id.clone(), cover: s("thumbnail"), badge: String::new(), kept: kept.contains(s("url").as_str()) };
                            let ready = covers.get(&e.cover).map(|c| c.tile);
                            if ready.is_none() {
                                want(&e.source, &e.cover);
                            }
                            card(&e, ready)
                        })
                        .collect();
                    if cards.is_empty() {
                        r.note = "No results".into();
                    }
                    f.cards.set_vec(cards);
                }
                Err(e) if is_cancelled(&e) => {}
                Err(e) => r.note = friendly(&e).into(),
            }
            self.find.rows.set_row_data(row, r);
        }
        self.go_on_finding();
    }

    fn open_found(&mut self, row: usize, i: usize) {
        let Some((source, item)) = self.find.found.get(row).and_then(|f| Some((f.source.clone(), f.items.get(i)?.clone()))) else { return };
        let r = self.db.open_manga(&source.id, source.anime, &item);
        if let Some(m) = self.check(r) {
            self.open_series(m.id);
        }
    }

    /// The heart of a series that entered the library or left it.
    pub fn found_kept(&self, source: &str, url: &str, kept: bool) {
        for f in self.find.found.iter().filter(|f| f.source.id == source) {
            for i in (0..f.items.len()).filter(|i| f.items[*i]["url"].as_str() == Some(url)) {
                if let Some(mut c) = f.cards.row_data(i) {
                    c.kept = kept;
                    f.cards.set_row_data(i, c);
                }
            }
        }
    }

    pub fn found_cover(&self, url: &str, tile: &Image) {
        for f in &self.find.found {
            for i in (0..f.items.len()).filter(|i| f.items[*i]["thumbnail"].as_str() == Some(url)) {
                if let Some(mut c) = f.cards.row_data(i) {
                    (c.cover, c.ready) = (tile.clone(), true);
                    f.cards.set_row_data(i, c);
                }
            }
        }
    }
}
