//! Videos in pieces (HLS), to save them as one file: reads the lists, and joins the pieces so that the
//! result has one clock and an index, as if it had always been a file. Nothing here touches the network.

use serde_json::{Value, json};
use std::collections::{BTreeMap, HashSet};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use url::Url;

pub const LIVE: &str = "This is a live video: it cannot be saved.";
pub const LOCKED: &str = "This video is protected: it cannot be saved.";
const BROKEN: &str = "The list of this video is damaged.";
const UNLIKE: &str = "This video is made of pieces that cannot be joined.";
const MAX_PIECES: usize = 50_000;
const MAX_TABLE: u64 = 64 << 20;

/// Ticks a second of the clock used here, the one of broadcast video.
const CLOCK: f64 = 90_000.0;

#[derive(Clone, Debug, PartialEq)]
pub struct Key {
    pub url: String,
    pub iv: Option<[u8; 16]>,
}

/// Where some bytes are: the address and, when they are a part of it, first byte and length.
#[derive(Clone, Debug, PartialEq)]
pub struct Place {
    pub url: String,
    pub range: Option<(u64, u64)>,
    pub key: Option<Key>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Piece {
    pub at: Place,
    pub start: f64,
    pub secs: f64,
    pub number: u64,
    /// Its clock may start again here.
    pub cut: bool,
    /// What must come before it, as an index in `maps`.
    pub map: Option<usize>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Media {
    pub pieces: Vec<Piece>,
    pub maps: Vec<Place>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Variant {
    pub url: String,
    pub height: Option<u32>,
    pub rate: u64,
    pub codecs: String,
    pub audio: String,
    pub subtitles: String,
}

/// A voice or subtitles apart from the pictures.
#[derive(Clone, Debug, PartialEq)]
pub struct Track {
    pub audio: bool,
    pub group: String,
    pub lang: String,
    pub url: String,
}

#[derive(Debug, PartialEq)]
pub enum List {
    Master(Vec<Variant>, Vec<Track>),
    Media(Media),
}

/// Only the web, also for what a list or a redirect points to.
pub fn address(base: &str, to: &str) -> Result<String, String> {
    let u = Url::parse(base).and_then(|b| b.join(to.trim())).map_err(|_| BROKEN)?;
    if !matches!(u.scheme(), "http" | "https") || !u.has_host() {
        return Err("This video points outside the web: it was refused.".into());
    }
    Ok(u.into())
}

/// `KEY=value,OTHER="a, b"`.
pub(crate) fn attributes(s: &str) -> BTreeMap<String, String> {
    let mut out = BTreeMap::new();
    let mut rest = s;
    while let Some((k, after)) = rest.split_once('=') {
        let (v, next) = match after.strip_prefix('"') {
            Some(q) => {
                let (v, next) = q.split_once('"').unwrap_or((q, ""));
                (v, next.strip_prefix(',').unwrap_or(next))
            }
            None => after.split_once(',').unwrap_or((after, "")),
        };
        out.insert(k.trim().to_ascii_uppercase(), v.trim().to_string());
        rest = next;
    }
    out
}

fn vector(s: &str) -> Option<[u8; 16]> {
    let hex = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X"))?;
    if hex.is_empty() || hex.len() > 32 {
        return None;
    }
    u128::from_str_radix(hex, 16).ok().map(u128::to_be_bytes)
}

/// "length@from"; without the second part it goes on from the piece before.
fn range(s: &str, after: u64) -> Result<(u64, u64), String> {
    let (n, from) = match s.trim().split_once('@') {
        Some((n, o)) => (n, o.trim().parse().map_err(|_| BROKEN)?),
        None => (s.trim(), after),
    };
    let n: u64 = n.trim().parse().map_err(|_| BROKEN)?;
    if n == 0 || from.checked_add(n).is_none() {
        return Err(BROKEN.into());
    }
    Ok((from, n))
}

pub fn read(text: &str, base: &str) -> Result<List, String> {
    let mut lines = text.trim_start_matches('\u{feff}').lines().map(str::trim).filter(|l| !l.is_empty());
    if !lines.next().is_some_and(|l| l.starts_with("#EXTM3U")) {
        return Err(BROKEN.into());
    }
    let lines: Vec<&str> = lines.collect();
    if lines.iter().any(|l| l.starts_with("#EXT-X-STREAM-INF")) { master(&lines, base) } else { media(&lines, base).map(List::Media) }
}

fn master(lines: &[&str], base: &str) -> Result<List, String> {
    let (mut variants, mut tracks, mut next) = (Vec::new(), Vec::new(), None);
    let mut silent = Vec::new();
    for l in lines {
        if let Some(a) = l.strip_prefix("#EXT-X-STREAM-INF:") {
            next = Some(attributes(a));
        } else if let Some(a) = l.strip_prefix("#EXT-X-MEDIA:") {
            let a = attributes(a);
            let get = |k: &str| a.get(k).cloned().unwrap_or_default();
            let audio = get("TYPE") == "AUDIO";
            if (audio || get("TYPE") == "SUBTITLES") && !get("URI").is_empty() {
                let name = if get("NAME").is_empty() { get("LANGUAGE") } else { get("NAME") };
                tracks.push((get("DEFAULT") != "YES", Track { audio, group: get("GROUP-ID"), lang: name, url: address(base, &get("URI"))? }));
            }
        } else if !l.starts_with('#') {
            let Some(a) = next.take() else { continue };
            let get = |k: &str| a.get(k).cloned().unwrap_or_default();
            let codecs = get("CODECS").to_ascii_lowercase();
            let pictures = codecs.is_empty() || a.contains_key("RESOLUTION") || ["avc", "hvc", "hev", "av01", "vp0", "dvh"].iter().any(|c| codecs.contains(c));
            let v = Variant {
                url: address(base, l)?,
                height: get("RESOLUTION").to_ascii_lowercase().split_once('x').and_then(|(_, h)| h.parse().ok()),
                rate: get("BANDWIDTH").parse().unwrap_or(0),
                codecs: codecs.clone(),
                audio: get("AUDIO"),
                subtitles: get("SUBTITLES"),
            };
            if pictures { variants.push(v) } else { silent.push(v) }
        }
    }
    if variants.is_empty() {
        variants = silent;
    }
    if variants.is_empty() {
        return Err(BROKEN.into());
    }
    tracks.sort_by_key(|(other, _)| *other);
    Ok(List::Master(variants, tracks.into_iter().map(|t| t.1).collect()))
}

fn media(lines: &[&str], base: &str) -> Result<Media, String> {
    let mut m = Media::default();
    let (mut key, mut map, mut secs, mut part, mut cut) = (None::<Key>, None, None, None, false);
    let (mut number, mut start, mut ended, mut end_of) = (0u64, 0.0, false, (String::new(), 0u64));
    for l in lines {
        let (tag, value) = l.split_once(':').unwrap_or((l, ""));
        match tag {
            "#EXTINF" => {
                let s: f64 = value.split(',').next().unwrap_or("").trim().parse().unwrap_or(0.0);
                secs = Some(if s.is_finite() { s.clamp(0.0, 86_400.0) } else { 0.0 });
            }
            "#EXT-X-BYTERANGE" => part = Some(value),
            "#EXT-X-MEDIA-SEQUENCE" => number = value.trim().parse().unwrap_or(0),
            "#EXT-X-DISCONTINUITY" => cut = true,
            "#EXT-X-ENDLIST" => ended = true,
            "#EXT-X-PLAYLIST-TYPE" if value.trim() == "VOD" => ended = true,
            "#EXT-X-KEY" => {
                let a = attributes(value);
                let get = |k: &str| a.get(k).map(String::as_str).unwrap_or_default();
                key = match get("METHOD") {
                    "NONE" => None,
                    "AES-128" if matches!(get("KEYFORMAT"), "" | "identity") => {
                        let iv = match get("IV") {
                            "" => None,
                            v => Some(vector(v).ok_or(BROKEN)?),
                        };
                        Some(Key { url: address(base, get("URI"))?, iv })
                    }
                    _ => return Err(LOCKED.into()),
                };
            }
            "#EXT-X-MAP" => {
                let a = attributes(value);
                let at = a.get("BYTERANGE").map(|r| range(r, 0)).transpose()?;
                let url = address(base, a.get("URI").ok_or(BROKEN)?)?;
                // Encrypted only when it can be told how: the number of a piece is not its own.
                let p = Place { url, range: at, key: key.clone().filter(|k| k.iv.is_some()) };
                map = Some(m.maps.iter().position(|o| *o == p).unwrap_or_else(|| {
                    m.maps.push(p);
                    m.maps.len() - 1
                }));
            }
            _ if l.starts_with('#') => {}
            _ => {
                let url = address(base, l)?;
                let range = part.take().map(|r| range(r, if end_of.0 == url { end_of.1 } else { 0 })).transpose()?;
                if let Some((from, n)) = range {
                    end_of = (url.clone(), from + n);
                }
                let s = secs.take().unwrap_or(0.0);
                m.pieces.push(Piece { at: Place { url, range, key: key.clone() }, start, secs: s, number, cut: std::mem::take(&mut cut), map });
                if m.pieces.len() > MAX_PIECES {
                    return Err("The list of this video is too long.".into());
                }
                start += s;
                number = number.checked_add(1).ok_or(BROKEN)?;
            }
        }
    }
    if !ended {
        return Err(LIVE.into());
    }
    if m.pieces.is_empty() {
        return Err(BROKEN.into());
    }
    Ok(m)
}

impl Media {
    /// The same video has the same one, whatever its addresses are today. `of` is the quality it was
    /// chosen as: another one may well have the same pieces.
    pub fn print(&self, of: Option<&Variant>) -> String {
        let mut s = of.map_or(String::new(), |v| format!("{:?} {} {};", v.height, v.rate, v.codecs));
        for m in &self.maps {
            s += &format!("{:?} {};", m.range, m.key.is_some());
        }
        for p in &self.pieces {
            s += &format!("{} {:.3} {} {:?} {:?} {};", p.number, p.secs, p.cut, p.at.range, p.map, p.at.key.is_some());
        }
        crate::paths::short_hash(&s)
    }
}

/// Something that can be chosen by quality.
#[derive(Clone, Copy, Debug, Default)]
pub struct Choice {
    pub height: Option<u32>,
    pub rate: u64,
    /// The one the source would open.
    pub preferred: bool,
    /// A list with several qualities inside: chosen again later.
    pub several: bool,
}

/// Which one to save. `wanted` is a height, or nothing for the best.
pub fn choose(all: &[Choice], wanted: Option<u32>) -> usize {
    let best = |of: &mut dyn Iterator<Item = (usize, &Choice)>| of.max_by_key(|(i, c)| (c.height.unwrap_or(0), c.preferred, c.rate, usize::MAX - i)).map(|(i, _)| i);
    let first = |f: &dyn Fn(&Choice) -> bool| all.iter().position(f);
    let Some(h) = wanted else {
        return first(&|c| c.preferred).or_else(|| first(&|c| c.several)).or_else(|| best(&mut all.iter().enumerate())).unwrap_or(0);
    };
    best(&mut all.iter().enumerate().filter(|(_, c)| c.height == Some(h)))
        .or_else(|| first(&|c| c.height.is_none() && c.preferred))
        .or_else(|| first(&|c| c.height.is_none()))
        .or_else(|| best(&mut all.iter().enumerate().filter(|(_, c)| c.height.is_some_and(|v| v < h))))
        .or_else(|| all.iter().enumerate().min_by_key(|(i, c)| (c.height, *i)).map(|(i, _)| i))
        .unwrap_or(0)
}

/// The height written in a title: "1920x1080", "1080p", "FHD 1080".
pub fn height(title: &str) -> Option<u32> {
    let t = title.to_ascii_lowercase();
    let words: Vec<&str> = t.split(|c: char| !c.is_ascii_alphanumeric()).filter(|w| !w.is_empty()).collect();
    let number = |s: &str| s.parse::<u32>().ok().filter(|n| (100..=9999).contains(n));
    let after = |w: &&str| w.split_once('x').and_then(|(a, b)| number(a).and(number(b)));
    let lines = |w: &&str| w.split_once('p').filter(|(_, r)| r.chars().all(|c| c.is_ascii_digit())).and_then(|(n, _)| number(n));
    let usual = |w: &&str| number(w).filter(|n| [4320, 2160, 1440, 1080, 720, 576, 540, 480, 360, 240, 144].contains(n));
    words.iter().find_map(after).or_else(|| words.iter().find_map(lines)).or_else(|| words.iter().find_map(usual))
}

// What the pieces are made of

/// What a file is, from its first bytes: only these are saved, and only as what they are.
pub fn container(head: &[u8]) -> Option<&'static str> {
    let is = |at: usize, s: &[u8]| head.get(at..at + s.len()) == Some(s);
    if [b"ftyp", b"styp", b"moov", b"moof", b"mdat", b"free", b"skip", b"wide"].iter().any(|b| is(4, *b)) {
        Some("mp4")
    } else if is(0, &[0x1A, 0x45, 0xDF, 0xA3]) {
        Some("mkv")
    } else if is(0, b"FLV\x01") {
        Some("flv")
    } else if is(0, b"RIFF") && is(8, b"AVI ") {
        Some("avi")
    } else if packets(head) == Some(0) {
        Some("ts")
    } else {
        None
    }
}

const PACKET: usize = 188;

/// Where the packets of a broadcast stream begin: some sites put a small picture before them.
pub(crate) fn packets(d: &[u8]) -> Option<usize> {
    let far = d.len().min(1 << 20);
    (0..far).find(|i| d[*i] == 0x47 && (1..5).all(|k| d.get(i + k * PACKET).is_none_or(|b| *b == 0x47)) && d.len() - i >= PACKET)
}

fn be(d: &[u8], at: usize, n: usize) -> Option<u64> {
    Some(d.get(at..at + n)?.iter().fold(0, |v, b| v << 8 | *b as u64))
}

/// Whether a whole file has pictures in it (or sound, for a voice). A look at its table, not a proof:
/// it tells a video from something short that only begins like one.
pub fn has_tracks(file: &Path, kind: &str, pictures: bool) -> std::io::Result<bool> {
    let mut f = File::open(file)?;
    let end = f.metadata()?.len();
    let mut at = 0;
    match kind {
        "mp4" => {
            while at < end {
                let mut h = Vec::new();
                f.seek(SeekFrom::Start(at))?;
                (&f).take(16).read_to_end(&mut h)?;
                let n = match be(&h, 0, 4) {
                    Some(0) => end - at,
                    Some(1) => be(&h, 8, 8).unwrap_or(0),
                    n => n.unwrap_or(0),
                };
                if n < 8 {
                    return Ok(false);
                }
                if h.get(4..8) == Some(b"moov") {
                    let mut moov = Vec::new();
                    f.seek(SeekFrom::Start(at))?;
                    (&f).take(n.min(MAX_TABLE)).read_to_end(&mut moov)?;
                    let wanted: &[u8] = if pictures { b"vide" } else { b"soun" };
                    return Ok(inside(&moov, &[b"moov", b"trak", b"mdia", b"hdlr"], 0, moov.len()).iter().any(|(a, _)| moov.get(a + 8..a + 12) == Some(wanted)));
                }
                at = at.saturating_add(n);
            }
            Ok(false)
        }
        "mkv" => {
            while at < end {
                let mut h = Vec::new();
                f.seek(SeekFrom::Start(at))?;
                (&f).take(12).read_to_end(&mut h)?;
                // Two numbers whose length is in their first bits: what it is, and how long.
                let long = |i: usize| h.get(i).map_or(9, |b| b.leading_zeros() as usize + 1);
                let id = long(0);
                let n = long(id);
                let (Some(kind), Some(size)) = (be(&h, 0, id), be(&h, id, n).filter(|_| n <= 8)) else { return Ok(false) };
                let all = (1u64 << (7 * n)) - 1;
                let size = size & all;
                at += (id + n) as u64;
                match kind {
                    0x1654_AE6B => return Ok(size > 0),
                    0x1853_8067 => {}
                    // As long as it takes: nothing can be found after it.
                    _ if size == all => return Ok(false),
                    _ => at = at.saturating_add(size),
                }
            }
            Ok(false)
        }
        _ => Ok(true),
    }
}

/// Boxes of an MP4: kind, where it starts, where its content starts, where it ends.
fn boxes(d: &[u8], from: usize, to: usize) -> Vec<([u8; 4], usize, usize, usize)> {
    let (mut out, mut at) = (Vec::new(), from);
    while at + 8 <= to {
        let (Some(n), Ok(kind)) = (be(d, at, 4), <[u8; 4]>::try_from(&d[at + 4..at + 8])) else { break };
        let (head, n) = match n {
            0 => (8, to - at),
            1 => (16, be(d, at + 8, 8).unwrap_or(0) as usize),
            n => (8, n as usize),
        };
        if n < head || n > to - at {
            break;
        }
        out.push((kind, at, at + head, at + n));
        at += n;
    }
    out
}

fn inside(d: &[u8], path: &[&[u8; 4]], from: usize, to: usize) -> Vec<(usize, usize)> {
    let Some((first, rest)) = path.split_first() else { return vec![(from, to)] };
    boxes(d, from, to).into_iter().filter(|b| b.0 == **first).flat_map(|b| inside(d, rest, b.2, b.3)).collect()
}

/// Joins pieces that arrive in order. What it knows goes in the journal, so it can go on after a restart.
#[derive(Clone, Debug, Default)]
pub struct Joiner {
    kind: String,
    /// The clock of the first piece, and what is added to that of the last one.
    base: Option<i64>,
    pub shift: i64,
    /// Tracks of an MP4 with the ticks of their clocks; the one the index is about.
    tracks: BTreeMap<u32, u32>,
    main: u32,
    /// Bytes before the index, and how many entries it has room for.
    before: usize,
    room: usize,
}

impl Joiner {
    /// From the first piece and what must come before it; also what to write at the start of the file.
    pub fn new(map: Option<&[u8]>, first: &[u8], pieces: usize) -> Result<(Joiner, Vec<u8>), String> {
        let mut j = Joiner::default();
        if let Some(map) = map.or_else(|| (container(first) == Some("mp4")).then_some(first)) {
            let own;
            let map = match boxes(map, 0, map.len()).iter().find(|b| &b.0 == b"moof") {
                Some(b) => {
                    own = map[..b.1].to_vec();
                    &own[..]
                }
                None => map,
            };
            j.kind = "mp4".into();
            j.read_tracks(map)?;
            let mut head = map.to_vec();
            blank(&mut head, &[b"sidx", b"styp"]);
            (j.before, j.room) = (head.len(), pieces);
            // Room for the index, written at the end.
            let n = 40 + 12 * pieces;
            head.extend((n as u32).to_be_bytes());
            head.extend(b"free");
            head.resize(j.before + n, 0);
            return Ok((j, head));
        }
        j.kind = if packets(first).is_some() {
            "ts"
        } else if adts(first).is_some() {
            "aac"
        } else {
            return Err(UNLIKE.into());
        }
        .into();
        Ok((j, Vec::new()))
    }

    pub fn save(&self) -> Value {
        json!({ "kind": self.kind, "base": self.base, "tracks": self.tracks.iter().collect::<Vec<_>>(), "main": self.main, "before": self.before, "room": self.room })
    }

    pub fn load(v: &Value, shift: i64) -> Option<Joiner> {
        let tracks = v["tracks"].as_array()?.iter().filter_map(|t| Some((t[0].as_u64()? as u32, t[1].as_u64()? as u32))).collect();
        let n = |k: &str| v[k].as_u64().map(|n| n as usize);
        Some(Joiner { kind: v["kind"].as_str()?.into(), base: v["base"].as_i64(), shift, tracks, main: n("main")? as u32, before: n("before")?, room: n("room")? })
    }

    /// From the clock of the last piece to the time in the joined video.
    pub fn offset(&self) -> i64 {
        self.shift - self.base.unwrap_or(0)
    }

    pub fn extension(&self) -> &'static str {
        if self.kind == "mp4" { "mp4" } else { "ts" }
    }

    fn read_tracks(&mut self, d: &[u8]) -> Result<(), String> {
        for (from, to) in inside(d, &[b"moov", b"trak"], 0, d.len()) {
            let version = |at: usize| d.get(at).is_some_and(|v| *v == 1);
            let id = inside(d, &[b"tkhd"], from, to).first().and_then(|(a, _)| be(d, a + if version(*a) { 20 } else { 12 }, 4));
            let ticks = inside(d, &[b"mdia", b"mdhd"], from, to).first().and_then(|(a, _)| be(d, a + if version(*a) { 20 } else { 12 }, 4));
            let kind = inside(d, &[b"mdia", b"hdlr"], from, to).first().and_then(|(a, _)| d.get(a + 8..a + 12).map(<[u8]>::to_vec));
            let (Some(id), Some(ticks)) = (id, ticks.filter(|t| *t > 0)) else { return Err(UNLIKE.into()) };
            for (a, b) in inside(d, &[b"mdia", b"minf", b"stbl", b"stsd"], from, to) {
                if boxes(d, a + 8, b).iter().any(|b| matches!(&b.0, b"encv" | b"enca")) {
                    return Err(LOCKED.into());
                }
            }
            if self.main == 0 || kind.as_deref() == Some(b"vide") {
                self.main = id as u32;
            }
            self.tracks.insert(id as u32, ticks as u32);
        }
        if self.tracks.is_empty() { Err(UNLIKE.into()) } else { Ok(()) }
    }

    /// The bytes to add to the file for the next piece, with its clock put right.
    pub fn add(&mut self, mut d: Vec<u8>, start: f64, cut: bool) -> Result<Vec<u8>, String> {
        let due = (start * CLOCK) as i64;
        match self.kind.as_str() {
            "mp4" => {
                blank(&mut d, &[b"sidx", b"ssix", b"styp", b"ftyp", b"moov"]);
                let times = self.times(&d);
                let first = times.iter().map(|t| t.2).min().ok_or(UNLIKE)?;
                self.settle(first, due, cut);
                for (at, long, _, ticks) in times {
                    let n = if long { 8 } else { 4 };
                    let new = be(&d, at, n).unwrap_or(0) as i128 + (self.shift as i128 * ticks as i128) / CLOCK as i128;
                    if new < 0 || (!long && new > u32::MAX as i128) {
                        return Err(UNLIKE.into());
                    }
                    d[at..at + n].copy_from_slice(&(new as u64).to_be_bytes()[8 - n..]);
                }
                Ok(d)
            }
            "aac" => {
                let (at, clock) = adts(&d).ok_or(UNLIKE)?;
                let first = clock.unwrap_or(due);
                self.settle(first, due, cut && clock.is_some());
                wrap(&d[at..], first + self.shift).ok_or(UNLIKE.into())
            }
            _ => {
                d.drain(..packets(&d).ok_or(UNLIKE)?);
                d.truncate(d.len() / PACKET * PACKET);
                if let Some(first) = clocks(&mut d, 0) {
                    self.settle(first, due, cut);
                    if self.shift != 0 {
                        clocks(&mut d, self.shift);
                    }
                }
                Ok(d)
            }
        }
    }

    /// After a cut the clock is set to where the list says the piece belongs.
    fn settle(&mut self, first: i64, due: i64, cut: bool) {
        let base = *self.base.get_or_insert(first - due);
        if cut {
            let off = base + due - first;
            // Some lists announce cuts where the clock goes on: left alone.
            self.shift = if off.abs() < CLOCK as i64 / 2 { 0 } else { off };
        }
    }

    /// The clocks of each part of an MP4 piece: place, whether 8 bytes long, value here, ticks a second.
    fn times(&self, d: &[u8]) -> Vec<(usize, bool, i64, u32)> {
        let mut out = Vec::new();
        for (from, to) in inside(d, &[b"moof", b"traf"], 0, d.len()) {
            let id = inside(d, &[b"tfhd"], from, to).first().and_then(|(a, _)| be(d, a + 4, 4)).unwrap_or(0) as u32;
            let (Some(ticks), Some((a, _))) = (self.tracks.get(&id), inside(d, &[b"tfdt"], from, to).first().copied()) else { continue };
            let long = d.get(a).is_some_and(|v| *v == 1);
            if let Some(t) = be(d, a + 4, if long { 8 } else { 4 }) {
                out.push((a + 4, long, (t as f64 / *ticks as f64 * CLOCK) as i64, *ticks));
            }
        }
        out
    }

    /// The index of an MP4, and where it goes: without it the engine would not know how long the video is.
    pub fn index(&self, sizes: &[u64], secs: &[f64]) -> Option<(u64, Vec<u8>)> {
        if self.kind != "mp4" || sizes.len() != self.room || sizes.len() > u16::MAX as usize || sizes.iter().any(|s| *s >= 1 << 31) {
            return None;
        }
        let ticks = *self.tracks.get(&self.main)?;
        let mut b = Vec::with_capacity(40 + 12 * sizes.len());
        b.extend((40 + 12 * sizes.len() as u32).to_be_bytes());
        b.extend(b"sidx\x01\0\0\0");
        b.extend(self.main.to_be_bytes());
        b.extend(ticks.to_be_bytes());
        b.extend(((self.base.unwrap_or(0).max(0) as f64 / CLOCK * ticks as f64) as u64).to_be_bytes());
        b.extend(0u64.to_be_bytes());
        b.extend((sizes.len() as u32).to_be_bytes());
        for (size, secs) in sizes.iter().zip(secs) {
            b.extend((*size as u32).to_be_bytes());
            b.extend(((secs * ticks as f64) as u32).to_be_bytes());
            b.extend([0x90, 0, 0, 0]);
        }
        Some((self.before as u64, b))
    }
}

/// Boxes that are wrong in a joined file become empty space.
fn blank(d: &mut [u8], kinds: &[&[u8; 4]]) {
    for (kind, at, ..) in boxes(d, 0, d.len()) {
        if kinds.contains(&&kind) {
            d[at + 4..at + 8].copy_from_slice(b"free");
        }
    }
}

const ROUND: i64 = 1 << 33;

pub(crate) fn stamp(b: &[u8]) -> i64 {
    ((b[0] as i64 >> 1) & 7) << 30 | (b[1] as i64) << 22 | (b[2] as i64 >> 1) << 15 | (b[3] as i64) << 7 | b[4] as i64 >> 1
}

fn set_stamp(b: &mut [u8], t: i64) {
    let t = t.rem_euclid(ROUND);
    b[0] = b[0] & 0xF1 | ((t >> 30) as u8 & 7) << 1;
    b[1] = (t >> 22) as u8;
    b[2] = (t >> 15 << 1) as u8 | 1;
    b[3] = (t >> 7) as u8;
    b[4] = (t << 1) as u8 | 1;
}

/// Moves every clock of a broadcast stream and returns the earliest one found at the start of its tracks.
fn clocks(d: &mut [u8], shift: i64) -> Option<i64> {
    let mut first = BTreeMap::new();
    for p in d.chunks_exact_mut(PACKET) {
        let (starts, extra, id) = (p[1] & 0x40 != 0, p[3] & 0x20 != 0, (p[1] as u16 & 0x1F) << 8 | p[2] as u16);
        let mut at = 4;
        if extra {
            let n = p[4] as usize;
            if n >= 7 && p[5] & 0x10 != 0 && shift != 0 {
                let t = (be(p, 6, 4).unwrap_or(0) as i64) << 1 | p[10] as i64 >> 7;
                let t = (t + shift).rem_euclid(ROUND);
                p[6..10].copy_from_slice(&((t >> 1) as u32).to_be_bytes());
                p[10] = p[10] & 0x7F | (t as u8 & 1) << 7;
            }
            at += 1 + n;
        }
        if !starts || p[3] & 0x10 == 0 || at + 19 > PACKET || p[at..at + 3] != [0, 0, 1] || !(0xBD..=0xEF).contains(&p[at + 3]) || p[at + 6] & 0xC0 != 0x80 {
            continue;
        }
        let flags = p[at + 7] >> 6;
        if flags & 2 != 0 {
            let t = stamp(&p[at + 9..]);
            first.entry(id).or_insert(t);
            set_stamp(&mut p[at + 9..], t + shift);
        }
        if flags == 3 {
            let t = stamp(&p[at + 14..]);
            set_stamp(&mut p[at + 14..], t + shift);
        }
    }
    first.into_values().min()
}

// Sound alone, as AAC frames one after the other: it has no clock, so it is put in a stream that has one.

const RATES: [u32; 13] = [96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350];

/// Where the frames begin, after a possible tag, and the clock written in it.
pub(crate) fn adts(d: &[u8]) -> Option<(usize, Option<i64>)> {
    let (mut at, mut clock) = (0, None);
    while d.get(at..at + 3) == Some(b"ID3") {
        let n = d.get(at + 6..at + 10)?.iter().fold(0usize, |v, b| v << 7 | (*b & 0x7F) as usize);
        let tag = d.get(at..at + 10 + n)?;
        let name = b"com.apple.streaming.transportStreamTimestamp\0";
        if let Some(i) = tag.windows(name.len()).position(|w| w == name) {
            clock = be(tag, i + name.len(), 8).map(|t| (t % ROUND as u64) as i64);
        }
        at += 10 + n;
    }
    frame(&d[at..]).map(|_| (at, clock))
}

/// Length and ticks of the frame at the start.
fn frame(d: &[u8]) -> Option<(usize, u32)> {
    if d.len() < 7 || d[0] != 0xFF || d[1] & 0xF6 != 0xF0 {
        return None;
    }
    let n = (d[3] as usize & 3) << 11 | (d[4] as usize) << 3 | d[5] as usize >> 5;
    (n >= 7 && n <= d.len()).then_some((n, *RATES.get(d[2] as usize >> 2 & 15)?))
}

pub(crate) fn checksum(d: &[u8]) -> [u8; 4] {
    d.iter().fold(!0u32, |c, b| (0..8).fold(c ^ (*b as u32) << 24, |c, _| if c >> 31 != 0 { c << 1 ^ 0x04C1_1DB7 } else { c << 1 })).to_be_bytes()
}

fn wrap(d: &[u8], start: i64) -> Option<Vec<u8>> {
    packetize(d, start, usize::MAX)
}

pub(crate) fn packetize(mut d: &[u8], start: i64, limit: usize) -> Option<Vec<u8>> {
    const SOUND: u16 = 0x101;
    let mut out = Vec::with_capacity(d.len() + d.len() / 8 + 376);
    // Two tables: which program there is, and that it is one track of AAC.
    let tables: [(u16, &[u8]); 2] = [
        (0, &[0x00, 0xB0, 0x0D, 0, 1, 0xC1, 0, 0, 0, 1, 0xF0, 0x00]),
        (0x1000, &[0x02, 0xB0, 0x12, 0, 1, 0xC1, 0, 0, 0xE1, 0x01, 0xF0, 0, 0x0F, 0xE1, 0x01, 0xF0, 0]),
    ];
    for (id, t) in tables {
        let from = out.len();
        out.extend([0x47, 0x40 | (id >> 8) as u8, id as u8, 0x10, 0]);
        out.extend(t);
        out.extend(checksum(t));
        out.resize(from + PACKET, 0xFF);
    }
    let (mut samples, mut count) = (0u64, 0u8);
    while let Some((_, rate)) = frame(d) {
        // A few frames together: one a packet would nearly double the size.
        let (mut n, mut frames) = (0, 0);
        while let Some((k, _)) = frame(&d[n..]).filter(|_| n < 2400 && frames < limit as u64) {
            n += k;
            frames += 1;
        }
        let t = start + (samples as f64 / rate as f64 * CLOCK).round() as i64;
        samples += 1024 * frames;
        let mut pes = vec![0, 0, 1, 0xC0];
        pes.extend(((n + 8) as u16).to_be_bytes());
        pes.extend([0x80, 0x80, 5, 0x21, 0, 0, 0, 0]);
        set_stamp(&mut pes[9..], t);
        pes.extend(&d[..n]);
        let mut rest = &pes[..];
        let mut first = true;
        while !rest.is_empty() {
            let mut extra: Vec<u8> = Vec::new();
            if first {
                let t = t.rem_euclid(ROUND);
                extra.push(0x10);
                extra.extend(((t >> 1) as u32).to_be_bytes());
                extra.extend([(t as u8 & 1) << 7 | 0x7E, 0]);
            }
            let mut head = if extra.is_empty() { 0 } else { extra.len() + 1 };
            let free = PACKET - 4 - head;
            if rest.len() < free {
                // The last packet is filled before the content, never after.
                let fill = free - rest.len();
                if head == 0 && fill > 1 {
                    extra.push(0);
                }
                let taken = if head == 0 { extra.len() + 1 } else { 0 };
                extra.resize(extra.len() + fill - taken.min(fill), 0xFF);
                head += fill;
            }
            out.extend([0x47, (first as u8) << 6 | (SOUND >> 8) as u8, SOUND as u8, if head > 0 { 0x30 } else { 0x10 } | count]);
            if head > 0 {
                out.push(extra.len() as u8);
                out.extend(&extra);
            }
            let k = (PACKET - 4 - head).min(rest.len());
            out.extend(&rest[..k]);
            rest = &rest[k..];
            count = (count + 1) & 15;
            first = false;
        }
        d = &d[n..];
    }
    (samples > 0).then_some(out)
}

// Subtitles

/// Which kind of subtitles a text is, from how it starts. Anything else could be a list the engine follows.
pub fn subtitles(text: &str) -> Option<&'static str> {
    let t = text.trim_start_matches('\u{feff}').trim_start();
    let first = t.lines().next()?.trim();
    if first.starts_with("WEBVTT") {
        Some("vtt")
    } else if first.eq_ignore_ascii_case("[Script Info]") {
        Some("ass")
    } else if t.contains("-->") && (first.contains("-->") && first.starts_with(|c: char| c.is_ascii_digit()) || first.chars().all(|c| c.is_ascii_digit())) {
        Some("srt")
    } else {
        None
    }
}

/// "01:02:03.456", also without hours, in ticks.
fn ticks(time: &str) -> Option<i64> {
    let (clock, ms) = time.trim().split_once('.')?;
    let ms: i64 = ms.get(..3)?.parse().ok()?;
    let secs = clock.split(':').try_fold(0i64, |t, n| t.checked_mul(60)?.checked_add(n.parse::<u32>().ok()? as i64))?;
    Some((secs.checked_mul(1000)?.checked_add(ms)?).checked_mul(CLOCK as i64 / 1000)?)
}

/// "X-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000": the clock of the video when that of the text says zero.
fn text_clock(piece: &str) -> Option<i64> {
    let l = piece.lines().take_while(|l| !l.is_empty()).find_map(|l| l.strip_prefix("X-TIMESTAMP-MAP="))?;
    let get = |k: &str| l.split(',').find_map(|p| p.trim().strip_prefix(k));
    get("MPEGTS:")?.trim().parse::<i64>().ok()?.checked_sub(ticks(get("LOCAL:")?)?)
}

/// The line with the times of a text, moved by some ticks. Nothing left when it all falls before the start.
fn moved(line: &str, by: i64) -> Option<String> {
    let (from, rest) = line.split_once("-->")?;
    let (to, more) = rest.trim_start().split_once([' ', '\t']).unwrap_or((rest.trim(), ""));
    let show = |t: i64| {
        let ms = t.max(0) / (CLOCK as i64 / 1000);
        format!("{:02}:{:02}:{:02}.{:03}", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    };
    let (from, to) = (ticks(from)?.saturating_add(by), ticks(to)?.saturating_add(by));
    let line = format!("{} --> {} {more}", show(from), show(to));
    Some(if to > 0 { line.trim_end().into() } else { String::new() })
}

/// Pieces of WebVTT, each with where it belongs, as one text. A line across two pieces is in both, and
/// is kept once. `clocks` tells, from each moment on, what brings the clock of the video to its time;
/// without it the first piece is taken as the start.
pub fn join_texts(parts: &[(f64, String)], clocks: &[(f64, i64)]) -> Option<String> {
    let (mut out, mut seen) = (String::from("WEBVTT\n"), HashSet::new());
    let mut first = None;
    for (start, p) in parts {
        if subtitles(p) != Some("vtt") {
            return None;
        }
        let p = p.replace("\r\n", "\n").replace('\r', "\n");
        let by = text_clock(&p).map(|zero| {
            let first = *first.get_or_insert(-zero);
            let known = clocks.iter().rev().find(|c| c.0 <= start + 0.01).or(clocks.first());
            // The clock of the video starts again after 26 hours: the turn nearest to the piece is the right one.
            let by = zero + known.map_or(first, |c| c.1);
            let far = by as f64 - start * CLOCK;
            by - (far / ROUND as f64).round() as i64 * ROUND
        });
        for b in p.split("\n\n").skip(1) {
            let b = b.trim_matches('\n');
            let line = b.lines().find(|l| l.contains("-->"));
            let new = by.zip(line).and_then(|(by, l)| Some((l, moved(l, by)?)));
            if new.as_ref().is_some_and(|n| n.1.is_empty()) {
                continue;
            }
            let b = &*new.map_or(b.to_string(), |(l, new)| b.replacen(l, &new, 1));
            // Not from the number that some put before the time: it starts again in each piece.
            let same = b.find("-->").and_then(|i| b[..i].rfind('\n')).map_or(b, |i| &b[i + 1..]);
            if !b.is_empty() && seen.insert(same.to_string()) {
                out += "\n";
                out += b;
                out += "\n";
            }
        }
    }
    Some(out)
}

#[cfg(test)]
#[path = "hls_tests.rs"]
pub mod tests;
