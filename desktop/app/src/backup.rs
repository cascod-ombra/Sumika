//! Android Backup.kt, version 1. Only the fields shared with this reader.
mod dialog;
mod store;
mod tachibk;
#[cfg(test)]
mod tests;

use crate::categories::MOST;
use flate2::{Compression, bufread::GzDecoder, write::GzEncoder};
use serde::{Deserialize, Serialize};
use std::io::{BufRead, BufReader, Read, Write};
use std::path::Path;

const FORMAT: &str = "sumika-backup";
const LIMIT: usize = 128 * 1024 * 1024;
const MAX_SERIES: usize = 50_000;
const MAX_ITEMS: usize = 500_000;
const SIZE: &str = "The backup exceeds the 128 MB limit.";
const COUNT: &str = "This backup contains too many entries.";
const INVALID: &str = "The backup is damaged or incomplete.";
const SAVE: &str = "Could not save the backup. Check the folder and free space.";
type Result<T> = std::result::Result<T, &'static str>;

#[derive(Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Backup {
    format: String,
    #[serde(default = "one")]
    version: i32,
    #[serde(default)]
    created_at: i64,
    #[serde(default)]
    manga: Vec<Series>,
    #[serde(default)]
    anime: Vec<Series>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    categories: Vec<Category>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    anime_categories: Vec<Category>,
    #[serde(default)]
    settings: store::Settings,
    #[serde(skip)]
    ignored: bool,
    #[serde(skip)]
    skipped: usize,
    #[serde(skip)]
    phone: usize,
}

fn one() -> i32 {
    1
}

#[derive(Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Series {
    source: i64,
    url: String,
    title: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    author: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    artist: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    genres: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    thumbnail_url: Option<String>,
    #[serde(default)]
    status: i32,
    #[serde(default)]
    favorite: bool,
    #[serde(default)]
    date_added: i64,
    #[serde(skip_serializing_if = "Option::is_none")]
    reader_mode: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    last_read_at: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    last_watched_at: Option<i64>,
    /// The names of its categories.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    categories: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    chapters: Vec<Chapter>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    episodes: Vec<Episode>,
}

/// Android's BCategory.
#[derive(Default, Deserialize, Serialize)]
struct Category {
    name: String,
    #[serde(default)]
    order: i32,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    hidden: bool,
}

#[derive(Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Chapter {
    url: String,
    name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    scanlator: Option<String>,
    #[serde(default)]
    date_upload: i64,
    #[serde(default)]
    source_order: i32,
    #[serde(default)]
    read: bool,
    #[serde(default)]
    last_page: i32,
    #[serde(default)]
    page_count: i32,
    #[serde(default)]
    last_read_at: i64,
}

#[derive(Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Episode {
    url: String,
    name: String,
    #[serde(default)]
    date_upload: i64,
    #[serde(default)]
    source_order: i32,
    #[serde(default)]
    seen: bool,
    #[serde(default)]
    position_ms: i64,
    #[serde(default)]
    duration_ms: i64,
    #[serde(default)]
    last_watched_at: i64,
}

impl Backup {
    fn new() -> Self {
        Self {
            format: FORMAT.into(),
            version: 1,
            ..Self::default()
        }
    }

    fn count(&self) -> usize {
        self.manga.len() + self.anime.len()
    }

    fn summary(&self) -> String {
        let chapters: usize = self.manga.iter().map(|m| m.chapters.len()).sum();
        let episodes: usize = self.anime.iter().map(|m| m.episodes.len()).sum();
        let mut lines = vec![dialog::local_day(self.created_at).unwrap_or_else(|| "Date unknown".into())];
        let mut counts = Vec::new();
        if self.count() > 0 {
            counts.push(format!("{} series", self.count()));
        }
        if chapters > 0 {
            counts.push(format!("{chapters} chapter{}", if chapters == 1 { "" } else { "s" }));
        }
        if episodes > 0 {
            counts.push(format!("{episodes} episode{}", if episodes == 1 { "" } else { "s" }));
        }
        match self.categories.len() + self.anime_categories.len() {
            0 => {}
            1 => counts.push("1 category".into()),
            n => counts.push(format!("{n} categories")),
        }
        if !counts.is_empty() {
            lines.push(counts.join(" · "));
        }
        lines.join("\n")
    }

    fn note(&self) -> String {
        let mut text = String::new();
        if self.phone > 0 {
            let verb = if self.phone == 1 { "was" } else { "were" };
            text.push_str(&format!("\n{} series from files on the phone {verb} left out.", self.phone));
        }
        if self.skipped > 0 {
            let noun = if self.skipped == 1 { "address" } else { "addresses" };
            text.push_str(&format!("\nSkipped {} invalid {noun}.", self.skipped));
        }
        if self.ignored {
            text.push_str("\nSome things in this file aren't available on Windows and were left out.");
        }
        text
    }

    fn validate(&mut self, restoring: bool) -> Result<()> {
        self.ignored |= self.settings.values().any(|(_, v)| v.is_none());
        if self.format != FORMAT {
            return Err("This is not a Sumika backup.");
        }
        if self.version != 1 {
            return Err("This backup version is not supported.");
        }
        if self.count() > MAX_SERIES {
            return Err(COUNT);
        }
        if self
            .manga
            .iter()
            .chain(&self.anime)
            .map(|m| m.chapters.len() + m.episodes.len())
            .sum::<usize>()
            > MAX_ITEMS
        {
            return Err(COUNT);
        }
        if [&self.categories, &self.anime_categories].into_iter().any(|c| c.len() > MOST)
            || self.manga.iter().chain(&self.anime).any(|m| m.categories.len() > MOST)
            || self.manga.iter().chain(&self.anime).map(|m| m.categories.len()).sum::<usize>() > MAX_ITEMS
        {
            return Err(COUNT);
        }
        if self.categories.iter().chain(&self.anime_categories).map(|c| &c.name).any(|s| s.len() > 65536)
            || self.manga.iter().chain(&self.anime).flat_map(|m| &m.categories).any(|s| s.len() > 65536)
        {
            return Err("A category has too much text.");
        }
        for (anime, list) in [(false, &mut self.manga), (true, &mut self.anime)] {
            if restoring {
                list.retain(|m| {
                    if m.source == 0 {
                        self.phone += 1;
                        return false;
                    }
                    address(&m.url, &mut self.skipped)
                });
            }
            for m in list {
                if anime {
                    self.ignored |=
                        !m.chapters.is_empty() || m.reader_mode.is_some() || m.author.is_some() || m.artist.is_some() || m.last_read_at.is_some();
                    m.chapters.clear();
                    m.reader_mode = None;
                    m.author = None;
                    m.artist = None;
                    m.last_read_at = None;
                } else {
                    self.ignored |= !m.episodes.is_empty() || m.last_watched_at.is_some();
                    m.episodes.clear();
                    m.last_watched_at = None;
                }
                if restoring {
                    m.chapters.retain(|c| address(&c.url, &mut self.skipped));
                    m.episodes.retain(|e| address(&e.url, &mut self.skipped));
                }
                if let Some(g) = &mut m.genres {
                    if let Some((end, _)) = g.match_indices('\n').nth(255) {
                        g.truncate(end);
                    }
                }
                if m.title.len() > 65536
                    || [&m.author, &m.artist, &m.genres].into_iter().flatten().any(|s| s.len() > 65536)
                    || m.description.as_ref().is_some_and(|s| s.len() > 1024 * 1024)
                {
                    return Err("A series has too much text.");
                }
                if m.thumbnail_url.as_deref().is_some_and(|url| !address(url, &mut self.skipped)) {
                    m.thumbnail_url = None;
                }
                if m.reader_mode.as_deref().is_some_and(|s| store::mode(s).is_none()) {
                    self.ignored = true;
                }
                for c in &m.chapters {
                    if c.name.len() > 65536
                        || c.scanlator.as_ref().is_some_and(|s| s.len() > 65536)
                        || c.last_page < 0
                        || c.page_count < 0
                        || c.last_read_at < 0
                    {
                        return Err("A chapter has an invalid name or reading position.");
                    }
                }
                for e in &m.episodes {
                    if e.name.len() > 65536 || e.position_ms < 0 || e.duration_ms < 0 || e.last_watched_at < 0 {
                        return Err("An episode has an invalid name or playback position.");
                    }
                }
            }
        }
        Ok(())
    }
}

// Only the extension knows how to interpret these identifiers.
fn address(s: &str, skipped: &mut usize) -> bool {
    let valid = !s.is_empty() && s.len() <= 16384 && !s.chars().any(char::is_control);
    *skipped += usize::from(!valid);
    valid
}

// Bound containers even inside unknown fields, before allocating the model.
fn check_json(raw: &[u8]) -> Result<()> {
    let (mut depth, mut containers, mut string, mut escaped) = (0usize, 0usize, false, false);
    // At depth three every object could be a series or a category. Allow room for settings too.
    let mut candidates = 0;
    for &c in raw {
        if string {
            if escaped {
                escaped = false;
            } else if c == b'\\' {
                escaped = true;
            } else if c == b'"' {
                string = false;
            }
        } else {
            match c {
                b'"' => string = true,
                b'{' | b'[' => {
                    depth += 1;
                    containers += 1;
                    if depth > 32 {
                        return Err("This backup is nested too deeply.");
                    }
                    if containers > 1_000_000 {
                        return Err(COUNT);
                    }
                    if c == b'{' && depth == 3 {
                        candidates += 1;
                        if candidates > 2 * (MAX_SERIES + MOST) {
                            return Err(COUNT);
                        }
                    }
                }
                b'}' | b']' => depth = depth.checked_sub(1).ok_or(INVALID)?,
                _ => {}
            }
        }
    }
    Ok(())
}

fn read(file: impl Read, limit: usize) -> Result<Backup> {
    let mut input = BufReader::new(file.take((limit + 1024 * 1024 + 1) as u64));
    let mut raw = Vec::new();
    if input.fill_buf().map_err(|_| INVALID)?.starts_with(&[31, 139]) {
        let mut gzip = GzDecoder::new(&mut input);
        (&mut gzip).take(limit as u64 + 1).read_to_end(&mut raw).map_err(|_| INVALID)?;
        if raw.len() > limit {
            return Err(SIZE);
        }
        if !input.fill_buf().map_err(|_| INVALID)?.is_empty() {
            return Err(INVALID);
        }
    } else {
        input.take(limit as u64 + 1).read_to_end(&mut raw).map_err(|_| INVALID)?;
        if raw.len() > limit {
            return Err(SIZE);
        }
    }
    // A protobuf message with a 123-byte first series begins with newline, then '{'.
    let json = raw.strip_prefix(b"\xef\xbb\xbf").unwrap_or(&raw);
    let mut b = if json.first() == Some(&b'{') {
        check_json(json)?;
        let mut de = serde_json::Deserializer::from_str(std::str::from_utf8(json).map_err(|_| INVALID)?);
        let mut ignored = false;
        let mut b: Backup = serde_ignored::deserialize(&mut de, |_| ignored = true).map_err(|_| INVALID)?;
        de.end().map_err(|_| INVALID)?;
        b.ignored = ignored;
        b
    } else {
        tachibk::decode(&raw)?
    };
    b.validate(true)?;
    Ok(b)
}

/// The library and the shared settings in one file, for the automatic backups.
pub(crate) fn write_library(library: &Path, to: &Path) -> Result<()> {
    let mut b = store::snapshot(&mut dialog::open_db(library)?, false, |_| {})
        .map_err(|_| "Could not read the library or it exceeds the backup limits.")?;
    b.validate(false)?;
    save(to, &b, false)
}

/// "3 Dec 2026" in the time of this PC; nothing for 0.
pub(crate) fn day(ms: i64) -> Option<String> {
    dialog::local_day(ms)
}

fn save(path: &Path, b: &Backup, other: bool) -> Result<()> {
    let mut file = tempfile::NamedTempFile::new_in(path.parent().ok_or(SAVE)?).map_err(|_| SAVE)?;
    let mut gzip = GzEncoder::new(std::io::BufWriter::new(file.as_file_mut()), Compression::fast());
    if other {
        tachibk::write(&mut gzip, b)?;
    } else {
        let mut out = Limited { out: &mut gzip, left: LIMIT };
        if serde_json::to_writer(&mut out, b).is_err() {
            return Err(if out.left == 0 { SIZE } else { SAVE });
        }
    }
    gzip.finish().and_then(|mut w| w.flush()).map_err(|_| SAVE)?;
    file.as_file().sync_all().map_err(|_| SAVE)?;
    file.persist(path).map_err(|_| SAVE)?;
    Ok(())
}

struct Limited<W> {
    out: W,
    left: usize,
}
impl<W: Write> Write for Limited<W> {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        let n = self.out.write(&buf[..buf.len().min(self.left)])?;
        self.left -= n;
        Ok(n)
    }
    fn flush(&mut self) -> std::io::Result<()> {
        self.out.flush()
    }
}
