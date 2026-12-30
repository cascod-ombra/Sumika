//! Cast v2 with the Default Media Receiver. One TLS channel carries all four namespaces.
use super::{media::Show, server::Server, *};
use native_tls::{TlsConnector, TlsStream};
use serde_json::json;
use std::io::{ErrorKind, Read, Write};
use std::net::TcpStream;

const MAX: usize = 64 * 1024;
const RECEIVER: &str = "receiver-0";
const SENDER: &str = "sender-0";
const APP: &str = "CC1AD845";
const CONNECTION: &str = "urn:x-cast:com.google.cast.tp.connection";
const HEART: &str = "urn:x-cast:com.google.cast.tp.heartbeat";
const CONTROL: &str = "urn:x-cast:com.google.cast.receiver";
const MEDIA: &str = "urn:x-cast:com.google.cast.media";
const PING: Duration = SILENCE;
const BAD: &str = "The TV sent an invalid Cast message.";

fn varint(bytes: &mut &[u8]) -> Option<usize> {
    let mut n = 0;
    for shift in (0..35).step_by(7) {
        let (&b, rest) = bytes.split_first()?;
        *bytes = rest;
        if shift == 28 && b > 15 {
            return None;
        }
        n |= ((b & 127) as usize) << shift;
        if b < 128 {
            return Some(n);
        }
    }
    None
}
pub(super) fn encode(src: &str, dst: &str, ns: &str, v: &Value) -> Result<Vec<u8>> {
    let mut out = vec![0, 0, 0, 0, 8, 0];
    let payload = v.to_string();
    for (field, s) in [(2, src), (3, dst), (4, ns), (6, &payload)] {
        if field == 6 {
            out.extend([40, 0])
        }
        out.push(field * 8 + 2);
        let mut n = s.len();
        if n > MAX {
            return Err(BAD);
        }
        while n >= 128 {
            out.push(n as u8 | 128);
            n >>= 7
        }
        out.push(n as u8);
        out.extend(s.as_bytes());
    }
    let len = out.len() - 4;
    if len > MAX {
        return Err(BAD);
    }
    out[..4].copy_from_slice(&(len as u32).to_be_bytes());
    Ok(out)
}

#[derive(Debug)]
pub(super) struct Message {
    pub src: String,
    pub dst: String,
    pub ns: String,
    pub data: Value,
}

/// Nothing when the bytes are not a message; one that is not JSON has empty data.
pub(super) fn decode(mut b: &[u8]) -> Option<Message> {
    if b.len() > MAX {
        return None;
    }
    let mut fields = [None; 7];
    let (mut kind, mut bytes) = (0, false);
    while !b.is_empty() {
        let key = varint(&mut b)?;
        let field = key >> 3;
        if field == 0 {
            return None;
        }
        match key & 7 {
            0 => {
                let n = varint(&mut b)?;
                if field == 5 {
                    kind = n;
                }
            }
            2 => {
                let len = varint(&mut b)?;
                let (s, next) = b.split_at_checked(len)?;
                b = next;
                bytes |= field == 7;
                if matches!(field, 2 | 3 | 4 | 6) {
                    fields[field] = Some(s);
                }
            }
            1 => b = b.get(8..)?,
            5 => b = b.get(4..)?,
            _ => return None,
        }
    }
    // The text can be missing only when there are bytes in its place.
    if fields[6].is_none() && !bytes {
        return None;
    }
    let text = |i: usize| String::from_utf8(fields[i]?.to_vec()).ok();
    let data = fields[6].filter(|_| kind == 0).and_then(|d| serde_json::from_slice(d).ok()).unwrap_or_default();
    Some(Message { src: text(2)?, dst: text(3)?, ns: text(4)?, data })
}

struct Wire {
    stream: TlsStream<TcpStream>,
    buffer: Vec<u8>,
}
impl Wire {
    fn new(home: Home, port: u16) -> Result<Self> {
        if !network::private(home.peer) {
            return Err(LOST);
        }
        let socket = home.connect(port, 5).map_err(|_| LOST)?;
        // Receivers use self-signed certificates. Never share this connector with the web client.
        let tls = TlsConnector::builder().danger_accept_invalid_certs(true).danger_accept_invalid_hostnames(true).use_sni(false).build().map_err(|_| LOST)?;
        let stream = tls.connect(&home.peer.to_string(), socket).map_err(|_| LOST)?;
        stream.get_ref().set_read_timeout(Some(Duration::from_millis(150))).map_err(|_| LOST)?;
        Ok(Self { stream, buffer: vec![] })
    }
    fn send(&mut self, dst: &str, ns: &str, v: Value) -> Result<()> {
        self.stream.write_all(&encode(SENDER, dst, ns, &v)?).map_err(|_| LOST)
    }
    fn read(&mut self) -> Result<Option<Message>> {
        let mut buf = [0; 8192];
        loop {
            let needed = if self.buffer.len() < 4 {
                4
            } else {
                let len = u32::from_be_bytes(self.buffer[..4].try_into().unwrap()) as usize;
                if !(1..=MAX).contains(&len) {
                    return Err(BAD);
                }
                len + 4
            };
            if self.buffer.len() == needed {
                let got = decode(&self.buffer[4..]).ok_or(BAD)?;
                self.buffer.clear();
                return Ok(Some(got));
            }
            let n = (needed - self.buffer.len()).min(buf.len());
            match self.stream.read(&mut buf[..n]) {
                Ok(0) => return Err(LOST),
                Ok(n) => self.buffer.extend(&buf[..n]),
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => return Ok(None),
                Err(_) => return Err(LOST),
            }
        }
    }
}

/// What is known of the TV, kept across a reconnection.
struct State {
    recovery: Recovery,
    missing: bool,
    finished: bool,
    request: u64,
    /// The app that plays on the TV, and where to talk to it.
    session: String,
    /// The one of the episode before, until ours is known: it is still playing if this one is stopped so early.
    inherited: String,
    transport: String,
    media: Option<i64>,
    /// The request that loaded the video, and when.
    load: Option<(u64, Instant)>,
    /// An empty status or the previous video suggests a lost LOAD, not a blocked fetch.
    ignored: bool,
    launched: bool,
    /// Of this connection: the app was greeted; the video answered.
    joined: bool,
    ready: bool,
}

impl State {
    fn request(&mut self, w: &mut Wire, receiver: bool, mut data: Value) -> Result<()> {
        self.request += 1;
        data["requestId"] = json!(self.request);
        if receiver {
            return w.send(RECEIVER, CONTROL, data);
        }
        if let Some(id) = self.media {
            data["mediaSessionId"] = json!(id);
        }
        w.send(&self.transport, MEDIA, data)
    }

    fn receiver(&mut self, w: &mut Wire, s: &Session, show: &Show, server: &Server, data: &Value) -> Result<()> {
        if lock(&s.receiver).replaced {
            return Err(REPLACED);
        }
        let status = &data["status"];
        let volume = &status["volume"];
        if let Some(level) = volume["level"].as_f64() {
            (s.tell)(Event::Volume((level * 100.0).clamp(0.0, 100.0), volume["muted"] == true));
        }
        let mut apps = status["applications"].as_array().into_iter().flatten();
        let Some(app) = apps.clone().find(|a| a["appId"] == APP) else {
            if !self.session.is_empty() {
                self.missing = true;
                let report = if apps.any(|a| a["isIdleScreen"] != true) { Report::Other } else { Report::Empty };
                return self.stopped(report, server);
            }
            if !self.launched {
                self.launched = true;
                self.request(w, true, json!({ "type": "LAUNCH", "appId": APP }))?;
            }
            return Ok(());
        };
        let session = app["sessionId"].as_str().filter(|v| !v.is_empty()).ok_or(BAD)?;
        if !self.session.is_empty() && session != self.session {
            self.missing = true;
            return self.stopped(Report::Other, server);
        }
        if std::mem::take(&mut self.missing) {
            self.recovery.clear();
        }
        if self.joined {
            return Ok(());
        }
        self.joined = true;
        self.session = session.into();
        lock(&s.receiver).session.clone_from(&self.session);
        self.transport = app["transportId"].as_str().filter(|v| !v.is_empty()).ok_or(BAD)?.into();
        w.send(&self.transport, CONNECTION, json!({ "type": "CONNECT", "origin": {} }))?;
        if let Some((_, since)) = &mut self.load {
            // Here again after the line dropped: the video is still there.
            *since = Instant::now();
            return self.request(w, false, json!({ "type": "GET_STATUS" }));
        }
        self.load(w, s, show, server)
    }

    fn load(&mut self, w: &mut Wire, s: &Session, show: &Show, server: &Server) -> Result<()> {
        self.media = None;
        self.ready = false;
        self.ignored = false;
        self.recovery.loaded();
        let e = &s.episode;
        let mut media = json!({ "contentId": server.url, "contentType": server.mime(), "streamType": "BUFFERED", "metadata": { "metadataType": 0, "title": e.title } });
        if self.recovery.time.length > 0.0 {
            media["duration"] = json!(self.recovery.time.length);
        }
        // Without these the TV takes the pieces for MPEG-TS.
        if let Some(pictures) = show.pictures {
            media["hlsVideoSegmentFormat"] = json!(pictures);
        }
        if let Some(sound) = show.sound {
            media["hlsSegmentFormat"] = json!(sound);
        }
        if let Some(sub) = &server.sub {
            media["tracks"] = json!([{ "trackId": 1, "type": "TEXT", "subtype": "SUBTITLES", "trackContentId": sub, "trackContentType": "text/vtt", "name": "Subtitles", "language": "und" }]);
        }
        let mut load = json!({ "type": "LOAD", "sessionId": self.session, "media": media, "autoplay": !self.recovery.time.paused, "currentTime": self.recovery.time.at });
        if server.sub.is_some() {
            load["activeTrackIds"] = json!([1]);
        }
        self.request(w, false, load)?;
        lock(&s.receiver).addresses.insert(server.url.clone());
        self.load = Some((self.request, Instant::now()));
        Ok(())
    }

    fn stopped(&mut self, report: Report, server: &Server) -> Result<()> {
        server.playing(false);
        match self.recovery.report(report, server) {
            Some(Action::Leave(e)) => return Err(e),
            Some(Action::Finish) => self.finished = true,
            Some(Action::Reload) => self.recovery.reload = true,
            Some(Action::Hold) => self.recovery.held = true,
            None => {}
        }
        Ok(())
    }

    fn status(&mut self, data: &Value, server: &Server, s: &Session) -> Result<()> {
        if self.missing {
            return Ok(());
        }
        let answer = self.load.is_some_and(|l| data["requestId"] == l.0);
        self.ignored = false;
        // Empty replies do not prove a lost LOAD while the TV is fetching the video.
        let limit = if server.reached() { PATIENCE } else { CONTACT };
        let overdue = self.load.is_some_and(|(_, sent)| sent.elapsed() >= limit) && server.waiting().is_none();
        let Some(status) = data["status"].as_array().and_then(|a| a.first()) else {
            if self.media.is_some() || answer {
                self.ready = true;
                self.stopped(Report::Empty, server)?;
            } else {
                self.ignored = true;
                if overdue {
                    return Err(REFUSED);
                }
            }
            return Ok(());
        };
        let content = status["media"]["contentId"].as_str();
        let loading = status["playerState"] == "LOADING" || status["extendedStatus"]["playerState"] == "LOADING";
        // Until ours is loaded, what the TV says may be about the video before.
        if self.media.is_none() && !answer && content != Some(&server.url) {
            if loading {
                self.ready = false;
                self.recovery.clear();
                return Ok(());
            }
            if content.is_some_and(|id| {
                let receiver = lock(&s.receiver);
                // On the very first LOAD there was no previous video of ours to protect.
                receiver.addresses.len() > 1 && !receiver.addresses.contains(id)
            }) {
                return self.stopped(Report::Other, server);
            }
            self.ignored = true;
            return if overdue { Err(REFUSED) } else { Ok(()) };
        }
        let id = status["mediaSessionId"].as_i64().ok_or(BAD)?;
        self.ready = !loading;
        if self.media.is_some_and(|known| known != id) || content.is_some_and(|v| !server.owns(v)) {
            return self.stopped(Report::Other, server);
        }
        self.media = Some(id);
        let state = status["playerState"].as_str().unwrap_or_default();
        if state == "IDLE" {
            let report = match status["idleReason"].as_str() {
                Some("FINISHED") => Report::Finished,
                Some("ERROR") => Report::Error,
                Some("INTERRUPTED") => Report::Interrupted,
                Some("CANCELLED") => Report::Cancelled,
                None if status["extendedStatus"]["playerState"] == "LOADING" => {
                    self.recovery.clear();
                    return Ok(());
                }
                _ if content.is_none() => Report::Empty,
                _ => Report::Stopped,
            };
            return self.stopped(report, server);
        }
        let r = &mut self.recovery;
        r.clear();
        if let Some(d) = status["media"]["duration"].as_f64().filter(|v| *v > 0.0) {
            r.time.length = d;
        }
        if matches!(state, "PLAYING" | "BUFFERING" | "LOADING") {
            r.resume = None;
        }
        server.playing(state == "PLAYING" && !r.time.paused);
        if r.seek || r.pause || r.resume.is_some() {
            return Ok(());
        }
        r.time.busy = !matches!(state, "PLAYING" | "PAUSED");
        if !r.time.busy && let Some(at) = status["currentTime"].as_f64() {
            r.time.paused = state == "PAUSED";
            r.held = false;
            r.playing(at);
        } else {
            r.time.sure = false;
        }
        (s.tell)(Event::Time(r.time));
        Ok(())
    }

    fn command(&mut self, w: &mut Wire, c: Command) -> Result<()> {
        let msg = match c {
            Command::Pause(p) => json!({ "type": if p { "PAUSE" } else { "PLAY" } }),
            Command::Seek(to) => json!({ "type": "SEEK", "currentTime": to }),
            Command::Volume(v) => json!({ "type": "SET_VOLUME", "volume": { "level": v / 100.0, "muted": false } }),
            Command::Mute(m) => json!({ "type": "SET_VOLUME", "volume": { "muted": m } }),
            Command::Stop => json!({ "type": "STOP" }),
        };
        self.request(w, matches!(c, Command::Volume(_) | Command::Mute(_)), msg)
    }

    fn ours(&self) -> &str {
        if self.session.is_empty() { &self.inherited } else { &self.session }
    }

    /// Stops the video, or the app if the video is not there yet, and waits a moment for the answer: closing
    /// the line with something unread could take the "stop" away with it.
    fn leave(&mut self, w: &mut Wire) -> Result<()> {
        if self.missing || self.ours().is_empty() || self.recovery.takeover_pending() {
            return Ok(());
        }
        // Back on a line that dropped, the app may not have answered yet: the TV itself can close it.
        if self.joined && self.media.is_some() {
            self.command(w, Command::Stop)?;
        } else {
            self.request(w, true, json!({ "type": "STOP", "sessionId": self.ours() }))?;
        }
        let end = Instant::now() + Duration::from_secs(1);
        while Instant::now() < end {
            if w.read()?.is_some_and(|m| m.data["requestId"] == self.request) {
                break;
            }
        }
        Ok(())
    }

    fn run(&mut self, w: &mut Wire, s: &Session, show: &Show, server: &Server) -> Result<()> {
        (self.joined, self.ready) = (false, false);
        w.send(RECEIVER, CONNECTION, json!({ "type": "CONNECT", "origin": {} }))?;
        self.request(w, true, json!({ "type": "GET_STATUS" }))?;
        let mut heard = Instant::now();
        let (mut ping, mut poll) = (heard, heard);
        loop {
            self.recovery.tick()?;
            if self.finished {
                (s.tell)(Event::Finished);
                return Ok(());
            }
            if s.cancel.is_cancelled() {
                return if s.replacing.is_cancelled() { Ok(()) } else { self.leave(w) };
            }
            while let Some(c) = s.command(Duration::ZERO) {
                if c == Command::Stop {
                    return if s.replacing.is_cancelled() { Ok(()) } else { self.leave(w) };
                }
                self.recovery.order(c);
                if matches!(c, Command::Volume(_) | Command::Mute(_)) {
                    self.command(w, c)?;
                }
            }
            if self.recovery.resume.is_some_and(|t| t.elapsed() >= RESUME) || server.changed(s) && !self.recovery.held {
                self.recovery.reload = true;
            }
            // LOADING can persist without a media id or even a connection to this PC.
            let since = self.load.filter(|_| !self.recovery.time.paused && !self.ignored && !self.missing).map(|l| l.1);
            self.recovery.check(s, server, since)?;
            if self.recovery.reload && !self.recovery.renewing {
                if !self.recovery.wait(s, true)? {
                    return if s.replacing.is_cancelled() { Ok(()) } else { self.leave(w) };
                }
                if server.changed(s) {
                    return Err(LOST);
                }
                if self.missing {
                    self.joined = false;
                    self.session.clear();
                    self.transport.clear();
                    self.load = None;
                    self.media = None;
                    self.ready = false;
                    self.recovery.loaded();
                    self.request(w, true, json!({ "type": "LAUNCH", "appId": APP }))?;
                } else {
                    self.load(w, s, show, server)?;
                }
                heard = Instant::now();
                continue;
            }
            if self.ready && !self.recovery.held && !self.missing {
                if self.recovery.seek {
                    self.command(w, Command::Seek(self.recovery.time.at))?;
                    self.recovery.seek = false;
                }
                if self.recovery.pause {
                    self.command(w, Command::Pause(self.recovery.time.paused))?;
                    self.recovery.pause = false;
                }
            }
            if heard.elapsed() > SILENCE * 3 {
                return Err(LOST);
            }
            if ping.elapsed() >= PING {
                w.send(RECEIVER, HEART, json!({ "type": "PING" }))?;
                self.request(w, true, json!({ "type": "GET_STATUS" }))?;
                ping = Instant::now();
            }
            if self.joined && !self.missing && poll.elapsed() >= CONFIRM {
                self.request(w, false, json!({ "type": "GET_STATUS" }))?;
                poll = Instant::now();
            }
            let Some(msg) = w.read()? else { continue };
            if msg.dst != SENDER && msg.dst != "*" {
                continue;
            }
            let kind = msg.data["type"].as_str().unwrap_or_default();
            match (msg.ns.as_str(), kind) {
                (HEART, "PING") => w.send(&msg.src, HEART, json!({ "type": "PONG" }))?,
                (CONTROL, "RECEIVER_STATUS") if msg.src == RECEIVER => {
                    self.receiver(w, s, show, server, &msg.data)?;
                    if !self.joined || self.missing {
                        self.recovery.heard();
                        heard = Instant::now();
                    }
                }
                (MEDIA, "MEDIA_STATUS") if msg.src == self.transport => {
                    self.recovery.heard();
                    heard = Instant::now();
                    self.status(&msg.data, server, s)?;
                }
                (CONNECTION, "CLOSE") => return Err(LOST),
                (MEDIA, "LOAD_CANCELLED") => return Err(REPLACED),
                (CONTROL, "LAUNCH_ERROR") | (MEDIA, "LOAD_FAILED") => return Err(REFUSED),
                (_, "INVALID_REQUEST") if !self.ready => return Err(REFUSED),
                (_, "INVALID_REQUEST") => (s.tell)(Event::Note("The TV refused that command.")),
                _ => {}
            }
        }
    }
}

fn wire(s: &Session) -> Result<Wire> {
    let d = s.device.borrow();
    let Protocol::Cast(port) = d.protocol else { unreachable!() };
    Wire::new(d.home, port)
}

pub(super) fn play(s: &Session, show: &Show) -> Result<()> {
    let mut state = State {
        recovery: Recovery::new(s, show.duration), missing: false, finished: false,
        request: 0, session: String::new(), inherited: lock(&s.receiver).session.clone(), transport: String::new(), media: None,
        load: None, ignored: false, launched: false, joined: false, ready: false,
    };
    let mut server = None::<Server>;
    loop {
        state.recovery.tick()?;
        if state.recovery.route(s) {
            if !state.recovery.renewing && server.as_ref().is_none_or(|v| v.changed(s)) {
                server = Server::open(s, show, 0., 0, false).ok();
                state.load = None;
                state.media = None;
                state.recovery.reload = false;
            }
            if let Some(v) = &server && let Ok(mut w) = wire(s) {
                let result = state.run(&mut w, s, show, v);
                if state.recovery.takeover_pending() && (result.is_ok() || s.cancel.is_cancelled()) {
                    return Err(REPLACED);
                }
                // A lost LOAD can leave the preceding episode playing in our receiver.
                let previous = !state.inherited.is_empty() && state.session == state.inherited;
                if matches!(result, Err(FIREWALL | BAD)) || result == Err(REFUSED) && previous && state.media.is_none() {
                    let _ = state.leave(&mut w);
                }
                if result != Err(LOST) {
                    return result;
                }
                // A failed video request can also make the receiver go silent.
                // Keep the source error so the player can renew an expired URL.
                state.recovery.check(s, v, None)?;
                if state.recovery.expired {
                    return result;
                }
                if state.session.is_empty() {
                    state.launched = false;
                }
            }
        }
        if !state.recovery.wait(s, false)? {
            if state.recovery.takeover_pending() {
                return Err(REPLACED);
            }
            if !s.replacing.is_cancelled() && !state.ours().is_empty() && let Ok(mut w) = wire(s) {
                state.joined = false;
                w.send(RECEIVER, CONNECTION, json!({ "type": "CONNECT", "origin": {} }))?;
                let _ = state.leave(&mut w);
            }
            return Ok(());
        }
    }
}

#[test]
fn protobuf() {
    let v = json!({"type":"PING","padding":"abc".repeat(300)});
    let f = encode("a", "b", HEART, &v).unwrap();
    assert_eq!(decode(&f[4..]).unwrap().data, v);
    for n in 4..f.len() {
        assert!(decode(&f[4..n]).is_none())
    }
    assert_eq!(decode(b"\x08\0\x12\x01a\x1a\x01b\x22\x01c\x28\x01\x3a\x01\xff").unwrap().data, Value::Null);
    assert!(decode(&[18, 255, 255, 255, 255, 255, 1]).is_none());
    assert!(decode(&vec![0; MAX + 1]).is_none());
    assert!(encode("a", "b", HEART, &json!("x".repeat(MAX))).is_err())
}
