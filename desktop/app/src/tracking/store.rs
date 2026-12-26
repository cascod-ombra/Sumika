//! The accounts and the series linked to them, in the library file.

use super::secret;
use crate::db::now;
use rusqlite::{Connection, OptionalExtension, Row, params};
use serde_json::{Value, json};

type R<T> = rusqlite::Result<T>;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Service {
    AniList,
    Mal,
}

pub const ALL: [Service; 2] = [Service::AniList, Service::Mal];

impl Service {
    pub fn key(self) -> &'static str {
        ["ANILIST", "MAL"][self as usize]
    }

    pub fn label(self) -> &'static str {
        ["AniList", "MyAnimeList"][self as usize]
    }

    /// The host of the address the sign-in comes back to.
    pub fn back(self) -> &'static str {
        ["anilist-auth", "mal-auth"][self as usize]
    }

    fn of(key: &str) -> Service {
        if key == "MAL" { Service::Mal } else { Service::AniList }
    }
}

/// A series here and the same one on an account.
#[derive(Clone, Debug, PartialEq)]
pub struct Link {
    pub manga: i64,
    pub anime: bool,
    pub service: Service,
    pub owner: i64,
    pub remote: i64,
    pub title: String,
    pub status: String,
    pub progress: i64,
    pub score: f64,
    pub total: i64,
    /// The account's progress already marked here; -1: never brought here.
    pub pulled: i64,
    pub waiting: i64,
}

/// An account as shown: never its token.
#[derive(Clone, Debug, PartialEq)]
pub struct Account {
    pub service: Service,
    pub owner: i64,
    pub name: String,
    pub error: String,
    /// It has a token, good or not.
    pub ready: bool,
    pub pull: bool,
    pub pulled_at: i64,
}

/// What opens an account. No Debug: it must not end up in a message.
#[derive(Clone)]
pub struct Session {
    pub token: String,
    pub refresh: String,
    /// When the token ends, in milliseconds.
    pub until: i64,
}

impl Session {
    pub fn seal(&self) -> Option<Vec<u8>> {
        secret::seal(json!([self.token, self.refresh, self.until]).to_string().as_bytes())
    }

    pub fn unseal(sealed: &[u8]) -> Option<Session> {
        let v: Value = serde_json::from_slice(&secret::unseal(sealed)?).ok()?;
        Some(Session { token: v[0].as_str()?.into(), refresh: v[1].as_str()?.into(), until: v[2].as_i64()? })
    }
}

// Accounts

pub fn account(c: &Connection, s: Service) -> Option<Account> {
    c.query_row("SELECT owner, name, error, secret IS NOT NULL, pull, pulled_at FROM tracker WHERE service=?1", [s.key()], |r| {
        Ok(Account { service: s, owner: r.get(0)?, name: r.get(1)?, error: r.get(2)?, ready: r.get(3)?, pull: r.get(4)?, pulled_at: r.get(5)? })
    })
    .optional()
    .ok()
    .flatten()
}

/// Another person on the same service starts from nothing; the same one goes on.
pub fn connect(c: &Connection, s: Service, owner: i64, name: &str, sealed: &[u8]) -> R<()> {
    c.execute(
        "INSERT INTO tracker(service,secret,owner,name) VALUES(?1,?2,?3,?4) ON CONFLICT(service) DO UPDATE SET secret=?2, name=?4, error='',
         pull=pull AND owner=?3, pulled_at=CASE WHEN owner=?3 THEN pulled_at ELSE 0 END, owner=?3",
        params![s.key(), sealed, owner, name],
    )
    .map(|_| ())
}

/// Forgets the account and what waits to be sent. The links stay, for when it comes back.
pub fn disconnect(c: &Connection, s: Service) -> R<()> {
    // What held the token is overwritten, not only freed: every connection here has `secure_delete`.
    let t = c.unchecked_transaction()?;
    t.execute("DELETE FROM tracker WHERE service=?1", [s.key()])?;
    t.execute("UPDATE track SET waiting=0 WHERE service=?1", [s.key()])?;
    t.commit()?;
    let _ = c.query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |_| Ok(()));
    Ok(())
}

pub fn secret_of(c: &Connection, s: Service) -> R<Option<(i64, Option<Vec<u8>>)>> {
    c.query_row("SELECT owner, secret FROM tracker WHERE service=?1", [s.key()], |r| Ok((r.get(0)?, r.get(1)?))).optional()
}

/// Puts a new secret (or none) in the place of `old`. False when the account was changed or removed meanwhile.
pub fn swap(c: &Connection, s: Service, old: &[u8], new: Option<&[u8]>) -> R<bool> {
    Ok(c.execute("UPDATE tracker SET secret=?3 WHERE service=?1 AND secret=?2", params![s.key(), old, new])? == 1)
}

pub fn set_error(c: &Connection, s: Service, owner: i64, error: &str) -> R<()> {
    c.execute("UPDATE tracker SET error=?3 WHERE service=?1 AND owner=?2 AND error<>?3", params![s.key(), owner, error]).map(|_| ())
}

pub fn set_pull(c: &Connection, s: Service, on: bool) -> R<()> {
    c.execute("UPDATE tracker SET pull=?2 WHERE service=?1", params![s.key(), on]).map(|_| ())
}

pub fn set_pulled_at(c: &Connection, s: Service, owner: i64, at: i64) -> R<()> {
    c.execute("UPDATE tracker SET pulled_at=?3 WHERE service=?1 AND owner=?2", params![s.key(), owner, at]).map(|_| ())
}

// Links

const LINK: &str = "SELECT t.manga, m.anime, t.service, t.owner, t.remote, t.title, t.status, t.progress, t.score, t.total, t.pulled, t.waiting
    FROM track t JOIN manga m ON m.id=t.manga";
const SAME: &str = "manga=?1 AND service=?2 AND owner=?3 AND remote=?4";

fn link(r: &Row) -> R<Link> {
    Ok(Link {
        manga: r.get(0)?,
        anime: r.get(1)?,
        service: Service::of(&r.get::<_, String>(2)?),
        owner: r.get(3)?,
        remote: r.get(4)?,
        title: r.get(5)?,
        status: r.get(6)?,
        progress: r.get(7)?,
        score: r.get(8)?,
        total: r.get(9)?,
        pulled: r.get(10)?,
        waiting: r.get(11)?,
    })
}

/// Of the account now connected.
pub fn link_of(c: &Connection, manga: i64, a: &Account) -> Option<Link> {
    c.query_row(&format!("{LINK} WHERE t.manga=?1 AND t.service=?2 AND t.owner=?3"), params![manga, a.service.key(), a.owner], link).optional().ok().flatten()
}

pub fn links(c: &Connection, a: &Account, only_waiting: bool) -> R<Vec<Link>> {
    c.prepare(&format!("{LINK} WHERE t.service=?1 AND t.owner=?2 AND (t.waiting>0 OR NOT ?3) ORDER BY t.rowid"))?
        .query_map(params![a.service.key(), a.owner, only_waiting], link)?
        .collect()
}

pub fn add(c: &Connection, l: &Link) -> R<()> {
    c.execute(
        "INSERT OR REPLACE INTO track(manga,service,owner,remote,title,status,progress,score,total) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9)",
        params![l.manga, l.service.key(), l.owner, l.remote, l.title, l.status, l.progress, l.score, l.total],
    )
    .map(|_| ())
}

pub fn remove(c: &Connection, l: &Link) -> R<()> {
    c.execute(&format!("DELETE FROM track WHERE {SAME}"), params![l.manga, l.service.key(), l.owner, l.remote]).map(|_| ())
}

pub fn set_waiting(c: &Connection, l: &Link, waiting: i64) -> R<()> {
    c.execute(&format!("UPDATE track SET waiting=?5 WHERE {SAME}"), params![l.manga, l.service.key(), l.owner, l.remote, waiting]).map(|_| ())
}

/// What the site says now, for a series on screen.
pub fn seen(c: &Connection, l: &Link) -> R<()> {
    c.execute(
        &format!("UPDATE track SET progress=?5, status=?6, score=?7, total=?8 WHERE {SAME}"),
        params![l.manga, l.service.key(), l.owner, l.remote, l.progress, l.status, l.score, l.total],
    )
    .map(|_| ())
}

/// After telling the account about `sent`. `before` is where it was: when all of that was here already, what was just
/// added is known too, and must not come back as if it had been read elsewhere.
pub fn synced(c: &Connection, l: &Link, before: i64, sent: i64) -> R<()> {
    let id = [l.manga, l.owner, l.remote, l.progress];
    c.execute(
        "UPDATE track SET progress=?4, status=?5, total=?6, score=?9,
         pulled=CASE WHEN pulled>=0 AND ?7<=pulled THEN MAX(pulled,?4) ELSE pulled END
         WHERE manga=?1 AND owner=?2 AND remote=?3 AND service=?8 AND progress<=?4",
        params![id[0], id[1], id[2], id[3], l.status, l.total, before, l.service.key(), l.score],
    )?;
    // Something may have been finished while this was on its way.
    c.execute(&format!("UPDATE track SET waiting=0 WHERE {SAME} AND waiting<=?5"), params![l.manga, l.service.key(), l.owner, l.remote, sent]).map(|_| ())
}

/// The account does not have this series: whatever it says from now on is new.
pub fn absent(c: &Connection, l: &Link) -> R<()> {
    c.execute(&format!("UPDATE track SET pulled=0 WHERE {SAME} AND pulled<0"), params![l.manga, l.service.key(), l.owner, l.remote]).map(|_| ())
}

// Chapters and their numbers

/// The number of a chapter from its name, when the source does not say it: "Ch. 12.5", "Episode 3", or the first number.
pub fn guess(name: &str) -> f64 {
    let low: Vec<char> = name.to_lowercase().chars().collect();
    let number = |mut i: usize| -> Option<f64> {
        let digit = |i: usize| low.get(i).is_some_and(char::is_ascii_digit);
        let mut s = String::new();
        while digit(i) {
            s.push(low[i]);
            i += 1;
        }
        if !s.is_empty() && matches!(low.get(i), Some('.' | ',')) && digit(i + 1) {
            s.push('.');
            i += 1;
            while digit(i) {
                s.push(low[i]);
                i += 1;
            }
        }
        s.parse().ok()
    };
    for i in 0..low.len() {
        // The longest first: "ch" is also the start of "chapter".
        for word in ["chapter", "ch.", "ch", "capitolo", "cap.", "cap", "episode", "ep.", "ep", "#"] {
            let n = word.chars().count();
            if low[i..].len() >= n && low[i..i + n].iter().copied().eq(word.chars()) {
                let gap = low[i + n..].iter().take_while(|c| c.is_whitespace()).count();
                if let Some(v) = number(i + n + gap) {
                    return v;
                }
            }
        }
    }
    (0..low.len()).find(|i| low[*i].is_ascii_digit()).and_then(number).unwrap_or(-1.0)
}

fn numbers(c: &Connection, manga: i64, read: bool, after: i64) -> R<Vec<(i64, f64)>> {
    c.prepare("SELECT id, number, name FROM chapter WHERE manga=?1 AND read=?2 AND id>?3")?
        .query_map(params![manga, read, after], |r| {
            let n: f64 = r.get(1)?;
            Ok((r.get(0)?, if n >= 0.0 { n } else { guess(&r.get::<_, String>(2)?) }))
        })?
        .collect()
}

/// How far a series was read here, in whole chapters or episodes. 0: not started, or without numbers.
pub fn highest(c: &Connection, manga: i64) -> i64 {
    numbers(c, manga, true, 0).unwrap_or_default().into_iter().map(|(_, n)| super::whole(n)).max().unwrap_or(0)
}

/// How far to tell an account. What waits may be more than is read here: a series moved to a source with fewer
/// chapters still has what it could not send before. Only the person takes it back: see `put_back`.
pub fn to_tell(c: &Connection, l: &Link) -> i64 {
    l.waiting.max(highest(c, l.manga))
}

/// The person marked something as unread. When that was the furthest, what waits goes back with it.
pub fn put_back(c: &Connection, manga: i64, before: i64) -> R<()> {
    let now = highest(c, manga);
    if now < before {
        c.execute("UPDATE track SET waiting=?2 WHERE manga=?1 AND waiting>?2", [manga, now])?;
    }
    Ok(())
}

/// The person marked them all as unread: nothing waits, not even what this source does not list.
pub fn all_back(c: &Connection, manga: i64) -> R<()> {
    c.execute("UPDATE track SET waiting=min(waiting,?2) WHERE manga=?1", [manga, highest(c, manga)]).map(|_| ())
}

/// Marks as read, without counting as read now, the chapters numbered above `from` and up to `to`.
fn mark(c: &Connection, manga: i64, from: i64, to: i64, after: i64) -> R<usize> {
    let mut n = 0;
    for (id, number) in numbers(c, manga, false, after)? {
        if number > from as f64 && number <= to as f64 {
            n += c.execute("UPDATE chapter SET read=1 WHERE id=?1", [id])?;
        }
    }
    Ok(n)
}

/// The numbers to mark: above the first, up to the second. What was brought here once is not marked again, so a
/// chapter put back to unread by hand stays unread.
pub fn to_mark(pulled: i64, remote: i64) -> Option<(i64, i64)> {
    (remote > 0 && remote > pulled).then_some((if pulled <= 0 { -1 } else { pulled }, remote))
}

/// Brings here where the account is. How many chapters were marked.
pub fn bring(c: &Connection, l: &Link, progress: i64, status: &str) -> R<usize> {
    let t = c.unchecked_transaction()?;
    let id = params![l.manga, l.service.key(), l.owner, l.remote];
    // Linked to another title, or unlinked, while the site was answering.
    let Some(pulled) = t.query_row(&format!("SELECT pulled FROM track WHERE {SAME}"), id, |r| r.get::<_, i64>(0)).optional()? else { return Ok(0) };
    let marked = to_mark(pulled, progress).map_or(Ok(0), |(from, to)| mark(&t, l.manga, from, to, 0))?;
    t.execute(
        &format!("UPDATE track SET pulled=MAX(pulled,?5), progress=?5, status=?6 WHERE {SAME}"),
        params![l.manga, l.service.key(), l.owner, l.remote, progress, status],
    )?;
    t.commit()?;
    Ok(marked)
}

pub fn last_chapter(c: &Connection, manga: i64) -> i64 {
    c.query_row("SELECT ifnull(max(id),0) FROM chapter WHERE manga=?1", [manga], |r| r.get(0)).unwrap_or(0)
}

/// Chapters the source lists only now, though the account says they were read.
pub fn reached(c: &Connection, manga: i64, after: i64) -> R<usize> {
    let to: i64 = c.query_row(
        "SELECT ifnull(max(t.pulled),0) FROM track t JOIN tracker k ON k.service=t.service AND k.owner=t.owner AND k.pull=1 WHERE t.manga=?1",
        [manga],
        |r| r.get(0),
    )?;
    if to <= 0 {
        return Ok(0);
    }
    // Together: one by one, each would be written to the disk.
    let t = c.unchecked_transaction()?;
    let n = mark(&t, manga, -1, to, after)?;
    t.commit()?;
    Ok(n)
}

/// Notes on the accounts now connected that a series was read further. Whether there is something to send.
pub fn finished(c: &Connection, manga: i64) -> R<bool> {
    let all: Vec<Link> = c
        .prepare(&format!("{LINK} JOIN tracker k ON k.service=t.service AND k.owner=t.owner WHERE t.manga=?1"))?
        .query_map([manga], link)?
        .collect::<R<_>>()?;
    if all.is_empty() {
        return Ok(false);
    }
    let mut any = false;
    for l in &all {
        let far = to_tell(c, l);
        if super::advance(l, far).is_some() {
            set_waiting(c, l, far)?;
            any = true;
        }
    }
    Ok(any)
}

/// Not from this moment on: the clock of a computer can be set back.
pub fn long_ago(at: i64, ms: i64) -> bool {
    !(0..ms).contains(&(now() - at))
}
