//! Library, repositories, extensions and settings, in one SQLite file.

use crate::discover::Interest;
use rusqlite::{Connection, OptionalExtension, Row, TransactionBehavior, params};
use serde_json::Value;
use std::collections::HashMap;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

type R<T> = rusqlite::Result<T>;

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Repo {
    pub url: String,
    pub name: String,
    pub key: String,
    pub website: String,
}

#[derive(Clone, Debug, Default)]
pub struct Extension {
    pub pkg: String,
    pub name: String,
    pub key: String,
    pub version: String,
    pub code: i64,
    /// File name inside the extensions folder.
    pub file: String,
    pub nsfw: bool,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Source {
    pub id: String,
    pub pkg: String,
    pub name: String,
    pub lang: String,
    pub latest: bool,
    /// Whether the extension offers settings for it.
    pub settings: bool,
    pub anime: bool,
}

#[derive(Clone, Debug, Default)]
pub struct Manga {
    pub id: i64,
    pub source: String,
    pub url: String,
    pub title: String,
    pub cover: String,
    pub author: String,
    pub artist: String,
    pub description: String,
    pub genres: Vec<String>,
    pub status: i64,
    pub memo: String,
    pub favorite: bool,
    pub fetched: i64,
    pub mode: Option<i64>,
    /// Its chapters are episodes: `page` and `pages` count seconds.
    pub anime: bool,
    /// From here on, filled only by `library`.
    pub unread: i64,
    pub total: i64,
    pub fresh: i64,
    pub added: i64,
    pub last_read: i64,
    /// When the newest chapter came out.
    pub latest: i64,
    /// Something of it is on this PC.
    pub saved: bool,
}

/// A row of Updates or History: a chapter, and when it was found or read.
pub struct Feed {
    pub manga: Manga,
    pub chapter: Chapter,
    pub at: i64,
}

#[derive(Clone, Debug, Default)]
pub struct Chapter {
    pub id: i64,
    pub manga: i64,
    pub url: String,
    pub name: String,
    pub scanlator: String,
    pub date: i64,
    pub memo: String,
    pub read: bool,
    pub page: i64,
    pub pages: i64,
}

/// Where a chapter being saved, or saved, stands.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub enum Kept {
    #[default]
    Waiting,
    Done,
    Failed,
    /// Its files are being deleted: gone on with at the next start if the app ends before.
    Leaving,
}

#[derive(Clone, Debug, Default)]
pub struct Download {
    pub chapter: i64,
    pub manga: i64,
    pub source: String,
    pub anime: bool,
    pub title: String,
    pub name: String,
    pub kept: Kept,
    /// Its folder, whole: it stays valid when the person chooses another one for the next downloads.
    /// Empty until the work starts.
    pub dir: String,
    pub done: i64,
    pub total: i64,
    pub bytes: i64,
    pub error: String,
    /// What is in the folder, written by `downloads`.
    pub info: Value,
}

pub struct Db {
    c: Connection,
    /// The session a reader or player belongs to, even while it is closing.
    session: Option<u64>,
    last_session: u64,
}

// Only the queries behind the pages use this view. Backups and tracking still see
// the real chapters. A chapter id can be reused after a source refresh.
const REAL: &str = "CREATE TEMP VIEW IF NOT EXISTS shelf AS SELECT * FROM main.chapter";
const PRIVATE: &str = "
CREATE TEMP TABLE marks(id INTEGER PRIMARY KEY, read INTEGER DEFAULT 0, page INTEGER DEFAULT 0,
    pages INTEGER DEFAULT 0, read_at INTEGER DEFAULT 0);
CREATE TEMP TRIGGER discard_mark AFTER DELETE ON main.chapter BEGIN DELETE FROM marks WHERE id=old.id; END;
CREATE TEMP VIEW shelf AS
    SELECT c.id,c.manga,c.url,c.name,c.scanlator,c.date,c.memo,c.pos,c.gone,c.found,
           ifnull(p.read,0) read, ifnull(p.page,0) page, ifnull(p.pages,0) pages, ifnull(p.read_at,0) read_at
    FROM main.chapter c LEFT JOIN marks p ON p.id=c.id;";

pub fn now() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

const SCHEMA: &str = "
CREATE TABLE repo(url TEXT PRIMARY KEY, name TEXT NOT NULL, key TEXT NOT NULL, website TEXT NOT NULL);
CREATE TABLE extension(pkg TEXT PRIMARY KEY, name TEXT NOT NULL, key TEXT NOT NULL, version TEXT NOT NULL,
  code INTEGER NOT NULL, file TEXT NOT NULL, nsfw INTEGER NOT NULL);
CREATE TABLE source(id TEXT PRIMARY KEY, pkg TEXT NOT NULL REFERENCES extension(pkg) ON DELETE CASCADE,
  name TEXT NOT NULL, lang TEXT NOT NULL, latest INTEGER NOT NULL, settings INTEGER NOT NULL DEFAULT 1, anime INTEGER NOT NULL DEFAULT 0);
CREATE TABLE manga(id INTEGER PRIMARY KEY, source TEXT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL,
  cover TEXT NOT NULL DEFAULT '', author TEXT NOT NULL DEFAULT '', artist TEXT NOT NULL DEFAULT '',
  description TEXT NOT NULL DEFAULT '', genres TEXT NOT NULL DEFAULT '[]', status INTEGER NOT NULL DEFAULT 0,
  memo TEXT NOT NULL DEFAULT '{}', favorite INTEGER NOT NULL DEFAULT 0, added INTEGER NOT NULL DEFAULT 0,
  fetched INTEGER NOT NULL DEFAULT 0, opened INTEGER NOT NULL DEFAULT 0, mode INTEGER, anime INTEGER NOT NULL DEFAULT 0, UNIQUE(source, url));
CREATE TABLE chapter(id INTEGER PRIMARY KEY, manga INTEGER NOT NULL REFERENCES manga(id) ON DELETE CASCADE,
  url TEXT NOT NULL, name TEXT NOT NULL, scanlator TEXT NOT NULL DEFAULT '', date INTEGER NOT NULL DEFAULT 0,
  memo TEXT NOT NULL DEFAULT '{}', pos INTEGER NOT NULL, read INTEGER NOT NULL DEFAULT 0,
  page INTEGER NOT NULL DEFAULT 0, pages INTEGER NOT NULL DEFAULT 0, read_at INTEGER NOT NULL DEFAULT 0,
  gone INTEGER NOT NULL DEFAULT 0, UNIQUE(manga, url));
CREATE INDEX chapter_read_at ON chapter(read_at) WHERE read_at > 0;
CREATE TABLE setting(k TEXT PRIMARY KEY, v TEXT NOT NULL);
";

/// Since version 4. `pos` is the order they were asked in; `state` is a `Kept`.
const DOWNLOADS: &str = "
CREATE TABLE download(chapter INTEGER PRIMARY KEY REFERENCES chapter(id) ON DELETE CASCADE, pos INTEGER NOT NULL,
  state INTEGER NOT NULL DEFAULT 0, dir TEXT NOT NULL DEFAULT '', done INTEGER NOT NULL DEFAULT 0, total INTEGER NOT NULL DEFAULT 0,
  bytes INTEGER NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT '', info TEXT NOT NULL DEFAULT '{}');
";
/// Since version 5. `number` is -1 when nobody said it: then it is looked for in the name. `secret` is encrypted, and
/// empty when the account has to sign in again. `waiting` is how far the account still has to be told, 0 for nothing.
const TRACKING: &str = "
ALTER TABLE chapter ADD COLUMN number REAL NOT NULL DEFAULT -1;
CREATE TABLE tracker(service TEXT PRIMARY KEY, secret BLOB, owner INTEGER NOT NULL, name TEXT NOT NULL,
  error TEXT NOT NULL DEFAULT '', pull INTEGER NOT NULL DEFAULT 0, pulled_at INTEGER NOT NULL DEFAULT 0);
CREATE TABLE track(manga INTEGER NOT NULL REFERENCES manga(id) ON DELETE CASCADE, service TEXT NOT NULL, owner INTEGER NOT NULL,
  remote INTEGER NOT NULL, title TEXT NOT NULL, status TEXT NOT NULL, progress INTEGER NOT NULL, score REAL NOT NULL, total INTEGER NOT NULL,
  pulled INTEGER NOT NULL DEFAULT -1, waiting INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(manga, service, owner));
-- Their chapters have no numbers yet: asked again when opened.
UPDATE manga SET fetched=0;
";
/// Since version 6: when a chapter came out in a series already known, 0 for all the others.
const FOUND: &str = "
ALTER TABLE chapter ADD COLUMN found INTEGER NOT NULL DEFAULT 0;
CREATE INDEX chapter_found ON chapter(found) WHERE found > 0;
";
/// Since version 7: categories, apart for manga and anime as on Android. A number is never given again, so what
/// was chosen cannot turn into something else. `hidden` is only carried for backups: nothing is hidden here.
const CATEGORIES: &str = "
CREATE TABLE category(id INTEGER PRIMARY KEY AUTOINCREMENT, anime INTEGER NOT NULL, name TEXT NOT NULL,
  sort INTEGER NOT NULL, hidden INTEGER NOT NULL DEFAULT 0);
CREATE TABLE manga_category(manga INTEGER NOT NULL REFERENCES manga(id) ON DELETE CASCADE,
  category INTEGER NOT NULL REFERENCES category(id) ON DELETE CASCADE, PRIMARY KEY(manga, category));
CREATE INDEX manga_category_category ON manga_category(category);
";
/// A chapter this much older than the last look at its series is not new: the site had only left it out.
const LATE: i64 = 14 * 86_400_000;
const VERSION: i64 = 7;

const MANGA: &str = "m.id, m.source, m.url, m.title, m.cover, m.author, m.artist, m.description, m.genres, m.status, m.memo, m.favorite, m.fetched, m.mode, m.anime";
/// The chapters of a series `c`: those the source lists, and those saved here even if it no longer does.
const LISTED: &str = "(c.gone=0 OR EXISTS(SELECT 1 FROM download d WHERE d.chapter=c.id AND d.state=1))";
const CHAPTER: &str = "c.id, c.manga, c.url, c.name, c.scanlator, c.date, c.memo, c.read, c.page, c.pages";

fn manga(r: &Row) -> R<Manga> {
    Ok(Manga {
        id: r.get(0)?,
        source: r.get(1)?,
        url: r.get(2)?,
        title: r.get(3)?,
        cover: r.get(4)?,
        author: r.get(5)?,
        artist: r.get(6)?,
        description: r.get(7)?,
        genres: serde_json::from_str(&r.get::<_, String>(8)?).unwrap_or_default(),
        status: r.get(9)?,
        memo: r.get(10)?,
        favorite: r.get(11)?,
        fetched: r.get(12)?,
        mode: r.get(13)?,
        anime: r.get(14)?,
        ..Default::default()
    })
}

fn chapter(r: &Row) -> R<Chapter> {
    Ok(Chapter {
        id: r.get(0)?,
        manga: r.get(1)?,
        url: r.get(2)?,
        name: r.get(3)?,
        scanlator: r.get(4)?,
        date: r.get(5)?,
        memo: r.get(6)?,
        read: r.get(7)?,
        page: r.get(8)?,
        pages: r.get(9)?,
    })
}

fn text(v: &Value, k: &str) -> String {
    v[k].as_str().unwrap_or_default().trim().to_string()
}

impl Db {
    pub fn open(path: &Path) -> Result<Db, String> {
        Self::init(Connection::open(path).map_err(|e| e.to_string())?)
    }

    fn init(mut c: Connection) -> Result<Db, String> {
        let run = |c: &mut Connection| -> R<i64> {
            c.busy_timeout(std::time::Duration::from_secs(3))?;
            c.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA foreign_keys=ON; PRAGMA secure_delete=ON;")?;
            let version: i64 = c.query_row("PRAGMA user_version", [], |r| r.get(0))?;
            if version >= VERSION {
                return Ok(version);
            }
            let t = c.transaction()?;
            if version == 0 {
                t.execute_batch(SCHEMA)?;
            }
            if version == 1 {
                // Nobody asked these extensions whether they have settings: the button shows, and opening it tells.
                t.execute_batch("ALTER TABLE source ADD COLUMN settings INTEGER NOT NULL DEFAULT 1")?;
            }
            if version == 1 || version == 2 {
                t.execute_batch(
                    "ALTER TABLE source ADD COLUMN anime INTEGER NOT NULL DEFAULT 0;
                     ALTER TABLE manga ADD COLUMN anime INTEGER NOT NULL DEFAULT 0;",
                )?;
            }
            if version < 4 {
                t.execute_batch(DOWNLOADS)?;
            }
            if version < 5 {
                t.execute_batch(TRACKING)?;
            }
            if version < 6 {
                t.execute_batch(FOUND)?;
            }
            t.execute_batch(CATEGORIES)?;
            t.pragma_update(None, "user_version", VERSION)?;
            t.commit()?;
            Ok(VERSION)
        };
        let version = run(&mut c).map_err(|e| e.to_string())?;
        if version > VERSION {
            return Err("this library was made by a newer version of Sumika".into());
        }
        c.execute_batch("PRAGMA temp_store=MEMORY").and_then(|_| c.execute_batch(REAL)).map_err(|e| e.to_string())?;
        Ok(Db { c, session: None, last_session: 0 })
    }

    pub fn session(&self) -> Option<u64> {
        self.session
    }

    pub fn set_incognito(&mut self, on: bool) -> R<()> {
        if on == self.session.is_some() {
            return Ok(());
        }
        let t = self.c.transaction()?;
        t.execute_batch("DROP VIEW temp.shelf")?;
        if on {
            t.execute_batch(PRIVATE)?;
        } else {
            t.execute_batch("DROP TRIGGER temp.discard_mark; DROP TABLE temp.marks")?;
            t.execute_batch(REAL)?;
        }
        t.commit()?;
        self.session = on.then(|| {
            self.last_session += 1;
            self.last_session
        });
        Ok(())
    }

    /// For the tables of `tracking`, which has its own questions.
    pub fn raw(&self) -> &Connection {
        &self.c
    }

    // Settings

    pub fn get(&self, k: &str) -> Option<String> {
        self.c.query_row("SELECT v FROM setting WHERE k=?1", [k], |r| r.get(0)).optional().ok().flatten()
    }

    pub fn set(&self, k: &str, v: &str) -> R<()> {
        self.c.execute("INSERT INTO setting VALUES(?1,?2) ON CONFLICT(k) DO UPDATE SET v=?2", [k, v]).map(|_| ())
    }

    // Repositories and extensions

    pub fn repos(&self) -> R<Vec<Repo>> {
        let mut s = self.c.prepare("SELECT url,name,key,website FROM repo ORDER BY name")?;
        s.query_map([], |r| Ok(Repo { url: r.get(0)?, name: r.get(1)?, key: r.get(2)?, website: r.get(3)? }))?.collect()
    }

    pub fn add_repo(&self, r: &Repo) -> R<()> {
        self.c.execute(
            "INSERT INTO repo VALUES(?1,?2,?3,?4) ON CONFLICT(url) DO UPDATE SET name=?2, key=?3, website=?4",
            params![r.url, r.name, r.key, r.website],
        )?;
        Ok(())
    }

    pub fn remove_repo(&self, url: &str) -> R<()> {
        self.c.execute("DELETE FROM repo WHERE url=?1", [url]).map(|_| ())
    }

    pub fn extensions(&self) -> R<Vec<Extension>> {
        let mut s = self.c.prepare("SELECT pkg,name,key,version,code,file,nsfw FROM extension ORDER BY name COLLATE NOCASE")?;
        s.query_map([], |r| {
            Ok(Extension {
                pkg: r.get(0)?,
                name: r.get(1)?,
                key: r.get(2)?,
                version: r.get(3)?,
                code: r.get(4)?,
                file: r.get(5)?,
                nsfw: r.get(6)?,
            })
        })?
        .collect()
    }

    pub fn save_extension(&mut self, e: &Extension, sources: &[Source]) -> R<()> {
        let t = self.c.transaction()?;
        t.execute("DELETE FROM extension WHERE pkg=?1", [&e.pkg])?;
        t.execute("INSERT INTO extension VALUES(?1,?2,?3,?4,?5,?6,?7)", params![e.pkg, e.name, e.key, e.version, e.code, e.file, e.nsfw])?;
        for s in sources {
            t.execute("INSERT INTO source VALUES(?1,?2,?3,?4,?5,?6,?7)", params![s.id, e.pkg, s.name, s.lang, s.latest, s.settings, s.anime])?;
        }
        t.commit()
    }

    pub fn remove_extension(&self, pkg: &str) -> R<()> {
        self.c.execute("DELETE FROM extension WHERE pkg=?1", [pkg]).map(|_| ())
    }

    pub fn sources(&self) -> R<Vec<Source>> {
        let mut s = self.c.prepare("SELECT id,pkg,name,lang,latest,settings,anime FROM source ORDER BY name COLLATE NOCASE, lang")?;
        s.query_map([], |r| Ok(Source { id: r.get(0)?, pkg: r.get(1)?, name: r.get(2)?, lang: r.get(3)?, latest: r.get(4)?, settings: r.get(5)?, anime: r.get(6)? }))?.collect()
    }

    // Series

    /// The series behind an entry of a catalogue: found again, or stored so it has an id.
    pub fn open_manga(&self, source: &str, anime: bool, item: &Value) -> R<Manga> {
        let url = text(item, "url");
        self.c.execute(
            "INSERT INTO manga(source,url,title,cover,memo,opened,anime) VALUES(?1,?2,?3,?4,?5,?6,?7)
             ON CONFLICT(source,url) DO UPDATE SET opened=?6, anime=?7, cover=CASE WHEN cover='' THEN ?4 ELSE cover END",
            params![source, url, text(item, "title"), text(item, "thumbnail"), memo(item), now(), anime],
        )?;
        self.c.query_row(&format!("SELECT {MANGA} FROM manga m WHERE source=?1 AND url=?2"), [source, &url], manga)
    }

    pub fn manga(&self, id: i64) -> R<Option<Manga>> {
        self.c.query_row(&format!("SELECT {MANGA} FROM manga m WHERE id=?1"), [id], manga).optional()
    }

    /// Stores what the source answered: details and the whole chapter list, newest first.
    pub fn update_manga(&mut self, id: i64, details: &Value, chapters: &[Value]) -> R<()> {
        // It reads before it writes: asking for the write lock at once is what makes it wait for its turn.
        let t = self.c.transaction_with_behavior(TransactionBehavior::Immediate)?;
        // The first time everything is new, so nothing is; also after a restore, which knows only what was read.
        let looked: i64 = t.query_row("SELECT fetched FROM manga WHERE id=?1", [id], |r| r.get(0)).optional()?.unwrap_or(0);
        let genres: Vec<&str> = details["genres"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
        t.execute(
            "UPDATE manga SET title=CASE WHEN ?2='' THEN title ELSE ?2 END, cover=CASE WHEN ?3='' THEN cover ELSE ?3 END,
             author=?4, artist=?5, description=?6, genres=?7, status=?8, memo=?9, fetched=?10 WHERE id=?1",
            params![
                id,
                text(details, "title"),
                text(details, "thumbnail"),
                text(details, "author"),
                text(details, "artist"),
                text(details, "description"),
                serde_json::to_string(&genres).unwrap_or_else(|_| "[]".into()),
                details["status"].as_i64().unwrap_or(0),
                memo(details),
                now()
            ],
        )?;
        // An empty answer never wipes the chapters we already know.
        if !chapters.is_empty() {
            let order = |t: &Connection| -> R<Vec<(i64, bool)>> {
                t.prepare("SELECT id, gone FROM chapter WHERE manga=?1 ORDER BY pos, id")?.query_map([id], |r| Ok((r.get(0)?, r.get(1)?)))?.collect()
            };
            let before = order(&t)?;
            t.execute("CREATE TEMP TABLE IF NOT EXISTS seen(url TEXT PRIMARY KEY)", [])?;
            t.execute("DELETE FROM seen", [])?;
            {
                let mut seen = t.prepare("INSERT OR IGNORE INTO seen VALUES(?1)")?;
                // A chapter listed twice keeps its first place.
                let mut fresh = Vec::new();
                for (i, c) in chapters.iter().enumerate() {
                    if seen.execute([text(c, "url")])? == 1 {
                        fresh.push((i, c));
                    }
                }
                // When a site changes the addresses, a chapter with the same name and group is the
                // same row: what was read stays read, also for a reader open on it.
                let mut moved = t.prepare(
                    "UPDATE chapter SET url=?2 WHERE ?3<>'' AND NOT EXISTS(SELECT 1 FROM chapter WHERE manga=?1 AND url=?2)
                     AND id=(SELECT id FROM chapter WHERE manga=?1 AND name=?3 AND scanlator=?4
                             AND url NOT IN (SELECT url FROM seen) ORDER BY gone, pos LIMIT 1)",
                )?;
                let mut up = t.prepare(
                    "INSERT INTO chapter(manga,url,name,scanlator,date,memo,pos,number,found) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9)
                     ON CONFLICT(manga,url) DO UPDATE SET name=?3, scanlator=?4, date=?5, memo=?6, pos=?7, number=?8, gone=0",
                )?;
                let mut there = t.prepare("SELECT EXISTS(SELECT 1 FROM chapter WHERE manga=?1 AND url=?2)")?;
                // They come newest first: with no date, only those above the ones already known are new.
                let mut above = !before.is_empty();
                let time = now();
                for (i, c) in fresh {
                    let (url, name, group) = (text(c, "url"), text(c, "name"), text(c, "scanlator"));
                    moved.execute(params![id, url, name, group])?;
                    let date = c["date"].as_i64().unwrap_or(0);
                    above &= !there.query_row(params![id, url], |r| r.get::<_, bool>(0))?;
                    let found = if looked > 0 && if date > 0 { date > looked - LATE } else { above } { time } else { 0 };
                    up.execute(params![id, url, name, group, date, memo(c), i as i64, c["number"].as_f64().filter(|n| *n >= 0.0).unwrap_or(-1.0), found])?;
                }
            }
            // Sites sometimes answer with half a list: chapters with a history, or saved, are only hidden.
            t.execute(
                "DELETE FROM chapter WHERE manga=?1 AND read=0 AND read_at=0 AND page=0 AND url NOT IN (SELECT url FROM seen)
                 AND id NOT IN (SELECT chapter FROM download)",
                [id],
            )?;
            t.execute("UPDATE chapter SET gone=1 WHERE manga=?1 AND url NOT IN (SELECT url FROM seen)", [id])?;
            // Those the site no longer lists stay right above the chapter that came before them.
            let now = order(&t)?;
            if now.iter().any(|c| c.1) {
                let gone: HashMap<i64, bool> = now.iter().copied().collect();
                let mut above: HashMap<i64, Vec<i64>> = HashMap::new();
                let mut older = 0;
                for (c, _) in before.iter().rev() {
                    match gone.get(c) {
                        Some(true) => above.entry(older).or_default().push(*c),
                        Some(false) => older = *c,
                        None => {}
                    }
                }
                let listed = now.iter().filter(|c| !c.1).map(|c| c.0).chain([0]);
                let all = listed.flat_map(|c| above.remove(&c).unwrap_or_default().into_iter().rev().chain([c]));
                let mut put = t.prepare("UPDATE chapter SET pos=?2 WHERE id=?1")?;
                for (i, c) in all.enumerate() {
                    put.execute([c, i as i64])?;
                }
            }
        }
        t.commit()
    }

    pub fn chapters(&self, manga: i64) -> R<Vec<Chapter>> {
        let mut s = self.c.prepare(&format!(
            "SELECT {CHAPTER} FROM shelf c WHERE manga=?1 AND {LISTED} ORDER BY pos"
        ))?;
        s.query_map([manga], chapter)?.collect()
    }

    pub fn chapter(&self, id: i64) -> R<Option<Chapter>> {
        self.c.query_row(&format!("SELECT {CHAPTER} FROM shelf c WHERE id=?1"), [id], chapter).optional()
    }

    /// As the one who opened a page sees it, whatever is on now. What a private session had ends with it.
    pub fn chapter_for_session(&self, id: i64, session: Option<u64>) -> R<Option<Chapter>> {
        if session == self.session {
            return self.chapter(id);
        }
        let real = self.c.query_row(&format!("SELECT {CHAPTER} FROM main.chapter c WHERE id=?1"), [id], chapter).optional()?;
        Ok(real.map(|c| if session.is_some() { Chapter { read: false, page: 0, pages: 0, ..c } } else { c }))
    }

    pub fn set_favorite(&self, id: i64, on: bool) -> R<()> {
        self.c.execute("UPDATE manga SET favorite=?2, added=?3 WHERE id=?1", params![id, on, now()]).map(|_| ())
    }

    pub fn set_mode(&self, id: i64, mode: i64) -> R<()> {
        self.c.execute("UPDATE manga SET mode=?2 WHERE id=?1", params![id, mode]).map(|_| ())
    }

    pub fn library(&self) -> R<Vec<Manga>> {
        let mut s = self.c.prepare(&format!(
            "SELECT {MANGA}, ifnull(n.unread,0), m.added, ifnull(n.last_read,0), ifnull(n.latest,0), ifnull(n.saved,0),
                ifnull(n.total,0), ifnull(n.fresh,0) FROM manga m
             LEFT JOIN (SELECT c.manga, sum(c.read=0) unread, max(c.read_at) last_read, max(c.date) latest,
                count(*) total, sum(c.found>0 AND c.read=0) fresh,
                max(EXISTS(SELECT 1 FROM download d WHERE d.chapter=c.id AND d.state=1)) saved
                FROM shelf c WHERE c.manga IN (SELECT id FROM manga WHERE favorite=1) AND {LISTED} GROUP BY c.manga) n ON n.manga=m.id
             WHERE favorite=1 ORDER BY title COLLATE NOCASE"
        ))?;
        s.query_map([], |r| {
            Ok(Manga {
                unread: r.get(15)?, added: r.get(16)?, last_read: r.get(17)?, latest: r.get(18)?, saved: r.get(19)?,
                total: r.get(20)?, fresh: r.get(21)?, ..manga(r)?
            })
        })?
        .collect()
    }

    fn feed(&self, at: &str, rest: &str, anime: bool, limit: i64) -> R<Vec<Feed>> {
        let mut s = self.c.prepare(&format!("SELECT c.manga, c.id, {at} FROM shelf c JOIN manga m ON m.id=c.manga WHERE m.anime=?1 AND {rest} LIMIT ?2"))?;
        let ids: Vec<(i64, i64, i64)> = s.query_map(params![anime, limit], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?.collect::<R<_>>()?;
        let mut out = Vec::new();
        for (m, c, at) in ids {
            if let (Some(manga), Some(chapter)) = (self.manga(m)?, self.chapter(c)?) {
                out.push(Feed { manga, chapter, at });
            }
        }
        Ok(out)
    }

    /// New chapters of the library, the last found first.
    pub fn updates(&self, anime: bool, limit: i64) -> R<Vec<Feed>> {
        self.feed("c.found", &format!("m.favorite=1 AND c.found>0 AND {LISTED} ORDER BY c.found DESC, c.manga, c.pos"), anime, limit)
    }

    /// Of each series with chapters found and not read, the newest one and how many they are.
    pub fn fresh(&self, anime: bool, limit: usize) -> R<Vec<(Feed, usize)>> {
        let mut s = self.c.prepare(&format!(
            "SELECT c.manga, c.id, c.found FROM shelf c JOIN manga m ON m.id=c.manga
             WHERE m.anime=?1 AND m.favorite=1 AND c.found>0 AND c.read=0 AND {LISTED} ORDER BY c.found DESC, c.manga, c.pos"
        ))?;
        let mut all: Vec<(i64, i64, i64, usize)> = Vec::new();
        let mut place = HashMap::new();
        for row in s.query_map([anime], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))? {
            let (manga, chapter, at) = row?;
            let i = *place.entry(manga).or_insert(all.len());
            if i == all.len() {
                all.push((manga, chapter, at, 0));
            }
            all[i].3 += 1;
        }
        let mut out = Vec::new();
        for (m, c, at, n) in all.into_iter().take(limit) {
            if let (Some(manga), Some(chapter)) = (self.manga(m)?, self.chapter(c)?) {
                out.push((Feed { manga, chapter, at }, n));
            }
        }
        Ok(out)
    }

    /// Every series read, the last one first, with its last chapter.
    pub fn history(&self, anime: bool, limit: i64) -> R<Vec<Feed>> {
        self.feed("max(c.read_at)", "c.read_at>0 GROUP BY c.manga ORDER BY max(c.read_at) DESC", anime, limit)
    }

    /// Out of the history: what is read stays read, and an unfinished chapter keeps its page.
    pub fn forget(&self, manga: i64, reset: bool) -> R<()> {
        if self.session.is_some() {
            let action = if reset { "DELETE FROM marks" } else { "UPDATE marks SET read_at=0" };
            return self.c.execute(&format!("{action} WHERE id IN (SELECT id FROM chapter WHERE manga=?1)"), [manga]).map(|_| ());
        }
        self.c.execute("UPDATE chapter SET read_at=0 WHERE manga=?1 AND read_at>0", [manga]).map(|_| ())
    }

    /// New chapters not read yet, found after a moment.
    pub fn news(&self, anime: bool, after: i64) -> R<i64> {
        self.c.query_row(
            &format!("SELECT count(*) FROM shelf c JOIN manga m ON m.id=c.manga WHERE m.favorite=1 AND m.anime=?1 AND c.found>?2 AND c.found>0 AND c.read=0 AND {LISTED}"),
            params![anime, after],
            |r| r.get(0),
        )
    }

    pub fn found_since(&self, at: i64) -> R<i64> {
        self.c.query_row("SELECT count(*) FROM shelf c JOIN manga m ON m.id=c.manga WHERE m.favorite=1 AND c.found>=?1 AND c.read=0", [at.max(1)], |r| r.get(0))
    }

    /// What says something about the user's taste: the library, what was opened, and what is known of it on their accounts.
    /// Scores out of 100. AniList gives them as each user writes them: up to 5 they may be stars, and say nothing.
    pub fn interests(&self, anime: bool) -> R<Vec<Interest>> {
        if self.session.is_some() {
            return Ok(Vec::new());
        }
        let mut s = self.c.prepare(&format!(
            "SELECT m.title, m.genres, ifnull(n.last,0), m.status=2 AND ifnull(n.unread,1)=0,
                max(CASE WHEN t.service='ANILIST' THEN t.remote END), max(CASE WHEN t.service='MAL' THEN t.remote END), ifnull(max(CASE WHEN t.service='MAL' OR t.score>5 AND t.score<=10 THEN t.score*10 WHEN t.score>10 THEN t.score ELSE 0 END),0)
             FROM manga m
             LEFT JOIN (SELECT c.manga, max(c.read_at) last, sum(c.read=0) unread FROM chapter c WHERE {LISTED} GROUP BY c.manga) n ON n.manga=m.id
             LEFT JOIN track t ON t.manga=m.id
             WHERE m.anime=?1 AND (m.favorite=1 OR n.last>0) GROUP BY m.id ORDER BY 3 DESC"
        ))?;
        s.query_map([anime], |r| {
            Ok(Interest {
                title: r.get(0)?,
                genres: serde_json::from_str(&r.get::<_, String>(1)?).unwrap_or_default(),
                recent: r.get(2)?,
                finished: r.get(3)?,
                anilist: r.get(4)?,
                mal: r.get(5)?,
                score: r.get(6)?,
            })
        })?
        .collect()
    }

    /// Series with something read, last one first, each with the chapter to go on with.
    pub fn reading(&self, anime: bool, limit: i64) -> R<Vec<(Manga, Chapter)>> {
        let ids: Vec<i64> = {
            let mut s = self.c.prepare("SELECT manga FROM shelf JOIN manga m ON m.id=manga WHERE read_at>0 AND m.anime=?2 GROUP BY manga ORDER BY max(read_at) DESC LIMIT ?1")?;
            s.query_map(params![limit, anime], |r| r.get(0))?.collect::<R<_>>()?
        };
        let mut out = Vec::new();
        for id in ids {
            if let (Some(m), Some(c)) = (self.manga(id)?, resume(&self.chapters_with_time(id)?)) {
                out.push((m, c));
            }
        }
        Ok(out)
    }

    fn chapters_with_time(&self, manga: i64) -> R<Vec<(Chapter, i64)>> {
        let mut s = self.c.prepare(&format!("SELECT {CHAPTER}, c.read_at FROM shelf c WHERE manga=?1 AND {LISTED} ORDER BY pos"))?;
        s.query_map([manga], |r| Ok((chapter(r)?, r.get(10)?)))?.collect()
    }

    pub fn any_chapter(&self, manga: i64) -> bool {
        self.c.query_row("SELECT EXISTS(SELECT 1 FROM chapter WHERE manga=?1)", [manga], |r| r.get(0)).unwrap_or(false)
    }

    /// The chapter "Continue" opens.
    pub fn next_to_read(&self, manga: i64) -> R<Option<Chapter>> {
        let all = self.chapters_with_time(manga)?;
        Ok(resume(&all).or_else(|| if all.iter().any(|(c, _)| c.read) { None } else { all.last().map(|(c, _)| c.clone()) }))
    }

    /// Read in the user's own library, whatever a session shows.
    pub fn read_for_real(&self, chapter: i64) -> bool {
        self.c.query_row("SELECT read FROM chapter WHERE id=?1", [chapter], |r| r.get(0)).unwrap_or(false)
    }

    /// `session` is that of the page which saves, taken when it opened. A private page never reaches the library,
    /// not even after its session ended; a page opened before the session goes on writing to it.
    pub fn progress(&self, manga: i64, chapter: i64, page: i64, pages: i64, finished: bool, session: Option<u64>) -> R<bool> {
        if session.is_some() {
            if session != self.session {
                return Ok(false);
            }
            return self.c.execute(
                "INSERT INTO marks(id,page,pages,read,read_at) SELECT id,?2,?3,?4,?5 FROM chapter WHERE id=?1 AND manga=?6
                 ON CONFLICT(id) DO UPDATE SET page=?2, pages=?3, read=(read OR ?4), read_at=?5",
                params![chapter, page, pages, finished, now(), manga],
            ).map(|n| n != 0);
        }
        self.c
            .execute(
                "UPDATE chapter SET page=?2, pages=?3, read=(read OR ?4), read_at=?5 WHERE id=?1 AND manga=?6",
                params![chapter, page, pages, finished, now(), manga],
            )
            .map(|n| n != 0)
    }

    /// Marking by hand never adds to history. Only marking unread resets the position.
    fn mark(&self, manga: i64, chapter: i64, read: bool, which: &str) -> R<bool> {
        self.c.execute(
            &format!("INSERT INTO marks(id,read) SELECT c.id,?3 FROM shelf c WHERE c.manga=?1 AND {which}
                      AND (c.read<>?3 OR (?3=0 AND c.page<>0))
                      ON CONFLICT(id) DO UPDATE SET read=?3, page=CASE WHEN ?3 THEN page ELSE 0 END"),
            params![manga, chapter, read],
        ).map(|n| n != 0)
    }

    pub fn set_read(&self, manga: i64, chapter: i64, read: bool) -> R<bool> {
        if self.session.is_some() {
            return self.mark(manga, chapter, read, "c.id=?2");
        }
        let far = crate::tracking::store::highest(&self.c, manga);
        let n = self.c.execute("UPDATE chapter SET read=?2, page=0 WHERE id=?1 AND manga=?3", params![chapter, read, manga])?;
        crate::tracking::store::put_back(&self.c, manga, far).map(|_| n != 0)
    }

    /// Marks this chapter and all the older ones. Whether any was not read yet.
    pub fn set_read_below(&self, manga: i64, chapter: i64) -> R<bool> {
        if self.session.is_some() {
            return self.mark(manga, chapter, true, &format!("{LISTED} AND pos>=(SELECT pos FROM chapter WHERE id=?2 AND manga=?1)"));
        }
        self.c
            .execute(
                &format!(
                    "UPDATE chapter AS c SET read=1, page=0 WHERE read=0 AND {LISTED} AND manga=?2
                     AND pos>=(SELECT pos FROM chapter WHERE id=?1 AND manga=?2)"
                ),
                [chapter, manga],
            )
            .map(|n| n != 0)
    }

    /// Every chapter read, or none. Whether anything changed.
    pub fn set_read_all(&self, manga: i64, read: bool) -> R<bool> {
        if self.session.is_some() {
            return self.mark(manga, 0, read, LISTED);
        }
        let n = self.c.execute(&format!("UPDATE chapter AS c SET read=?2, page=0 WHERE manga=?1 AND (read<>?2 OR page<>0) AND {LISTED}"), params![manga, read])?;
        if !read {
            crate::tracking::store::all_back(&self.c, manga)?;
        }
        Ok(n != 0)
    }

    /// Whether the library has nothing worth keeping.
    pub fn is_empty(&self) -> bool {
        self.c.query_row("SELECT NOT EXISTS(SELECT 1 FROM manga WHERE favorite)", [], |r| r.get(0)).unwrap_or(false)
    }

    // Downloads

    /// Puts chapters in the queue, in this order. Those already there keep their place and state.
    pub fn add_downloads(&mut self, chapters: &[i64]) -> R<()> {
        let t = self.c.transaction()?;
        let last: i64 = t.query_row("SELECT ifnull(max(pos),0) FROM download", [], |r| r.get(0))?;
        {
            let mut add = t.prepare("INSERT OR IGNORE INTO download(chapter,pos) SELECT id, ?2 FROM chapter WHERE id=?1")?;
            for (i, c) in chapters.iter().enumerate() {
                add.execute([*c, last + 1 + i as i64])?;
            }
        }
        t.commit()
    }

    fn some_downloads(&self, which: &str, id: impl rusqlite::ToSql) -> R<Vec<Download>> {
        let mut s = self.c.prepare(&format!(
            "SELECT d.chapter, c.manga, m.source, m.anime, m.title, c.name, d.state, d.dir, d.done, d.total, d.bytes, d.error, d.info
             FROM download d JOIN chapter c ON c.id=d.chapter JOIN manga m ON m.id=c.manga WHERE {which} ORDER BY d.pos"
        ))?;
        s.query_map([id], |r| {
            Ok(Download {
                chapter: r.get(0)?,
                manga: r.get(1)?,
                source: r.get(2)?,
                anime: r.get(3)?,
                title: r.get(4)?,
                name: r.get(5)?,
                kept: [Kept::Waiting, Kept::Done, Kept::Failed, Kept::Leaving][r.get::<_, i64>(6)?.clamp(0, 3) as usize],
                dir: r.get(7)?,
                done: r.get(8)?,
                total: r.get(9)?,
                bytes: r.get(10)?,
                error: r.get(11)?,
                info: serde_json::from_str(&r.get::<_, String>(12)?).unwrap_or_default(),
            })
        })?
        .collect()
    }

    pub fn downloads(&self) -> R<Vec<Download>> {
        self.some_downloads("?1=0", 0)
    }

    pub fn waiting_downloads(&self) -> R<Vec<(i64, String)>> {
        let mut s = self.c.prepare(
            "SELECT d.chapter, m.source FROM download d JOIN chapter c ON c.id=d.chapter
             JOIN manga m ON m.id=c.manga WHERE d.state=0 ORDER BY d.pos"
        )?;
        s.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?.collect()
    }

    pub fn download_dirs(&self, except: Option<i64>) -> R<Vec<String>> {
        let mut s = self.c.prepare("SELECT dir FROM download WHERE dir<>'' AND chapter IS NOT ?1")?;
        s.query_map([except], |r| r.get(0))?.collect()
    }

    pub fn downloads_of(&self, manga: i64) -> R<Vec<Download>> {
        self.some_downloads("c.manga=?1", manga)
    }

    pub fn download(&self, chapter: i64) -> R<Option<Download>> {
        Ok(self.some_downloads("d.chapter=?1", chapter)?.pop())
    }

    pub fn downloads_in(&self, chapters: &[i64]) -> R<Vec<Download>> {
        self.some_downloads("d.chapter IN (SELECT value FROM json_each(?1))", serde_json::json!(chapters).to_string())
    }

    pub fn save_downloads(&mut self, all: &[Download]) -> R<()> {
        self.c.execute_batch("BEGIN")?;
        let r = all.iter().try_for_each(|d| self.save_download(d));
        self.c.execute_batch(if r.is_ok() { "COMMIT" } else { "ROLLBACK" }).and(r)
    }

    /// Writes state, folder, sizes, error and content of one that is still wanted.
    pub fn save_download(&self, d: &Download) -> R<()> {
        self.c
            .prepare_cached("UPDATE download SET state=?2, dir=?3, done=?4, total=?5, bytes=?6, error=?7, info=?8 WHERE chapter=?1")?
            .execute(params![d.chapter, d.kept as i64, d.dir, d.done, d.total, d.bytes, d.error, d.info.to_string()])
            .map(|_| ())
    }

    pub fn remove_downloads(&self, chapters: &[i64]) -> R<()> {
        self.c.execute("DELETE FROM download WHERE chapter IN (SELECT value FROM json_each(?1))", [serde_json::json!(chapters).to_string()]).map(|_| ())
    }

    /// Forgets series that were only looked at: not in the library, not linked to an account, nothing read or saved, a month old.
    pub fn clean(&self) -> R<()> {
        self.c
            .execute(
                "DELETE FROM manga WHERE favorite=0 AND opened<?1 AND NOT EXISTS(SELECT 1 FROM track t WHERE t.manga=manga.id)
                 AND NOT EXISTS(SELECT 1 FROM chapter c WHERE c.manga=manga.id AND (c.read_at>0 OR c.read=1 OR c.page>0 OR c.id IN (SELECT chapter FROM download)))",
                [now() - 30 * 86_400_000],
            )
            .map(|_| ())
    }
}

/// From the chapters (newest first): the last one opened if it is unfinished, otherwise the next unread one.
fn resume(all: &[(Chapter, i64)]) -> Option<Chapter> {
    let (at, last) = all.iter().enumerate().filter(|(_, (_, t))| *t > 0).max_by_key(|(_, (_, t))| *t)?;
    if !last.0.read {
        return Some(last.0.clone());
    }
    all[..at].iter().rev().find(|(c, _)| !c.read).map(|(c, _)| c.clone())
}

fn memo(v: &Value) -> String {
    if v["memo"].is_object() { v["memo"].to_string() } else { "{}".into() }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn db() -> Db {
        Db::init(Connection::open_in_memory().unwrap()).unwrap()
    }

    fn list(names: &[&str], prefix: &str) -> Vec<Value> {
        names.iter().map(|n| json!({"url": format!("{prefix}{n}"), "name": n})).collect()
    }

    fn names(d: &Db, id: i64) -> Vec<String> {
        d.chapters(id).unwrap().into_iter().map(|c| c.name).collect()
    }

    #[test]
    fn a_saved_chapter_skips_deleted_neighbors() {
        let mut d = db();
        let m = d.open_manga("1", false, &json!({"url": "/a"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["4", "3", "2", "1"], "/")).unwrap();
        let three = d.chapters(m).unwrap()[1].id;
        d.add_downloads(&[three]).unwrap();
        d.save_download(&Download { kept: Kept::Done, ..d.download(three).unwrap().unwrap() }).unwrap();
        for _ in 0..2 {
            d.update_manga(m, &json!({}), &list(&["4", "1"], "/")).unwrap();
            assert_eq!(names(&d, m), ["4", "3", "1"]);
            assert_eq!(d.c.query_row("SELECT count(DISTINCT pos) FROM chapter", [], |r| r.get::<_, i64>(0)).unwrap(), 3);
        }
    }

    #[test]
    fn a_reused_chapter_id_does_not_inherit_progress() {
        let mut d = db();
        let a = d.open_manga("1", false, &json!({"url": "/a"})).unwrap().id;
        let b = d.open_manga("1", false, &json!({"url": "/b"})).unwrap().id;
        d.update_manga(a, &json!({}), &list(&["2", "1"], "/")).unwrap();
        let old = d.chapters(a).unwrap()[1].id;
        d.update_manga(a, &json!({}), &list(&["2"], "/")).unwrap();
        d.update_manga(b, &json!({}), &list(&["1"], "/")).unwrap();
        assert_eq!(d.chapters(b).unwrap()[0].id, old);
        assert!(!d.progress(a, old, 9, 10, true, None).unwrap());
        assert!(!d.set_read(a, old, true).unwrap());
        assert!(!d.set_read_below(a, old).unwrap());
        let c = d.chapter(old).unwrap().unwrap();
        assert_eq!((c.page, c.pages, c.read), (0, 0, false));
        assert!(d.reading(false, 5).unwrap().is_empty());
    }

    #[test]
    fn a_saved_chapter_the_site_removed_counts_everywhere() {
        let mut d = db();
        let id = d.open_manga("s", false, &json!({"url": "m", "title": "M"})).unwrap().id;
        d.set_favorite(id, true).unwrap();
        d.update_manga(id, &json!({}), &list(&["3", "2", "1"], "/")).unwrap();
        let all: Vec<i64> = d.chapters(id).unwrap().iter().map(|c| c.id).collect();
        d.progress(id, all[2], 9, 10, true, None).unwrap();
        d.add_downloads(&all[1..2]).unwrap();
        d.save_download(&Download { kept: Kept::Done, ..d.download(all[1]).unwrap().unwrap() }).unwrap();
        d.update_manga(id, &json!({}), &list(&["3", "1"], "/")).unwrap();
        assert_eq!(d.library().unwrap()[0].unread, 2);
        assert_eq!(d.next_to_read(id).unwrap().unwrap().name, "2");
        assert_eq!(d.reading(false, 5).unwrap()[0].1.name, "2");
        d.set_read_below(id, all[0]).unwrap();
        assert!(d.chapters(id).unwrap().iter().all(|c| c.read));
        assert_eq!(names(&d, id), ["3", "2", "1"]);
    }

    #[test]
    fn opening_twice_is_the_same_series_and_keeps_the_library() {
        let d = db();
        let item = json!({"url": "/a", "title": "A", "thumbnail": "https://x/a.webp"});
        let a = d.open_manga("1", false, &item).unwrap();
        d.set_favorite(a.id, true).unwrap();
        let b = d.open_manga("1", false, &item).unwrap();
        assert_eq!(a.id, b.id);
        assert!(b.favorite);
        assert_ne!(d.open_manga("2", false, &item).unwrap().id, a.id);
    }

    #[test]
    fn refresh_keeps_what_was_read_even_if_addresses_change() {
        let mut d = db();
        let m = d.open_manga("1", false, &json!({"url": "/a", "title": "A"})).unwrap().id;
        d.update_manga(m, &json!({"title": "A"}), &list(&["3", "2", "1"], "/old/")).unwrap();
        let two = d.chapters(m).unwrap()[1].id;
        d.progress(m, two, 9, 10, true, None).unwrap();
        d.update_manga(m, &json!({}), &list(&["4", "3", "2", "1"], "/old/")).unwrap();
        assert_eq!(names(&d, m), ["4", "3", "2", "1"]);
        assert!(d.chapters(m).unwrap()[2].read);
        d.update_manga(m, &json!({}), &list(&["4", "3", "2", "1"], "/new/")).unwrap();
        let after = d.chapters(m).unwrap();
        assert_eq!(after.len(), 4);
        assert!(after[2].read && !after[1].read);
        assert_eq!(d.manga(m).unwrap().unwrap().title, "A");
    }

    #[test]
    fn half_a_list_or_new_addresses_lose_nothing() {
        let mut d = db();
        let m = d.open_manga("1", false, &json!({"url": "/a", "title": "A"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["3", "2", "1"], "/")).unwrap();
        let two = d.chapters(m).unwrap()[1].id;
        assert!(d.set_read_below(m, two).unwrap()); // marked by hand, never opened
        assert!(!d.set_read_below(m, two).unwrap()); // already so: nothing to tell the accounts
        d.update_manga(m, &json!({}), &list(&["3"], "/")).unwrap();
        assert_eq!(names(&d, m), ["3"]);
        d.update_manga(m, &json!({}), &list(&["3", "2", "1"], "/")).unwrap();
        assert_eq!(d.chapters(m).unwrap().iter().map(|c| c.read).collect::<Vec<_>>(), [false, true, true]);
        d.update_manga(m, &json!({}), &list(&["3", "2", "1"], "/new/")).unwrap();
        let after = d.chapters(m).unwrap();
        assert_eq!(after.iter().map(|c| c.read).collect::<Vec<_>>(), [false, true, true]);
        assert_eq!(after[1].id, two); // a reader open on it still saves its page
    }

    #[test]
    fn an_empty_answer_does_not_wipe_chapters_and_doubles_are_ignored() {
        let mut d = db();
        let m = d.open_manga("1", false, &json!({"url": "/a", "title": "A"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["2", "1", "2"], "/")).unwrap();
        assert_eq!(names(&d, m), ["2", "1"]);
        d.update_manga(m, &json!({}), &[]).unwrap();
        assert_eq!(names(&d, m), ["2", "1"]);
    }

    #[test]
    fn continue_goes_to_the_right_chapter() {
        let mut d = db();
        let m = d.open_manga("1", false, &json!({"url": "/a", "title": "A"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["3", "2", "1"], "/")).unwrap();
        let id = |d: &Db, n: usize| d.chapters(m).unwrap()[3 - n].id;
        assert_eq!(d.next_to_read(m).unwrap().unwrap().name, "1");
        d.progress(m, id(&d, 1), 4, 10, false, None).unwrap();
        assert_eq!(d.next_to_read(m).unwrap().unwrap().name, "1");
        d.progress(m, id(&d, 1), 9, 10, true, None).unwrap();
        assert_eq!(d.next_to_read(m).unwrap().unwrap().name, "2");
        d.set_read_below(m, id(&d, 3)).unwrap();
        assert!(d.next_to_read(m).unwrap().is_none());
        assert!(d.reading(false, 10).unwrap().is_empty());
    }

    #[test]
    fn manga_and_anime_stay_apart() {
        let mut d = db();
        for (source, anime) in [("1", false), ("2", true)] {
            let m = d.open_manga(source, anime, &json!({"url": "/a", "title": source})).unwrap().id;
            d.set_favorite(m, true).unwrap();
            d.update_manga(m, &json!({}), &list(&["1"], "/")).unwrap();
            d.progress(m, d.chapters(m).unwrap()[0].id, 5, 1440, false, None).unwrap();
        }
        for (title, anime) in [("1", false), ("2", true)] {
            let (taste, going) = (d.interests(anime).unwrap(), d.reading(anime, 9).unwrap());
            assert_eq!((taste.len(), going.len()), (1, 1));
            assert_eq!((taste[0].title.as_str(), going[0].0.anime, going[0].0.title.as_str()), (title, anime, title));
        }
        assert_eq!(d.library().unwrap().iter().map(|m| (m.anime, m.unread)).collect::<Vec<_>>(), [(false, 1), (true, 1)]);
    }

    #[test]
    fn incognito_shows_only_this_sessions_reading_and_watching() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("library.db");
        let mut d = Db::open(&path).unwrap();
        let mut series = Vec::new();
        for (source, anime) in [("m", false), ("a", true)] {
            let m = d.open_manga(source, anime, &json!({"url": "/", "title": source})).unwrap().id;
            d.set_favorite(m, true).unwrap();
            d.update_manga(m, &json!({}), &list(&["1"], "/")).unwrap();
            d.update_manga(m, &json!({}), &list(&["2", "1"], "/")).unwrap();
            let all = d.chapters(m).unwrap();
            d.progress(m, all[0].id, 9, 10, true, None).unwrap();
            series.push((anime, m, all[0].id, all[1].id));
        }
        // A second connection detects any commit to the real file, even one undone later.
        let other = Db::open(&path).unwrap();
        let version = || other.c.query_row("PRAGMA data_version", [], |r| r.get::<_, i64>(0)).unwrap();
        let before = version();
        d.set_incognito(true).unwrap();
        let session = d.session();
        assert!(session.is_some());
        for &(anime, m, new, first) in &series {
            assert!(d.history(anime, 10).unwrap().is_empty() && d.reading(anime, 10).unwrap().is_empty());
            assert!(d.interests(anime).unwrap().is_empty());
            let row = d.library().unwrap().into_iter().find(|r| r.id == m).unwrap();
            assert_eq!((row.unread, row.fresh, row.last_read), (2, 1, 0));
            let c = d.chapter(new).unwrap().unwrap();
            assert_eq!((c.read, c.page, c.pages), (false, 0, 0));
            assert_eq!(d.next_to_read(m).unwrap().unwrap().id, first);
            assert_eq!(d.fresh(anime, 1).unwrap()[0].0.chapter.id, new);
            assert_eq!(d.news(anime, 0).unwrap(), 1);
            let (at, length) = if anime { (360, 1440) } else { (4, 20) };
            assert!(d.progress(m, first, at, length, false, session).unwrap());
            d.set_incognito(true).unwrap();
            assert_eq!(d.session(), session);
            let h = &d.history(anime, 1).unwrap()[0];
            assert_eq!((h.chapter.id, h.chapter.page, h.chapter.pages), (first, at, length));
            assert_eq!(d.reading(anime, 1).unwrap()[0].1.page, at);
            assert_eq!(d.next_to_read(m).unwrap().unwrap().page, at);
            assert!(d.progress(m, first, length - 1, length, true, session).unwrap());
            assert!(d.progress(m, first, at, length, false, session).unwrap());
            assert_eq!(d.next_to_read(m).unwrap().unwrap().id, new);
            assert!(d.set_read(m, new, true).unwrap());
            assert!(d.updates(anime, 1).unwrap()[0].chapter.read);
            assert!(d.fresh(anime, 1).unwrap().is_empty());
            assert_eq!(d.news(anime, 0).unwrap(), 0);
            let row = d.library().unwrap().into_iter().find(|r| r.id == m).unwrap();
            assert_eq!((row.unread, row.fresh, row.last_read > 0), (0, 0, true));
            assert_eq!(other.history(anime, 1).unwrap()[0].chapter.id, new);
            assert_eq!(other.chapter(first).unwrap().unwrap().pages, 0);
        }
        d.set_incognito(false).unwrap();
        for &(anime, _, new, first) in &series {
            assert_eq!(d.history(anime, 1).unwrap()[0].chapter.id, new);
            assert_eq!(d.chapter(first).unwrap().unwrap().pages, 0);
        }
        // What the session had went with it: the next one starts with nothing.
        d.set_incognito(true).unwrap();
        for &(anime, ..) in &series {
            assert!(d.history(anime, 1).unwrap().is_empty());
        }
        d.set_incognito(false).unwrap();
        assert_eq!(version(), before);
    }

    #[test]
    fn review_autoplay_reads_and_writes_only_its_own_progress() {
        let mut d = db();
        let m = d.open_manga("s", true, &json!({"url": "/"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["2", "1"], "/")).unwrap();
        let id = d.chapters(m).unwrap()[0].id;
        d.progress(m, id, 42, 100, false, None).unwrap();
        d.set_incognito(true).unwrap();
        let private = d.session();
        d.progress(m, id, 65, 100, false, private).unwrap();
        assert_eq!(d.chapter_for_session(id, None).unwrap().unwrap().page, 42);
        assert_eq!(d.chapter_for_session(id, private).unwrap().unwrap().page, 65);
        d.set_incognito(false).unwrap();
        assert_eq!(d.chapter_for_session(id, private).unwrap().unwrap().page, 0);
        assert!(!d.progress(m, id, 99, 100, true, private).unwrap());
        assert!(!d.read_for_real(id));
        d.set_incognito(true).unwrap();
        d.progress(m, id, 90, 100, true, d.session()).unwrap();
        let old = d.chapter_for_session(id, private).unwrap().unwrap();
        assert_eq!((old.page, old.pages, old.read), (0, 0, false));
    }

    #[test]
    fn a_page_opened_before_incognito_goes_on_writing_to_the_library() {
        let mut d = db();
        let m = d.open_manga("s", false, &json!({"url": "/"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["2", "1"], "/")).unwrap();
        let ids: Vec<_> = d.chapters(m).unwrap().iter().map(|c| c.id).collect();
        d.set_incognito(true).unwrap();
        assert!(d.progress(m, ids[0], 9, 10, true, None).unwrap());
        assert!(d.progress(m, ids[1], 9, 10, true, d.session()).unwrap());
        // Each went its way: what deletes downloads looks only at the library.
        assert_eq!([d.read_for_real(ids[0]), d.read_for_real(ids[1])], [true, false]);
        assert_eq!(d.chapters(m).unwrap().iter().map(|c| c.read).collect::<Vec<_>>(), [false, true]);
        assert_eq!(d.history(false, 1).unwrap()[0].chapter.id, ids[1]);
        d.set_incognito(false).unwrap();
        assert_eq!(d.chapters(m).unwrap().iter().map(|c| c.read).collect::<Vec<_>>(), [true, false]);
        assert_eq!(d.history(false, 1).unwrap()[0].chapter.id, ids[0]);
    }

    #[test]
    fn incognito_drops_late_saves_and_ends_on_close() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("library.db");
        let mut d = Db::open(&path).unwrap();
        let m = d.open_manga("s", false, &json!({"url": "/"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["1"], "/")).unwrap();
        let id = d.chapters(m).unwrap()[0].id;
        d.set_incognito(true).unwrap();
        let page = d.session();
        assert!(d.progress(m, id, 1, 10, false, page).unwrap());
        d.set_incognito(false).unwrap();
        assert!(!d.progress(m, id, 9, 10, true, page).unwrap());
        assert!(d.history(false, 1).unwrap().is_empty());
        d.set_incognito(true).unwrap();
        assert_ne!(d.session(), page);
        assert!(!d.progress(m, id, 9, 10, true, page).unwrap());
        assert!(d.history(false, 1).unwrap().is_empty());
        assert!(d.progress(m, id, 9, 10, true, d.session()).unwrap());
        drop(d);
        let d = Db::open(&path).unwrap();
        assert_eq!(d.session(), None);
        assert!(d.history(false, 1).unwrap().is_empty());
        assert!(!d.chapter(id).unwrap().unwrap().read);
    }

    #[test]
    fn incognito_marks_and_clears_only_the_private_series() {
        let mut d = db();
        let m = d.open_manga("s", true, &json!({"url": "/"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["3", "2", "1"], "/")).unwrap();
        let ids: Vec<_> = d.chapters(m).unwrap().iter().map(|c| c.id).collect();
        d.progress(m, ids[0], 5, 6, true, None).unwrap();
        d.c.execute("INSERT INTO track(manga,service,owner,remote,title,status,progress,score,total,waiting) VALUES(?1,'MAL',1,5,'A','watching',1,0,3,3)", [m]).unwrap();
        let kept = |d: &Db| d.chapters(m).unwrap().iter().map(|c| (c.read, c.page, c.pages)).collect::<Vec<_>>();
        let own = kept(&d);
        d.set_incognito(true).unwrap();
        let middle = || d.chapter(ids[1]).unwrap().unwrap();
        assert!(!d.set_read(m, -1, true).unwrap());
        assert!(!d.set_read_below(m + 1, ids[0]).unwrap());
        assert!(d.set_read_below(m, ids[1]).unwrap());
        assert!(!d.set_read_below(m, ids[1]).unwrap());
        assert_eq!(d.chapters(m).unwrap().iter().map(|c| c.read).collect::<Vec<_>>(), [false, true, true]);
        assert!(d.history(true, 1).unwrap().is_empty());
        assert!(d.set_read_all(m, false).unwrap());
        assert!(d.progress(m, ids[1], 40, 100, false, d.session()).unwrap());
        assert!(d.set_read(m, ids[1], true).unwrap());
        d.forget(m, false).unwrap();
        assert!(d.history(true, 1).unwrap().is_empty());
        assert_eq!((middle().read, middle().page, middle().pages), (true, 40, 100));
        assert!(d.set_read(m, ids[1], false).unwrap());
        assert_eq!((middle().read, middle().page, middle().pages), (false, 0, 100));
        assert!(d.progress(m, ids[1], 50, 100, false, d.session()).unwrap());
        assert!(d.set_read_all(m, true).unwrap());
        d.forget(m, true).unwrap();
        assert!(d.chapters(m).unwrap().iter().all(|c| !c.read && c.page == 0 && c.pages == 0));
        assert!(d.history(true, 1).unwrap().is_empty());
        d.set_incognito(false).unwrap();
        assert_eq!(d.history(true, 1).unwrap()[0].chapter.id, ids[0]);
        assert_eq!(kept(&d), own);
        assert_eq!(d.c.query_row("SELECT waiting FROM track", [], |r| r.get::<_, i64>(0)).unwrap(), 3);
    }

    #[test]
    fn libraries_of_older_versions_open_with_everything() {
        for version in 1..=6 {
            let c = Connection::open_in_memory().unwrap();
            let mut old = SCHEMA.to_string();
            if version < 3 {
                old = old.replace(", anime INTEGER NOT NULL DEFAULT 0", "");
            }
            if version < 2 {
                old = old.replace(", settings INTEGER NOT NULL DEFAULT 1", "");
            }
            c.execute_batch(&old).unwrap();
            if version >= 4 {
                c.execute_batch(DOWNLOADS).unwrap();
            }
            if version >= 5 {
                c.execute_batch(TRACKING).unwrap();
            }
            if version == 6 {
                c.execute_batch(FOUND).unwrap();
            }
            c.execute_batch(&format!(
                "PRAGMA user_version={version}; INSERT INTO extension VALUES('p','P','k','1',1,'f',0);
                 INSERT INTO source(id,pkg,name,lang,latest) VALUES('7','p','S','en',1);
                 INSERT INTO manga(id,source,url,title,favorite,fetched) VALUES(5,'7','/a','A',1,99);
                 INSERT INTO chapter(manga,url,name,pos,read,page,read_at) VALUES(5,'/1','One',0,1,3,9);
                 INSERT INTO setting VALUES('theme','2');"
            ))
            .unwrap();
            if version == 6 {
                c.execute_batch(
                    "UPDATE chapter SET number=4.5, found=77; INSERT INTO download(chapter,pos,state,dir) VALUES(1,1,1,'d');
                     INSERT INTO tracker(service,owner,name) VALUES('s',1,'me');
                     INSERT INTO track(manga,service,owner,remote,title,status,progress,score,total) VALUES(5,'s',1,9,'A','r',1,0,2);",
                )
                .unwrap();
            }
            if version == 4 {
                c.execute_batch("INSERT INTO download(chapter,pos,state,dir) VALUES(1,1,1,'d')").unwrap();
            }
            let mut d = Db::init(c).unwrap();
            if version == 4 {
                assert_eq!(d.downloads().unwrap()[0].dir, "d");
            }
            if version == 6 {
                // Everything a library of the last version held is still there.
                let kept = d.c.query_row(
                    "SELECT (SELECT count(*) FROM download)+(SELECT count(*) FROM track)+(SELECT count(*) FROM tracker),
                     number, found FROM chapter",
                    [],
                    |r| Ok((r.get::<_, i64>(0)?, r.get::<_, f64>(1)?, r.get::<_, i64>(2)?)),
                );
                assert_eq!(kept.unwrap(), (3, 4.5, 77));
                d.c.execute_batch("DELETE FROM download; DELETE FROM track; DELETE FROM tracker; UPDATE chapter SET number=-1, found=0").unwrap();
            }
            let shelf = d.add_category(false, "Kept").unwrap();
            d.set_categories(5, &[shelf].into()).unwrap();
            for _ in 0..2 {
                assert_eq!(d.categories_of(5).unwrap(), [shelf].into());
                assert_eq!(d.categories(false).unwrap()[0].name, "Kept");
                assert!(d.sources().unwrap()[0].settings, "{version}");
                assert_eq!(d.library().unwrap()[0].title, "A");
                // Its chapters are asked again, for their numbers.
                assert_eq!(d.library().unwrap()[0].fetched, if version >= 5 { 99 } else { 0 });
                assert!(d.updates(false, 9).unwrap().is_empty());
                let c = d.chapters(5).unwrap();
                assert_eq!((c.len(), c[0].read, c[0].page, d.get("theme").as_deref()), (1, true, 3, Some("2")));
                d.add_downloads(&[c[0].id]).unwrap();
                assert_eq!(d.downloads().unwrap().len(), 1);
                assert_eq!(d.c.query_row("SELECT number FROM chapter", [], |r| r.get::<_, f64>(0)).unwrap(), -1.0);
                assert_eq!(d.c.query_row("SELECT (SELECT count(*) FROM track)+(SELECT count(*) FROM tracker)", [], |r| r.get::<_, i64>(0)).unwrap(), 0);
                d = Db::init(d.c).unwrap(); // and again
            }
        }
    }

    #[test]
    fn library_counts_only_listed_chapters_and_unread_updates() {
        let mut d = db();
        let id = d.open_manga("s", true, &json!({"url": "/a"})).unwrap().id;
        d.set_favorite(id, true).unwrap();
        let check = |d: &Db, total, unread, fresh, badge: &str, progress| {
            let m = &d.library().unwrap()[0];
            assert_eq!((m.total, m.unread, m.fresh), (total, unread, fresh));
            assert_eq!(m.fresh, d.news(true, 0).unwrap());
            let first = d.fresh(true, 20).unwrap().first().map(|(f, n)| (f.chapter.url.clone(), *n));
            assert_eq!(first, (fresh > 0).then(|| (d.updates(true, 9).unwrap().into_iter().find(|f| !f.chapter.read).unwrap().chapter.url, fresh as usize)));
            let tile = crate::grid::Entry::library(m);
            assert_eq!((tile.badge.as_str(), tile.progress), (badge, progress));
        };
        check(&d, 0, 0, 0, "", 0.0);
        d.update_manga(id, &json!({}), &list(&["2", "1"], "/")).unwrap();
        check(&d, 2, 2, 0, "", 0.0);
        d.update_manga(id, &json!({}), &list(&["4", "3", "2", "1"], "/")).unwrap();
        check(&d, 4, 4, 2, "2 new", 0.0);
        let all = d.chapters(id).unwrap();
        d.set_read(id, all[0].id, true).unwrap();
        check(&d, 4, 3, 1, "1 new", 0.25);
        d.progress(id, all[1].id, 1, 10, false, None).unwrap();
        d.update_manga(id, &json!({}), &list(&["2", "1"], "/")).unwrap();
        check(&d, 2, 2, 0, "", 0.0);
        d.set_read_all(id, true).unwrap();
        check(&d, 2, 0, 0, "", 1.0);
    }

    #[test]
    fn updates_and_history() {
        let mut d = db();
        let m = d.open_manga("1", false, &json!({"url": "/a", "title": "A"})).unwrap().id;
        d.set_favorite(m, true).unwrap();
        let day = 86_400_000;
        d.update_manga(m, &json!({}), &list(&["2", "1"], "/")).unwrap();
        assert!(d.updates(false, 9).unwrap().is_empty()); // known only now
        let mut more = list(&["4", "3", "2", "1", "0"], "/");
        more[0]["date"] = json!(now() - day);
        more[4]["date"] = json!(now() - 90 * day); // left out before: not new
        d.update_manga(m, &json!({}), &more).unwrap();
        d.update_manga(m, &json!({}), &more).unwrap(); // and only once
        d.update_manga(m, &json!({}), &more[..4]).unwrap(); // half a list, then whole again
        more[4]["date"] = json!(0);
        d.update_manga(m, &json!({}), &more).unwrap();
        let names = |f: Vec<Feed>| f.into_iter().map(|f| f.chapter.name).collect::<Vec<_>>();
        assert_eq!(names(d.updates(false, 9).unwrap()), ["4", "3"]);
        assert_eq!((d.news(false, 0).unwrap(), d.news(false, now() + 1).unwrap(), d.news(true, 0).unwrap()), (2, 0, 0));
        assert!(d.updates(true, 9).unwrap().is_empty() && d.history(false, 9).unwrap().is_empty());

        let c = d.chapters(m).unwrap();
        d.progress(m, c[3].id, 9, 10, true, None).unwrap();
        d.c.execute("UPDATE chapter SET read_at=read_at-5 WHERE read_at>0", []).unwrap();
        d.progress(m, c[2].id, 4, 10, false, None).unwrap();
        assert_eq!(names(d.history(false, 9).unwrap()), ["2"]);
        let l = &d.library().unwrap()[0];
        assert_eq!((l.unread, l.last_read > 0, l.latest > now() - 2 * day, l.saved), (4, true, true, false));
        d.forget(m, false).unwrap();
        assert!(d.history(false, 9).unwrap().is_empty() && d.chapters(m).unwrap()[3].read);
        // Restored from a backup: only what was read is there, and nothing was ever asked to the site.
        d.c.execute_batch("DELETE FROM chapter WHERE read=0; UPDATE chapter SET found=0; UPDATE manga SET fetched=0").unwrap();
        d.update_manga(m, &json!({}), &more).unwrap();
        assert!(d.updates(false, 9).unwrap().is_empty());
        d.set_favorite(m, false).unwrap();
        assert!(d.updates(false, 9).unwrap().is_empty() && d.library().unwrap().is_empty());
    }

    #[test]
    fn a_newer_library_is_refused() {
        let c = Connection::open_in_memory().unwrap();
        c.execute_batch(&format!("PRAGMA user_version={}", VERSION + 1)).unwrap();
        assert!(Db::init(c).is_err());
    }

    #[test]
    fn the_queue_keeps_order_and_what_is_saved_is_never_forgotten() {
        let mut d = db();
        let m = d.open_manga("1", false, &json!({"url": "/a", "title": "A"})).unwrap().id;
        d.update_manga(m, &json!({}), &list(&["3", "2", "1"], "/")).unwrap();
        let id: Vec<i64> = d.chapters(m).unwrap().iter().map(|c| c.id).collect();
        d.add_downloads(&[id[2], id[0]]).unwrap();
        d.add_downloads(&[id[1], id[2], 999]).unwrap(); // one twice, one that does not exist
        assert_eq!(d.downloads().unwrap().iter().map(|d| d.chapter).collect::<Vec<_>>(), [id[2], id[0], id[1]]);
        let mut one = d.download(id[2]).unwrap().unwrap();
        assert_eq!((one.title.as_str(), one.name.as_str(), one.kept), ("A", "1", Kept::Waiting));
        (one.kept, one.bytes, one.info) = (Kept::Done, 77, json!({"pages": 3}));
        d.save_download(&one).unwrap();
        // The source drops all but one; the month passes.
        d.update_manga(m, &json!({}), &list(&["3"], "/")).unwrap();
        assert_eq!(names(&d, m), ["3", "1"]); // the saved one shows, the one waiting is only kept
        assert_eq!(d.downloads_of(m).unwrap().len(), 3);
        d.c.execute("UPDATE manga SET opened=1", []).unwrap();
        d.clean().unwrap();
        let one = d.download(id[2]).unwrap().unwrap();
        assert_eq!((one.kept, one.bytes, one.info["pages"].as_i64()), (Kept::Done, 77, Some(3)));
        for i in id {
            d.remove_downloads(&[i]).unwrap();
        }
        d.clean().unwrap();
        assert!(d.manga(m).unwrap().is_none());
    }

    #[test]
    fn removing_an_extension_keeps_the_library() {
        let mut d = db();
        let e = Extension { pkg: "p.a".into(), ..Default::default() };
        let s = Source { id: "1".into(), ..Default::default() };
        d.save_extension(&e, std::slice::from_ref(&s)).unwrap();
        d.save_extension(&e, &[s]).unwrap(); // an update replaces it
        assert_eq!(d.sources().unwrap().len(), 1);
        let m = d.open_manga("1", false, &json!({"url": "/a", "title": "A"})).unwrap().id;
        d.set_favorite(m, true).unwrap();
        d.remove_extension("p.a").unwrap();
        assert!(d.sources().unwrap().is_empty());
        assert_eq!(d.library().unwrap().len(), 1);
    }
}
