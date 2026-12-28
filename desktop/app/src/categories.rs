//! Categories: the shelves of the library. Manga and anime have their own, as on Android. Nothing here ever
//! deletes a series.

use crate::app::{App, with};
use crate::db::{Db, Manga};
use crate::{Shelf, ShelfUi};
use rusqlite::{OptionalExtension, params};
use slint::{ComponentHandle, ModelRc, VecModel};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;

/// The most characters in a name, and the most categories of one kind. Backups follow the same limits.
pub const NAME: usize = 100;
pub const MOST: usize = 500;
/// What a chip stands for, besides a category.
const ALL: i64 = 0;
const LOOSE: i64 = -1;

#[derive(Clone, Debug, PartialEq)]
pub struct Category {
    pub id: i64,
    pub name: String,
}

#[derive(Default)]
pub struct Shelves {
    chips: Rc<VecModel<Shelf>>,
    list: Rc<VecModel<Shelf>>,
    /// The series whose categories are being chosen, and those ticked.
    picking: Option<(i64, HashSet<i64>)>,
    /// Whether the categories being edited are those of anime.
    anime: bool,
}

/// A name as it is kept: without line breaks, trimmed, at most NAME characters. None when nothing is left.
pub fn tidy(name: &str) -> Option<String> {
    let flat: String = name.chars().map(|c| if c.is_control() { ' ' } else { c }).collect();
    let cut: String = flat.trim().chars().take(NAME).collect();
    let cut = cut.trim_end();
    (!cut.is_empty()).then(|| cut.to_string())
}

/// Names differing only in case are the same category.
pub fn same(a: &str, b: &str) -> bool {
    a.to_lowercase() == b.to_lowercase()
}

impl Db {
    pub fn categories(&self, anime: bool) -> rusqlite::Result<Vec<Category>> {
        let mut s = self.raw().prepare("SELECT id,name FROM category WHERE anime=?1 ORDER BY sort, name COLLATE NOCASE, id")?;
        s.query_map([anime], |r| Ok(Category { id: r.get(0)?, name: r.get(1)? }))?.collect()
    }

    /// The name to keep, if it can be that of category `id` (0 for a new one).
    fn free_name(&self, anime: bool, name: &str, id: i64) -> Result<String, String> {
        let Some(tidied) = tidy(name) else { return Err("Give the category a name.".into()) };
        if name.trim().chars().count() > NAME {
            return Err(format!("Use at most {NAME} characters."));
        }
        let all = self.categories(anime).map_err(|e| e.to_string())?;
        if all.iter().any(|c| c.id != id && same(&c.name, &tidied)) {
            return Err("There is already a category with this name.".into());
        }
        if id == 0 && all.len() >= MOST {
            return Err(format!("There can be at most {MOST} categories."));
        }
        Ok(tidied)
    }

    /// Adds it after the others.
    pub fn add_category(&self, anime: bool, name: &str) -> Result<i64, String> {
        let name = self.free_name(anime, name, 0)?;
        self.raw()
            .execute(
                "INSERT INTO category(anime,name,sort) VALUES(?1,?2,(SELECT ifnull(max(sort),-1)+1 FROM category WHERE anime=?1))",
                params![anime, name],
            )
            .map_err(|e| e.to_string())?;
        Ok(self.raw().last_insert_rowid())
    }

    pub fn rename_category(&self, id: i64, name: &str) -> Result<(), String> {
        let anime = self.kind_of(id).map_err(|e| e.to_string())?.ok_or("This category is not there any more.")?;
        let name = self.free_name(anime, name, id)?;
        self.raw().execute("UPDATE category SET name=?2 WHERE id=?1", params![id, name]).map(|_| ()).map_err(|e| e.to_string())
    }

    fn kind_of(&self, id: i64) -> rusqlite::Result<Option<bool>> {
        self.raw().query_row("SELECT anime FROM category WHERE id=?1", [id], |r| r.get(0)).optional()
    }

    /// One place up, or down.
    pub fn move_category(&self, id: i64, down: bool) -> rusqlite::Result<()> {
        let Some(anime) = self.kind_of(id)? else { return Ok(()) };
        let mut order: Vec<i64> = self.categories(anime)?.iter().map(|c| c.id).collect();
        let Some(at) = order.iter().position(|c| *c == id) else { return Ok(()) };
        let to = if down { (at + 1).min(order.len() - 1) } else { at.saturating_sub(1) };
        order.swap(at, to);
        let t = self.raw().unchecked_transaction()?;
        for (sort, id) in order.iter().enumerate() {
            t.execute("UPDATE category SET sort=?2 WHERE id=?1", params![id, sort as i64])?;
        }
        t.commit()
    }

    /// The series in it stay in the library.
    pub fn delete_category(&self, id: i64) -> rusqlite::Result<()> {
        self.raw().execute("DELETE FROM category WHERE id=?1", [id]).map(|_| ())
    }

    /// The categories of each series that is in some.
    pub fn category_links(&self, anime: bool) -> rusqlite::Result<HashMap<i64, Vec<i64>>> {
        let mut s = self.raw().prepare(
            "SELECT l.manga, l.category FROM manga_category l JOIN category c ON c.id=l.category WHERE c.anime=?1",
        )?;
        let mut all: HashMap<i64, Vec<i64>> = HashMap::new();
        let mut rows = s.query([anime])?;
        while let Some(r) = rows.next()? {
            all.entry(r.get(0)?).or_default().push(r.get(1)?);
        }
        Ok(all)
    }

    pub fn categories_of(&self, manga: i64) -> rusqlite::Result<HashSet<i64>> {
        let mut s = self.raw().prepare("SELECT category FROM manga_category WHERE manga=?1")?;
        s.query_map([manga], |r| r.get(0))?.collect()
    }

    /// The series is in these and no others. Those of the other kind, or no longer there, are left out.
    pub fn set_categories(&self, manga: i64, ids: &HashSet<i64>) -> rusqlite::Result<()> {
        let t = self.raw().unchecked_transaction()?;
        t.execute("DELETE FROM manga_category WHERE manga=?1", [manga])?;
        for id in ids {
            t.execute(
                "INSERT INTO manga_category SELECT m.id, c.id FROM manga m JOIN category c ON c.anime=m.anime WHERE m.id=?1 AND c.id=?2",
                [manga, *id],
            )?;
        }
        t.commit()
    }
}

/// Leaves the series of the chip that is on. Returns the chip, All when the chosen one is not there any more, and
/// whether some series are in no category.
pub fn pick(mine: &mut Vec<Manga>, all: &[Category], links: &HashMap<i64, Vec<i64>>, chosen: i64) -> (i64, bool) {
    if all.is_empty() {
        return (ALL, false);
    }
    let loose = mine.iter().any(|m| !links.contains_key(&m.id));
    let on = if (chosen == LOOSE && loose) || all.iter().any(|c| c.id == chosen) { chosen } else { ALL };
    match on {
        ALL => {}
        LOOSE => mine.retain(|m| !links.contains_key(&m.id)),
        id => mine.retain(|m| links.get(&m.id).is_some_and(|l| l.contains(&id))),
    }
    (on, loose)
}

fn key(anime: bool) -> &'static str {
    if anime { "category-anime" } else { "category" }
}

fn shelf(id: i64, name: &str, on: bool) -> Shelf {
    Shelf { id: id as i32, name: name.into(), on, count: 0 }
}

/// Count before choosing a shelf, filtering or searching. Links may outlive a favourite.
fn chips(mine: &[Manga], all: &[Category], links: &HashMap<i64, Vec<i64>>) -> Vec<Shelf> {
    if all.is_empty() {
        return Vec::new();
    }
    let mut counts = HashMap::new();
    for m in mine {
        for &id in links.get(&m.id).map(Vec::as_slice).unwrap_or(&[LOOSE]) {
            *counts.entry(id).or_insert(0) += 1;
        }
    }
    let mut rows = vec![Shelf { count: mine.len() as i32, ..shelf(ALL, "All", false) }];
    rows.extend(all.iter().map(|c| Shelf { count: *counts.get(&c.id).unwrap_or(&0), ..shelf(c.id, &c.name, false) }));
    if let Some(&count) = counts.get(&LOOSE) {
        rows.push(Shelf { count, ..shelf(LOOSE, "Uncategorised", false) });
    }
    rows
}

impl App {
    /// For the library about to be shown: the chips, and only the series of the one that is on.
    pub fn shelve(&self, mine: &mut Vec<Manga>) {
        let all = self.db.categories(self.anime).unwrap_or_default();
        let links = self.db.category_links(self.anime).unwrap_or_default();
        let chosen = self.db.get(key(self.anime)).and_then(|s| s.parse().ok()).unwrap_or(ALL);
        let had = !mine.is_empty();
        let rows = chips(mine, &all, &links);
        let (on, _) = pick(mine, &all, &links, chosen);
        // Not while the library is still empty: what was chosen may be only not there yet.
        if on != chosen && had {
            let _ = self.db.set(key(self.anime), &on.to_string());
        }
        self.shelves.chips.set_vec(rows);
        self.ui.global::<ShelfUi>().set_chosen(on as i32);
    }

    /// The list of the sheet, from the library file.
    fn list_shelves(&mut self) {
        let ticked = self.shelves.picking.as_ref().map(|p| p.1.clone()).unwrap_or_default();
        let r = self.db.categories(self.shelves.anime);
        let all = self.check(r).unwrap_or_default();
        self.shelves.list.set_vec(all.iter().map(|c| shelf(c.id, &c.name, ticked.contains(&c.id))).collect::<Vec<_>>());
    }

    fn open_shelves(&mut self, sheet: i32, anime: bool, note: &str) {
        self.shelves.anime = anime;
        self.list_shelves();
        let ui = self.ui.global::<ShelfUi>();
        ui.set_note(note.into());
        ui.set_error("".into());
        ui.set_new_name("".into());
        ui.set_renaming(0);
        ui.set_asking(0);
        ui.set_sheet(sheet);
    }

    fn manage_shelves(&mut self) {
        self.shelves.picking = None;
        let anime = self.anime;
        self.open_shelves(1, anime, if anime { "Anime" } else { "Manga" });
    }

    /// The categories of the series on the page, if it is in the library.
    pub fn pick_shelves(&mut self) {
        let Some(id) = self.series_id() else { return };
        let Ok(Some(m)) = self.db.manga(id) else { return };
        if !m.favorite {
            return;
        }
        self.shelves.picking = Some((id, self.db.categories_of(id).unwrap_or_default()));
        self.open_shelves(2, m.anime, &m.title);
    }

    /// A series just added to the library: asked where to put it, when there are categories.
    pub fn offer_shelves(&mut self, anime: bool) {
        if self.db.categories(anime).is_ok_and(|c| !c.is_empty()) {
            self.pick_shelves();
        }
    }

    fn close_shelves(&mut self) {
        self.shelves.picking = None;
        self.ui.global::<ShelfUi>().set_sheet(0);
    }

    /// What was changed shows in the sheet and in the library behind it.
    fn shelves_changed(&mut self, r: Result<(), String>) -> bool {
        let ok = r.is_ok();
        self.ui.global::<ShelfUi>().set_error(r.err().unwrap_or_default().into());
        self.list_shelves();
        self.show_library();
        ok
    }

    fn add_shelf(&mut self) {
        let name = self.ui.global::<ShelfUi>().get_new_name();
        let r = self.db.add_category(self.shelves.anime, &name);
        if let (Ok(id), Some(p)) = (&r, &mut self.shelves.picking) {
            // Made from a series: that series goes in it.
            p.1.insert(*id);
        }
        if self.shelves_changed(r.map(|_| ())) {
            self.ui.global::<ShelfUi>().set_new_name("".into());
        }
    }

    fn rename_shelf(&mut self) {
        let ui = self.ui.global::<ShelfUi>();
        let (id, name) = (ui.get_renaming(), ui.get_draft());
        let r = self.db.rename_category(id.into(), &name);
        if self.shelves_changed(r) {
            self.ui.global::<ShelfUi>().set_renaming(0);
        }
    }

    pub fn begin_categories(&mut self) {
        let ui = self.ui.global::<ShelfUi>();
        ui.set_chips(ModelRc::from(self.shelves.chips.clone()));
        ui.set_list(ModelRc::from(self.shelves.list.clone()));
        ui.on_choose(|id| {
            with(move |a| {
                // The chip already on goes back to All.
                let id = if a.ui.global::<ShelfUi>().get_chosen() == id { ALL } else { id.into() };
                let r = a.db.set(key(a.anime), &id.to_string());
                a.check(r);
                a.show_library();
            })
        });
        ui.on_manage(|| with(App::manage_shelves));
        ui.on_pick(|| with(App::pick_shelves));
        ui.on_add(|| with(App::add_shelf));
        ui.on_rename(|| with(App::rename_shelf));
        ui.on_move(|id, down| {
            with(move |a| {
                let r = a.db.move_category(id.into(), down);
                a.shelves_changed(r.map_err(|e| e.to_string()));
            })
        });
        ui.on_delete(|id| {
            with(move |a| {
                let r = a.db.delete_category(id.into());
                a.ui.global::<ShelfUi>().set_asking(0);
                a.shelves_changed(r.map_err(|e| e.to_string()));
            })
        });
        ui.on_toggle(|id| {
            with(move |a| {
                let Some((_, ticked)) = &mut a.shelves.picking else { return };
                if !ticked.remove(&id.into()) {
                    ticked.insert(id.into());
                }
                a.list_shelves();
            })
        });
        ui.on_save(|| {
            with(|a| {
                let Some((manga, ticked)) = a.shelves.picking.take() else { return };
                let r = a.db.set_categories(manga, &ticked);
                if a.check(r).is_some() {
                    a.toast("Categories saved");
                }
                a.close_shelves();
                a.show_library();
            })
        });
        ui.on_close(|| with(App::close_shelves));
    }
}

#[cfg(feature = "testkit")]
pub fn testkit(ui: &crate::AppWindow, cmd: &str, rest: &str) -> Option<String> {
    let g = ui.global::<ShelfUi>();
    let id = || rest.split(' ').next().and_then(|v| v.parse().ok()).unwrap_or(0);
    match cmd {
        "category" => g.invoke_choose(id()),
        "categories" => g.invoke_manage(),
        // The heart of the series page, and the search of the library.
        "favorite" => ui.global::<crate::Backend>().invoke_series_favorite(),
        "library-words" => ui.global::<crate::Backend>().invoke_library_search(rest.into()),
        "category-pick" => g.invoke_pick(),
        "category-add" => {
            g.set_new_name(rest.into());
            g.invoke_add();
        }
        // "category-rename 3 New name"
        "category-rename" => {
            g.set_renaming(id());
            g.set_draft(rest.split_once(' ').map_or("", |p| p.1).into());
            g.invoke_rename();
        }
        "category-edit" => {
            use slint::Model;
            g.set_draft(g.get_list().iter().find(|s| s.id == id()).map(|s| s.name).unwrap_or_default());
            g.set_asking(0);
            g.set_renaming(id());
        }
        "category-ask" => {
            g.set_renaming(0);
            g.set_asking(id());
        }
        "category-up" => g.invoke_move(id(), false),
        "category-down" => g.invoke_move(id(), true),
        "category-delete" => g.invoke_delete(id()),
        "category-toggle" => g.invoke_toggle(id()),
        "category-save" => g.invoke_save(),
        "category-close" => g.invoke_close(),
        _ => return None,
    }
    Some("ok".into())
}

#[cfg(feature = "testkit")]
pub fn state(ui: &crate::AppWindow) -> serde_json::Value {
    use slint::Model;
    let g = ui.global::<ShelfUi>();
    let rows = |m: ModelRc<Shelf>| m.iter().map(|s| serde_json::json!([s.id, s.name.as_str(), s.on])).collect::<Vec<_>>();
    serde_json::json!({
        "chips": rows(g.get_chips()), "chosen": g.get_chosen(), "sheet": g.get_sheet(), "list": rows(g.get_list()),
        "note": g.get_note().as_str(), "error": g.get_error().as_str(), "renaming": g.get_renaming(), "asking": g.get_asking(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn db() -> (tempfile::TempDir, Db) {
        let dir = tempfile::tempdir().unwrap();
        let db = Db::open(&dir.path().join("library.db")).unwrap();
        (dir, db)
    }

    fn series(d: &Db, url: &str, anime: bool) -> Manga {
        let m = d.open_manga("7", anime, &json!({ "url": url, "title": url })).unwrap();
        d.set_favorite(m.id, true).unwrap();
        d.manga(m.id).unwrap().unwrap()
    }

    fn names(d: &Db, anime: bool) -> Vec<String> {
        d.categories(anime).unwrap().into_iter().map(|c| c.name).collect()
    }

    #[test]
    fn names_are_trimmed_not_empty_not_twice_and_not_too_long() {
        let (_dir, d) = db();
        let a = d.add_category(false, "  To finish \n").unwrap();
        assert_eq!(names(&d, false), ["To finish"]);
        for bad in ["", "   ", "\t\n", "to FINISH", " To finish "] {
            assert!(d.add_category(false, bad).is_err(), "{bad:?}");
        }
        assert!(d.add_category(false, &"a".repeat(NAME + 1)).is_err());
        d.add_category(false, &"é".repeat(NAME)).unwrap();
        // Not only for plain letters.
        d.add_category(false, "Été").unwrap();
        assert!(d.add_category(false, "ÉTÉ").is_err());
        // Manga and anime have their own, as on Android.
        d.add_category(true, "To finish").unwrap();
        // A category may be renamed to itself in other letters, not to another one.
        d.rename_category(a, "TO FINISH").unwrap();
        assert!(d.rename_category(a, "été").is_err());
        assert!(d.rename_category(a, "  ").is_err());
        assert!(d.rename_category(999, "Lost").is_err());
        assert_eq!(names(&d, false)[0], "TO FINISH");
        assert_eq!(tidy(&format!(" {}  b", "a".repeat(NAME - 1))).unwrap(), "a".repeat(NAME - 1));
    }

    #[test]
    fn there_is_a_most() {
        let (_dir, d) = db();
        for i in 0..MOST {
            d.add_category(false, &i.to_string()).unwrap();
        }
        assert!(d.add_category(false, "one more").unwrap_err().contains("at most"));
        d.add_category(true, "one more").unwrap();
        // The ones there can still be renamed.
        d.rename_category(d.categories(false).unwrap()[0].id, "zero").unwrap();
    }

    #[test]
    fn the_order_moves_and_stays_in_bounds() {
        let (_dir, d) = db();
        let ids: Vec<i64> = ["b", "a", "c"].iter().map(|n| d.add_category(false, n).unwrap()).collect();
        assert_eq!(names(&d, false), ["b", "a", "c"]);
        d.move_category(ids[0], false).unwrap();
        d.move_category(ids[2], true).unwrap();
        d.move_category(999, true).unwrap();
        assert_eq!(names(&d, false), ["b", "a", "c"]);
        d.move_category(ids[2], false).unwrap();
        assert_eq!(names(&d, false), ["b", "c", "a"]);
        d.move_category(ids[0], true).unwrap();
        assert_eq!(names(&d, false), ["c", "b", "a"]);
        d.add_category(false, "d").unwrap();
        assert_eq!(names(&d, false), ["c", "b", "a", "d"]);
    }

    #[test]
    fn links_keep_to_their_kind_and_deleting_never_takes_a_series() {
        let (_dir, d) = db();
        let (m, a) = (series(&d, "/m", false), series(&d, "/a", true));
        let one = d.add_category(false, "One").unwrap();
        let two = d.add_category(false, "Two").unwrap();
        let other = d.add_category(true, "Other").unwrap();
        d.set_categories(m.id, &HashSet::from([one, two, other, 999])).unwrap();
        d.set_categories(a.id, &HashSet::from([one, other])).unwrap();
        assert_eq!(d.categories_of(m.id).unwrap(), HashSet::from([one, two]));
        assert_eq!(d.categories_of(a.id).unwrap(), HashSet::from([other]));
        // Out of the library and in again, it is where it was.
        d.set_favorite(m.id, false).unwrap();
        d.set_favorite(m.id, true).unwrap();
        assert_eq!(d.categories_of(m.id).unwrap().len(), 2);
        d.delete_category(one).unwrap();
        d.delete_category(two).unwrap();
        assert!(d.categories_of(m.id).unwrap().is_empty());
        assert_eq!(d.library().unwrap().len(), 2);
        // The number of a deleted category is not given again: the chip remembered cannot turn into another one.
        assert!(d.add_category(false, "New").unwrap() > other);
    }

    #[test]
    fn chip_counts_follow_membership_and_kind() {
        let (_dir, d) = db();
        let (x, y, a) = (series(&d, "/x", false), series(&d, "/y", false), series(&d, "/a", true));
        let counts = |anime| {
            let mine: Vec<_> = d.library().unwrap().into_iter().filter(|m| m.anime == anime).collect();
            chips(&mine, &d.categories(anime).unwrap(), &d.category_links(anime).unwrap())
                .iter().map(|c| (i64::from(c.id), c.count)).collect::<Vec<_>>()
        };
        assert!(counts(false).is_empty());
        let one = d.add_category(false, "One").unwrap();
        let two = d.add_category(false, "Two").unwrap();
        let other = d.add_category(true, "One").unwrap();
        d.set_categories(x.id, &HashSet::from([one, two])).unwrap();
        d.set_categories(a.id, &HashSet::from([other])).unwrap();
        assert_eq!(counts(true), [(ALL, 1), (other, 1)]);
        assert_eq!(counts(false), [(ALL, 2), (one, 1), (two, 1), (LOOSE, 1)]);
        d.set_categories(y.id, &HashSet::from([two])).unwrap();
        assert_eq!(counts(false), [(ALL, 2), (one, 1), (two, 2)]);
        d.set_favorite(x.id, false).unwrap();
        assert_eq!(counts(false), [(ALL, 1), (one, 0), (two, 1)]);
    }

    #[test]
    fn the_chips_filter_and_fall_back_to_all() {
        let (_dir, d) = db();
        let (x, y) = (series(&d, "/x", false), series(&d, "/y", false));
        let one = d.add_category(false, "One").unwrap();
        d.set_categories(x.id, &HashSet::from([one])).unwrap();
        let shown = |chosen| {
            let mut mine = vec![x.clone(), y.clone()];
            let got = pick(&mut mine, &d.categories(false).unwrap(), &d.category_links(false).unwrap(), chosen);
            (got, mine.iter().map(|m| m.url.clone()).collect::<Vec<_>>())
        };
        assert_eq!(shown(ALL), ((ALL, true), vec!["/x".into(), "/y".into()]));
        assert_eq!(shown(one), ((one, true), vec!["/x".into()]));
        assert_eq!(shown(LOOSE), ((LOOSE, true), vec!["/y".into()]));
        assert_eq!(shown(999).0, (ALL, true));
        d.set_categories(y.id, &HashSet::from([one])).unwrap();
        // Nothing left outside: no chip for it.
        assert_eq!(shown(LOOSE), ((ALL, false), vec!["/x".into(), "/y".into()]));
        d.delete_category(one).unwrap();
        assert_eq!(shown(one), ((ALL, false), vec!["/x".into(), "/y".into()]));
    }
}
