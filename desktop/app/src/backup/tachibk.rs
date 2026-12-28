//! OtherAppBackup.kt. Fixed nesting: backup, manga, chapters and history.
use super::*;
use crate::repo::{Wire, fields};
use std::collections::HashMap;

fn text(bytes: &[u8]) -> Result<String> {
    std::str::from_utf8(bytes).map(str::to_owned).map_err(|_| INVALID)
}

// Sources and tracking are not imported, but a truncated record still invalidates the file.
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

/// OCategory: a name and a place; series point at the place.
fn category(bytes: &[u8]) -> Result<Category> {
    let mut c = Category::default();
    for field in fields(bytes) {
        match field.map_err(|_| INVALID)? {
            (1, Wire::Bytes(v)) => c.name = text(v)?,
            (2, Wire::Int(n)) => c.order = i32::try_from(n as i64).map_err(|_| INVALID)?,
            (1 | 2, _) => return Err(INVALID),
            // Flags of the other apps' library screen.
            _ => {}
        }
    }
    Ok(c)
}

/// Numbers written one after the other in one field.
fn packed(bytes: &[u8]) -> Result<Vec<u64>> {
    let (mut all, mut n, mut shift) = (Vec::new(), 0u64, 0);
    for &b in bytes {
        if shift > 63 {
            return Err(INVALID);
        }
        n |= u64::from(b & 127) << shift;
        if b < 128 {
            if all.len() >= MOST {
                return Err(COUNT);
            }
            all.push(n);
            (n, shift) = (0, 0);
        } else {
            shift += 7;
        }
    }
    if shift > 0 {
        return Err(INVALID);
    }
    Ok(all)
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
    let mut skipped_records = 0;
    // The places of the categories of each series: their names may come later in the file.
    let mut shelved: Vec<Vec<u64>> = Vec::new();
    let mut links = 0;
    for field in fields(raw) {
        let bytes = match field.map_err(|_| INVALID)? {
            (1, Wire::Bytes(v)) => v,
            (2, Wire::Bytes(v)) => {
                if b.categories.len() >= MOST {
                    return Err(COUNT);
                }
                b.categories.push(category(v)?);
                continue;
            }
            (101, Wire::Bytes(v)) => {
                skip_record(v, &mut skipped_records)?;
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
        let mut places = Vec::new();
        for f in fields(bytes) {
            if places.len() > MOST {
                return Err(COUNT);
            }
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
                (17, Wire::Int(n)) => places.push(n),
                (17, Wire::Bytes(v)) => places.extend(packed(v)?),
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
                (1..=9 | 13 | 16..=18 | 100 | 104, _) => return Err(INVALID),
                _ => b.ignored = true,
            }
        }
        if !genres.is_empty() {
            m.genres = Some(genres.join("\n"));
        }
        for c in &mut m.chapters {
            c.last_read_at = dates.get(&c.url).copied().unwrap_or(0);
        }
        places.sort_unstable();
        places.dedup();
        links += places.len();
        if places.len() > MOST || links > MAX_ITEMS {
            return Err(COUNT);
        }
        shelved.push(places);
        b.manga.push(m);
    }
    // Cut to the length they can have here: each is copied for every series in it.
    let names: HashMap<u64, String> = b.categories.iter().filter_map(|c| Some((c.order as u64, crate::categories::tidy(&c.name)?))).collect();
    for (m, places) in b.manga.iter_mut().zip(shelved) {
        m.categories = places.iter().filter_map(|p| names.get(p).cloned()).collect();
    }
    if series == 0 && b.categories.is_empty() {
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
    // Each category gets a place of its own, as the other apps want, in the order shown here.
    let mut shelves: Vec<&Category> = b.categories.iter().collect();
    shelves.sort_by_cached_key(|c| (c.order, c.name.to_lowercase()));
    for (place, c) in shelves.iter().enumerate() {
        let mut row = Message::default();
        row.bytes(1, &c.name);
        row.int(2, place as i64);
        let mut record = Message::default();
        record.bytes(2, row.0);
        size += record.0.len();
        out.write_all(&record.0).map_err(|_| SAVE)?;
    }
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
        for name in &m.categories {
            if let Some(place) = shelves.iter().position(|c| c.name == *name) {
                row.int(17, place as i64);
            }
        }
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
