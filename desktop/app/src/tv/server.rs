//! Only the chosen peer, on the interface that found it, for the life of this load.
use super::{
    media::{FETCH, Item, PIECE, Parts, Show, Source},
    mixer::Mixer,
    subtitles, *,
};
use crate::save::Web;
use std::io::{self, BufReader, ErrorKind, Read, Seek, SeekFrom, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::sync::{
    Arc, Weak,
    atomic::{AtomicBool, AtomicUsize, Ordering},
};
use windows::Win32::Security::Cryptography::{BCRYPT_USE_SYSTEM_PREFERRED_RNG, BCryptGenRandom};

fn range(s: &str, total: u64) -> Option<(u64, u64)> {
    let (a, b) = s.trim().strip_prefix("bytes=")?.split_once('-')?;
    if a.is_empty() {
        let from = total.saturating_sub(b.parse().ok()?);
        return Some((from, total - from));
    }
    let from = a.trim().parse::<u64>().ok()?;
    let end = if b.is_empty() { total } else { b.trim().parse::<u64>().ok()?.saturating_add(1).min(total) };
    Some((from, end.saturating_sub(from)))
}

struct Shared {
    show: Show,
    first: usize,
    cast: bool,
    root: String,
    secret: String,
    sub: Option<Item>,
    clients: Mutex<Vec<Weak<TcpStream>>>,
    closed: Cancel,
    contact: AtomicBool,
    /// Since when, and how many times in a row, the site of the video has not given it.
    trouble: Mutex<Option<(Instant, usize)>>,
    room: Arc<Room>,
    /// Connections that get the stream made here.
    streams: Mutex<Vec<Weak<TcpStream>>>,
}
pub(super) struct Server {
    shared: Arc<Shared>,
    pub url: String,
    pub sub: Option<String>,
    pub base: f64,
}
impl Drop for Server {
    fn drop(&mut self) {
        self.shared.closed.cancel();
        for client in self.shared.clients.lock().unwrap().iter().filter_map(Weak::upgrade) {
            let _ = client.shutdown(Shutdown::Both);
        }
    }
}
/// Refusals in a row that are not a passing thing.
const TIMES: usize = 3;
const BIND: &str = "Sumika could not open a connection for the TV.";
impl Server {
    pub fn open(s: &Session, show: &Show, pos: f64, first: usize) -> Result<Self> {
        let home = s.device.home;
        if !network::private(home.local) || !network::private(home.peer) {
            return Err(BIND);
        }
        let listener = TcpListener::bind((home.local, 0)).map_err(|_| BIND)?;
        listener.set_nonblocking(true).map_err(|_| BIND)?;
        let mut bytes = [0u8; 16];
        // The system RNG fills the whole path token.
        unsafe { BCryptGenRandom(None, &mut bytes, BCRYPT_USE_SYSTEM_PREFERRED_RNG).ok().map_err(|_| BIND)? }
        let secret = format!("/{:032x}/", u128::from_be_bytes(bytes));
        let root = format!("http://{}{secret}", listener.local_addr().map_err(|_| BIND)?);
        let cast = s.device.cast();
        let first = first.max(show.index(pos));
        let base = show.start(first);
        let sub = show.subtitles.as_ref().and_then(|v| subtitles::convert(v, base, cast)).map(|d| Item {
            size: Some(d.len() as u64),
            mime: if cast { "text/vtt; charset=utf-8" } else { "text/srt; charset=utf-8" },
            source: Source::Bytes(d),
        });
        let shared = Arc::new(Shared {
            show: show.clone(),
            first,
            cast,
            root,
            secret,
            sub,
            clients: Mutex::default(),
            closed: Cancel::default(),
            contact: AtomicBool::new(false),
            trouble: Mutex::default(),
            room: Arc::default(),
            streams: Mutex::default(),
        });
        let server = Server { url: format!("{}{}", shared.root, show.main), sub: shared.caption(), base, shared: shared.clone() };
        std::thread::Builder::new().spawn(move || shared.listen(listener, home.peer)).map_err(|_| BIND)?;
        Ok(server)
    }
    /// Whether the TV came for the video it was told about at `since`.
    pub fn check(&self, since: Instant) -> Result<()> {
        if self.shared.trouble.lock().unwrap().is_some_and(|t| t.1 >= TIMES) {
            return Err(FETCH);
        }
        if since.elapsed() >= CONTACT && !self.shared.contact.load(Ordering::Relaxed) { Err(FIREWALL) } else { Ok(()) }
    }
    /// For a TV that waits: whether it is because of the site of the video.
    pub fn starved(&self) -> Result<()> {
        if self.shared.trouble.lock().unwrap().is_some_and(|t| t.0.elapsed() > Duration::from_secs(20)) { Err(FETCH) } else { Ok(()) }
    }
    /// What really went wrong: a TV left without its video only says that it stopped.
    pub fn why(&self, e: &'static str) -> &'static str {
        if matches!(e, REFUSED | STOPPED) && self.shared.trouble.lock().unwrap().is_some() { FETCH } else { e }
    }
    pub fn owns(&self, uri: &str) -> bool {
        uri.contains(&self.shared.secret)
    }
    pub fn mime(&self) -> &str {
        self.shared.main().mime
    }
    pub fn didl(&self, title: &str) -> String {
        let size = self.shared.main().size.map_or(String::new(), |n| format!(" size=\"{n}\""));
        let sub=self.sub.as_ref().map_or(String::new(),|s|format!("<res protocolInfo=\"http-get:*:text/srt:*\">{s}</res><sec:CaptionInfo sec:type=\"srt\">{s}</sec:CaptionInfo><sec:CaptionInfoEx sec:type=\"srt\">{s}</sec:CaptionInfoEx>"));
        format!(
            "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:sec=\"http://www.sec.co.kr/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>{title}</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo=\"http-get:*:{}:{}\"{size}>{}</res>{sub}</item></DIDL-Lite>",
            self.mime(),
            self.shared.features(),
            self.url
        )
    }
}

static CLIENTS: AtomicUsize = AtomicUsize::new(0);
struct Slot;
impl Drop for Slot {
    fn drop(&mut self) {
        CLIENTS.fetch_sub(1, Ordering::Relaxed);
    }
}
impl Shared {
    fn main(&self) -> &Item {
        &self.show.files.0[&self.show.main]
    }
    fn caption(&self) -> Option<String> {
        self.sub.as_ref().map(|_| format!("{}video.{}", self.root, if self.cast { "vtt" } else { "srt" }))
    }
    fn features(&self) -> String {
        format!("DLNA.ORG_OP={};DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000", if self.main().size.is_some() { "01" } else { "00" })
    }
    fn listen(self: Arc<Self>, listener: TcpListener, peer: Ipv4Addr) {
        while !self.closed.is_cancelled() {
            let (socket, addr) = match listener.accept() {
                Ok(v) => v,
                Err(e) if e.kind() == ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(20));
                    continue;
                }
                // Someone who left before being let in.
                Err(_) => {
                    std::thread::sleep(Duration::from_millis(100));
                    continue;
                }
            };
            if addr.ip() != peer {
                continue;
            }
            let socket = Arc::new(socket);
            let mut list = self.clients.lock().unwrap();
            if self.closed.is_cancelled() {
                break;
            }
            list.retain(|w| w.strong_count() > 0);
            // Those of a server just closed may still be waiting for the site of the video: they count apart.
            if list.len() >= 8 || CLIENTS.try_update(Ordering::Relaxed, Ordering::Relaxed, |n| (n < 24).then_some(n + 1)).is_err() {
                continue;
            }
            let slot = Slot;
            list.push(Arc::downgrade(&socket));
            let shared = self.clone();
            let _ = std::thread::Builder::new().spawn(move || {
                let _slot = slot;
                let _ = shared.answer(&socket);
            });
        }
    }

    /// Takes note of how the site of the video answered.
    fn heard(&self, good: bool) {
        let mut t = self.trouble.lock().unwrap();
        *t = if good { None } else { Some(t.map_or((Instant::now(), 1), |(since, n)| (since, n + 1))) };
    }

    fn answer(&self, socket: &Arc<TcpStream>) -> io::Result<()> {
        let mut out: &TcpStream = socket;
        out.set_nonblocking(false)?;
        out.set_nodelay(true)?;
        out.set_read_timeout(Some(Duration::from_secs(10)))?;
        // No limit to writing: a TV with enough in store, or paused, takes nothing for minutes.
        let mut input = BufReader::new(out);
        let req = dlna::line(&mut input)?;
        let h = dlna::headers(&mut input)?;
        let mut words = req.split_whitespace();
        let method = words.next().unwrap_or("");
        let path = words.next().unwrap_or("").split('?').next().unwrap_or("");
        let cors = if self.cast {
            "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Allow-Headers: Range, Content-Type, Accept, Origin, X-Requested-With\r\nAccess-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\nAccess-Control-Allow-Private-Network: true\r\n"
        } else {
            ""
        };
        let mut send = |status: &str, head: &str| write!(out, "HTTP/1.1 {status}\r\n{cors}Connection: close\r\n{head}\r\n");
        let empty = "Content-Length: 0\r\n";
        let id = path.strip_prefix(&self.secret).or_else(|| path.strip_prefix(&self.root)).unwrap_or("");
        let item = if id == if self.cast { "video.vtt" } else { "video.srt" } { self.sub.as_ref() } else { self.show.files.0.get(id) };
        let Some(item) = item else { return send("404 Not Found", empty) };
        if method == "OPTIONS" && self.cast {
            return send("204 No Content", empty);
        }
        if !matches!(method, "HEAD" | "GET") {
            return send("405 Method Not Allowed", empty);
        }
        self.contact.store(true, Ordering::Relaxed);
        let mut head = format!("Content-Type: {}\r\n", item.mime);
        if !self.cast && id == self.show.main {
            head += &format!("transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: {}\r\n", self.features());
            if let Some(sub) = self.caption() {
                head += &format!("CaptionInfo.sec: {sub}\r\n")
            }
        }
        let mut total = item.size;
        let mut upstream = None;
        let clean;
        let _held;
        let source = match &item.source {
            Source::Hidden(url) => {
                let start = Instant::now();
                let mut held = loop {
                    if let Some(h) = self.room.take(false) {
                        break h;
                    }
                    if self.closed.is_cancelled() || start.elapsed().as_secs() > 20 {
                        return send("503 Service Unavailable", empty);
                    }
                    std::thread::sleep(Duration::from_millis(50));
                };
                let d = media::uncover(&self.show.web, url);
                self.heard(!matches!(d, Err(FETCH)));
                let Ok(d) = d else { return send("502 Bad Gateway", empty) };
                held.fit(d.len());
                _held = held;
                total = Some(d.len() as u64);
                clean = Source::Bytes(d);
                &clean
            }
            s => s,
        };
        if let Source::Web(url) = source
            && total.is_none()
        {
            let a = self.show.web.open(url, None, "");
            self.heard(a.is_ok());
            let Ok(a) = a else { return send("502 Bad Gateway", empty) };
            total = a.total;
            upstream = Some(a);
        }
        let (mut from, mut n, mut status) = (0, total, "200 OK");
        if let Some(total) = total {
            if let Some((a, len)) = h.get("range").and_then(|s| range(s, total)) {
                if len == 0 {
                    return send("416 Range Not Satisfiable", &format!("Content-Range: bytes */{total}\r\n{empty}"));
                }
                from = a;
                n = Some(len);
                status = "206 Partial Content";
                head += &format!("Content-Range: bytes {}-{}/{total}\r\n", a, a + len - 1);
                upstream = None;
            }
            head += &format!("Accept-Ranges: bytes\r\nContent-Length: {}\r\n", n.unwrap());
        } else {
            head += "Accept-Ranges: none\r\n"
        }
        send(status, &head)?;
        if method == "HEAD" {
            return Ok(());
        }
        match source {
            Source::Bytes(b) => out.write_all(&b[from as usize..(from + n.unwrap()) as usize]),
            Source::Local(p) => {
                let mut file = std::fs::File::open(p)?;
                file.seek(SeekFrom::Start(from))?;
                io::copy(&mut file.take(n.unwrap()), &mut out)?;
                Ok(())
            }
            Source::Stream => {
                {
                    // Each one keeps pieces in memory. A TV that asks once more has left the first.
                    let mut list = self.streams.lock().unwrap();
                    list.retain(|w| w.strong_count() > 0);
                    if list.len() >= 3
                        && let Some(old) = list.remove(0).upgrade()
                    {
                        let _ = old.shutdown(Shutdown::Both);
                    }
                    list.push(Arc::downgrade(socket));
                }
                self.parts(out)
            }
            Source::Web(url) => self.copy(url, from, n, upstream, out),
            Source::Cut(p, start) => {
                let mut file = std::fs::File::open(p)?;
                file.seek(SeekFrom::Start(start + from))?;
                io::copy(&mut file.take(n.unwrap()), &mut out)?;
                Ok(())
            }
            Source::Hidden(_) => Ok(()),
        }
    }
    fn copy(&self, url: &str, mut from: u64, mut left: Option<u64>, mut upstream: Option<crate::save::Answer>, mut out: &TcpStream) -> io::Result<()> {
        let mut failures = 0;
        let mut buf = vec![0; 65536];
        while left != Some(0) && !self.closed.is_cancelled() {
            if failures > 4 {
                self.heard(false);
                return Err(ErrorKind::UnexpectedEof.into());
            }
            if failures > 0 {
                std::thread::sleep(Duration::from_secs(failures))
            }
            failures += 1;
            let range = (from != 0 || left.is_some()).then_some((from, left.unwrap_or(0)));
            let mut a = match upstream.take().map_or_else(|| self.show.web.open(url, range, ""), Ok) {
                Ok(a) => a,
                Err(e) if e.lasting() => {
                    self.heard(false);
                    return Err(ErrorKind::UnexpectedEof.into());
                }
                Err(_) => continue,
            };
            let skip = from - a.from;
            if skip > 0 && io::copy(&mut a.body.by_ref().take(skip), &mut io::sink()).ok() != Some(skip) {
                continue;
            }
            while !self.closed.is_cancelled() {
                let max = left.unwrap_or(u64::MAX).min(buf.len() as u64) as usize;
                if max == 0 {
                    return Ok(());
                }
                match a.body.read(&mut buf[..max]) {
                    Ok(0) if left.is_none() => return Ok(()),
                    Ok(0) | Err(_) => {
                        failures = failures.max(1);
                        break;
                    }
                    Ok(n) => {
                        out.write_all(&buf[..n])?;
                        from += n as u64;
                        left = left.map(|l| l - n as u64);
                        if failures > 0 {
                            self.heard(true);
                        }
                        failures = 0
                    }
                }
            }
        }
        Ok(())
    }
    fn parts(&self, mut out: &TcpStream) -> io::Result<()> {
        let p = self.show.stream.as_ref().unwrap();
        let video = p.spans(false);
        let mut pictures = Ahead::new(p, &self.show.web, false, &self.closed, &self.room);
        let mut sound = Ahead::new(p, &self.show.web, true, &self.closed, &self.room);
        let mut mixer = (!p.audio.pieces.is_empty()).then(|| Mixer::new(p.spans(true), video[self.first].start, |i| sound.get(i).map(|(d, _)| d)));
        for i in self.first..video.len() {
            let bytes = pictures.get(i).and_then(|(v, held)| Ok((if let Some(m) = &mut mixer { m.mix(&v, video[i], i + 1 == video.len())? } else { v }, held)));
            if bytes == Err(FETCH) {
                // Already asked for several times.
                (0..TIMES).for_each(|_| self.heard(false));
            }
            let (bytes, _held) = bytes.map_err(io::Error::other)?;
            out.write_all(&bytes)?;
        }
        Ok(())
    }
}

/// The memory for pieces: what a server may keep of them, all connections together. Ten seconds of
/// video are a few MB: the limit is for what is far from usual.
#[derive(Debug, Default)]
struct Room(Mutex<usize>);
const ROOM: usize = 6 * PIECE;

/// A place in it, given back when dropped.
#[derive(Debug)]
struct Held {
    room: Arc<Room>,
    n: usize,
}
impl PartialEq for Held {
    fn eq(&self, o: &Self) -> bool {
        self.n == o.n
    }
}
impl Room {
    /// For a piece of any size. One needed right now has it in any case, or everything would wait.
    fn take(self: &Arc<Self>, now: bool) -> Option<Held> {
        let mut used = self.0.lock().unwrap();
        if !now && *used + PIECE > ROOM {
            return None;
        }
        *used += PIECE;
        Some(Held { room: self.clone(), n: PIECE })
    }
}
impl Held {
    /// Now that its size is known.
    fn fit(&mut self, n: usize) {
        let mut used = self.room.0.lock().unwrap();
        *used = *used - self.n + n;
        self.n = n;
    }
}
impl Drop for Held {
    fn drop(&mut self) {
        *self.room.0.lock().unwrap() -= self.n;
    }
}

// Three requests in flight, consumed in order. Back off after large pieces or an error.
struct Ahead {
    parts: Arc<Parts>,
    web: Arc<Web>,
    audio: bool,
    closed: Cancel,
    stop: Cancel,
    slow: Cancel,
    width: usize,
    pending: std::collections::BTreeMap<usize, Receiver<Result<(Vec<u8>, Held)>>>,
    room: Arc<Room>,
}
impl Drop for Ahead {
    fn drop(&mut self) {
        self.stop.cancel()
    }
}
impl Ahead {
    fn new(parts: &Arc<Parts>, web: &Arc<Web>, audio: bool, closed: &Cancel, room: &Arc<Room>) -> Self {
        Self {
            parts: parts.clone(),
            web: web.clone(),
            audio,
            closed: closed.clone(),
            stop: Cancel::default(),
            slow: Cancel::default(),
            width: 3,
            pending: Default::default(),
            room: room.clone(),
        }
    }
    fn get(&mut self, i: usize) -> Result<(Vec<u8>, Held)> {
        let count = if self.audio { self.parts.audio.pieces.len() } else { self.parts.video.pieces.len() };
        if self.slow.is_cancelled() {
            self.width = 1
        }
        for j in i..count.min(i + self.width) {
            if self.pending.contains_key(&j) {
                continue;
            }
            let Some(mut held) = self.room.take(j == i) else { break };
            let (parts, web, audio, closed, stop, slow) = (self.parts.clone(), self.web.clone(), self.audio, self.closed.clone(), self.stop.clone(), self.slow.clone());
            let (tx, rx) = mpsc::sync_channel(1);
            std::thread::Builder::new()
                .spawn(move || {
                    for attempt in 0..=4 {
                        if stop.is_cancelled() || closed.is_cancelled() {
                            break;
                        }
                        let data = parts.read(&web, audio, j);
                        if !matches!(data, Err(FETCH)) || attempt == 4 {
                            let _ = tx.send(data.map(|d| {
                                held.fit(d.len());
                                (d, held)
                            }));
                            break;
                        }
                        slow.cancel();
                        std::thread::sleep(Duration::from_secs(attempt + 1));
                    }
                })
                .map_err(|_| FETCH)?;
            self.pending.insert(j, rx);
        }
        let d = self.pending.remove(&i).ok_or(FETCH)?.recv().map_err(|_| FETCH)??;
        if d.0.len() > 5 << 20 {
            self.width = self.width.min(2)
        }
        Ok(d)
    }
}
#[test]
fn memory_has_a_limit() {
    let room = Arc::new(Room::default());
    let used = || *room.0.lock().unwrap();
    let mut held: Vec<Held> = std::iter::from_fn(|| room.take(false)).collect();
    assert_eq!((held.len() * PIECE, used()), (ROOM, ROOM));
    // Usual pieces leave room for the others.
    held.iter_mut().for_each(|h| h.fit(2 << 20));
    assert!(used() == 12 << 20 && room.take(false).is_some() && used() == 12 << 20);

    // With no room left, a stream still goes on: one piece at a time, the one it needs.
    let full: Vec<Held> = std::iter::from_fn(|| room.take(false)).collect();
    let before = used();
    let show = media::prepare(&super::tests::film_episode(), false, &Cancel::default()).unwrap();
    let mut ahead = Ahead::new(show.stream.as_ref().unwrap(), &show.web, false, &Cancel::default(), &room);
    for i in 0..3 {
        let (piece, held) = ahead.get(i).unwrap();
        assert!(ahead.pending.is_empty() && held.n == piece.len() && used() == before + piece.len());
    }
    drop((full, held));
    // With room, it reads ahead, and gives everything back.
    let first = ahead.get(0).unwrap();
    assert_eq!(ahead.pending.len(), 2);
    drop((first, ahead));
    let start = Instant::now();
    while used() > 0 {
        assert!(start.elapsed() < Duration::from_secs(10), "{} never given back", used());
        std::thread::sleep(Duration::from_millis(10));
    }
}
#[test]
fn ranges() {
    for (s, r) in [
        ("0-", Some((0, 100))),
        ("10-19", Some((10, 10))),
        ("90-500", Some((90, 10))),
        ("-5", Some((95, 5))),
        ("100-", Some((100, 0))),
        ("9-3", Some((9, 0))),
        ("0-1,5-6", None),
        ("-0", Some((100, 0))),
        ("x-y", None),
    ] {
        assert_eq!(range(&format!("bytes={s}"), 100), r)
    }
}
