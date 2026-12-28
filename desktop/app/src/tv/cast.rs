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
const PING: Duration = Duration::from_secs(if cfg!(test) { 1 } else { 5 });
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
#[derive(Default)]
struct State {
    request: u64,
    /// The app that plays on the TV, and where to talk to it.
    session: String,
    transport: String,
    media: Option<i64>,
    position: f64,
    duration: f64,
    /// The request that loaded the video, and when.
    load: Option<(u64, Instant)>,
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
        let status = &data["status"];
        let volume = &status["volume"];
        if let Some(level) = volume["level"].as_f64() {
            (s.tell)(Event::Volume((level * 100.0).clamp(0.0, 100.0), volume["muted"] == true));
        }
        let mut apps = status["applications"].as_array().into_iter().flatten();
        let Some(app) = apps.clone().find(|a| a["appId"] == APP) else {
            if !self.session.is_empty() {
                return Err(if apps.any(|a| a["isIdleScreen"] != true) { REPLACED } else { STOPPED });
            }
            if !self.launched {
                self.launched = true;
                self.request(w, true, json!({ "type": "LAUNCH", "appId": APP }))?;
            }
            return Ok(());
        };
        let session = app["sessionId"].as_str().filter(|v| !v.is_empty()).ok_or(BAD)?;
        if !self.session.is_empty() && session != self.session {
            return Err(REPLACED);
        }
        if self.joined {
            return Ok(());
        }
        self.joined = true;
        self.session = session.into();
        self.transport = app["transportId"].as_str().filter(|v| !v.is_empty()).ok_or(BAD)?.into();
        w.send(&self.transport, CONNECTION, json!({ "type": "CONNECT", "origin": {} }))?;
        if self.load.is_some() {
            // Here again after the line dropped: the video is still there.
            return self.request(w, false, json!({ "type": "GET_STATUS" }));
        }
        let e = &s.episode;
        let mut media = json!({ "contentId": server.url, "contentType": server.mime(), "streamType": "BUFFERED", "metadata": { "metadataType": 0, "title": e.title } });
        if self.duration > 0.0 {
            media["duration"] = json!(self.duration);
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
        let mut load = json!({ "type": "LOAD", "sessionId": session, "media": media, "autoplay": !e.paused, "currentTime": e.position });
        if server.sub.is_some() {
            load["activeTrackIds"] = json!([1]);
        }
        self.request(w, false, load)?;
        self.load = Some((self.request, Instant::now()));
        Ok(())
    }

    /// Whether the video got to its end.
    fn status(&mut self, data: &Value, server: &Server, tell: &dyn Fn(Event)) -> Result<bool> {
        let Some(status) = data["status"].as_array().and_then(|a| a.first()) else {
            return match self.media {
                None => Ok(false),
                // It ended while the line was down.
                Some(_) if near_end(self.position, self.duration) => {
                    tell(Event::Finished);
                    Ok(true)
                }
                Some(_) => Err(STOPPED),
            };
        };
        let id = status["mediaSessionId"].as_i64().ok_or(BAD)?;
        if self.media.is_some_and(|known| known != id) {
            return Err(REPLACED);
        }
        let content = status["media"]["contentId"].as_str();
        let answer = self.load.is_some_and(|l| data["requestId"] == l.0);
        // Until ours is loaded, what the TV says may be about the video before.
        if self.media.is_none() && !answer && content != Some(&server.url) {
            return Ok(false);
        }
        if content.is_some_and(|v| !server.owns(v)) {
            return Err(REPLACED);
        }
        self.media = Some(id);
        self.ready = true;
        let state = status["playerState"].as_str().unwrap_or_default();
        if state == "IDLE" {
            return match status["idleReason"].as_str() {
                Some("FINISHED") => {
                    tell(Event::Finished);
                    Ok(true)
                }
                Some("ERROR") => Err(REFUSED),
                Some("INTERRUPTED") => Err(REPLACED),
                // Without a reason it has not started yet.
                None if status["extendedStatus"]["playerState"] == "LOADING" => Ok(false),
                _ => Err(STOPPED),
            };
        }
        if let Some(d) = status["media"]["duration"].as_f64().filter(|v| *v > 0.0) {
            self.duration = d;
        }
        if let Some(at) = status["currentTime"].as_f64() {
            let sure = matches!(state, "PLAYING" | "PAUSED");
            if sure {
                self.position = at;
            } else {
                server.starved()?;
            }
            tell(Event::Time(Time { at, length: self.duration, paused: state == "PAUSED", busy: matches!(state, "BUFFERING" | "LOADING"), sure }));
        }
        Ok(false)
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

    /// Stops the video, or the app if the video is not there yet, and waits a moment for the answer: closing
    /// the line with something unread could take the "stop" away with it.
    fn leave(&mut self, w: &mut Wire) -> Result<()> {
        if self.session.is_empty() {
            return Ok(());
        }
        // Back on a line that dropped, the app may not have answered yet: the TV itself can close it.
        if self.joined && self.media.is_some() {
            self.command(w, Command::Stop)?;
        } else {
            self.request(w, true, json!({ "type": "STOP", "sessionId": self.session }))?;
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
        let start = Instant::now();
        let (mut ping, mut heard, mut poll) = (start, start, start);
        loop {
            if s.cancel.is_cancelled() {
                return self.leave(w);
            }
            while self.ready
                && let Some(c) = s.command(Duration::ZERO)
            {
                if c == Command::Stop {
                    return self.leave(w);
                }
                self.command(w, c)?;
            }
            if let Some((_, since)) = self.load {
                server.check(since)?;
            }
            if heard.elapsed() > SILENCE || !self.ready && start.elapsed() > SILENCE * 2 {
                return Err(LOST);
            }
            if ping.elapsed() >= PING {
                w.send(RECEIVER, HEART, json!({ "type": "PING" }))?;
                self.request(w, true, json!({ "type": "GET_STATUS" }))?;
                ping = Instant::now();
            }
            if self.ready && poll.elapsed().as_secs() >= 1 {
                self.request(w, false, json!({ "type": "GET_STATUS" }))?;
                poll = Instant::now();
            }
            let Some(msg) = w.read()? else { continue };
            heard = Instant::now();
            if msg.dst != SENDER && msg.dst != "*" {
                continue;
            }
            let kind = msg.data["type"].as_str().unwrap_or_default();
            match (msg.ns.as_str(), kind) {
                (HEART, "PING") => w.send(&msg.src, HEART, json!({ "type": "PONG" }))?,
                (CONTROL, "RECEIVER_STATUS") if msg.src == RECEIVER => self.receiver(w, s, show, server, &msg.data)?,
                (MEDIA, "MEDIA_STATUS") if msg.src == self.transport => {
                    if self.status(&msg.data, server, s.tell)? {
                        return Ok(());
                    }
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

pub(super) fn play(s: &Session, show: &Show, port: u16) -> Result<()> {
    let server = Server::open(s, show, 0.0, 0)?;
    let mut state = State { position: s.episode.position, duration: show.duration, ..Default::default() };
    let mut tries = 0;
    loop {
        let result = Wire::new(s.device.home, port).and_then(|mut w| {
            let r = state.run(&mut w, s, show, &server);
            // The TV would go on asking for a video that is no longer served.
            if matches!(r, Err(e) if e == FIREWALL || e == BAD) {
                let _ = state.leave(&mut w);
            }
            r.map_err(|e| server.why(e))
        });
        // The line can drop while the TV plays on: back to the same video, once each time it worked.
        if std::mem::take(&mut state.ready) {
            tries = 0;
        }
        tries += 1;
        // Also when it was let go meanwhile: someone has to tell the TV to stop.
        if result != Err(LOST) || state.session.is_empty() || tries > 1 {
            return result;
        }
        std::thread::sleep(Duration::from_millis(500));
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
