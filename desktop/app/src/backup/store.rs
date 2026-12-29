use super::*;
use crate::categories::tidy;
use rusqlite::{Connection, OptionalExtension, TransactionBehavior, params};
use serde_json::json;
use std::collections::HashMap;

// In the order of theme.slint. Glass and Dusk are only here: the phone reads them as its own default.
const THEMES: [&str; 8] = ["dark", "indigo", "plum", "white", "pink", "green", "glass", "dusk"];
const MODES: [(i64, &str); 4] = [(0, "RIGHT_TO_LEFT"), (1, "LEFT_TO_RIGHT"), (2, "VERTICAL"), (3, "LONG_STRIP")];

pub(super) fn mode(name: &str) -> Option<i64> {
    MODES.iter().find(|(_, s)| *s == name).map(|p| p.0)
}

fn mode_name(n: i64) -> Option<String> {
    MODES.iter().find(|(i, _)| *i == n).map(|p| p.1.into())
}

fn language(s: &str) -> bool {
    (2..=35).contains(&s.len()) && s.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-' || c == b'_')
}

#[derive(Default, Deserialize, Serialize)]
pub(super) struct Settings {
    #[serde(skip_serializing_if = "Option::is_none")]
    theme_picked: Option<Text>,
    #[serde(skip_serializing_if = "Option::is_none")]
    reader_mode: Option<Text>,
    #[serde(skip_serializing_if = "Option::is_none")]
    player_speed: Option<Speed>,
    #[serde(skip_serializing_if = "Option::is_none")]
    player_audio_lang: Option<Text>,
    #[serde(skip_serializing_if = "Option::is_none")]
    player_sub_lang: Option<Text>,
}

#[derive(Deserialize, Serialize)]
struct Text {
    s: String,
}
#[derive(Deserialize, Serialize)]
struct Speed {
    f: f32,
}

impl Settings {
    fn load(db: &Connection) -> rusqlite::Result<Self> {
        let get = |k: &str| {
            db.query_row("SELECT v FROM setting WHERE k=?1", [k], |r| r.get::<_, String>(0))
                .optional()
        };
        let lang = |k| -> rusqlite::Result<_> { Ok(get(k)?.filter(|s| language(s)).map(|s| Text { s })) };
        Ok(Self {
            theme_picked: get("theme")?
                .and_then(|s| THEMES.get(s.parse::<usize>().ok()?))
                .map(|s| Text { s: s.to_string() }),
            reader_mode: get("mode")?.and_then(|s| mode_name(s.parse().ok()?)).map(|s| Text { s }),
            player_speed: get("speed")?
                .and_then(|s| s.parse().ok())
                .filter(|v| (0.25..=4.0).contains(v))
                .map(|f| Speed { f }),
            player_audio_lang: lang("audio-language")?,
            player_sub_lang: lang("subtitle-language")?,
        })
    }

    pub(super) fn values(&self) -> impl Iterator<Item = (&'static str, Option<String>)> {
        let lang = |v: &Text| language(&v.s).then(|| v.s.clone());
        [
            self.theme_picked
                .as_ref()
                .map(|t| ("theme", THEMES.iter().position(|k| *k == t.s).map(|i| i.to_string()))),
            self.reader_mode.as_ref().map(|t| ("mode", mode(&t.s).map(|i| i.to_string()))),
            self.player_speed
                .as_ref()
                .map(|v| ("speed", (0.25..=4.0).contains(&v.f).then(|| v.f.to_string()))),
            self.player_audio_lang.as_ref().map(|v| ("audio-language", lang(v))),
            self.player_sub_lang.as_ref().map(|v| ("subtitle-language", lang(v))),
        ]
        .into_iter()
        .flatten()
    }
}

fn optional(s: String) -> Option<String> {
    (!s.is_empty()).then_some(s)
}

pub(super) fn snapshot(db: &mut Connection, other: bool, progress: impl Fn(usize)) -> rusqlite::Result<Backup> {
    let tx = db.transaction()?;
    let mut b = Backup::new();
    b.created_at = crate::db::now();
    if !other {
        b.settings = Settings::load(&tx)?;
    }
    let mut shelves = tx.prepare("SELECT name,sort,hidden,anime FROM category ORDER BY sort, name COLLATE NOCASE, id")?;
    let mut rows = shelves.query([])?;
    while let Some(r) = rows.next()? {
        let shelf = Category { name: r.get(0)?, order: r.get::<_, i64>(1)?.clamp(0, i32::MAX.into()) as i32, hidden: r.get(2)? };
        match r.get::<_, bool>(3)? {
            false => b.categories.push(shelf),
            // The other apps' file is for manga only.
            true if !other => b.anime_categories.push(shelf),
            true => {}
        }
    }
    let mut shelved = tx.prepare(
        "SELECT c.name FROM manga_category l JOIN category c ON c.id=l.category
         WHERE l.manga=?1 AND c.anime=?2 ORDER BY c.sort, c.name COLLATE NOCASE, c.id",
    )?;
    let mut series = tx.prepare(
        "SELECT id,source,url,title,cover,author,artist,description,genres,status,favorite,added,mode,anime
         FROM manga m WHERE favorite OR EXISTS(SELECT 1 FROM chapter WHERE manga=m.id AND (read OR read_at>0 OR page>0))
         ORDER BY id",
    )?;
    let mut items = tx.prepare(
        "SELECT url,name,scanlator,date,pos,read,page,pages,read_at FROM chapter
         WHERE manga=?1 AND (?2 OR read OR read_at>0 OR page>0) ORDER BY pos,id",
    )?;
    let mut rows = series.query([])?;
    let mut count = 0;
    while let Some(r) = rows.next()? {
        let anime: bool = r.get(13)?;
        let favorite: bool = r.get(10)?;
        if other && (anime || !favorite) {
            continue;
        }
        let source = r.get::<_, String>(1)?.parse::<i64>().map_err(|_| rusqlite::Error::InvalidQuery)?;
        let url = r.get::<_, String>(2)?;
        if !address(&url, &mut b.skipped) {
            continue;
        }
        let mut genres: Vec<String> = serde_json::from_str(&r.get::<_, String>(8)?).map_err(|_| rusqlite::Error::InvalidQuery)?;
        genres.truncate(256);
        let mut m = Series {
            source,
            url,
            title: r.get(3)?,
            thumbnail_url: optional(r.get(4)?).filter(|s| address(s, &mut b.skipped)),
            author: if anime { None } else { optional(r.get(5)?) },
            artist: if anime { None } else { optional(r.get(6)?) },
            description: optional(r.get(7)?),
            genres: optional(genres.join("\n")),
            status: r.get(9)?,
            favorite,
            date_added: r.get(11)?,
            reader_mode: if anime { None } else { r.get::<_, Option<i64>>(12)?.and_then(mode_name) },
            categories: shelved.query_map(params![r.get::<_, i64>(0)?, anime], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?,
            ..Series::default()
        };
        let mut children = items.query(params![r.get::<_, i64>(0)?, other])?;
        let mut last = 0;
        while let Some(c) = children.next()? {
            let url: String = c.get(0)?;
            if !address(&url, &mut b.skipped) {
                continue;
            }
            let at = c.get(8)?;
            last = last.max(at);
            if anime {
                let ms = |i| c.get::<_, i64>(i)?.checked_mul(1000).ok_or(rusqlite::Error::InvalidQuery);
                m.episodes.push(Episode {
                    url,
                    name: c.get(1)?,
                    date_upload: c.get(3)?,
                    source_order: c.get(4)?,
                    seen: c.get(5)?,
                    position_ms: ms(6)?,
                    duration_ms: ms(7)?,
                    last_watched_at: at,
                });
            } else {
                m.chapters.push(Chapter {
                    url,
                    name: c.get(1)?,
                    scanlator: optional(c.get(2)?),
                    date_upload: c.get(3)?,
                    source_order: c.get(4)?,
                    read: c.get(5)?,
                    last_page: c.get(6)?,
                    page_count: c.get(7)?,
                    last_read_at: at,
                });
            }
            count += 1;
            if count % 5000 == 0 {
                progress(count);
            }
            if count > MAX_ITEMS {
                return Err(rusqlite::Error::InvalidQuery);
            }
        }
        if anime {
            m.last_watched_at = Some(last);
            b.anime.push(m);
        } else {
            m.last_read_at = Some(last);
            b.manga.push(m);
        }
        if b.count() > MAX_SERIES {
            return Err(rusqlite::Error::InvalidQuery);
        }
    }
    Ok(b)
}

#[derive(Default, Debug, PartialEq)]
pub(super) struct Changes {
    pub added: usize,
    pub updated: usize,
    pub unchanged: usize,
    pub settings: usize,
    pub conflicts: usize,
    /// Categories made, and those there was no room for.
    pub categories: usize,
    pub left_out: usize,
}

impl Changes {
    pub(super) fn summary(&self) -> String {
        let mut lines = Vec::new();
        if self.added == 0 && self.updated == 0 && self.settings == 0 && self.categories == 0 {
            if self.conflicts == 0 && self.left_out == 0 {
                return "Everything was already here.".into();
            }
            lines.push("Nothing was restored.".into());
        }
        for (n, label) in [
            (self.added, "series added"),
            (self.updated, "updated"),
            (self.unchanged, "already up to date"),
            (self.categories, if self.categories == 1 { "category added" } else { "categories added" }),
            (self.settings, if self.settings == 1 { "setting changed" } else { "settings changed" }),
        ] {
            if n > 0 {
                lines.push(format!("{n} {label}"));
            }
        }
        if self.conflicts > 0 {
            lines.push(format!("Skipped {} series with a conflicting media type.", self.conflicts));
        }
        if self.left_out > 0 {
            lines.push(format!("Some categories were left out: there can be at most {MOST}."));
        }
        lines.join("\n")
    }
}

/// The categories of one kind, by name without case: those here, and those of the file that are not. Android
/// matches them by their exact name; here names differing only in case are one category, as when they are typed.
fn shelve(tx: &Connection, anime: bool, file: &[Category], changes: &mut Changes) -> rusqlite::Result<HashMap<String, i64>> {
    let mut all = HashMap::new();
    let mut here = tx.prepare("SELECT id,name FROM category WHERE anime=?1")?;
    let mut rows = here.query([anime])?;
    while let Some(r) = rows.next()? {
        all.insert(r.get::<_, String>(1)?.to_lowercase(), r.get(0)?);
    }
    let mut new: Vec<&Category> = file.iter().collect();
    new.sort_by_key(|c| c.order);
    for c in new {
        let Some(name) = tidy(&c.name) else { continue };
        let key = name.to_lowercase();
        if all.contains_key(&key) {
            continue;
        }
        if all.len() >= MOST {
            changes.left_out += 1;
            continue;
        }
        tx.execute("INSERT INTO category(anime,name,sort,hidden) VALUES(?1,?2,?3,?4)", params![anime, name, c.order.max(0), c.hidden])?;
        all.insert(key, tx.last_insert_rowid());
        changes.categories += 1;
    }
    Ok(all)
}

pub(super) fn restore(db: &mut Connection, b: &Backup, progress: impl Fn(usize)) -> rusqlite::Result<Changes> {
    let tx = db.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let mut changes = Changes::default();
    {
        let mut lookup = tx.prepare("SELECT id,anime FROM manga WHERE source=?1 AND url=?2")?;
        let mut insert = tx.prepare(
            "INSERT INTO manga(source,url,title,cover,author,artist,description,genres,status,favorite,added,mode,anime,opened)
             VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14)",
        )?;
        // Android keeps the first known addition date, reader choice and metadata.
        let mut update = tx.prepare(
            "UPDATE manga SET favorite=favorite OR ?2, added=CASE WHEN added=0 THEN ?3 ELSE added END,
              mode=coalesce(mode,?4), opened=max(opened,?5)
             WHERE id=?1 AND (favorite<?2 OR (added=0 AND ?3!=0) OR (mode IS NULL AND ?4 IS NOT NULL) OR opened<?5)",
        )?;
        let mut child = tx.prepare(
            "INSERT INTO chapter(manga,url,name,scanlator,date,pos,read,page,pages,read_at)
             VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10)
             ON CONFLICT(manga,url) DO UPDATE SET read=read OR ?7,
                page=CASE WHEN ?10>read_at THEN ?8 ELSE page END, pages=max(pages,?9), read_at=max(read_at,?10)
             WHERE read<?7 OR pages<?9 OR read_at<?10",
        )?;
        // Links are only ever added: what is here stays where it is.
        let mut link = tx.prepare("INSERT OR IGNORE INTO manga_category VALUES(?1,?2)")?;
        let mut done = 0;
        for (anime, list, shelves) in [(false, &b.manga, &b.categories), (true, &b.anime, &b.anime_categories)] {
            let shelves = shelve(&tx, anime, shelves, &mut changes)?;
            for m in list {
                let source = m.source.to_string();
                let existing: Option<(i64, bool)> = lookup.query_row(params![source, m.url], |r| Ok((r.get(0)?, r.get(1)?))).optional()?;
                let mode = if anime { None } else { m.reader_mode.as_deref().and_then(mode) };
                let at = if anime { m.last_watched_at } else { m.last_read_at }.unwrap_or(0);
                let mut changed = false;
                let id = if let Some((id, kind)) = existing {
                    if kind != anime {
                        changes.conflicts += 1;
                        continue;
                    }
                    changed = update.execute(params![id, m.favorite, m.date_added, mode, at])? > 0;
                    id
                } else {
                    let text = |s: &Option<String>| s.clone().unwrap_or_default();
                    let genres = json!(m.genres.iter().flat_map(|g| g.lines()).collect::<Vec<_>>()).to_string();
                    insert.insert(params![
                        source,
                        m.url,
                        m.title,
                        text(&m.thumbnail_url),
                        text(&m.author),
                        text(&m.artist),
                        text(&m.description),
                        genres,
                        m.status,
                        m.favorite,
                        m.date_added,
                        mode,
                        anime,
                        at
                    ])?
                };
                for c in &m.chapters {
                    changed |= child.execute(params![
                        id,
                        c.url,
                        c.name,
                        c.scanlator.as_deref().unwrap_or(""),
                        c.date_upload,
                        c.source_order,
                        c.read,
                        c.last_page,
                        c.page_count,
                        c.last_read_at
                    ])? > 0;
                    done += 1;
                    if done % 5000 == 0 {
                        progress(done);
                    }
                }
                for e in &m.episodes {
                    changed |= child.execute(params![
                        id,
                        e.url,
                        e.name,
                        "",
                        e.date_upload,
                        e.source_order,
                        e.seen,
                        e.position_ms / 1000,
                        e.duration_ms / 1000,
                        e.last_watched_at
                    ])? > 0;
                    done += 1;
                    if done % 5000 == 0 {
                        progress(done);
                    }
                }
                for name in m.categories.iter().filter_map(|n| tidy(n)) {
                    if let Some(shelf) = shelves.get(&name.to_lowercase()) {
                        changed |= link.execute(params![id, shelf])? > 0;
                    }
                }
                if existing.is_none() {
                    changes.added += 1;
                } else if changed {
                    changes.updated += 1;
                } else {
                    changes.unchanged += 1;
                }
            }
        }
        for (key, value) in b.settings.values() {
            if let Some(value) = value {
                changes.settings += tx.execute(
                    "INSERT INTO setting(k,v) VALUES(?1,?2) ON CONFLICT(k) DO UPDATE SET v=?2 WHERE v!=?2",
                    params![key, value],
                )?;
            }
        }
    }
    tx.commit()?;
    Ok(changes)
}
