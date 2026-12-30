use super::{
    media::Show,
    server::{Jump, Server},
    *,
};
use std::io::{self, BufRead, BufReader, ErrorKind, Read, Write};
use windows::Data::Xml::Dom::{IXmlNode, XmlDocument, XmlLoadSettings};
use windows::core::HSTRING;

pub(super) const SEARCH: &str =
    "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n";
/// How often the TV is asked, and how long what it says may still be about before the last order.
const POLL: Duration = Duration::from_millis(if cfg!(test) { 100 } else { 1000 });
const SETTLE: Duration = Duration::from_millis(if cfg!(test) { 300 } else { 2500 });
/// A TV that says it is stopped for this long, without ever playing, has refused the video.
const REFUSAL: Duration = Duration::from_millis(if cfg!(test) { 1500 } else { 10000 });
const AV: &str = "urn:schemas-upnp-org:service:AVTransport:1";
const RC: &str = "urn:schemas-upnp-org:service:RenderingControl:1";

fn valid(u: &Url, peer: Ipv4Addr) -> bool {
    u.scheme() == "http" && u.host() == Some(url::Host::Ipv4(peer)) && u.username().is_empty() && u.password().is_none()
}
pub(super) fn location(data: &[u8], peer: Ipv4Addr) -> Option<Url> {
    std::str::from_utf8(data)
        .ok()?
        .lines()
        .filter_map(|s| s.split_once(':'))
        .find(|(k, _)| k.eq_ignore_ascii_case("location"))
        .and_then(|(_, v)| Url::parse(v.trim()).ok())
        .filter(|u| valid(u, peer))
}

fn xml(s: &str) -> Option<IXmlNode> {
    use windows::core::Interface;
    let s = s.trim_matches(|c: char| c.is_whitespace() || c == '\0' || c == '\u{feff}');
    let lower = s.to_ascii_lowercase();
    if lower.contains("<!doctype") || lower.contains("<!entity") {
        return None;
    }
    let doc = XmlDocument::new().ok()?;
    let settings = XmlLoadSettings::new().ok()?;
    settings.SetProhibitDtd(true).ok()?;
    settings.SetResolveExternals(false).ok()?;
    settings.SetMaxElementDepth(48).ok()?;
    doc.LoadXmlWithSettings(&HSTRING::from(s), &settings).ok()?;
    doc.cast().ok()
}
fn get(node: &IXmlNode, key: &str) -> String {
    node.SelectSingleNode(&HSTRING::from(format!(".//*[local-name()='{key}']"))).and_then(|v| v.InnerText()).map(|v| v.to_string().trim().to_owned()).unwrap_or_default()
}
fn parse(s: &str, home: Home, url: &Url) -> Option<Device> {
    let doc = xml(s)?;
    let base = Url::parse(&get(&doc, "URLBase")).ok().filter(|u| valid(u, home.peer)).unwrap_or_else(|| url.clone());
    let mut transport = None;
    let mut rendering = None;
    let services = doc.SelectNodes(&HSTRING::from("//*[local-name()='service']")).ok()?;
    for i in 0..services.Length().ok()?.min(128) {
        let service = services.Item(i).ok()?;
        let key = get(&service, "serviceType");
        let path = get(&service, "controlURL");
        if path.is_empty() {
            continue;
        }
        let control = base.join(&path).ok().filter(|u| valid(u, home.peer));
        if key.starts_with(&AV[..AV.len() - 1]) {
            transport = transport.or(control)
        } else if key.starts_with(&RC[..RC.len() - 1]) {
            rendering = rendering.or(control)
        }
    }
    let name = get(&doc, "friendlyName");
    Some(Device {
        home,
        id: get(&doc, "UDN"),
        name: if name.is_empty() { home.peer.to_string() } else { name.chars().take(100).collect() },
        protocol: Protocol::Dlna { transport: transport?, rendering },
    })
}
pub(super) fn describe(home: Home, url: &Url) -> Option<Device> {
    let (200, s) = request(home, url, "", "", 3, None).ok()? else { return None };
    parse(&s, home, url)
}

pub(super) fn line(input: &mut impl BufRead) -> io::Result<String> {
    let mut buf = Vec::new();
    input.take(8193).read_until(b'\n', &mut buf)?;
    if buf.last() != Some(&b'\n') || buf.len() > 8192 {
        return Err(ErrorKind::InvalidData.into());
    }
    Ok(String::from_utf8_lossy(&buf).trim_end().to_owned())
}
pub(super) fn headers(input: &mut impl BufRead) -> io::Result<std::collections::HashMap<String, String>> {
    let mut map = std::collections::HashMap::new();
    for _ in 0..100 {
        let l = line(input)?;
        if l.is_empty() {
            return Ok(map);
        }
        let (k, v) = l.split_once(':').ok_or(ErrorKind::InvalidData)?;
        map.insert(k.trim().to_ascii_lowercase(), v.trim().to_owned());
    }
    Err(ErrorKind::InvalidData.into())
}
fn response(mut r: impl BufRead) -> io::Result<(u16, String)> {
    const LIMIT: u64 = 512 << 10;
    let bad = ErrorKind::InvalidData;
    for _ in 0..5 {
        let status = line(&mut r)?.split_whitespace().nth(1).and_then(|v| v.parse().ok()).ok_or(bad)?;
        let h = headers(&mut r)?;
        if status == 100 {
            continue;
        }
        let mut body = vec![];
        if h.get("transfer-encoding").is_some_and(|s| s.to_ascii_lowercase().contains("chunked")) {
            loop {
                let n = u64::from_str_radix(line(&mut r)?.split(';').next().unwrap_or("").trim(), 16).map_err(|_| bad)?;
                if n == 0 {
                    break;
                }
                if n > LIMIT - body.len() as u64 || r.by_ref().take(n).read_to_end(&mut body)? as u64 != n || !line(&mut r)?.is_empty() {
                    return Err(bad.into());
                }
            }
        } else {
            let n = h.get("content-length").map(|v| v.parse::<u64>()).transpose().map_err(|_| bad)?;
            let got = r.take(n.unwrap_or(LIMIT + 1).min(LIMIT + 1)).read_to_end(&mut body)? as u64;
            if got > LIMIT || n.is_some_and(|n| n != got) {
                return Err(bad.into());
            }
        }
        return Ok((status, String::from_utf8_lossy(&body).into_owned()));
    }
    Err(bad.into())
}
/// Reads until a moment that does not move, however slowly the rest comes.
struct Timed<'a> {
    stream: std::net::TcpStream,
    end: Instant,
    cancel: Option<&'a Cancel>,
}
impl Read for Timed<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        loop {
            let left = self.end.saturating_duration_since(Instant::now());
            if left < Duration::from_millis(1) || self.cancel.is_some_and(Cancel::is_cancelled) {
                return Err(ErrorKind::TimedOut.into());
            }
            if self.cancel.is_none() {
                self.stream.set_read_timeout(Some(left))?;
            }
            match self.stream.read(buf) {
                Err(e) if self.cancel.is_some() && e.kind() == ErrorKind::WouldBlock => {
                    std::thread::sleep(left.min(Duration::from_millis(20)));
                }
                result => return result,
            }
        }
    }
}

/// `timeout` is for all of it, in seconds.
fn request(home: Home, url: &Url, action: &str, body: &str, timeout: u64, cancel: Option<&Cancel>) -> io::Result<(u16, String)> {
    if !valid(url, home.peer) {
        return Err(ErrorKind::PermissionDenied.into());
    }
    let end = Instant::now() + Duration::from_secs(timeout);
    let port = url.port().unwrap_or(80);
    let mut stream = home.connect(port, if cancel.is_some() { 1 } else { timeout })?;
    let method = if action.is_empty() { "GET" } else { "POST" };
    let path = &url[url::Position::BeforePath..url::Position::AfterQuery];
    write!(stream, "{method} {path} HTTP/1.1\r\nHost: {}:{port}\r\nConnection: close\r\nContent-Length: {}\r\n{action}\r\n{body}", home.peer, body.len())?;
    if cancel.is_some() {
        stream.set_nonblocking(true)?;
    }
    response(BufReader::new(Timed { stream, end, cancel }))
}
fn escape(s: &str) -> String {
    s.chars()
        .filter(|c| !c.is_control())
        .collect::<String>()
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}
pub(super) fn time(s: &str) -> Option<f64> {
    let mut t = s.split(':');
    let h = t.next()?.parse::<u32>().ok()?;
    let m = t.next()?.parse::<u32>().ok()?;
    let sec = t.next()?.parse::<f64>().ok()?;
    (t.next().is_none() && m < 60 && (0.0..60.0).contains(&sec)).then_some(h as f64 * 3600. + m as f64 * 60. + sec)
}
fn clock(t: f64) -> String {
    let t = t as u64;
    format!("{}:{:02}:{:02}", t / 3600, t / 60 % 60, t % 60)
}

struct Controller {
    cancel: Cancel,
    home: Home,
    av: Url,
    rc: Option<Url>,
}
impl Controller {
    fn new(s: &Session) -> Self {
        let d = s.device.borrow();
        let Protocol::Dlna { transport, rendering } = &d.protocol else { unreachable!() };
        Self { cancel: s.cancel.clone(), home: d.home, av: transport.clone(), rc: rendering.clone() }
    }

    fn call(&self, action: &str, args: &[(&str, &str)]) -> std::result::Result<IXmlNode, u16> {
        let (url, service) = if action.ends_with("Volume") || action.ends_with("Mute") { (self.rc.as_ref().ok_or(401u16)?, RC) } else { (&self.av, AV) };
        let mut body = format!(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:{action} xmlns:u=\"{service}\"><InstanceID>0</InstanceID>"
        );
        for (k, v) in args {
            body += &format!("<{k}>{}</{k}>", escape(v))
        }
        body += &format!("</u:{action}></s:Body></s:Envelope>");
        let h = format!("Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPACTION: \"{service}#{action}\"\r\n");
        // Slow volume replies are fine, but must not hold up Stop on exit.
        let patience = if matches!(action, "SetAVTransportURI" | "Play") { 30 } else { 5 };
        let cancel = (service == RC).then_some(&self.cancel);
        if cancel.is_some_and(Cancel::is_cancelled) {
            return Err(0);
        }
        let (status, s) = request(self.home, url, &h, &body, patience, cancel).map_err(|_| 0u16)?;
        let answer = xml(&s);
        if !(200..300).contains(&status) {
            return Err(answer.and_then(|a| get(&a, "errorCode").parse().ok()).unwrap_or(status));
        }
        answer.ok_or(0)
    }
    fn start(&self) -> Result<()> {
        for i in 0..4 {
            match self.call("Play", &[("Speed", "1")]) {
                Ok(_) => return Ok(()),
                Err(701) if i < 3 => std::thread::sleep(Duration::from_secs(1)),
                Err(0) => return Err(LOST),
                _ => return Err(REFUSED),
            }
        }
        Err(REFUSED)
    }
    fn load(&self, server: &Server, title: &str) -> Result<()> {
        let _ = self.call("Stop", &[]);
        let meta = server.didl(&escape(title));
        let load = |s: &str| self.call("SetAVTransportURI", &[("CurrentURI", &server.url), ("CurrentURIMetaData", s)]);
        match load(&meta) {
            Ok(_) => Ok(()),
            Err(0) => Err(LOST),
            // First as a stream in which it cannot move, with all the rest.
            Err(_) if server.timed() => Err(REFUSED),
            Err(_) => load("").map(|_| ()).map_err(|e| if e == 0 { LOST } else { REFUSED }),
        }
    }
    fn sound(&self, tell: &dyn Fn(Event)) {
        let master = [("Channel", "Master")];
        if let Some(level) = self.call("GetVolume", &master).ok().and_then(|n| get(&n, "CurrentVolume").parse::<u8>().ok()) {
            let muted = self.call("GetMute", &master).is_ok_and(|n| matches!(get(&n, "CurrentMute").as_str(), "1" | "true"));
            tell(Event::Volume(level.min(100) as f64, muted));
        }
    }
}

/// How long the TV may take to show the place it has gone to by itself, and to count from it.
const JUMP: Duration = Duration::from_secs(30);

/// Zero on the clock of the TV, in the episode. Most TVs count a stream from where it starts, some by the times inside
/// it; after a jump of their own they go on with the clock they had, or count from there.
struct Clock {
    /// Where the stream it was first given starts.
    base: f64,
    /// What the first sure answer shows holds for the whole stream: after a silence nobody could say.
    zero: Option<f64>,
    /// With the zero before it.
    jump: Option<(Jump, f64)>,
}

impl Clock {
    fn new(base: f64) -> Self {
        Self { base, zero: (base == 0.).then_some(0.), jump: None }
    }
    fn zero(&self) -> f64 {
        self.zero.unwrap_or(self.base)
    }
    fn jumped(&mut self, j: Jump) {
        self.jump = Some((j, self.zero()));
    }
    /// Just jumped: some say that they are stopped for a moment.
    fn moving(&self) -> bool {
        self.jump.is_some_and(|(j, _)| j.since.elapsed() < RESUME)
    }
    /// The place in the episode, if what the TV says makes sense; `expected` is the last one known.
    fn place(&mut self, tv: f64, expected: f64) -> Option<f64> {
        if let Some((j, before)) = self.jump {
            let gone = j.since.elapsed();
            if gone < JUMP {
                let there = j.start - 2. ..=j.start.max(j.to) + 8. + gone.as_secs_f64();
                // A step back can go before the old clock's zero.
                if let Some(zero) = [self.zero(), before, j.start, 0.].into_iter().find(|z| *z <= j.start && there.contains(&(tv + z))) {
                    self.zero = Some(zero);
                    return Some(tv + zero);
                }
                // Still the clock of before. If it lasts, that request was not to move.
                if gone < RESUME {
                    return None;
                }
                self.zero = Some(before);
                return Some(tv + before);
            }
            self.jump = None;
        }
        if let Some(zero) = self.zero {
            return Some(tv + zero);
        }
        let zero = if (tv - expected).abs() < (tv + self.base - expected).abs() { 0. } else { self.base };
        // Zero is what both say before the first picture.
        if tv > 0. && (tv + zero - expected).abs() < 10. {
            self.zero = Some(zero);
        }
        Some(tv + zero)
    }
}

/// TVs that refused a stream in which they could move, and played it without: until the app closes.
static PLAIN: Mutex<Vec<String>> = Mutex::new(vec![]);

fn who(s: &Session) -> String {
    let d = s.device.borrow();
    if d.id.is_empty() { d.home.peer.to_string() } else { d.id.clone() }
}

pub(super) fn play(s: &Session, show: &Show) -> Result<()> {
    let result = control(s, show);
    if result == Err(FIREWALL) || result == Err(REFUSED) || result.is_ok() && s.cancel.is_cancelled() && !s.replacing.is_cancelled() {
        let _ = Controller::new(s).call("Stop", &[]);
    }
    result
}

fn stop(s: &Session) -> Result<()> {
    s.cancel.cancel();
    Ok(())
}

fn control(s: &Session, show: &Show) -> Result<()> {
    let tell = s.tell;
    let mut r = Recovery::new(s, show.duration);
    let tv_id = who(s);
    let known = PLAIN.lock().unwrap().contains(&tv_id);
    let mut plain = known;
    'load: loop {
        r.tick()?;
        if s.cancel.is_cancelled() {
            return Ok(());
        }
        if r.reload && !r.wait(s, true)? {
            return stop(s);
        }
        // One try is enough, however long it takes to open the server.
        r.reload = false;
        while !r.route(s) {
            if !r.wait(s, false)? {
                return stop(s);
            }
        }
        // The confirmation poll or a failed connection may have brought a later seek.
        let mut first = show.index(r.time.at);
        if r.seek && r.time.at > r.reached && show.start(first) <= r.reached && first + 1 < show.count() {
            first += 1;
        }
        let Ok(server) = Server::open(s, show, r.time.at, first, plain) else {
            if !r.wait(s, false)? {
                return stop(s);
            }
            continue;
        };
        lock(&s.receiver).addresses.insert(server.url.clone());
        let mut count = Clock::new(server.base);
        let mut last = None::<Instant>;
        let mut seek = (!show.parts() && r.time.at > 3.).then_some(r.time.at);
        let mut tv = Controller::new(s);
        r.loaded();
        let load = tv.load(&server, &s.episode.title).and_then(|_| {
            if !r.time.paused && !s.cancel.is_cancelled() { tv.start() } else { Ok(()) }
        });
        if load.is_err() {
            // Play may have started before its reply was lost.
            r.check(s, &server, None)?;
        }
        if let Err(e) = load && !r.renewing {
            if e != LOST {
                if server.timed() {
                    plain = true;
                    continue;
                }
                return Err(e);
            }
            if !r.wait(s, false)? {
                return stop(s);
            }
            continue;
        }
        r.heard();
        let mut asked = Instant::now();
        let mut loaded = asked;
        let mut volume = None::<Instant>;
        let (mut started, mut tries) = (false, 0);
        let mut poll = asked;
        loop {
            r.tick()?;
            if let Some(c) = s.command(poll.saturating_duration_since(Instant::now()).min(Duration::from_secs(1))) {
                r.order(c);
                match c {
                    Command::Stop if r.takeover_pending() => return Err(REPLACED),
                    Command::Stop => return stop(s),
                    Command::Pause(p) => {
                        if r.reload || r.renewing {
                            poll = Instant::now();
                        } else if !r.held {
                            if p {
                                r.pause = tv.call("Pause", &[]).is_err();
                            } else {
                                r.pause = tv.start().is_err();
                                loaded = Instant::now();
                            }
                        }
                        asked = Instant::now();
                    }
                    Command::Seek(_) if show.parts() && !r.held => {
                        // Keep r.seek pending until a fresh poll confirms the URI is still ours.
                        poll = Instant::now();
                    }
                    Command::Seek(to) => {
                        seek = Some(to);
                        r.seek = false;
                        tries = 0;
                        asked = Instant::now();
                        poll = asked;
                    }
                    Command::Volume(_) | Command::Mute(_) => {
                        let master = ("Channel", "Master");
                        let ok = if let Command::Volume(v) = c {
                            let _ = tv.call("SetMute", &[master, ("DesiredMute", "0")]);
                            if s.cancel.is_cancelled() {
                                return stop(s);
                            }
                            tv.call("SetVolume", &[master, ("DesiredVolume", &v.round().to_string())])
                        } else {
                            tv.call("SetMute", &[master, ("DesiredMute", if c == Command::Mute(true) { "1" } else { "0" })])
                        };
                        if ok.is_err() {
                            tell(Event::Note("This TV refused the volume change."))
                        }
                        volume = Some(Instant::now());
                    }
                }
            }
            if s.cancel.is_cancelled() || Instant::now() < poll {
                continue;
            }
            poll = Instant::now() + POLL;
            r.check(s, &server, None)?;
            let answer = tv.call("GetTransportInfo", &[]).and_then(|state| tv.call("GetPositionInfo", &[]).map(|at| (state, at)));
            let Ok((state, at)) = answer else {
                loop {
                    if !r.wait(s, false)? {
                        return stop(s);
                    }
                    if r.route(s) {
                        tv = Controller::new(s);
                        break;
                    }
                }
                continue;
            };
            // Count the answer we just received before testing the silence deadline.
            r.heard();
            r.tick()?;
            if let Some(j) = server.jump().filter(|_| !r.seek) {
                count.jumped(j);
                // Until it says so itself, also for a video that has to be sent again.
                (r.time.at, r.time.sure) = (j.start, false);
            }
            let uri = get(&at, "TrackURI");
            let foreign = !uri.is_empty() && uri != "NOT_IMPLEMENTED" && !server.owns(&uri) && !lock(&s.receiver).addresses.contains(&uri);
            if !r.time.paused && !foreign && !r.held {
                r.check(s, &server, Some(loaded))?;
            }
            if r.renewing {
                // Still listen for a takeover and control the buffer. Never reload the expired URL.
                if foreign {
                    // Before the first picture TrackURI may still name the previous app.
                    if started && let Some(Action::Leave(e)) = r.report(Report::Other, &server) {
                        return Err(e);
                    }
                    continue;
                }
                r.clear();
                if r.pause {
                    r.pause = if r.time.paused { tv.call("Pause", &[]).is_err() } else { tv.start().is_err() };
                }
                continue;
            }
            let health = state;
            let state = get(&health, "CurrentTransportState");
            let stopped = matches!(state.as_str(), "STOPPED" | "NO_MEDIA_PRESENT");
            // What happened there while nobody heard it comes before what was asked for here meanwhile.
            let taken = (started || r.seek) && foreign;
            let ended = started && stopped && !server.again();
            if !taken && (r.reload || server.changed(s) && !r.held && !ended) {
                r.reload = true;
                continue 'load;
            }
            if r.seek && !r.held && !taken && !ended {
                if show.parts() {
                    continue 'load;
                }
                seek = Some(r.time.at);
                tries = 0;
                r.seek = false;
            }
            if r.pause && !r.held && !taken {
                if r.time.paused {
                    let _ = tv.call("Pause", &[]);
                } else {
                    let _ = tv.start();
                }
                asked = Instant::now();
                r.pause = false;
                continue;
            }
            let settled = asked.elapsed() >= SETTLE;
            let playing = state == "PLAYING";
            server.playing(playing && !r.time.paused);
            if playing {
                last = Some(Instant::now());
            }
            if playing || state == "TRANSITIONING" {
                r.resume = None;
            } else if let Some(t) = r.resume.filter(|_| !taken) {
                if t.elapsed() >= RESUME {
                    r.reload = true;
                    continue 'load;
                }
                continue;
            }
            if !taken && stopped && (!settled && r.time.paused || count.moving()) {
                continue;
            }
            // Refused without a word: once more, as a stream in which it cannot move.
            if stopped && settled && !started && !r.time.paused && server.timed() && server.waiting().is_none() && !server.trouble(Duration::from_secs(45))
                && (get(&health, "CurrentTransportStatus") == "ERROR_OCCURRED" || loaded.elapsed() >= REFUSAL && server.reached())
            {
                plain = true;
                continue 'load;
            }
            if taken || stopped && settled && (started || r.time.paused || server.trouble(Duration::from_secs(45))) {
                let report = if foreign { Report::Other } else if uri.is_empty() || state == "NO_MEDIA_PRESENT" { Report::Empty } else { Report::Stopped };
                r.dry = server.dry(last);
                match r.report(report, &server) {
                    None => continue,
                    Some(Action::Leave(e)) => return Err(e),
                    Some(Action::Finish) => {
                        tell(Event::Finished);
                        return Ok(());
                    }
                    Some(Action::Reload) => {
                        r.reload = true;
                        continue 'load;
                    }
                    Some(Action::Hold) => {
                        r.held = true;
                        r.time.sure = false;
                    }
                }
            } else if !foreign && (playing || (started || r.time.paused) && state == "PAUSED_PLAYBACK") {
                r.clear();
                r.held = false;
                started = true;
                if plain && !known && playing {
                    let mut list = PLAIN.lock().unwrap();
                    if !list.contains(&tv_id) {
                        list.push(tv_id.clone());
                    }
                }
                if !show.parts() && (settled || r.time.length <= 0.0)
                    && let Some(d) = time(&get(&at, "TrackDuration")).filter(|d| *d > 0.0)
                {
                    r.time.length = d
                }
                if let Some(to) = seek {
                    if tv.call("Seek", &[("Unit", "REL_TIME"), ("Target", &clock(to))]).is_ok() {
                        seek = None;
                        asked = Instant::now()
                    } else {
                        tries += 1;
                        if tries > 10 {
                            seek = None;
                            tell(Event::Note("This TV cannot seek in this file."))
                        }
                    }
                    r.time.sure = false;
                } else {
                    if settled {
                        r.time.paused = !playing;
                    }
                    if let Some(t) = time(&get(&at, "RelTime")).and_then(|t| count.place(t, r.time.at))
                        && (settled || (-2.0..8.0).contains(&(t - r.time.at)))
                    {
                        r.playing(t);
                        server.clock(count.zero(), t);
                    } else {
                        r.time.sure = false;
                    }
                }
            } else {
                r.clear();
                r.time.sure = false;
                if !started && !r.time.paused && loaded.elapsed().as_secs() > 30 && server.waiting().is_none() {
                    if server.timed() {
                        plain = true;
                        continue 'load;
                    }
                    return Err(REFUSED);
                }
            }
            r.time.busy = !r.time.paused && (!started || state == "TRANSITIONING" || seek.is_some());
            tell(Event::Time(r.time));
            if volume.is_none_or(|t| t.elapsed().as_secs() >= 5) {
                tv.sound(tell);
                volume = Some(Instant::now())
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOME: Home = Home { local: Ipv4Addr::new(192, 168, 0, 2), peer: Ipv4Addr::new(192, 168, 0, 3) };

    #[test]
    fn who_answers_the_search() {
        let at = |s: &str| location(format!("HTTP/1.1 200 OK\r\nST: x\r\nLocation: {s}\r\n\r\n").as_bytes(), HOME.peer).map(String::from);
        assert_eq!(at("http://192.168.0.3:9197/dmr").as_deref(), Some("http://192.168.0.3:9197/dmr"));
        for no in ["http://192.168.0.4/dmr", "https://192.168.0.3/dmr", "http://tv.example/dmr", "http://a:b@192.168.0.3/", "file:///c:/x", ""] {
            assert_eq!(at(no), None, "{no}");
        }
        assert!(location(b"\xff\xfe", HOME.peer).is_none());
    }

    #[test]
    fn descriptions() {
        let url = Url::parse("http://192.168.0.3:9197/dmr").unwrap();
        let service = |kind: &str, to: &str| format!("<service><serviceType>urn:schemas-upnp-org:service:{kind}:1</serviceType><controlURL>{to}</controlURL></service>");
        let page = |base: &str, list: &str| {
            format!(
                "<?xml version=\"1.0\"?>\n<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:sec=\"http://www.sec.co.kr/dlna\">{base}<device><friendlyName>[TV] Room &amp; more</friendlyName><UDN>uuid:1</UDN><serviceList>{list}</serviceList></device></root>"
            )
        };
        let both = service("RenderingControl", "/upnp/control/RenderingControl1") + &service("AVTransport", "/upnp/control/AVTransport1") + &service("AVTransport", "/second");
        let to = |s: &str| match parse(s, HOME, &url).map(|d| (d.name, d.id, d.protocol)) {
            Some((name, id, Protocol::Dlna { transport, rendering })) => Some((name, id, transport.to_string(), rendering.map(String::from))),
            _ => None,
        };
        let good = ("[TV] Room & more".to_string(), "uuid:1".to_string(), "http://192.168.0.3:9197/upnp/control/AVTransport1".to_string(), Some("http://192.168.0.3:9197/upnp/control/RenderingControl1".to_string()));
        assert_eq!(to(&page("", &both)), Some(good.clone()));
        // Another machine named as the base is ignored; as the place to control, it leaves nothing to control.
        assert_eq!(to(&page("<URLBase>http://192.168.0.9/</URLBase>", &both)), Some(good));
        assert_eq!(to(&page("<URLBase>http://192.168.0.3:80/</URLBase>", &both)).unwrap().2, "http://192.168.0.3/upnp/control/AVTransport1");
        assert_eq!(to(&page("", &service("AVTransport", "http://192.168.0.9/control"))), None);
        assert_eq!(to(&page("", &service("RenderingControl", "/x"))), None);
        for no in ["", "hello", "<root><device>", "<!DOCTYPE root [<!ENTITY a SYSTEM \"file:///c:/windows/win.ini\">]><root>&a;</root>"] {
            assert_eq!(to(no), None, "{no}");
        }
        let xxe = page("", &both).replace("<root", "<!DocType root [<!ENTITY a SYSTEM \"http://192.168.0.9/\">]><root");
        assert_eq!(to(&xxe), None);
        assert_eq!(to(&("<a>".repeat(200) + &page("", &both).replace("<?xml version=\"1.0\"?>", "") + &"</a>".repeat(200))), None);
    }

    #[test]
    fn answers() {
        let read = |s: &str| response(s.as_bytes()).ok();
        let ok = Some((200, "hello".to_string()));
        assert_eq!(read("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello, there"), ok);
        assert_eq!(read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2;x=y\r\nhe\r\n3\r\nllo\r\n0\r\n\r\n"), ok);
        assert_eq!(read("HTTP/1.0 200 OK\r\n\r\nhello"), ok);
        assert_eq!(read("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\ncontent-length: 5\r\n\r\nhello"), ok);
        for no in ["", "HTTP/1.1", "HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\nhello", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n", "HTTP/1.1 200 OK\r\nContent-Length: -1\r\n\r\n"] {
            assert_eq!(read(no), None, "{no}");
        }
        let long = "x".repeat(600 << 10);
        assert_eq!(read(&format!("HTTP/1.1 200 OK\r\n\r\n{long}")), None);
        assert_eq!(read(&format!("HTTP/1.1 200 OK\r\nContent-Length: {}\r\n\r\n{long}", long.len())), None);
        assert_eq!(read(&format!("HTTP/1.1 200 {long}")), None);
        assert_eq!(read(&("HTTP/1.1 200 OK\r\n".to_string() + &"a: b\r\n".repeat(200) + "\r\n")), None);
    }

    /// What the clock of a TV means, one answer after the other.
    #[test]
    fn the_place_in_the_episode() {
        let play = |c: &mut Clock, said: &[(f64, f64)]| said.iter().map(|(tv, expected)| c.place(*tv, *expected)).collect::<Vec<_>>();
        // Started in the middle: some count from where the stream begins, some from the clock inside it.
        for said in [5.0, 605.0] {
            assert_eq!(Clock::new(600.0).place(said, 604.0), Some(605.0));
        }
        // Three minutes went by unheard, and what was expected stood still.
        assert_eq!(play(&mut Clock::new(300.0), &[(2.0, 302.5), (182.0, 302.0)]), [Some(302.0), Some(482.0)]);
        let mut c = Clock::new(300.0);
        assert_eq!((c.place(0.0, 301.0), c.zero), (Some(300.0), None));
        assert_eq!(play(&mut c, &[(302.0, 302.5), (700.0, 302.0)]), [Some(302.0), Some(700.0)]);

        let ago = |start: f64, secs: u64| Jump { start, to: start + 3.0, since: Instant::now().checked_sub(Duration::from_secs(secs)).unwrap() };
        // From the start or from the middle, then a jump of the TV: it keeps its clock, or counts from there.
        for (base, before) in [(0.0, 100.0), (600.0, 40.0)] {
            for (start, kept) in [(1000.0, 1000.0 - base), (800.0, 800.0 - base)] {
                for said in [[kept, kept + 4.0], [0.0, 4.0], [0.0, kept + 4.0]] {
                    let mut c = Clock::new(base);
                    assert_eq!(c.place(before, base + before), Some(base + before));
                    c.jumped(ago(start, 0));
                    // It still says where it was: nothing to tell yet.
                    if base == 0.0 {
                        assert_eq!(c.place(before + 1.0, start), None);
                    }
                    assert_eq!(play(&mut c, &[(said[0], start), (said[1], start)]), [Some(start), Some(start + 4.0)], "{base} {start} {said:?}");
                    // It holds from then on, also after a silence.
                    c.jump = None;
                    assert_eq!(c.place(said[1] + 200.0, start + 4.0), Some(start + 204.0));
                }
            }
        }
        // The arrows of a remote count as its TV does: resumed at 20:00, it shows 1:00 and asks for 1:10.
        let mut c = Clock::new(1200.0);
        assert_eq!((c.place(60.0, 1260.0), c.zero()), (Some(1260.0), 1200.0));
        c.jumped(ago(1266.0, 1));
        assert_eq!(c.zero(), 1200.0, "until it says where it is");
        assert_eq!((c.place(73.0, 1269.0), c.zero()), (Some(1273.0), 1200.0));
        // Some start again from zero.
        c.jumped(ago(1278.0, 1));
        assert_eq!((c.place(3.0, 1281.0), c.zero()), (Some(1281.0), 1278.0));
        // One that reads the times inside the stream.
        let mut c = Clock::new(1200.0);
        assert_eq!((c.place(1260.0, 1260.0), c.zero()), (Some(1260.0), 0.0));
        // Backwards, and twice in a row.
        let mut c = Clock::new(0.0);
        c.jumped(ago(60.0, 1));
        assert_eq!(c.place(61.0, 60.0), Some(61.0));
        c.jumped(ago(20.0, 0));
        assert_eq!(play(&mut c, &[(62.0, 20.0), (21.0, 20.0)]), [None, Some(21.0)]);
        // Only a look at another place: it goes on where it was.
        let mut c = Clock::new(0.0);
        c.jumped(ago(900.0, 7));
        assert_eq!(play(&mut c, &[(110.0, 900.0), (111.0, 110.0)]), [Some(110.0), Some(111.0)]);
    }

    #[test]
    fn times() {
        assert_eq!((time("1:02:03"), time("00:00:04.500"), time("0:00:00")), (Some(3723.0), Some(4.5), Some(0.0)));
        for no in ["NOT_IMPLEMENTED", "", "1:2", "0:60:00", "0:00:60", "0:00:-1", "1:2:3:4", "0:0:NaN"] {
            assert_eq!(time(no), None, "{no}");
        }
        assert_eq!((clock(3723.9), clock(0.0)), ("1:02:03".into(), "0:00:00".into()));
        assert!(near_end(1195.0, 1200.0) && !near_end(1000.0, 1200.0) && !near_end(5.0, 0.0));
        assert_eq!(escape("a<b> & \"c\"\n'"), "a&lt;b&gt; &amp; &quot;c&quot;&apos;");
    }
}
