//! Which languages Explore shows: one choice for manga and one for anime, used by Sources, by
//! Extensions and by the search in all sources. The same rules as on Android.

use crate::app::{App, lang_name, with};
use crate::db::{Db, Source};
use crate::repo::is_anime;
use crate::{Backend, LangRow, LangUi, SourceItem, SourceLanguage};
use slint::{ComponentHandle, Model, ModelRc, VecModel};
use std::collections::{BTreeMap, HashMap, HashSet};

fn last_languages(db: &Db) -> HashMap<String, String> {
    db.get("source-languages").and_then(|v| serde_json::from_str(&v).ok()).unwrap_or_default()
}

fn group_key(s: &Source) -> String {
    format!("{}:{}:{}", s.anime, s.pkg, s.name)
}

/// Keep the order of Explore, also when the language last opened is no longer there.
pub fn source_cards(shown: &[Source], pinned: &HashSet<String>, db: &Db) -> Vec<SourceItem> {
    let last = last_languages(db);
    let mut groups: Vec<Vec<&Source>> = Vec::new();
    let mut positions = HashMap::new();
    for s in shown {
        let i = *positions.entry((&s.pkg, &s.name)).or_insert_with(|| {
            groups.push(Vec::new());
            groups.len() - 1
        });
        groups[i].push(s);
    }
    let mut cards = Vec::new();
    let mut add = |group: &[&Source]| {
        let remembered = last.get(&group_key(group[0]));
        let s = group.iter().copied().find(|s| Some(&s.lang) == remembered).unwrap_or(group[0]);
        let languages = group.iter().map(|l| SourceLanguage { id: l.id.as_str().into(), name: lang_name(&l.lang).into() }).collect::<Vec<_>>();
        cards.push(SourceItem {
            id: s.id.as_str().into(), pkg: s.pkg.as_str().into(), name: s.name.as_str().into(), info: lang_name(&s.lang).into(),
            latest: s.latest, settings: s.settings, languages: ModelRc::new(VecModel::from(languages)),
            pinned: pinned.contains(&s.id), favourite: group.iter().any(|l| pinned.contains(&l.id)), ..Default::default()
        });
    };
    for group in groups {
        // As on Android, two sources in the same language need separate cards.
        let mut seen = HashSet::new();
        if group.iter().all(|s| seen.insert(code(&s.lang))) {
            add(&group);
        } else {
            for s in group {
                add(&[s]);
            }
        }
    }
    cards.sort_by_key(|s| !s.favourite);
    cards
}

#[derive(Default)]
pub struct Langs {
    /// The sheet was opened from Extensions, and not from Sources.
    offers: bool,
    /// Fixed when the sheet opens, so the rows do not jump.
    order: Vec<String>,
    words: String,
}

/// Extensions write "many languages" in more than one way.
pub fn code(lang: &str) -> &str {
    match lang {
        "" | "all" | "multi" | "mul" => "all",
        l => l,
    }
}

/// Until the person picks: the language of Windows and "Many languages". An extension that has neither
/// shows all of its own, so none is hidden without a word.
fn at_first(mine: &str, extensions: &[HashSet<String>]) -> HashSet<String> {
    let base = |l: &str| l.split(['-', '_']).next().unwrap_or(l).to_lowercase();
    let liked = |l: &&String| *l == "all" || base(l) == base(mine);
    extensions.iter().flat_map(|e| { let any = e.iter().any(|l| liked(&l)); e.iter().filter(move |l| !any || liked(l)) }).cloned().collect()
}

/// What the button says.
fn summary(all: &HashSet<String>, on: &HashSet<String>) -> String {
    let mut names: Vec<String> = all.iter().filter(|l| on.contains(*l)).map(|l| lang_name(l)).collect();
    names.sort();
    match names.len() {
        0 => "No language".into(),
        n if n == all.len() => "All languages".into(),
        1 | 2 => names.join(", "),
        n => format!("{n} languages"),
    }
}

/// The name as its own speakers write it; empty when it says nothing new.
fn own_name(code: &str) -> String {
    let own = crate::paths::locale_name(code, true).unwrap_or_default();
    let mut c = own.chars();
    let own: String = c.next().map(|f| f.to_uppercase().chain(c).collect()).unwrap_or_default();
    if code == "all" || own.to_lowercase() == lang_name(code).to_lowercase() { String::new() } else { own }
}

impl App {
    pub fn remember_language(&mut self, s: &Source) {
        let mut last = last_languages(&self.db);
        let key = group_key(s);
        if last.get(&key) != Some(&s.lang) {
            last.insert(key, s.lang.clone());
            let r = self.db.set("source-languages", &serde_json::json!(last).to_string());
            if self.check(r).is_some() {
                self.show_sources();
            }
        }
    }

    pub fn begin_langs(&self) {
        let l = self.ui.global::<LangUi>();
        l.on_show(|offers| with(move |a| a.open_langs(offers)));
        l.on_search(|t| {
            with(move |a| {
                a.langs.words = t.trim().to_lowercase();
                a.show_langs();
            })
        });
        l.on_pick(|code| with(move |a| {
            let mut on = a.spoken(a.langs.offers);
            if !on.remove(code.as_str()) {
                on.insert(code.into());
            }
            a.keep_languages(on);
        }));
        l.on_every(|yes| with(move |a| {
            let these = std::mem::take(&mut a.langs.order);
            let mut on = a.spoken(a.langs.offers);
            on.retain(|l| !these.contains(l));
            if yes {
                on.extend(these.iter().cloned());
            }
            a.langs.order = these;
            a.keep_languages(on);
        }));
    }

    fn lang_key(&self) -> &'static str {
        if self.anime { "languages-anime" } else { "languages-manga" }
    }

    /// The languages of each extension: those installed, or also those the repositories offer.
    fn lang_sets(&self, offers: bool) -> Vec<HashSet<String>> {
        let mut mine: BTreeMap<&str, HashSet<String>> = BTreeMap::new();
        for s in self.sources.iter().filter(|s| s.anime == self.anime) {
            mine.entry(&s.pkg).or_default().insert(code(&s.lang).into());
        }
        let theirs = self.available.iter().filter(|a| offers && is_anime(&a.pkg) == self.anime);
        mine.into_values().chain(theirs.map(|a| a.langs.iter().map(|l| code(l).to_string()).collect())).collect()
    }

    /// The languages switched on.
    pub fn spoken(&self, offers: bool) -> HashSet<String> {
        let kept = self.db.get(self.lang_key()).and_then(|v| serde_json::from_str(&v).ok());
        kept.unwrap_or_else(|| at_first(crate::paths::system_language(), &self.lang_sets(offers)))
    }

    fn keep_languages(&mut self, on: HashSet<String>) {
        let r = self.db.set(self.lang_key(), &serde_json::json!(on).to_string());
        self.check(r);
        self.show_sources();
        self.show_extensions();
        if !self.find.query.is_empty() {
            let words = self.find.query.clone();
            self.find(&words);
        }
        self.show_langs();
    }

    fn open_langs(&mut self, offers: bool) {
        let on = self.spoken(offers);
        let mut all: Vec<String> = self.lang_sets(offers).into_iter().flatten().collect::<HashSet<_>>().into_iter().collect();
        all.sort_by_key(|l| (!on.contains(l), l != "all", lang_name(l)));
        self.langs = Langs { offers, order: all, words: String::new() };
        self.show_langs();
        self.ui.global::<LangUi>().set_open(true);
    }

    fn show_langs(&self) {
        let (on, words) = (self.spoken(self.langs.offers), &self.langs.words);
        let rows: Vec<LangRow> = self
            .langs
            .order
            .iter()
            .map(|l| (l, lang_name(l), own_name(l)))
            .filter(|(l, name, own)| [name, own].iter().any(|n| n.to_lowercase().contains(words)) || *l == words)
            .map(|(l, name, own)| LangRow { code: l.as_str().into(), name: name.into(), own: own.into(), on: on.contains(l) })
            .collect();
        self.ui.global::<LangUi>().set_rows(ModelRc::new(VecModel::from(rows)));
    }

    /// The buttons that open the sheet, and how many sources are left out.
    pub fn show_lang_buttons(&self) {
        let l = self.ui.global::<LangUi>();
        for offers in [false, true] {
            let all: HashSet<String> = self.lang_sets(offers).into_iter().flatten().collect();
            let on = self.spoken(offers);
            // Also with one alone, if it is off: there must be a way back.
            let (text, many) = (summary(&all, &on).into(), all.len() > 1 || !all.is_subset(&on));
            if offers {
                l.set_offers_now(text);
                l.set_offers_many(many);
            } else {
                l.set_sources_now(text);
                l.set_sources_many(many);
            }
        }
        let all = self.sources.iter().filter(|s| s.anime == self.anime).count();
        let shown: usize = self.ui.global::<Backend>().get_sources().iter().map(|s| s.languages.row_count()).sum();
        l.set_hidden(all as i32 - shown as i32);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn set(l: &[&str]) -> HashSet<String> {
        l.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn cards_keep_names_packages_and_per_language_pins() {
        let dir = tempfile::tempdir().unwrap();
        let db = Db::open(&dir.path().join("library.db")).unwrap();
        let source = |id: &str, pkg: &str, name: &str, lang: &str| Source {
            id: id.into(), pkg: pkg.into(), name: name.into(), lang: lang.into(), settings: lang == "it", ..Default::default()
        };
        let all = [
            source("a", "first", "Shows", "en"), source("b", "second", "Shows", "en"),
            source("c", "second", "Shows", "it"), source("d", "second", "Shows (Films)", "en"),
        ];
        let pinned = set(&["c"]);
        let rows = source_cards(&all, &pinned, &db);
        assert_eq!(rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), ["b", "a", "d"]);
        assert!(rows[0].favourite && !rows[0].pinned && !rows[0].settings);
        assert_eq!(rows[0].languages.row_count(), 2);
        assert_eq!(rows[0].languages.row_data(1).unwrap().id, "c");
        assert_eq!(rows[1].languages.row_count(), 1);
        let key = group_key(&all[2]);
        db.set("source-languages", &serde_json::json!({key: "it"}).to_string()).unwrap();
        let rows = source_cards(&all, &pinned, &db);
        assert_eq!(rows[0].id, "c");
        assert!(rows[0].pinned && rows[0].settings);
        let gone = [all[1].clone(), source("e", "second", "Shows", "fr")];
        let rows = source_cards(&gone, &pinned, &db);
        assert_eq!(rows[0].id, "b");
        assert!(!rows[0].favourite);
        let duplicate = [all[1].clone(), source("f", "second", "Shows", "en")];
        assert_eq!(source_cards(&duplicate, &pinned, &db).len(), 2);
    }

    #[test]
    fn languages_at_first() {
        let exts = [set(&["it", "en"]), set(&["fr"]), set(&["pt-BR", "pt", "es", "all"]), set(&["nl", "de"])];
        assert_eq!(at_first("it-IT", &exts), set(&["it", "fr", "all", "nl", "de"]));
        // Portuguese of any country for who has Windows in Portuguese.
        assert_eq!(at_first("pt-PT", &exts), set(&["pt-BR", "pt", "fr", "all", "nl", "de", "it", "en"]));
        assert_eq!(at_first("", &[]), set(&[]));
    }

    #[test]
    fn what_the_button_says() {
        let all = set(&["it", "en", "fr", "all"]);
        assert_eq!(summary(&all, &all), "All languages");
        assert_eq!(summary(&all, &set(&["it", "en", "de"])), "English, Italian");
        assert_eq!(summary(&all, &set(&["it", "en", "all"])), "3 languages");
        assert_eq!(summary(&all, &set(&["de"])), "No language");
        assert_eq!([code("multi"), code("mul"), code(""), code("it")], ["all", "all", "all", "it"]);
    }

    #[test]
    fn names_of_their_own() {
        assert_eq!((own_name("de").as_str(), own_name("all").as_str(), own_name("en").as_str()), ("Deutsch", "", ""));
    }
}
