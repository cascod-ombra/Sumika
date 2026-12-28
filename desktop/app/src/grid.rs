//! Covers in rows. The list asks only for the rows on screen, and only those exist.

use crate::app::post;
use crate::db::Manga;
use crate::{Card, GridRow};
use slint::{Image, Model, ModelNotify, ModelRc, ModelTracker, VecModel};
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, VecDeque};
use std::rc::Rc;

#[derive(Clone, Default)]
pub struct Entry {
    pub id: i32,
    pub title: String,
    pub source: String,
    pub cover: String,
    pub badge: String,
    pub progress: f32,
    pub kept: bool,
}

impl Entry {
    pub fn library(m: &Manga) -> Self {
        Self {
            id: m.id as i32, title: m.title.clone(), source: m.source.clone(), cover: m.cover.clone(),
            badge: if m.fresh > 0 { format!("{} new", m.fresh) } else { String::new() },
            progress: if m.total > 0 { (m.total - m.unread) as f32 / m.total as f32 } else { 0.0 },
            kept: false,
        }
    }
}

/// First letter of a title, for tiles without a picture.
pub fn letter(title: &str) -> String {
    title.chars().find(|c| c.is_alphanumeric()).map(|c| c.to_uppercase().collect()).unwrap_or_else(|| "?".into())
}

pub fn card(e: &Entry, cover: Option<Image>) -> Card {
    Card {
        id: e.id,
        title: e.title.as_str().into(),
        letter: letter(&e.title).into(),
        ready: cover.is_some(),
        cover: cover.unwrap_or_default(),
        badge: e.badge.as_str().into(),
        progress: e.progress,
        kept: e.kept,
    }
}

type Row = Rc<VecModel<Card>>;
/// Rows kept made: more than any screen shows, few enough to weigh little.
const ROWS: usize = 24;

pub struct GridModel {
    entries: RefCell<Vec<Entry>>,
    columns: Cell<usize>,
    made: RefCell<HashMap<usize, Row>>,
    order: RefCell<VecDeque<usize>>,
    covers: Rc<RefCell<Covers>>,
    notify: ModelNotify,
}

impl GridModel {
    pub fn new(covers: Rc<RefCell<Covers>>) -> Rc<GridModel> {
        Rc::new(GridModel {
            entries: Default::default(),
            columns: Cell::new(5),
            made: Default::default(),
            order: Default::default(),
            covers,
            notify: Default::default(),
        })
    }

    pub fn len(&self) -> usize {
        self.entries.borrow().len()
    }

    pub fn reset(&self) {
        self.made.borrow_mut().clear();
        self.order.borrow_mut().clear();
        self.notify.reset();
    }

    pub fn set_columns(&self, n: usize) {
        if n > 0 && self.columns.replace(n) != n {
            self.reset();
        }
    }

    pub fn set(&self, entries: Vec<Entry>) {
        *self.entries.borrow_mut() = entries;
        self.reset();
    }

    pub fn append(&self, more: Vec<Entry>) {
        if more.is_empty() {
            return;
        }
        let before = self.row_count();
        let partial = self.len() % self.columns.get() != 0;
        self.entries.borrow_mut().extend(more);
        if partial {
            self.made.borrow_mut().remove(&(before - 1));
            self.order.borrow_mut().retain(|r| *r != before - 1);
            self.notify.row_changed(before - 1);
        }
        let added = self.row_count() - before;
        if added > 0 {
            self.notify.row_added(before, added);
        }
    }

    /// Puts a picture that just arrived on the tiles waiting for it.
    pub fn cover_ready(&self, url: &str, image: &Image) {
        self.change(|e| e.cover == url, |_| {}, |c| {
            c.cover = image.clone();
            c.ready = true;
        });
    }

    pub fn set_kept(&self, source: &str, cover_or_title: impl Fn(&Entry) -> bool, kept: bool) {
        self.change(|e| e.source == source && cover_or_title(e), |e| e.kept = kept, |c| c.kept = kept);
    }

    fn change(&self, which: impl Fn(&Entry) -> bool, entry: impl Fn(&mut Entry), tile: impl Fn(&mut Card)) {
        let n = self.columns.get();
        for (i, e) in self.entries.borrow_mut().iter_mut().enumerate().filter(|(_, e)| which(e)) {
            entry(e);
            if let Some(row) = self.made.borrow().get(&(i / n)) {
                if let Some(mut c) = row.row_data(i % n) {
                    tile(&mut c);
                    row.set_row_data(i % n, c);
                }
            }
        }
    }
}

impl Model for GridModel {
    type Data = GridRow;

    fn row_count(&self) -> usize {
        self.len().div_ceil(self.columns.get())
    }

    fn row_data(&self, row: usize) -> Option<GridRow> {
        if row >= self.row_count() {
            return None;
        }
        if let Some(r) = self.made.borrow().get(&row) {
            return Some(GridRow { cells: ModelRc::from(r.clone()) });
        }
        let n = self.columns.get();
        let entries = self.entries.borrow();
        let covers = self.covers.borrow();
        let cells: Vec<Card> = entries[row * n..entries.len().min((row + 1) * n)]
            .iter()
            .map(|e| {
                if covers.fresh(&e.cover).is_none() {
                    want(&e.source, &e.cover);
                }
                card(e, covers.get(&e.cover).map(|c| c.tile))
            })
            .collect();
        let r = Rc::new(VecModel::from(cells));
        let mut order = self.order.borrow_mut();
        let mut made = self.made.borrow_mut();
        made.insert(row, r.clone());
        order.push_back(row);
        while order.len() > ROWS {
            if let Some(old) = order.pop_front() {
                made.remove(&old);
            }
        }
        Some(GridRow { cells: ModelRc::from(r) })
    }

    fn model_tracker(&self) -> &dyn ModelTracker {
        &self.notify
    }
}

/// Asks for a picture, from any place of the window's thread.
pub fn want(source: &str, url: &str) {
    if !url.is_empty() {
        let (s, u) = (source.to_string(), url.to_string());
        post(move |app| app.want_cover(s, u));
    }
}

/// A cover made for the tiles, `size` pixels wide, and for "Continue reading".
#[derive(Clone)]
pub struct Cover {
    pub size: u32,
    pub tile: Image,
    pub small: Image,
}

/// The last pictures used, ready to be shown again at once.
#[derive(Default)]
pub struct Covers {
    /// Width tiles have now.
    pub size: u32,
    ready: HashMap<String, Cover>,
    order: VecDeque<String>,
}

impl Covers {
    const KEPT: usize = 72;

    /// Maybe of an older size: better than nothing until the new one is made.
    pub fn get(&self, url: &str) -> Option<Cover> {
        self.ready.get(url).cloned()
    }

    pub fn fresh(&self, url: &str) -> Option<Cover> {
        self.get(url).filter(|c| c.size == self.size)
    }

    pub fn put(&mut self, url: &str, image: Cover) {
        if self.ready.insert(url.into(), image).is_none() {
            self.order.push_back(url.into());
        }
        while self.order.len() > Self::KEPT {
            if let Some(old) = self.order.pop_front() {
                self.ready.remove(&old);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn grid(n: usize, columns: usize) -> Rc<GridModel> {
        let g = GridModel::new(Default::default());
        g.set_columns(columns);
        g.set((0..n).map(entry).collect());
        g
    }
    fn entry(i: usize) -> Entry {
        Entry { id: i as i32, title: format!("t{i}"), cover: String::new(), source: "s".into(), ..Default::default() }
    }
    fn ids(g: &GridModel) -> Vec<i32> {
        (0..g.row_count()).flat_map(|r| g.row_data(r).unwrap().cells.iter().map(|c| c.id).collect::<Vec<_>>()).collect()
    }

    #[test]
    fn every_entry_is_in_one_place_whatever_the_columns() {
        for (n, c) in [(0, 3), (1, 3), (3, 3), (7, 3), (200, 6)] {
            let g = grid(n, c);
            assert_eq!(g.row_count(), n.div_ceil(c));
            assert_eq!(ids(&g), (0..n as i32).collect::<Vec<_>>());
            g.set_columns(4);
            assert_eq!(ids(&g), (0..n as i32).collect::<Vec<_>>());
        }
        assert!(grid(3, 3).row_data(1).is_none());
    }

    #[test]
    fn append_completes_the_last_row() {
        let g = grid(5, 3);
        ids(&g);
        g.append((5..11).map(entry).collect());
        assert_eq!(ids(&g), (0..11).collect::<Vec<_>>());
    }

    #[test]
    fn letters() {
        assert_eq!(letter("«école»"), "É");
        assert_eq!(letter("進撃"), "進");
        assert_eq!(letter("..."), "?");
    }
}
