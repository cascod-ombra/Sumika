use super::{
    mixer::{self, AUDIO, Mixer, Span},
    *,
};
use crate::{
    hls::{self, List, Media, Piece, Place, Variant},
    save::{self, Web},
};
use serde_json::json;
use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::Arc;

pub(super) const FORMAT: &str = "This video format cannot play on the TV.";
pub(super) const FETCH: &str = "The video server did not send the video.";
/// The same address may work again.
pub(super) const AGAIN: &str = "The video site is not answering.";

pub(super) fn failure(e: save::Oops) -> &'static str {
    if e.lasting() { FETCH } else { AGAIN }
}

const TEXT: &str = "The TV cannot show these subtitles.";
const LIMIT: usize = 8 << 20;
/// The largest piece: far more than ten seconds of the best pictures.
pub(super) const PIECE: usize = 32 << 20;
pub(super) const HLS: &str = "application/vnd.apple.mpegurl";

#[derive(Clone)]
pub(super) enum Source {
    Local(PathBuf),
    /// From a byte of a file on.
    Cut(PathBuf, u64),
    Web(String),
    /// A piece with a small picture before it, to take away.
    Hidden(String),
    Bytes(Vec<u8>),
    Stream,
}
pub(super) struct Item {
    pub source: Source,
    pub mime: &'static str,
    pub size: Option<u64>,
}
#[derive(Default)]
pub(super) struct Files(pub HashMap<String, Item>);
impl Files {
    fn add(&mut self, id: &str, source: Source, mime: &'static str, size: Option<u64>) {
        self.0.insert(id.into(), Item { source, mime, size });
    }
    fn list(&mut self, id: &str, text: String) {
        self.add(id, Source::Bytes(text.as_bytes().to_vec()), HLS, Some(text.len() as u64))
    }
    fn opaque(&mut self, source: Source, mime: &'static str, size: Option<u64>) -> String {
        let id = format!("p{}", self.0.len());
        self.add(&id, source, mime, size);
        id
    }
    // Build a closed list from known tags. Unknown tags cannot introduce more URLs.
    fn rewrite(&mut self, m: &Media, audio: bool, hidden: bool, file: Option<&Path>) -> Result<String> {
        let target = m.pieces.iter().map(|p| p.secs.ceil() as u32).max().unwrap_or(1).max(1);
        let mut out = format!("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:{target}\n#EXT-X-MEDIA-SEQUENCE:{}\n#EXT-X-PLAYLIST-TYPE:VOD\n", m.pieces[0].number);
        let mut map = None;
        let mut key = None;
        for p in &m.pieces {
            if p.cut {
                out += "#EXT-X-DISCONTINUITY\n"
            }
            let init = p.map.filter(|_| p.map != map).map(|i| &m.maps[i]);
            map = p.map;
            for at in init.into_iter().chain([&p.at]) {
                if at.key.as_ref() != key {
                    key = at.key.as_ref();
                    if let Some(k) = key {
                        let id = self.opaque(Source::Web(k.url.clone()), "application/octet-stream", None);
                        out += &format!("#EXT-X-KEY:METHOD=AES-128,URI=\"{id}\"");
                        if let Some(iv) = k.iv {
                            out += &format!(",IV=0x{:032x}", u128::from_be_bytes(iv))
                        }
                        out.push('\n')
                    } else {
                        out += "#EXT-X-KEY:METHOD=NONE\n"
                    }
                }
                let mime = if map.is_some() {
                    if audio { "audio/mp4" } else { "video/mp4" }
                } else if audio && bare(at) {
                    "audio/aac"
                } else {
                    "video/mp2t"
                };
                // A piece of a saved file is a file of its own here.
                let mut range = at.range;
                let id = match (file, range) {
                    (Some(f), Some((from, n))) => {
                        range = None;
                        self.opaque(Source::Cut(f.into(), from), mime, Some(n))
                    }
                    _ if hidden && map.is_none() && at.key.is_none() && range.is_none() => self.opaque(Source::Hidden(at.url.clone()), mime, None),
                    _ => self.opaque(Source::Web(at.url.clone()), mime, None),
                };
                if std::ptr::eq(at, &p.at) {
                    out += &format!("#EXTINF:{:.6},\n", p.secs);
                    if let Some((from, n)) = range {
                        out += &format!("#EXT-X-BYTERANGE:{n}@{from}\n")
                    }
                    out += &id;
                } else {
                    out += &format!("#EXT-X-MAP:URI=\"{id}\"");
                    if let Some((from, n)) = range {
                        out += &format!(",BYTERANGE=\"{n}@{from}\"")
                    }
                }
                out.push('\n');
            }
            if out.len() > LIMIT {
                return Err(FORMAT);
            }
        }
        Ok(out + "#EXT-X-ENDLIST\n")
    }
}

pub(super) struct Parts {
    pub video: Media,
    pub audio: Media,
    pub local: Option<(PathBuf, PathBuf)>,
    pub keys: Keys,
}
/// Most lists have one key for all their pieces.
pub(super) type Keys = Mutex<HashMap<String, [u8; 16]>>;

fn bare(at: &Place) -> bool {
    at.url.split('?').next().is_some_and(|s| s.ends_with(".aac"))
}
/// Without what some sites put before the pictures.
fn uncovered(mut data: Vec<u8>) -> Result<Vec<u8>> {
    data.drain(..hls::packets(&data).ok_or(FORMAT)?);
    Ok(data)
}
pub(super) fn uncover(web: &Web, url: &str) -> Result<Vec<u8>> {
    uncovered(web.whole(url, None, PIECE).map_err(failure)?.1)
}
impl Parts {
    pub fn read(&self, web: &Web, audio: bool, i: usize) -> Result<Vec<u8>> {
        let p = &if audio { &self.audio } else { &self.video }.pieces[i];
        let data = if let Some((v, a)) = &self.local {
            let (start, n) = p.at.range.ok_or(FORMAT)?;
            let mut f = File::open(if audio { a } else { v }).map_err(|_| FETCH)?;
            f.seek(SeekFrom::Start(start)).map_err(|_| FETCH)?;
            if n > PIECE as u64 {
                return Err(FORMAT);
            }
            let mut b = vec![0; n as usize];
            f.read_exact(&mut b).map_err(|_| FETCH)?;
            b
        } else {
            fetch(web, p, PIECE, &self.keys)?
        };
        if audio { Ok(data) } else { uncovered(data) }
    }
    pub fn spans(&self, audio: bool) -> Vec<Span> {
        let mut section = 0;
        (if audio { &self.audio } else { &self.video })
            .pieces
            .iter()
            .map(|p| {
                section += p.cut as usize;
                Span { start: p.start, end: p.start + p.secs, section }
            })
            .collect()
    }
    fn check(&self, web: &Web) -> Result<()> {
        let v = self.read(web, false, 0)?;
        if !self.audio.pieces.is_empty() {
            Mixer::new(self.spans(true), 0., |i| self.read(web, true, i)).mix(&v, self.spans(false)[0], false)?;
        }
        Ok(())
    }
}
#[derive(Clone)]
pub(super) struct Show {
    pub web: Arc<Web>,
    pub files: Arc<Files>,
    pub main: String,
    pub stream: Option<Arc<Parts>>,
    pub subtitles: Option<Arc<String>>,
    pub tracks: Value,
    pub duration: f64,
    /// What the pieces of a list are made of, when Cast has to be told.
    pub pictures: Option<&'static str>,
    pub sound: Option<&'static str>,
}
impl Show {
    pub fn parts(&self) -> bool {
        self.stream.is_some()
    }
    pub fn count(&self) -> usize {
        self.stream.as_ref().map_or(0, |p| p.video.pieces.len())
    }
    pub fn index(&self, at: f64) -> usize {
        self.stream.as_ref().map_or(0, |p| p.video.pieces.partition_point(|p| p.start <= at).saturating_sub(1))
    }
    /// Remote arrows land on the closest piece. Keep the earlier one on a tie.
    pub fn index_near(&self, at: f64) -> usize {
        let i = self.index(at);
        if i + 1 < self.count() && self.start(i + 1) - at < at - self.start(i) { i + 1 } else { i }
    }
    pub fn start(&self, i: usize) -> f64 {
        self.stream.as_ref().map_or(0., |p| p.video.pieces[i].start)
    }
}

fn fetch(web: &Web, p: &Piece, max: usize, keys: &Keys) -> Result<Vec<u8>> {
    let b = web.whole(&p.at.url, p.at.range, max).map_err(failure)?.1;
    let Some(k) = &p.at.key else { return Ok(b) };
    let known = keys.lock().unwrap().get(&k.url).copied();
    let key = match known {
        Some(key) => key,
        None => {
            let key = web.whole(&k.url, None, 16).map_err(failure)?.1.try_into().map_err(|_| FORMAT)?;
            keys.lock().unwrap().insert(k.url.clone(), key);
            key
        }
    };
    save::unlock(b, &key, k.iv.unwrap_or((p.number as u128).to_be_bytes())).ok_or(FORMAT)
}
fn parse(data: &[u8], base: &str) -> Result<List> {
    if data.len() > LIMIT || base.len() > 8192 || data.split(|b| *b == 10).any(|l| l.len() > 16384) {
        return Err(FORMAT);
    }
    hls::read(&String::from_utf8_lossy(data), base).map_err(|e| match e.as_str() {
        hls::LIVE => "Live video cannot play on this TV.",
        hls::LOCKED => "Protected video cannot play on this TV.",
        _ => FORMAT,
    })
}
fn playlist(web: &Web, url: &str) -> Result<Media> {
    let (base, list) = web.whole(url, None, LIMIT).map_err(failure)?;
    match parse(&list, &base)? {
        List::Media(m) => Ok(m),
        _ => Err(FORMAT),
    }
}
fn captions(web: &Web, source: &Source) -> Result<String> {
    let data = match source {
        Source::Local(path) => {
            let mut d = Vec::new();
            File::open(path).map_err(|_| TEXT)?.take(LIMIT as u64 + 1).read_to_end(&mut d).map_err(|_| TEXT)?;
            if d.len() > LIMIT {
                return Err(TEXT);
            }
            d
        }
        Source::Web(url) => {
            let (base, d) = web.whole(url, None, LIMIT).map_err(|_| TEXT)?;
            if save::is_list(&d) {
                let List::Media(m) = parse(&d, &base)? else { return Err(TEXT) };
                if !m.maps.is_empty() || m.pieces.len() > 2000 {
                    return Err(TEXT);
                }
                let mut parts = vec![];
                let mut left = LIMIT;
                let keys = Keys::default();
                for p in &m.pieces {
                    let bytes = fetch(web, p, left, &keys)?;
                    left -= bytes.len();
                    parts.push((p.start, String::from_utf8_lossy(&bytes).into_owned()))
                }
                return hls::join_texts(&parts, &[]).ok_or(TEXT);
            }
            d
        }
        _ => return Err(TEXT),
    };
    Ok(String::from_utf8_lossy(&data).into_owned())
}

fn choose(variants: &[Variant], height: Option<u32>) -> &Variant {
    let fits = height.unwrap_or(1080);
    variants
        .iter()
        .max_by_key(|v| {
            let h = v.height.unwrap_or(0);
            (v.codecs.is_empty() || v.codecs.contains("avc"), h <= fits, if h <= fits { h } else { u32::MAX - h }, v.rate)
        })
        .unwrap()
}
fn language(s: &str) -> String {
    let s = s.split(['-', '_']).next().unwrap_or("").trim().to_ascii_lowercase();
    match s.as_str() {
        "ita" | "italian" => "it",
        "jpn" | "japanese" => "ja",
        "eng" | "english" => "en",
        "fre" | "fra" | "french" => "fr",
        "deu" | "ger" | "german" => "de",
        "spa" | "spanish" => "es",
        "por" | "portuguese" => "pt",
        _ => &s,
    }
    .into()
}
struct Track {
    label: String,
    lang: String,
    source: Option<Source>,
    default: bool,
}
fn select(list: &[Track], wanted: &str, pick: Option<usize>, audio: bool, tracks: &mut Vec<Value>) -> Option<usize> {
    let same = |t: &Track| !wanted.is_empty() && language(wanted) == language(&t.lang);
    let at = if !audio && wanted == "off" {
        None
    } else {
        pick.filter(|&i| i < list.len())
            .or_else(|| list.iter().position(same))
            .or_else(|| list.iter().position(|t| t.default))
            .or_else(|| (audio && !list.is_empty()).then_some(0))
    };
    for (i, t) in list.iter().enumerate() {
        let mut label = t.label.clone();
        if list.iter().filter(|x| x.label == label).count() > 1 {
            label += &format!(" {}", i + 1)
        }
        tracks.push(json!({"type":if audio{"audio"}else{"sub"},"id":i,"title":label,"lang":t.lang,"selected":Some(i)==at}))
    }
    at
}

pub(super) fn prepare(e: &Episode, cast: bool, cancel: &Cancel) -> Result<Show> {
    let v = &e.video;
    let url = v["url"].as_str().unwrap_or_default();
    let web = Arc::new(Web::new(&v["headers"], url, cancel));
    let mut files = Files::default();
    let (mut audio, mut subs, mut tracks) = (vec![], vec![], vec![]);
    let (mut video, mut duration, mut rate) = (None, e.duration, 0);
    let (mut source, mut size, mut head);
    let mut file = None;
    if let Some(own) = &e.own {
        let mut f = File::open(&own.video).map_err(|_| FORMAT)?;
        size = Some(f.metadata().map_err(|_| FORMAT)?.len());
        head = vec![];
        (&mut f).take(4096).read_to_end(&mut head).map_err(|_| FORMAT)?;
        source = Source::Local(own.video.clone());
        for (list, local) in [(&mut audio, &own.audio), (&mut subs, &own.subtitles)] {
            for (p, l) in local {
                list.push(Track { label: l.clone(), lang: l.clone(), source: Some(Source::Local(p.clone())), default: list.is_empty() })
            }
        }
        if hls::container(&head) == Some("ts") && (cast || !audio.is_empty()) {
            video = Some(cut::cut(&own.video, false, cancel)?);
            file = Some(own.video.clone());
        }
    } else {
        let mut a = web.open(url, None, "").map_err(failure)?;
        head = a.start(4096).map_err(failure)?;
        source = Source::Web(url.into());
        size = a.total;
        if save::is_list(&head) {
            a.rest(&mut head, LIMIT).map_err(failure)?;
            video = Some(match parse(&head, &a.url)? {
                List::Media(m) => m,
                List::Master(variants, _) => {
                    let variant = choose(&variants, hls::height(v["title"].as_str().unwrap_or_default()));
                    rate = variant.rate;
                    for l in String::from_utf8_lossy(&head).lines().filter_map(|s| s.trim().strip_prefix("#EXT-X-MEDIA:")).take(128) {
                        let attrs = hls::attributes(l);
                        let field = |k: &str| attrs.get(k).cloned().unwrap_or_default();
                        let group = field("GROUP-ID");
                        let list = match field("TYPE").as_str() {
                            "AUDIO" if group == variant.audio => &mut audio,
                            "SUBTITLES" if group == variant.subtitles || variant.subtitles.is_empty() => &mut subs,
                            _ => continue,
                        };
                        let lang = field("LANGUAGE");
                        let label = field("NAME");
                        let uri = attrs.get("URI").and_then(|u| hls::address(&a.url, u).ok()).map(Source::Web);
                        list.push(Track { label, lang, source: uri, default: field("DEFAULT") == "YES" })
                    }
                    playlist(&web, &variant.url)?
                }
            });
        }
        for (name, list) in [("audio", &mut audio), ("subtitles", &mut subs)] {
            for t in v[name].as_array().into_iter().flatten().take(64) {
                let Some(u) = t["url"].as_str().filter(|s| super::super::on_the_web(s)) else { continue };
                let l = t["lang"].as_str().unwrap_or_default().to_owned();
                list.push(Track { label: l.clone(), lang: l, source: Some(Source::Web(u.into())), default: name == "subtitles" && list.is_empty() })
            }
        }
    }
    let inside = if let Some(own) = &e.own {
        !own.silent
    } else if audio.is_empty() || audio.iter().any(|t| t.source.is_none()) {
        false
    } else if let Some(m) = &video {
        m.maps.is_empty() && uncovered(fetch(&web, &m.pieces[0], PIECE, &Keys::default())?).is_ok_and(|d| mixer::has_sound(&d))
    } else {
        true
    };
    if inside && !audio.is_empty() {
        audio.insert(0, Track { label: "Original".into(), lang: String::new(), source: None, default: true })
    }
    // A single file cannot take a voice from outside: only who asks for it is told.
    let first = e.pick[0].or((inside && video.is_none()).then_some(0));
    let voice = select(&audio, &e.audio, first, true, &mut tracks).and_then(|i| audio[i].source.as_ref());
    let sub = select(&subs, &e.sub, e.pick[1], false, &mut tracks).and_then(|i| subs[i].source.as_ref());
    let subtitles = if let Some(t) = sub {
        match captions(&web, t).ok().filter(|s| super::subtitles::convert(s, 0., cast).is_some()) {
            Some(s) => Some(Arc::new(s)),
            None if e.pick[1].is_some() => return Err(TEXT),
            None => {
                for t in &mut tracks {
                    if t["type"] == "sub" {
                        t["selected"] = json!(false)
                    }
                }
                None
            }
        }
    } else {
        None
    };
    let mut stream = None;
    let (mut pictures, mut sound) = (None, None);
    // DLNA takes a saved file as it is, unless the voice is apart.
    if !cast && file.is_some() && voice.is_none() {
        video = None;
    }
    let (name, mime) = if let Some(video) = video {
        let last = video.pieces.last().ok_or(FORMAT)?;
        duration = last.start + last.secs;
        let mut apart = None;
        let audio = match voice {
            Some(Source::Local(p)) if file.is_some() => {
                apart = Some(p.clone());
                cut::cut(p, true, cancel).map_err(|_| AUDIO)?
            }
            Some(Source::Web(u)) => playlist(&web, u).map_err(|e| if matches!(e, AGAIN | FETCH) { e } else { AUDIO })?,
            None => Media::default(),
            _ => return Err(AUDIO),
        };
        size = None;
        if cast {
            let one = &video.pieces[0];
            let hidden = file.is_none() && one.map.is_none() && one.at.key.is_none() && one.at.range.is_none() && {
                let start = web.open(&one.at.url, None, "").and_then(|mut a| a.start(1 << 17)).map_err(failure)?;
                hls::packets(&start).is_some_and(|n| n > 0)
            };
            pictures = one.map.map(|_| "fmp4");
            sound = match audio.pieces.first() {
                None => pictures,
                Some(a) if a.map.is_some() => Some("fmp4"),
                Some(a) => bare(&a.at).then_some("aac"),
            };
            let list = files.rewrite(&video, false, hidden, file.as_deref())?;
            let main = if audio.pieces.is_empty() {
                list
            } else {
                files.list("v.m3u8", list);
                let a = files.rewrite(&audio, true, false, apart.as_deref())?;
                files.list("a.m3u8", a);
                format!(
                    "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Audio\",DEFAULT=YES,AUTOSELECT=YES,URI=\"a.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH={},AUDIO=\"a\"\nv.m3u8\n",
                    rate.max(1000000)
                )
            };
            size = Some(main.len() as u64);
            source = Source::Bytes(main.into_bytes());
            ("video.m3u8", HLS)
        } else {
            if !video.maps.is_empty() || !audio.maps.is_empty() {
                return Err(FORMAT);
            }
            let p = Parts { video, audio, local: file.zip(apart), keys: Keys::default() };
            p.check(&web)?;
            stream = Some(Arc::new(p));
            source = Source::Stream;
            ("video.ts", "video/mpeg")
        }
    } else {
        if voice.is_some() {
            return Err(AUDIO);
        }
        match hls::container(&head) {
            Some("mp4") => ("video.mp4", "video/mp4"),
            Some("mkv") if head.windows(4).take(64).any(|w| w == b"webm") => ("video.webm", "video/webm"),
            Some("mkv") => ("video.mkv", "video/x-matroska"),
            Some("ts") => ("video.ts", if cast { "video/mp2t" } else { "video/mpeg" }),
            _ => return Err(FORMAT),
        }
    };
    files.add(name, source, mime, size);
    Ok(Show { web, files: Arc::new(files), main: name.into(), stream, subtitles, tracks: Value::Array(tracks), duration, pictures, sound })
}

#[test]
fn rewritten() {
    let original=b"#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\",IV=0x02\n#EXT-X-MAP:URI=\"init.mp4\",BYTERANGE=\"12@0\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:10@12\nhttps://video.invalid/f?private\n#EXT-X-KEY:METHOD=NONE\n#EXT-X-EXTRA:URI=\"leak\"\n#EXTINF:2,\nf\n#EXT-X-ENDLIST";
    let List::Media(m) = parse(original, "https://video.invalid/").unwrap() else { panic!() };
    let mut files = Files::default();
    let s = files.rewrite(&m, false, false, None).unwrap();
    assert!(!s.contains("private") && !s.contains("invalid") && !s.contains("leak"));
    assert!(s.contains("URI=\"p0\"") && s.contains("URI=\"p1\"") && s.contains("10@12\np2") && s.contains("METHOD=NONE"));
    assert_eq!(files.0.len(), 4)
}
