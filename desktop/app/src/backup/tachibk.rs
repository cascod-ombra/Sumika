//! OtherAppBackup.kt. Fixed nesting: backup, manga, chapters and history.
use super::*;
use crate::repo::{Wire, fields};
use std::collections::HashMap;

fn text(bytes: &[u8]) -> Result<String> {
    std::str::from_utf8(bytes).map(str::to_owned).map_err(|_| INVALID)
}

// Categories, sources and tracking are not imported, but a truncated record still invalidates the file.
fn skip_record(bytes: &[u8], count: &mut usize) -> Result<()> {
    *count += 1;
    if *count > MAX_ITEMS {
        return Err(COUNT);
    }
    for f in fields(bytes) {
        f.map_err(|_| INVALID)?;
    }
    Ok(())
}

fn chapter(bytes: &[u8], ignored: &mut bool) -> Result<Chapter> {
    let mut c = Chapter::default();
    for field in fields(bytes) {
        match field.map_err(|_| INVALID)? {
            (1, Wire::Bytes(v)) => c.url = text(v)?,
            (2, Wire::Bytes(v)) => c.name = text(v)?,
            (3, Wire::Bytes(v)) => c.scanlator = Some(text(v)?),
            (4, Wire::Int(n @ 0..=1)) => c.read = n == 1,
            (6, Wire::Int(n)) => c.last_page = n.try_into().map_err(|_| INVALID)?,
            (8, Wire::Int(n)) => c.date_upload = n as i64,
            (10, Wire::Int(n)) => c.source_order = i32::try_from(n as i64).map_err(|_| INVALID)?,
            (1..=4 | 6 | 8 | 10, _) => return Err(INVALID),
            _ => *ignored = true,
        }
    }
    Ok(c)
}

fn history(bytes: &[u8], ignored: &mut bool) -> Result<(String, i64)> {
    let (mut url, mut at) = (String::new(), 0);
    for field in fields(bytes) {
        match field.map_err(|_| INVALID)? {
            (1, Wire::Bytes(v)) => url = text(v)?,
            (2, Wire::Int(n)) => at = n as i64,
            (1 | 2, _) => return Err(INVALID),
            _ => *ignored = true,
        }
    }
    Ok((url, at))
}

pub(super) fn decode(raw: &[u8]) -> Result<Backup> {
    let mut b = Backup::new();
    let (mut chapters, mut histories, mut series) = (0, 0, 0);
    let mut categories = false;
    let mut skipped_records = 0;
    for field in fields(raw) {
        let bytes = match field.map_err(|_| INVALID)? {
            (1, Wire::Bytes(v)) => v,
            (tag @ (2 | 101), Wire::Bytes(v)) => {
                skip_record(v, &mut skipped_records)?;
                categories |= tag == 2;
                b.ignored = true;
                continue;
            }
            (1 | 2 | 101, _) => return Err(INVALID),
            _ => {
                b.ignored = true;
                continue;
            }
        };
        series += 1;
        if series > MAX_SERIES {
            return Err(COUNT);
        }
        let mut m = Series {
            favorite: true,
            ..Series::default()
        };
        let mut dates = HashMap::new();
        let mut genres = Vec::new();
        for f in fields(bytes) {
            match f.map_err(|_| INVALID)? {
                (1, Wire::Int(n)) => m.source = n as i64,
                (2, Wire::Bytes(v)) => m.url = text(v)?,
                (3, Wire::Bytes(v)) => m.title = text(v)?,
                (4, Wire::Bytes(v)) => m.artist = Some(text(v)?),
                (5, Wire::Bytes(v)) => m.author = Some(text(v)?),
                (6, Wire::Bytes(v)) => m.description = Some(text(v)?),
                (7, Wire::Bytes(v)) => {
                    if genres.len() < 256 {
                        genres.push(text(v)?);
                    }
                }
                (8, Wire::Int(n)) => m.status = n as i32,
                (9, Wire::Bytes(v)) => m.thumbnail_url = Some(text(v)?),
                (13, Wire::Int(n)) => m.date_added = n as i64,
                (16, Wire::Bytes(v)) => {
                    chapters += 1;
                    if chapters > MAX_ITEMS {
                        return Err(COUNT);
                    }
                    m.chapters.push(chapter(v, &mut b.ignored)?);
                }
                (18, Wire::Bytes(v)) => {
                    skip_record(v, &mut skipped_records)?;
                    b.ignored = true;
                }
                (100, Wire::Int(n @ 0..=1)) => m.favorite = n == 1,
                (104, Wire::Bytes(v)) => {
                    histories += 1;
                    if histories > MAX_ITEMS {
                        return Err(COUNT);
                    }
                    let (url, at) = history(v, &mut b.ignored)?;
                    m.last_read_at = Some(m.last_read_at.unwrap_or(0).max(at));
                    dates.insert(url, at);
                }
                (1..=9 | 13 | 16 | 18 | 100 | 104, _) => return Err(INVALID),
                _ => b.ignored = true,
            }
        }
        if !genres.is_empty() {
            m.genres = Some(genres.join("\n"));
        }
        for c in &mut m.chapters {
            c.last_read_at = dates.get(&c.url).copied().unwrap_or(0);
        }
        b.manga.push(m);
    }
    if series == 0 && !categories {
        return Err("This file is empty or is not a supported backup.");
    }
    Ok(b)
}

#[derive(Default)]
struct Message(Vec<u8>);

impl Message {
    fn varint(&mut self, mut n: u64) {
        while n >= 128 {
            self.0.push((n as u8) | 128);
            n >>= 7;
        }
        self.0.push(n as u8);
    }

    fn int(&mut self, tag: u64, n: i64) {
        self.varint(tag << 3);
        self.varint(n as u64);
    }

    fn bytes(&mut self, tag: u64, data: impl AsRef<[u8]>) {
        self.varint(tag << 3 | 2);
        self.varint(data.as_ref().len() as u64);
        self.0.extend_from_slice(data.as_ref());
    }
}

pub(super) fn write(mut out: impl Write, b: &Backup) -> Result<()> {
    if b.manga.is_empty() {
        return Err("Add manga to your library before exporting a manga backup.");
    }
    let mut size = 0;
    for m in &b.manga {
        let mut row = Message::default();
        row.int(1, m.source);
        row.bytes(2, &m.url);
        row.bytes(3, &m.title);
        for (tag, value) in [(4, &m.artist), (5, &m.author), (6, &m.description), (9, &m.thumbnail_url)] {
            if let Some(s) = value {
                row.bytes(tag, s);
            }
        }
        for g in m.genres.iter().flat_map(|s| s.lines()) {
            row.bytes(7, g);
        }
        row.int(8, m.status.into());
        row.int(13, m.date_added);
        row.int(100, 1);
        for c in &m.chapters {
            let mut item = Message::default();
            item.bytes(1, &c.url);
            item.bytes(2, &c.name);
            if let Some(s) = &c.scanlator {
                item.bytes(3, s);
            }
            item.int(4, c.read.into());
            item.int(6, c.last_page.into());
            item.int(8, c.date_upload);
            // Unknown chapter number, a protobuf fixed32 float.
            item.varint(9 << 3 | 5);
            item.0.extend_from_slice(&(-1.0f32).to_le_bytes());
            item.int(10, c.source_order.into());
            row.bytes(16, item.0);
            if c.last_read_at > 0 {
                let mut h = Message::default();
                h.bytes(1, &c.url);
                h.int(2, c.last_read_at);
                row.bytes(104, h.0);
            }
        }
        let mut header = Message::default();
        header.varint(10);
        header.varint(row.0.len() as u64);
        size += header.0.len() + row.0.len();
        if size > LIMIT {
            return Err(SIZE);
        }
        out.write_all(&header.0).and_then(|_| out.write_all(&row.0)).map_err(|_| SAVE)?;
    }
    Ok(())
}
