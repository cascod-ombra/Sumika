//! Which languages Explore shows: one choice for manga and one for anime, used by Sources, by
//! Extensions and by the search in all sources. The same rules as on Android.

use crate::app::{App, lang_name, with};
use crate::repo::is_anime;
use crate::{Backend, LangRow, LangUi};
use slint::{ComponentHandle, Model, ModelRc, VecModel};
use std::collections::{BTreeMap, HashSet};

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
        l.set_hidden(all as i32 - self.ui.global::<Backend>().get_sources().row_count() as i32);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn set(l: &[&str]) -> HashSet<String> {
        l.iter().map(|s| s.to_string()).collect()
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
