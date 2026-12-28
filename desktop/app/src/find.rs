//! The same words asked to every source at once, and the sources kept at the top. Also for the series to move to.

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
    pub rows: Rc<VecModel<FindRow>>,
    running: usize,
    cancel: Cancel,
    turn: u64,
}

struct Found {
    source: Source,
    ext: ExtFile,
    asked: bool,
    items: Vec<Value>,
    cards: Rc<VecModel<Card>>,
}

impl Find {
    pub fn result(&self, row: usize, i: usize) -> Option<(Source, Value)> {
        let f = self.found.get(row)?;
        Some((f.source.clone(), f.items.get(i)?.clone()))
    }
}

/// Out with every language of the card if any was a favourite, in with the one on it if none was.
fn toggled(mut all: HashSet<String>, card: &[String], id: &str) -> HashSet<String> {
    let before = all.len();
    all.retain(|p| !card.contains(p));
    if all.len() == before {
        all.insert(id.into());
    }
    all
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
        // The heart of a card stands for all its languages: one press must be able to put it out.
        let card = self.ui.global::<Backend>().get_sources().iter().find(|s| s.languages.iter().any(|l| l.id == id));
        let ids: Vec<String> = card.map(|s| s.languages.iter().map(|l| l.id.to_string()).collect()).unwrap_or_else(|| vec![id.into()]);
        let all = toggled(self.pinned(), &ids, id);
        let r = self.db.set("pinned", &json!(all).to_string());
        self.check(r);
        self.show_sources();
    }

    /// Asks everyone, favourites first. No words: back to the list of sources.
    pub fn find(&mut self, words: &str) {
        let words = words.trim();
        self.ui.global::<Backend>().set_find_words(words.into());
        let sources = if words.is_empty() { Vec::new() } else { self.shown_sources() };
        self.start_find(false, words, sources);
    }

    /// The search of Explore, or the one for the series to move to.
    fn search(&mut self, moving: bool) -> &mut Find {
        if moving { &mut self.moves.find } else { &mut self.find }
    }

    pub fn start_find(&mut self, moving: bool, words: &str, sources: Vec<Source>) {
        let found = sources.into_iter().filter_map(|s| Some(Found { ext: self.asks(&s.id)?, source: s, asked: false, items: Vec::new(), cards: Default::default() })).collect();
        let find = self.search(moving);
        find.cancel.cancel();
        find.turn += 1;
        (find.cancel, find.running) = (Cancel::default(), 0);
        find.query = words.into();
        find.found = found;
        let rows: Vec<FindRow> = if moving { &self.moves.find } else { &self.find }
            .found
            .iter()
            .map(|f| {
                let (icon, has_icon) = self.icon(&f.source.pkg);
                FindRow { pkg: f.source.pkg.as_str().into(), name: f.source.name.as_str().into(), info: crate::app::lang_name(&f.source.lang).into(), busy: true, note: "".into(), cards: ModelRc::from(f.cards.clone()), icon, has_icon }
            })
            .collect();
        self.search(moving).rows.set_vec(rows);
        self.go_on_finding(moving);
    }

    fn go_on_finding(&mut self, moving: bool) {
        let host = self.host.clone();
        while self.search(moving).running < TOGETHER {
            let find = self.search(moving);
            let Some(row) = find.found.iter().position(|f| !f.asked) else { return };
            find.found[row].asked = true;
            let source = find.found[row].source.id.clone();
            // Its extension may have been updated since the search began.
            let now = self.asks(&source);
            let find = self.search(moving);
            let ext = now.unwrap_or_else(|| find.found[row].ext.clone());
            find.running += 1;
            let (host, cancel, turn) = (host.clone(), find.cancel.clone(), find.turn);
            let ask = json!({ "page": 1, "query": find.query });
            self.net.run(move || {
                #[cfg(feature = "testkit")]
                if let Some(got) = crate::testkit::pretend("search", &json!({ "source": source }), None) {
                    return post(move |a| a.got_found(moving, turn, row, got));
                }
                let got = host.ask(&ext, &source, "search", ask, &cancel);
                post(move |a| a.got_found(moving, turn, row, got));
            });
        }
    }

    /// Explore is left: who has not answered yet is asked again when it comes back.
    pub fn pause_find(&mut self) {
        let find = &mut self.find;
        if find.running == 0 {
            return;
        }
        find.cancel.cancel();
        find.turn += 1;
        (find.cancel, find.running) = (Cancel::default(), 0);
        for (f, r) in find.found.iter_mut().zip(find.rows.iter()) {
            f.asked = !r.busy;
        }
    }

    /// Only while its results are on screen: not under a series, a source, or the list of extensions.
    pub fn resume_find(&mut self) {
        let b = self.ui.global::<Backend>();
        if b.get_tab() != 1 || b.get_explore_tab() != 0 || b.get_catalog_open() || b.get_series_open() {
            return;
        }
        self.go_on_finding(false);
    }

    fn got_found(&mut self, moving: bool, turn: u64, row: usize, got: Result<Value, String>) {
        let find = if moving { &mut self.moves.find } else { &mut self.find };
        if turn != find.turn {
            return;
        }
        find.running -= 1;
        if let (Some(f), Some(mut r)) = (find.found.get_mut(row), find.rows.row_data(row)) {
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
                            let e = Entry { id: i as i32, title: s("title"), source: f.source.id.clone(), cover: s("thumbnail"), kept: kept.contains(s("url").as_str()), ..Default::default() };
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
            find.rows.set_row_data(row, r);
        }
        self.go_on_finding(moving);
    }

    fn open_found(&mut self, row: usize, i: usize) {
        let Some((source, item)) = self.find.result(row, i) else { return };
        let r = self.db.open_manga(&source.id, source.anime, &item);
        if let Some(m) = self.check(r) {
            self.open_series(m.id);
        }
    }

    /// The heart of a series that entered the library or left it.
    pub fn found_kept(&self, source: &str, url: &str, kept: bool) {
        for f in self.find.found.iter().chain(&self.moves.find.found).filter(|f| f.source.id == source) {
            for i in (0..f.items.len()).filter(|i| f.items[*i]["url"].as_str() == Some(url)) {
                if let Some(mut c) = f.cards.row_data(i) {
                    c.kept = kept;
                    f.cards.set_row_data(i, c);
                }
            }
        }
    }

    pub fn found_cover(&self, url: &str, tile: &Image) {
        for f in self.find.found.iter().chain(&self.moves.find.found) {
            for i in (0..f.items.len()).filter(|i| f.items[*i]["thumbnail"].as_str() == Some(url)) {
                if let Some(mut c) = f.cards.row_data(i) {
                    (c.cover, c.ready) = (tile.clone(), true);
                    f.cards.set_row_data(i, c);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_heart_goes_out_for_every_language() {
        let set = |v: &[&str]| v.iter().map(|s| s.to_string()).collect::<HashSet<_>>();
        let card = ["it".to_string(), "en".to_string()];
        assert_eq!(toggled(set(&["other"]), &card, "en"), set(&["other", "en"]));
        assert_eq!(toggled(set(&["other", "it"]), &card, "en"), set(&["other"]));
        assert_eq!(toggled(set(&["it", "en"]), &card, "en"), set(&[]));
    }
}
