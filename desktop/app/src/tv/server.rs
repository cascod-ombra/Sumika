//! Only the chosen peer, on the interface that found it, for the life of this load.
use super::{
    media::{FETCH, Item, PIECE, Parts, Show, Source},
    mixer::Mixer,
    subtitles, *,
};
use crate::save::Web;
use media::AGAIN;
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

/// "npt=12.5-", "npt=0:01:02.500-0:02:00": where it starts, in seconds.
fn npt(s: &str) -> Option<f64> {
    let from = s.trim().strip_prefix("npt=")?.split('-').next()?.trim();
    if from.contains(':') { dlna::time(from) } else { from.parse().ok().filter(|t: &f64| t.is_finite() && *t >= 0.) }
}

/// The TV asked for `to` and got the piece starting closest to it.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Jump {
    pub start: f64,
    pub to: f64,
    pub since: Instant,
}

struct Shared {
    show: Show,
    /// Where a request that names no time starts.
    first: usize,
    /// For a TV that refuses a stream in which it could move.
    plain: bool,
    cast: bool,
    root: String,
    secret: String,
    sub: Option<Item>,
    clients: Mutex<Vec<Weak<Client>>>,
    closed: Cancel,
    contact: AtomicBool,
    playing: AtomicBool,
    home: Home,
    state: Mutex<Status>,
    room: Arc<Room>,
    /// Connections that get the stream made here.
    streams: Mutex<Vec<Weak<Client>>>,
}
#[derive(Default)]
struct Status {
    open: usize,
    sent: bool,
    /// All of it, to its end: not only the last bytes of a file.
    whole: bool,
    long: bool,
    again: bool,
    broken: Option<Instant>,
    /// The TV or the line, not us, ended the stream before its end.
    cut: Option<Instant>,
    /// Zero on the clock of the TV, in the episode: it asks for places by that clock.
    zero: f64,
    place: f64,
    /// Last time requested on the TV's own clock, initially the start.
    requested: f64,
    jump: Option<Jump>,
    waited: Option<Instant>,
    error: Option<&'static str>,
}

impl Status {
    /// A remote cannot ask for a negative time on a clock that restarted at resume.
    fn asked(&self, tv: f64) -> f64 {
        if tv == 0. && self.zero > 0. && self.place - self.zero < 10. {
            (self.place - 10.).max(0.)
        } else {
            tv + self.zero
        }
    }

    /// An immediate request for zero may be the back arrow. A late repeat after
    /// a cut is the TV trying the same URL again without knowing where it was.
    fn restart(&self, time: Option<f64>, now: Instant) -> bool {
        if !self.long || self.open != 0 {
            return false;
        }
        let Some(t) = time else { return true };
        t == self.requested && (self.broken.is_some_and(|b| now.duration_since(b) <= Duration::from_secs(45))
            || t == 0. && self.cut.is_some_and(|c| now.duration_since(c) > Duration::from_secs(3)))
    }
}

struct Client {
    socket: TcpStream,
    waiting: Mutex<Option<Instant>>,
    writing: Mutex<Option<Instant>>,
}

impl Client {
    fn close(&self) {
        let _ = self.socket.shutdown(Shutdown::Both);
    }
    fn gone(&self) -> bool {
        match self.socket.peek(&mut [0]) {
            Ok(n) => n == 0,
            Err(e) => !matches!(e.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock),
        }
    }
}

struct Video<'a> {
    shared: &'a Shared,
    client: &'a Client,
    main: bool,
    written: std::cell::Cell<usize>,
}
impl Drop for Video<'_> {
    fn drop(&mut self) {
        self.ready();
        self.shared.state.lock().unwrap().open -= 1;
    }
}

impl Video<'_> {
    fn waiting(&self) {
        self.client.waiting.lock().unwrap().get_or_insert_with(Instant::now);
    }
    fn ready(&self) {
        if self.client.waiting.lock().unwrap().take().is_some_and(|t| t.elapsed() > WAIT) {
            self.shared.state.lock().unwrap().waited = Some(Instant::now());
        }
    }
    /// The fault is here. A TV that hangs up says nothing: it does so also when someone stops it.
    fn fail(&self, why: &'static str) -> io::Error {
        if why != AGAIN {
            let mut state = self.shared.state.lock().unwrap();
            state.error.get_or_insert(why);
            state.broken = Some(Instant::now());
        }
        io::Error::other(why)
    }
    fn retry(&self, failures: usize) -> io::Result<()> {
        self.waiting();
        let delay = Duration::from_millis([1, 2, 3, 5][failures.min(3)] * if cfg!(test) { 40 } else { 1000 });
        let end = Instant::now() + delay;
        loop {
            if self.shared.closed.is_cancelled() || self.client.gone() {
                return Err(ErrorKind::ConnectionAborted.into());
            }
            if Instant::now() >= end {
                return Ok(());
            }
            std::thread::sleep(end.saturating_duration_since(Instant::now()).min(Duration::from_millis(200)));
        }
    }
    fn ask<T>(&self, mut ask: impl FnMut() -> Result<T>) -> Result<T> {
        let mut failures = 0;
        self.waiting();
        loop {
            match ask() {
                Ok(data) => {
                    self.ready();
                    return Ok(data);
                }
                Err(AGAIN) => {
                    self.retry(failures).map_err(|_| AGAIN)?;
                    failures += 1;
                }
                Err(e) => return Err(e),
            }
        }
    }
}

impl Write for &Video<'_> {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        self.ready();
        *self.client.writing.lock().unwrap() = Some(Instant::now());
        let n = (&self.client.socket).write(&data[..data.len().min(65536)])?;
        *self.client.writing.lock().unwrap() = None;
        // A slow first piece is a startup delay. Once it arrives, only a later stall
        // can explain the TV running out of this stream.
        if n > 0 && self.main && self.shared.show.parts() && self.written.get() == 0 {
            self.shared.state.lock().unwrap().waited = None;
        }
        self.written.set(self.written.get() + n);
        if self.main && self.shared.show.parts() && self.written.get() > if cfg!(test) { 1024 } else { 8 << 20 } {
            self.shared.state.lock().unwrap().long = true;
        }
        Ok(n)
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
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
        for client in self.shared.clients() {
            client.close();
        }
    }
}
const DRY: Duration = Duration::from_millis(if cfg!(test) { 400 } else { 4000 });
const WAIT: Duration = Duration::from_millis(if cfg!(test) { 120 } else { 3000 });
const BIND: &str = "Sumika could not open a connection for the TV.";
impl Server {
    pub fn open(s: &Session, show: &Show, pos: f64, first: usize, plain: bool) -> Result<Self> {
        let home = s.device.borrow().home;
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
        let cast = s.device.borrow().cast();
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
            plain,
            cast,
            root,
            secret,
            sub,
            clients: Mutex::default(),
            closed: Cancel::default(),
            contact: AtomicBool::new(false),
            state: Mutex::new(Status { zero: base, place: base, ..Default::default() }),
            home,
            playing: AtomicBool::new(false),
            room: Arc::default(),
            streams: Mutex::default(),
        });
        let server = Server { url: format!("{}{}", shared.root, show.main), sub: shared.caption(), base, shared: shared.clone() };
        std::thread::Builder::new().spawn(move || shared.listen(listener)).map_err(|_| BIND)?;
        Ok(server)
    }
    pub fn changed(&self, s: &Session) -> bool {
        self.shared.home != s.device.borrow().home || self.shared.state.lock().unwrap().again
    }
    /// The TV asked for the stream once more, and needs another address for it.
    pub fn again(&self) -> bool {
        self.shared.state.lock().unwrap().again
    }
    pub fn playing(&self, playing: bool) {
        self.shared.playing.store(playing, Ordering::Relaxed);
    }
    pub fn waiting(&self) -> Option<Instant> {
        self.shared.clients().iter().filter_map(|c| *c.waiting.lock().unwrap()).min()
    }
    pub fn sent(&self) -> bool {
        self.shared.state.lock().unwrap().sent
    }
    pub fn whole(&self) -> bool {
        self.shared.state.lock().unwrap().whole
    }
    /// Whether the TV can move in the stream by itself.
    pub fn timed(&self) -> bool {
        self.shared.timed()
    }
    /// Keep the origin and the last confirmed reading together for the next arrow.
    pub fn clock(&self, zero: f64, place: f64) {
        let mut state = self.shared.state.lock().unwrap();
        (state.zero, state.place) = (zero, place);
    }
    /// The place the TV has gone to by itself, once.
    pub fn jump(&self) -> Option<Jump> {
        self.shared.state.lock().unwrap().jump.take()
    }
    /// The TV went on playing what it had, long after the stream was cut: nobody stopped it, it ran dry.
    pub fn dry(&self, playing: Option<Instant>) -> bool {
        let state = self.shared.state.lock().unwrap();
        self.shared.show.parts() && state.open == 0 && !state.sent
            && state.cut.zip(playing).is_some_and(|(cut, playing)| playing.saturating_duration_since(cut) >= DRY)
    }
    pub fn trouble(&self, within: Duration) -> bool {
        let waiting = self.waiting();
        let state = self.shared.state.lock().unwrap();
        state.again || waiting.is_some_and(|t| t.elapsed() > WAIT) || [state.waited, state.broken].into_iter().flatten().any(|t| t.elapsed() <= within)
    }
    /// The TV has come for something.
    pub fn reached(&self) -> bool {
        self.shared.contact.load(Ordering::Relaxed)
    }
    pub fn check(&self, since: Option<Instant>) -> Result<()> {
        if let Some(e) = self.shared.state.lock().unwrap().error {
            return Err(e);
        }
        if self.waiting().is_some_and(|t| t.elapsed() >= PATIENCE) {
            return Err(FETCH);
        }
        if since.is_some_and(|t| t.elapsed() >= CONTACT) && !self.shared.contact.load(Ordering::Relaxed) { Err(FIREWALL) } else { Ok(()) }
    }
    pub fn owns(&self, uri: &str) -> bool {
        uri.contains(&self.shared.secret)
    }
    pub fn mime(&self) -> &str {
        self.shared.main().mime
    }
    pub fn didl(&self, title: &str) -> String {
        let mut size = self.shared.main().size.map_or(String::new(), |n| format!(" size=\"{n}\""));
        if let Some(d) = self.shared.length() {
            let ms = (d * 1000.).round() as u64;
            size += &format!(" duration=\"{}:{:02}:{:02}.{:03}\"", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000);
        }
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
        let moves = if self.main().size.is_some() { "01" } else if self.timed() { "10" } else { "00" };
        format!("DLNA.ORG_OP={moves};DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000")
    }
    /// The length to tell a TV, if it is known.
    fn length(&self) -> Option<f64> {
        (self.show.duration > 0. && !self.cast && !self.plain).then_some(self.show.duration)
    }
    fn timed(&self) -> bool {
        self.show.parts() && self.length().is_some()
    }
    fn clients(&self) -> Vec<Arc<Client>> {
        self.clients.lock().unwrap().iter().filter_map(Weak::upgrade).collect()
    }
    fn reap(&self) {
        for c in self.clients() {
            let mut writing = c.writing.lock().unwrap();
            if !self.playing.load(Ordering::Relaxed) {
                if writing.is_some() {
                    *writing = Some(Instant::now());
                }
            } else if writing.is_some_and(|t| t.elapsed() >= Duration::from_secs(600)) {
                drop(writing);
                c.close();
            }
        }
    }

    fn reopen(&self, old: TcpListener, addr: std::net::SocketAddr) -> Option<TcpListener> {
        drop(old);
        let mut delay = Duration::from_millis(200);
        while !self.closed.is_cancelled() {
            std::thread::sleep(delay);
            delay = (delay * 2).min(Duration::from_secs(5));
            match TcpListener::bind(addr) {
                Ok(l) if l.set_nonblocking(true).is_ok() => return Some(l),
                Err(e) if e.kind() == ErrorKind::AddrInUse => {
                    self.state.lock().unwrap().again = true;
                    break;
                }
                _ => {}
            }
        }
        None
    }
    fn listen(self: Arc<Self>, mut listener: TcpListener) {
        let Ok(addr) = listener.local_addr() else { return };
        let mut checked = Instant::now();
        while !self.closed.is_cancelled() {
            if checked.elapsed() >= Duration::from_secs(1) {
                self.reap();
                checked = Instant::now();
            }
            let (socket, addr) = match listener.accept() {
                Ok(v) => v,
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::ConnectionAborted | ErrorKind::ConnectionReset | ErrorKind::Interrupted) => {
                    std::thread::sleep(Duration::from_millis(20));
                    continue;
                }
                Err(_) => {
                    self.state.lock().unwrap().broken = Some(Instant::now());
                    let Some(new) = self.reopen(listener, addr) else { break };
                    listener = new;
                    continue;
                }
            };
            if addr.ip() != self.home.peer {
                continue;
            }
            let socket = Arc::new(Client { socket, waiting: Mutex::default(), writing: Mutex::default() });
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

    fn answer(&self, socket: &Arc<Client>) -> io::Result<()> {
        let mut out = &socket.socket;
        out.set_nonblocking(false)?;
        out.set_nodelay(true)?;
        out.set_read_timeout(Some(Duration::from_secs(10)))?;
        out.set_write_timeout(Some(Duration::from_secs(10)))?;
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
        socket.socket.set_read_timeout(Some(Duration::from_millis(5)))?;
        let mut state = self.state.lock().unwrap();
        let mut start = self.first;
        let mut wanted = None;
        if id == self.show.main
            && let Some(length) = self.length()
        {
            if h.get("getmediainfo.sec").is_some_and(|v| v.trim() == "1") {
                head += &format!("MediaInfo.sec: SEC_Duration={};\r\n", (length * 1000.).round() as u64);
            }
            // Told by the clock of the TV, as the times it asks for: what it shows is what its remote counts from.
            let zero = if self.timed() { state.zero } else { 0. };
            let told = |t: f64| (t - zero).max(0.);
            head += &format!("X-AvailableSeekRange: 1 npt=0-{:.3}\r\n", told(length));
            if let Some(t) = h.get("timeseekrange.dlna.org").filter(|_| self.timed()).and_then(|s| npt(s)) {
                if t >= length {
                    drop(state);
                    return send("416 Range Not Satisfiable", empty);
                }
                // Some TVs probe zero before the first picture, even on resume.
                if t > 0. || state.long {
                    let to = state.asked(t).min(length);
                    start = self.show.index_near(to);
                    wanted = Some((t, Jump { start: self.show.start(start), to, since: Instant::now() }));
                }
                let at = self.show.start(start);
                let range = format!("npt={:.3}-{:.3}/{length:.3}", told(at), told(length));
                head += &format!("TimeSeekRange.dlna.org: {range}\r\nX-Seek-Range: {range}\r\n");
            }
        }
        let main = id == self.show.main && item.mime != media::HLS;
        let video = method == "GET" && (main || id.starts_with('p'));
        let stream = matches!(item.source, Source::Stream);
        let transfer = if video {
            if stream && state.restart(wanted.map(|(t, _)| t), Instant::now()) {
                state.again = true;
                drop(state);
                return send("503 Service Unavailable", &format!("Retry-After: 1\r\n{empty}"));
            }
            state.open += 1;
            if stream {
                if let Some((t, j)) = wanted {
                    state.requested = t;
                    state.jump = Some(j);
                    state.place = j.start;
                    (state.sent, state.whole) = (false, false);
                    state.broken = None;
                    state.waited = None;
                }
                state.cut = None;
            }
            Some(Video { shared: self, client: socket, main, written: Default::default() })
        } else {
            None
        };
        drop(state);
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
                let ask = || media::uncover(&self.show.web, url);
                let d = match &transfer {
                    Some(v) => v.ask(ask).map_err(|e| v.fail(e))?,
                    None => ask().map_err(io::Error::other)?,
                };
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
            let ask = || self.show.web.open(url, None, "").map_err(media::failure);
            let a = match &transfer {
                Some(v) => v.ask(ask).map_err(|e| v.fail(e))?,
                None => ask().map_err(io::Error::other)?,
            };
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
        } else if wanted.is_none() {
            head += "Accept-Ranges: none\r\n"
        }
        send(status, &head)?;
        if method == "HEAD" {
            return Ok(());
        }
        let Some(video) = transfer else {
            if let Source::Bytes(b) = source {
                out.write_all(&b[from as usize..(from + n.unwrap()) as usize])?;
            }
            return Ok(());
        };
        out.set_write_timeout(None)?;
        let mut out = &video;
        match source {
            Source::Bytes(b) => out.write_all(&b[from as usize..(from + n.unwrap()) as usize])?,
            Source::Local(p) | Source::Cut(p, _) => {
                let mut file = std::fs::File::open(p)?;
                let start = if let Source::Cut(_, start) = source { *start } else { 0 };
                file.seek(SeekFrom::Start(start + from))?;
                if io::copy(&mut file.take(n.unwrap()), &mut out)? != n.unwrap() {
                    return Err(video.fail(FETCH));
                }
            }
            Source::Stream => {
                let mut list = self.streams.lock().unwrap();
                list.retain(|w| w.strong_count() > 0);
                let old = (list.len() >= 3).then(|| list.remove(0));
                list.push(Arc::downgrade(socket));
                drop(list);
                if let Some(old) = old.and_then(|w| w.upgrade()) {
                    old.close();
                }
                self.parts(out, start).inspect_err(|_| {
                    self.state.lock().unwrap().cut = Some(Instant::now());
                })?;
            }
            Source::Web(url) => self.copy(url, from, n, upstream, out)?,
            Source::Hidden(_) => unreachable!(),
        }
        if main && (total.is_none() || Some(from + n.unwrap()) == total) {
            let mut state = self.state.lock().unwrap();
            state.sent = true;
            state.whole |= stream || from == 0;
            // Once the whole file is on the TV, a slow start cannot explain a later Stop.
            // A range ending at the last byte alone is no such guarantee.
            if !stream && from == 0 {
                state.waited = None;
            }
        }
        Ok(())
    }
    fn copy(&self, url: &str, mut from: u64, mut left: Option<u64>, mut upstream: Option<crate::save::Answer>, mut out: &Video) -> io::Result<()> {
        let mut failures = 0;
        let mut buf = vec![0; 65536];
        while left != Some(0) && !self.closed.is_cancelled() {
            if failures > 0 {
                out.retry(failures - 1)?;
            }
            failures += 1;
            out.waiting();
            let range = (from != 0 || left.is_some()).then_some((from, left.unwrap_or(0)));
            let mut a = match upstream.take().map_or_else(|| self.show.web.open(url, range, ""), Ok) {
                Ok(a) => a,
                Err(e) if e.lasting() => return Err(out.fail(FETCH)),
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
                out.waiting();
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
                        failures = 0
                    }
                }
            }
        }
        Ok(())
    }
    fn parts(&self, mut out: &Video, first: usize) -> io::Result<()> {
        let p = self.show.stream.as_ref().unwrap();
        let video = p.spans(false);
        let mut pictures = Ahead::new(p, &self.show.web, false, &self.closed, &self.room);
        let mut sound = Ahead::new(p, &self.show.web, true, &self.closed, &self.room);
        let video_out = out;
        let mut mixer = (!p.audio.pieces.is_empty()).then(|| Mixer::new(p.spans(true), video[first].start, |i| video_out.ask(|| sound.get(i)).map(|(d, _)| d)));
        for i in first..video.len() {
            let bytes = out.ask(|| pictures.get(i)).and_then(|(v, held)| Ok((if let Some(m) = &mut mixer { m.mix(&v, video[i], i + 1 == video.len())? } else { v }, held)));
            let (bytes, _held) = bytes.map_err(|e| out.fail(e))?;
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

/// The bytes of a piece and the memory reserved for them.
type BufferedPiece = (Vec<u8>, Held);

// Three requests in flight, consumed in order. Back off after large pieces or an error.
struct Ahead {
    parts: Arc<Parts>,
    web: Arc<Web>,
    audio: bool,
    closed: Cancel,
    stop: Cancel,
    slow: Cancel,
    width: usize,
    pending: std::collections::BTreeMap<usize, Receiver<Result<BufferedPiece>>>,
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
    fn get(&mut self, i: usize) -> Result<BufferedPiece> {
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
                    if stop.is_cancelled() || closed.is_cancelled() {
                        return;
                    }
                    let data = parts.read(&web, audio, j);
                    if data.is_err() {
                        slow.cancel();
                    }
                    let _ = tx.send(data.map(|d| {
                        held.fit(d.len());
                        (d, held)
                    }));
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
fn the_back_arrow_can_go_before_the_resume_point() {
    let mut s = Status { zero: 1200., place: 1204., ..Default::default() };
    assert_eq!((s.asked(0.), s.asked(12.)), (1194., 1212.));
    (s.zero, s.place) = (1192., 1195.);
    assert_eq!(s.asked(0.), 1185.);
    s.place = 1202.;
    assert_eq!(s.asked(0.), 1192.);
    (s.zero, s.place) = (4., 6.);
    assert_eq!(s.asked(0.), 0.);
}

#[test]
fn only_a_late_repeat_after_a_cut_needs_recovery() {
    let cut = Instant::now();
    let mut s = Status { long: true, cut: Some(cut), ..Default::default() };
    let late = cut + Duration::from_millis(3001);
    assert!(!s.restart(Some(0.), cut + Duration::from_secs(3)));
    assert!(s.restart(Some(0.), late));
    assert!(!s.restart(Some(10.), late));
    s.open = 1;
    assert!(!s.restart(Some(0.), late));
    s.open = 0;
    s.requested = 10.;
    assert!(!s.restart(Some(0.), late));
    s.broken = Some(cut);
    assert!(s.restart(Some(10.), late));
    assert!(!s.restart(Some(10.), cut + Duration::from_secs(46)));
}

#[test]
fn times_asked() {
    for (s, t) in [("npt=12.5-", Some(12.5)), ("npt=0-", Some(0.)), (" npt=0:01:02.500-0:02:00", Some(62.5)), ("npt=600.000-900/1440", Some(600.)), ("npt=30", Some(30.)),
        ("npt=now-", None), ("npt=-5", None), ("bytes=0-", None), ("npt=NaN-", None), ("npt=inf-", None), ("", None)] {
        assert_eq!(npt(s), t, "{s}")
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

#[test]
fn listen_again_at_the_same_address() {
    let local = Ipv4Addr::LOCALHOST;
    let e = super::tests::film_episode();
    let show = media::prepare(&e, false, &Cancel::default()).unwrap();
    let device = Device { home: Home { local, peer: local }, protocol: Protocol::Cast(1), id: "1".into(), name: "TV".into() };
    let s = Session {
        device: RefCell::new(device), episode: e, rx: mpsc::channel().1, replacing: Cancel::default(), aside: Cancel::default(), before: Before::default(), receiver: Receiving::default(),
        next: RefCell::default(), cancel: Cancel::default(), tell: &|_| {},
    };
    let server = Server::open(&s, &show, 0., 0, false).unwrap();
    let old = TcpListener::bind((local, 0)).unwrap();
    let addr = old.local_addr().unwrap();
    let new = server.shared.reopen(old, addr).unwrap();
    assert_eq!(new.local_addr().unwrap(), addr);
    let _client = TcpStream::connect(addr).unwrap();
    assert!(new.accept().is_ok());
}
