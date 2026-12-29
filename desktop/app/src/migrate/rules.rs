//! What moving a series to another source carries over, and how the same series is recognised elsewhere.
//! Nothing here knows of the window or of the network.

use crate::db::{Db, now};
use rusqlite::{Connection, Transaction, TransactionBehavior, params};
use std::collections::HashSet;
use windows::Win32::Globalization::{NormalizationD, NormalizeString};

/// What the person chose to bring along.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Carry {
    pub progress: bool,
    pub categories: bool,
    /// The series it comes from stays in the library too.
    pub keep: bool,
}

impl Default for Carry {
    fn default() -> Carry {
        Carry { progress: true, categories: true, keep: false }
    }
}

/// The new source has no chapters for a series that has some: almost always a broken page. Nothing is changed.
pub const EMPTY: &str = "EMPTY_TARGET";

/// Where a chapter stands, wherever it comes from. `page` and `pages` count seconds for an episode.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Place {
    /// Below zero: nobody knows it.
    pub number: f64,
    pub read: bool,
    pub page: i64,
    pub pages: i64,
    /// When it was read or watched, 0 when it is not in the history.
    pub at: i64,
}

fn alike(a: f64, b: f64) -> bool {
    (a - b).abs() < 0.001
}

/// The chapters of the new source after the move. They are matched by number, as the names differ from site to site:
/// up to the highest one read all count as read, so one missing from the old site leaves no hole; an unfinished one
/// keeps its page. Chapters without a number are never guessed, and what was already read there never goes back.
pub fn transfer(old: &[Place], new: &[Place]) -> Vec<Place> {
    let known: Vec<&Place> = old.iter().filter(|p| p.number >= 0.0).collect();
    let most = known.iter().filter(|p| p.read).map(|p| p.number).fold(-1.0, f64::max);
    let mut all: Vec<Place> = new
        .iter()
        .map(|n| {
            if n.number < 0.0 {
                return *n;
            }
            let same = || known.iter().filter(|p| alike(p.number, n.number));
            let mut to = *n;
            to.at = same().map(|p| p.at).fold(n.at, i64::max);
            if !n.read && (n.number <= most + 0.001 || same().any(|p| p.read)) {
                (to.read, to.page) = (true, 0);
            } else if !n.read
                && let Some(p) = same().max_by_key(|p| p.page).filter(|p| p.page > n.page)
            {
                (to.page, to.pages) = (p.page, p.pages);
            }
            to
        })
        .collect();
    // The last one read may be missing there, or have no number: the series still goes on from the same point.
    let last = old.iter().map(|p| p.at).max().unwrap_or(0);
    if last > all.iter().map(|p| p.at).max().unwrap_or(0)
        && let Some(p) = all.iter_mut().filter(|p| p.read && p.number >= 0.0).max_by(|a, b| a.number.total_cmp(&b.number))
    {
        p.at = last;
    }
    all
}

/// The number a name states, for a source that does not give it: "Ch. 12.5", "Episode 3", or just "12". Nothing else
/// is taken for one ("Oneshot 2021"), nor are names with a season, where the numbers start again: a wrong one would
/// mark as read what was not.
pub fn number(name: &str) -> f64 {
    let low = name.trim().to_lowercase();
    let first = |s: &str| {
        let end = s.find(|c: char| !c.is_ascii_digit() && c != '.' && c != ',').unwrap_or(s.len());
        let n = s[..end].trim_end_matches(['.', ',']).replace(',', ".");
        n.starts_with(|c: char| c.is_ascii_digit()).then(|| n.parse::<f64>().ok()).flatten().map(|v| (v, end))
    };
    if let Some((v, _)) = first(&low).filter(|(_, end)| *end == low.len()) {
        return v;
    }
    let mut stated = -1.0;
    for (i, _) in low.char_indices().filter(|(i, _)| !low[..*i].ends_with(char::is_alphanumeric)) {
        let word = &low[i..];
        if ["season", "stagione", "saison", "temporada"].iter().any(|s| word.starts_with(s)) {
            return -1.0;
        }
        let after = ["chapter", "capitolo", "episodio", "episode", "cap", "ch", "ep", "#"].iter().find_map(|w| word.strip_prefix(w));
        if stated < 0.0
            && let Some((v, _)) = after.and_then(|a| first(a.trim_start_matches('.').trim_start()))
        {
            stated = v;
        }
    }
    stated
}

fn places(c: &Connection, manga: i64) -> rusqlite::Result<Vec<(i64, Place)>> {
    c.prepare("SELECT id, number, name, read, page, pages, read_at FROM chapter WHERE manga=?1")?
        .query_map([manga], |r| {
            let n: f64 = r.get(1)?;
            let number = if n >= 0.0 { n } else { number(&r.get::<_, String>(2)?) };
            Ok((r.get(0)?, Place { number, read: r.get(3)?, page: r.get(4)?, pages: r.get(5)?, at: r.get(6)? }))
        })?
        .collect()
}

impl Db {
    /// How many chapters a series has, counted as those of another source are.
    pub fn listed(&self, manga: i64) -> usize {
        let all = "SELECT number, name FROM chapter WHERE manga=?1 AND gone=0";
        let read = |r: &rusqlite::Row| Ok(Some(r.get::<_, f64>(0)?).filter(|n| *n >= 0.0).unwrap_or(number(&r.get::<_, String>(1)?)));
        let numbers = self.raw().prepare(all).and_then(|mut s| s.query_map([manga], read)?.collect::<rusqlite::Result<Vec<f64>>>());
        numbers.map_or(0, |n| count(&n))
    }

    /// Puts `to` in the library in the place of `from`. All of it or nothing. `to` was just asked to its source.
    pub fn move_series(&self, from: i64, to: i64, carry: Carry) -> Result<(), String> {
        let said = |e: rusqlite::Error| format!("Your library could not be saved: {e}");
        // It reads before it writes: asking for the write lock at once is what makes it wait for its turn.
        let t = Transaction::new_unchecked(self.raw(), TransactionBehavior::Immediate).map_err(said)?;
        if from == to {
            return Err("This is the same series.".into());
        }
        // It may have left the library while it waited its turn: it must not come back.
        let there = "SELECT count(DISTINCT anime)=1 AND count(*)=2 AND max(id=?1 AND favorite) FROM manga WHERE id IN (?1,?2)";
        if !t.query_row(there, [from, to], |r| r.get::<_, bool>(0)).map_err(said)? {
            return Err("This series is not in your library any more.".into());
        }
        let (old, new) = (places(&t, from).map_err(said)?, places(&t, to).map_err(said)?);
        let listed: i64 = t.query_row("SELECT count(*) FROM chapter WHERE manga=?1 AND gone=0", [to], |r| r.get(0)).map_err(said)?;
        if listed == 0 && !old.is_empty() {
            return Err(EMPTY.into());
        }
        carry_over(&t, from, to, carry, &old, &new).and_then(|_| t.commit()).map_err(said)
    }
}

fn carry_over(t: &Connection, from: i64, to: i64, carry: Carry, old: &[(i64, Place)], new: &[(i64, Place)]) -> rusqlite::Result<()> {
    if carry.categories {
        t.execute("INSERT OR IGNORE INTO manga_category(manga,category) SELECT ?2, category FROM manga_category WHERE manga=?1", [from, to])?;
    }
    if carry.progress {
        let bare = |l: &[(i64, Place)]| l.iter().map(|p| p.1).collect::<Vec<_>>();
        let (was, is) = (bare(new), transfer(&bare(old), &bare(new)));
        for ((id, _), (_, b)) in new.iter().zip(was.iter().zip(&is)).filter(|(_, (a, b))| a != b) {
            t.execute("UPDATE chapter SET read=?2, page=?3, pages=?4, read_at=?5 WHERE id=?1", params![id, b.read, b.page, b.pages, b.at])?;
        }
        // The history is moved: the series must not be in it twice. One that stays keeps its own, or it could not go on
        // from where it was; so does one whose chapters found no place there.
        if !carry.keep && was != is {
            t.execute("UPDATE chapter SET read_at=0 WHERE manga=?1 AND read_at>0", [from])?;
        }
        // The same title on the accounts of the person: it goes on being updated from the new source.
        t.execute(
            "INSERT OR IGNORE INTO track(manga,service,owner,remote,title,status,progress,score,total,pulled,waiting)
             SELECT ?2,service,owner,remote,title,status,progress,score,total,pulled,waiting FROM track WHERE manga=?1",
            [from, to],
        )?;
        // Already linked there to the same title: what could not be sent yet must not be lost.
        t.execute(
            "UPDATE track SET waiting=max(track.waiting,o.waiting) FROM track o
             WHERE track.manga=?2 AND o.manga=?1 AND o.service=track.service AND o.owner=track.owner AND o.remote=track.remote",
            [from, to],
        )?;
        if !carry.keep {
            // One linked there to another title is not the same: what is only here is not thrown away.
            let same = "SELECT 1 FROM track n WHERE n.manga=?2 AND n.service=track.service AND n.owner=track.owner AND n.remote=track.remote";
            t.execute(&format!("DELETE FROM track WHERE manga=?1 AND EXISTS({same})"), [from, to])?;
        }
    }
    t.execute(
        "UPDATE manga SET favorite=1, mode=ifnull(mode,(SELECT mode FROM manga WHERE id=?1)),
         added=ifnull((SELECT added FROM manga WHERE id=?1 AND favorite=1 AND added>0),CASE WHEN favorite=1 AND added>0 THEN added ELSE ?3 END) WHERE id=?2",
        [from, to, now()],
    )?;
    if !carry.keep {
        t.execute("UPDATE manga SET favorite=0 WHERE id=?1", [from])?;
    }
    Ok(())
}

// The same series elsewhere

/// How alike two titles must be to be the same series.
const ALIKE: f64 = 0.85;
/// Results looked at in each source: the closest titles only, so vague words do not ask for dozens of chapter lists.
const LOOKED: usize = 2;

/// Without the tag sites add at the end, such as "(ITA)" or "[SUB ITA]", which others do not use.
pub fn words(title: &str) -> &str {
    let title = title.trim();
    let bare = || {
        let open = if title.ends_with([')', ']']) { title.rfind(['(', '['])? } else { return None };
        let inside = &title[open + 1..title.len() - 1];
        let bare = title[..open].trim_end();
        ((1..=12).contains(&inside.chars().count()) && !inside.contains([')', ']']) && !bare.is_empty()).then_some(bare)
    };
    bare().unwrap_or(title)
}

/// The words of a title, without accents, capitals or signs.
fn plain(title: &str) -> Vec<String> {
    let wide: Vec<u16> = words(title).encode_utf16().collect();
    let mut room = vec![0u16; wide.len() * 6 + 16];
    let n = if wide.is_empty() { 0 } else { unsafe { NormalizeString(NormalizationD, &wide, Some(&mut room)) } };
    let apart = if n > 0 { &room[..n as usize] } else { &wide[..] };
    let mark = |c: &char| matches!(*c as u32, 0x300..=0x36F | 0x1AB0..=0x1AFF | 0x1DC0..=0x1DFF | 0x20D0..=0x20FF | 0x3099..=0x309A | 0xFE20..=0xFE2F);
    let clean: String = char::decode_utf16(apart.iter().copied()).flatten().filter(|c| !mark(c)).flat_map(char::to_lowercase).collect();
    clean.split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).map(String::from).collect()
}

/// The numbers in a title. "Black Clover" and "Black Clover 2" differ by one letter, and are two series.
/// A lone I, V or X is not counted: it is more often a word, as in "Hunter x Hunter".
fn numbers(words: &[String]) -> Vec<String> {
    const ROMAN: [&str; 7] = ["ii", "iii", "iv", "vi", "vii", "viii", "ix"];
    let mut all = Vec::new();
    for w in words {
        match ROMAN.iter().position(|r| r == w) {
            Some(i) => all.push([2, 3, 4, 6, 7, 8, 9][i].to_string()),
            None => all.extend(w.split(|c: char| !c.is_numeric()).filter(|n| !n.is_empty()).map(|n| n.trim_start_matches('0').to_string())),
        }
    }
    all
}

/// What the tag left out by `words` says of the series: "(Season 2)" and "(2)" are the second one, as "2" is in a name;
/// the first is what a series is called when nothing is said. Then the year. "[4K]", "[1080p]" and "[VI]" say nothing.
fn tag(title: &str) -> (Vec<String>, Option<String>) {
    let all = title.trim()[words(title).len()..].to_lowercase();
    let said: Vec<&str> = all.split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).collect();
    let number = |w: &&str| {
        let bare = ["st", "nd", "rd", "th", "a", "ª"].iter().find_map(|e| w.strip_suffix(e)).unwrap_or(w);
        let digits = bare.len() <= 2 && bare.chars().all(|c| c.is_ascii_digit());
        ["", "", "ii", "iii", "iv"].iter().rposition(|r| *r == bare).filter(|n| *n > 1).or_else(|| bare.parse().ok().filter(|_| digits))
    };
    // "Season 2", "S2" or "2nd season": the number follows its word, is one with it, or comes before.
    let of = |names: &[&str]| {
        said.iter().enumerate().find_map(|(i, w)| {
            let rest = names.iter().find_map(|n| w.strip_prefix(n))?;
            if !rest.is_empty() {
                return number(&rest);
            }
            said.get(i + 1).and_then(number).or_else(|| said.get(i.checked_sub(1)?).and_then(number))
        })
    };
    let season = of(&["season", "stagione", "s"]).or_else(|| if said.len() == 1 || said.first() == Some(&"tv") { said.last().and_then(number) } else { None });
    let part = of(&["parte", "part", "pt", "cour"]);
    let numbers = season.filter(|n| *n > 1).map(|n| n.to_string()).into_iter().chain(part.filter(|n| *n > 1).map(|n| format!("p{n}")));
    let year = said.iter().find(|w| w.len() == 4 && w.parse::<u32>().is_ok_and(|y| (1950..2040).contains(&y))).map(|w| w.to_string());
    (numbers.collect(), year)
}

/// 1 for the same title, down to 0. With other numbers, or another year, it is another series, however close the rest is.
pub fn likeness(a: &str, b: &str) -> f64 {
    let ((in_a, year_a), (in_b, year_b)) = (tag(a), tag(b));
    let (a, b) = (plain(a), plain(b));
    let all = |w: &[String], tag: Vec<String>| numbers(w).into_iter().chain(tag).collect::<Vec<_>>();
    if a.is_empty() || b.is_empty() || all(&a, in_a) != all(&b, in_b) || (year_a.is_some() && year_b.is_some() && year_a != year_b) {
        return 0.0;
    }
    let letters = |w: Vec<String>| w.concat().chars().collect::<Vec<char>>();
    let (a, b) = (letters(a), letters(b));
    if a == b {
        return 1.0;
    }
    let mut before: Vec<usize> = (0..=b.len()).collect();
    for (i, x) in a.iter().enumerate() {
        let mut row = vec![i + 1];
        for (j, y) in b.iter().enumerate() {
            row.push((row[j] + 1).min(before[j + 1] + 1).min(before[j] + usize::from(x != y)));
        }
        before = row;
    }
    1.0 - before[b.len()] as f64 / a.len().max(b.len()) as f64
}

/// The results worth a look, the closest first.
pub fn close(title: &str, found: &[String]) -> Vec<(usize, f64)> {
    let mut all: Vec<(usize, f64)> = found.iter().enumerate().map(|(i, t)| (i, likeness(title, t))).filter(|(_, l)| *l >= ALIKE).collect();
    all.sort_by(|a, b| b.1.total_cmp(&a.1));
    all.truncate(LOOKED);
    all
}

/// How many chapters a list really has: the same one from several groups counts once, those without a number one each.
pub fn count(numbers: &[f64]) -> usize {
    let known: HashSet<i64> = numbers.iter().filter(|n| **n >= 0.0).map(|n| (n * 1000.0).round() as i64).collect();
    known.len() + numbers.iter().filter(|n| **n < 0.0).count()
}

/// A result that looks like the series.
#[derive(Clone, Debug, PartialEq)]
pub struct Hit {
    /// The place of its source among the chosen ones.
    pub source: usize,
    pub item: serde_json::Value,
    pub title: String,
    pub likeness: f64,
    pub count: usize,
}

/// The one to move to: with the most chapters, or from the first source. One without chapters is never chosen.
pub fn best(hits: &[Hit], first: bool) -> Option<usize> {
    let rank = |h: &Hit| if first { (h.source, 0) } else { (0, usize::MAX - h.count) };
    let all = hits.iter().enumerate().filter(|(_, h)| h.count > 0);
    all.min_by(|(_, a), (_, b)| {
        rank(a).cmp(&rank(b)).then(b.likeness.total_cmp(&a.likeness)).then(a.source.cmp(&b.source)).then(b.count.cmp(&a.count))
    })
    .map(|(i, _)| i)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::Manga;
    use serde_json::json;
    use std::path::Path;

    fn place(number: f64, read: bool, page: i64, at: i64) -> Place {
        Place { number, read, page, pages: if page > 0 { 20 } else { 0 }, at }
    }

    fn fresh(numbers: &[f64]) -> Vec<Place> {
        numbers.iter().map(|n| Place { number: *n, ..Default::default() }).collect()
    }

    #[test]
    fn read_up_to_the_highest_number_even_with_holes() {
        let r = transfer(&[place(1.0, true, 0, 1), place(3.0, true, 0, 2), place(4.0, false, 7, 5)], &fresh(&[1.0, 2.0, 3.0, 4.0, 5.0]));
        assert_eq!(r.iter().map(|p| p.read).collect::<Vec<_>>(), [true, true, true, false, false]);
        assert_eq!((r[3].page, r[3].pages, r[3].at, r[4]), (7, 20, 5, fresh(&[5.0])[0]));
    }

    #[test]
    fn half_chapters_doubles_and_unknown_numbers() {
        let r = transfer(&[place(10.5, true, 0, 3), place(10.5, false, 4, 9), place(-1.0, true, 0, 1)], &fresh(&[10.0, 10.5, -1.0, 11.0]));
        assert_eq!(r.iter().map(|p| p.read).collect::<Vec<_>>(), [true, true, false, false]);
        assert_eq!((r[1].page, r[1].at), (0, 9));
        // Only something without a number was read: nothing is guessed.
        assert_eq!(transfer(&[place(-1.0, true, 0, 4)], &fresh(&[1.0])), fresh(&[1.0]));
        assert_eq!(transfer(&[], &fresh(&[1.0, 2.0])), fresh(&[1.0, 2.0]));
    }

    #[test]
    fn what_was_already_read_there_never_goes_back() {
        let old = [place(1.0, false, 3, 5), place(2.0, false, 9, 6), place(3.0, false, 2, 1)];
        let new = [place(1.0, true, 0, 50), place(2.0, false, 4, 2), place(3.0, false, 15, 70)];
        let r = transfer(&old, &new);
        assert_eq!((r[0], r[2]), (new[0], new[2]));
        assert_eq!((r[1].page, r[1].at), (9, 6));
    }

    #[test]
    fn the_last_chapter_missing_there_does_not_lose_the_place() {
        let r = transfer(&[place(1.0, true, 0, 10), place(2.0, true, 0, 20), place(2.5, false, 4, 30)], &fresh(&[1.0, 2.0, 3.0]));
        assert_eq!(r.iter().map(|p| p.at).collect::<Vec<_>>(), [10, 30, 0]);
    }

    fn library(d: &mut Db, source: &str, chapters: &[&str]) -> i64 {
        let m = d.open_manga(source, false, &json!({ "url": "/x", "title": "X" })).unwrap().id;
        let list: Vec<_> = chapters.iter().map(|c| json!({ "url": format!("/{c}"), "name": format!("Chapter {c}") })).collect();
        d.update_manga(m, &json!({}), &list).unwrap();
        m
    }

    fn get(d: &Db, id: i64) -> Manga {
        d.manga(id).unwrap().unwrap()
    }

    fn setup() -> (Db, i64, i64) {
        let mut d = Db::open(Path::new(":memory:")).unwrap();
        let a = library(&mut d, "1", &["3", "2", "1"]);
        let b = library(&mut d, "2", &["4", "3", "2", "1"]);
        d.set_favorite(a, true).unwrap();
        d.set_mode(a, 2).unwrap();
        let c = d.chapters(a).unwrap();
        d.progress(a, c[2].id, 9, 10, true, None).unwrap();
        d.progress(a, c[1].id, 5, 10, false, None).unwrap();
        d.raw().execute("UPDATE manga SET added=77 WHERE id=?1", [a]).unwrap();
        let shelf = d.add_category(false, "Mine").unwrap();
        d.set_categories(a, &[shelf].into()).unwrap();
        let track = "INSERT INTO track(manga,service,owner,remote,title,status,progress,score,total) VALUES(?1,'MAL',1,?2,'X','reading',1,0,0)";
        d.raw().execute(track, [a, 500]).unwrap();
        (d, a, b)
    }

    fn links(d: &Db, id: i64) -> Vec<i64> {
        d.raw().prepare("SELECT remote FROM track WHERE manga=?1").unwrap().query_map([id], |r| r.get(0)).unwrap().map(Result::unwrap).collect()
    }

    #[test]
    fn a_moved_series_takes_the_place_of_the_old_one() {
        let (d, a, b) = setup();
        d.move_series(a, b, Carry::default()).unwrap();
        assert_eq!((get(&d, a).favorite, get(&d, b).favorite, get(&d, b).mode), (false, true, Some(2)));
        let c = d.chapters(b).unwrap();
        assert_eq!(c.iter().map(|c| (c.read, c.page)).collect::<Vec<_>>(), [(false, 0), (false, 0), (false, 5), (true, 0)]);
        assert_eq!(d.next_to_read(b).unwrap().unwrap().id, c[2].id);
        assert_eq!(d.library().unwrap().iter().map(|m| (m.id, m.added)).collect::<Vec<_>>(), [(b, 77)]);
        assert_eq!(d.history(false, 9).unwrap().iter().map(|f| f.manga.id).collect::<Vec<_>>(), [b]);
        assert_eq!(d.categories_of(b).unwrap().len(), 1);
        assert_eq!((links(&d, a), links(&d, b)), (vec![], vec![500]));
    }

    #[test]
    fn what_was_not_sent_yet_is_not_lost() {
        let (d, a, b) = setup();
        d.move_series(a, b, Carry { keep: true, ..Carry::default() }).unwrap();
        // Read further on the old one, without a network.
        d.raw().execute("UPDATE track SET waiting=iif(manga=?1,9,0)", [a]).unwrap();
        d.move_series(a, b, Carry::default()).unwrap();
        let left: Vec<(i64, i64)> = d.raw().prepare("SELECT manga, waiting FROM track").unwrap().query_map([], |r| Ok((r.get(0)?, r.get(1)?))).unwrap().map(Result::unwrap).collect();
        assert_eq!(left, [(b, 9)]);
    }

    #[test]
    fn only_what_was_chosen_comes_along() {
        let (d, a, b) = setup();
        d.move_series(a, b, Carry { progress: false, categories: false, keep: true }).unwrap();
        assert_eq!((get(&d, a).favorite, get(&d, b).favorite), (true, true));
        assert!(d.chapters(b).unwrap().iter().all(|c| !c.read && c.page == 0));
        assert_eq!(d.history(false, 9).unwrap()[0].manga.id, a);
        assert_eq!((d.categories_of(b).unwrap().len(), links(&d, a), links(&d, b)), (0, vec![500], vec![]));
        // With the original kept, both are on the account; a link chosen there by hand is not replaced.
        d.raw().execute("UPDATE track SET remote=9, manga=?1", [b]).unwrap();
        d.raw().execute("INSERT INTO track(manga,service,owner,remote,title,status,progress,score,total) VALUES(?1,'MAL',1,500,'X','reading',1,0,0)", [a]).unwrap();
        d.move_series(a, b, Carry { keep: true, ..Carry::default() }).unwrap();
        assert_eq!((links(&d, a), links(&d, b)), (vec![500], vec![9]));
        // The one that stays still goes on from where it was.
        assert_eq!(d.next_to_read(a).unwrap().unwrap().page, 5);
        d.move_series(a, b, Carry::default()).unwrap();
        assert_eq!((links(&d, a), links(&d, b)), (vec![500], vec![9]));
        // It left the library while waiting: it does not come back.
        d.set_favorite(b, false).unwrap();
        assert!(d.move_series(a, b, Carry::default()).is_err() && !get(&d, b).favorite);
    }

    #[test]
    fn only_numbers_that_are_stated() {
        for (name, n) in [("Chapter 5", 5.0), ("Vol. 2 Ch. 12.5 - The 3 kings", 12.5), ("Episodio 7", 7.0), ("Cap.3", 3.0), ("12", 12.0), ("#4", 4.0), ("Ep 10,5", 10.5)] {
            assert_eq!(number(name), n, "{name}");
        }
        for name in ["Oneshot 2021", "Volume 12 Extra", "March 2021", "Stagione 2 Episodio 3", "Episode 3 (Season 2)", "Chapter", "", "Ch. ...", "Step 3"] {
            assert_eq!(number(name), -1.0, "{name}");
        }
    }

    #[test]
    fn an_empty_source_changes_nothing() {
        let (mut d, a, _) = setup();
        let empty = library(&mut d, "3", &[]);
        assert_eq!(d.move_series(a, empty, Carry::default()), Err(EMPTY.into()));
        assert_eq!((get(&d, a).favorite, get(&d, empty).favorite), (true, false));
        assert_eq!((d.history(false, 9).unwrap()[0].manga.id, links(&d, a)), (a, vec![500]));
        // Nor the same series, one of the other kind, or one no longer there.
        let film = d.open_manga("9", true, &json!({ "url": "/f", "title": "F" })).unwrap().id;
        assert!([a, film, 999].iter().all(|to| d.move_series(a, *to, Carry::default()).is_err()));
        assert!(get(&d, a).favorite);
    }

    #[test]
    fn there_and_back_again() {
        let (d, a, b) = setup();
        let before: Vec<_> = d.chapters(a).unwrap().iter().map(|c| (c.read, c.page)).collect();
        d.move_series(a, b, Carry::default()).unwrap();
        d.move_series(b, a, Carry::default()).unwrap();
        assert_eq!(d.chapters(a).unwrap().iter().map(|c| (c.read, c.page)).collect::<Vec<_>>(), before);
        assert_eq!(d.library().unwrap().iter().map(|m| (m.id, m.added)).collect::<Vec<_>>(), [(a, 77)]);
        assert_eq!((links(&d, a), d.history(false, 9).unwrap().len()), (vec![500], 1));
    }

    #[test]
    fn progress_without_numbers_stays_where_it_was() {
        let mut d = Db::open(Path::new(":memory:")).unwrap();
        let a = library(&mut d, "1", &["one"]);
        let b = library(&mut d, "2", &["alpha", "beta"]);
        d.set_favorite(a, true).unwrap();
        d.progress(a, d.chapters(a).unwrap()[0].id, 3, 9, true, None).unwrap();
        d.move_series(a, b, Carry::default()).unwrap();
        assert!(d.chapters(b).unwrap().iter().all(|c| !c.read));
        assert_eq!(d.history(false, 9).unwrap()[0].manga.id, a);
    }

    #[test]
    fn titles() {
        assert_eq!([words("Naruto (ITA)"), words("One Piece [SUB ITA] "), words("(TV)"), words("A (a very long note here)"), words("Re:Zero")], ["Naruto", "One Piece", "(TV)", "A (a very long note here)", "Re:Zero"]);
        assert_eq!(likeness("Ao Ashi", "ao-ashi!"), 1.0);
        assert_eq!(likeness("Pokémon (ITA)", "POKEMON"), 1.0);
        assert!(likeness("Naruto", "Naruto Shippuden") < ALIKE && likeness("", "x") == 0.0 && likeness("!!", "??") == 0.0);
        assert!(likeness("Shingeki no Kyojin", "Shingeki no Kyojiin") >= ALIKE);
        assert_eq!(likeness("進撃の巨人", "進撃の巨人"), 1.0);
        // The next season is another series, even when it is one letter away.
        for (a, b) in [("Black Clover", "Black Clover 2"), ("The Apothecary Diaries 2", "The Apothecary Diaries 3"), ("Mushoku Tensei", "Mushoku Tensei II"), ("Blue Period 10", "Blue Period 1")] {
            assert_eq!(likeness(a, b), 0.0, "{a} / {b}");
        }
        assert!(likeness("Mushoku Tensei 2", "Mushoku Tensei II") >= ALIKE);
        assert!(likeness("Hunter x Hunter (2011)", "Hunter × Hunter") >= ALIKE);
        assert_eq!(likeness("20th Century Boys", "20th century boys"), 1.0);
        // So it is when the season is in the tag at the end.
        for (a, b) in [("Serie (Season 1)", "Serie (Season 2)"), ("Serie", "Serie (Season 2)"), ("Serie", "Serie [S2]"), ("Serie (ITA)", "Serie (2)"), ("Serie", "Serie (2nd Season)"),
            ("Serie", "Serie (Stagione 2)"), ("Serie", "Serie (II)"), ("Serie (Part 2)", "Serie (Season 2)"), ("Serie", "Serie (Part 2)"), ("Serie (Parte 2)", "Serie (Parte 3)"), ("Serie (1999)", "Serie (2011)"), ("Serie (S2 Part 1)", "Serie (S2 Part 2)"), ("Serie (S2 Part 2)", "Serie (S3 Part 2)"), ("Serie", "Serie (TV 2)")] {
            assert_eq!((likeness(a, b), likeness(b, a)), (0.0, 0.0), "{a} / {b}");
        }
        for (a, b) in [("Serie (Season 1)", "Serie"), ("Serie (Season 2)", "Serie [S2]"), ("Serie [4K]", "Serie [1080p]"), ("Serie [VI]", "Serie [SUB ITA]"), ("Serie (Season 2)", "SERIE (2ª Stagione)"), ("Serie", "Serie (TV)"), ("Serie [10-bit]", "Serie [1080p]"), ("Serie (S2 Part 1)", "Serie (Season 2)"), ("Serie [SUB]", "Serie [HD 5.1]"), ("Serie (2)", "Serie (Season II)")] {
            assert_eq!((likeness(a, b), likeness(b, a)), (1.0, 1.0), "{a} / {b}");
        }
        assert!(likeness("Black Clover 2", "Black Clover (Season 2)") >= ALIKE);
        let found = ["Bleach", "Naruto Shippuden", "Naruto [ITA]", "Narutoo", "naruto"].map(String::from);
        assert_eq!(close("Naruto", &found).iter().map(|x| x.0).collect::<Vec<_>>(), [2, 4]);
        assert_eq!(count(&[1.0, 1.0, 1.5, -1.0, -1.0]), 4);
    }

    #[test]
    fn which_one() {
        let hit = |source, likeness, count| Hit { source, item: json!({}), title: String::new(), likeness, count };
        let all = [hit(0, 0.9, 10), hit(1, 1.0, 0), hit(2, 0.95, 30), hit(3, 1.0, 30)];
        assert_eq!((best(&all, false), best(&all, true)), (Some(3), Some(0)));
        assert_eq!((best(&all[1..2], false), best(&[], true)), (None, None));
    }
}
