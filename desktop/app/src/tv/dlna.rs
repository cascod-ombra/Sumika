use super::{media::Show, server::Server, *};
use std::io::{self, BufRead, BufReader, ErrorKind, Read, Write};
use windows::Data::Xml::Dom::{IXmlNode, XmlDocument, XmlLoadSettings};
use windows::core::HSTRING;

pub(super) const SEARCH: &str =
    "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n";
/// How often the TV is asked, and how long what it says may still be about before the last order.
const POLL: Duration = Duration::from_millis(if cfg!(test) { 100 } else { 1000 });
const SETTLE: Duration = Duration::from_millis(if cfg!(test) { 300 } else { 2500 });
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
    let (200, s) = request(home, url, "", "", 3).ok()? else { return None };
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
struct Timed {
    stream: std::net::TcpStream,
    end: Instant,
}
impl Read for Timed {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let left = self.end.saturating_duration_since(Instant::now());
        if left < Duration::from_millis(1) {
            return Err(ErrorKind::TimedOut.into());
        }
        self.stream.set_read_timeout(Some(left))?;
        self.stream.read(buf)
    }
}

/// `timeout` is for all of it, in seconds.
fn request(home: Home, url: &Url, action: &str, body: &str, timeout: u64) -> io::Result<(u16, String)> {
    if !valid(url, home.peer) {
        return Err(ErrorKind::PermissionDenied.into());
    }
    let end = Instant::now() + Duration::from_secs(timeout);
    let port = url.port().unwrap_or(80);
    let mut stream = home.connect(port, timeout)?;
    let method = if action.is_empty() { "GET" } else { "POST" };
    let path = &url[url::Position::BeforePath..url::Position::AfterQuery];
    write!(stream, "{method} {path} HTTP/1.1\r\nHost: {}:{port}\r\nConnection: close\r\nContent-Length: {}\r\n{action}\r\n{body}", home.peer, body.len())?;
    response(BufReader::new(Timed { stream, end }))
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
fn time(s: &str) -> Option<f64> {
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

struct Controller<'a> {
    home: Home,
    av: &'a Url,
    rc: Option<&'a Url>,
}
impl Controller<'_> {
    fn call(&self, action: &str, args: &[(&str, &str)]) -> std::result::Result<IXmlNode, u16> {
        let (url, service) = if action.ends_with("Volume") || action.ends_with("Mute") { (self.rc.ok_or(401u16)?, RC) } else { (self.av, AV) };
        let mut body = format!(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:{action} xmlns:u=\"{service}\"><InstanceID>0</InstanceID>"
        );
        for (k, v) in args {
            body += &format!("<{k}>{}</{k}>", escape(v))
        }
        body += &format!("</u:{action}></s:Body></s:Envelope>");
        let h = format!("Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPACTION: \"{service}#{action}\"\r\n");
        let patience = if matches!(action, "SetAVTransportURI" | "Play") { 30 } else { 5 };
        let (status, s) = request(self.home, url, &h, &body, patience).map_err(|_| 0u16)?;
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
            Err(_) => load("").map(|_| ()).map_err(|_| REFUSED),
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

fn position(tv: f64, base: f64, expected: f64) -> f64 {
    if (tv + base - expected).abs() <= (tv - expected).abs() { tv + base } else { tv }
}

pub(super) fn play(session: &Session, show: &Show, av: &Url, rc: Option<&Url>) -> Result<()> {
    let tv = Controller { home: session.device.home, av, rc };
    let mut owns = true;
    let result = control(session, show, &tv, &mut owns);
    if owns {
        let _ = tv.call("Stop", &[]);
    }
    result
}
fn control(s: &Session, show: &Show, tv: &Controller, owns: &mut bool) -> Result<()> {
    let tell = s.tell;
    let (mut pos, mut length, mut paused) = (s.episode.position, show.duration, s.episode.paused);
    let mut first = 0;
    // The last place the TV gave, and whether it took a seek since.
    let (mut real, mut jumped);
    'load: loop {
        if s.cancel.is_cancelled() {
            return Ok(());
        }
        let server = Server::open(s, show, pos, first)?;
        let base = server.base;
        let mut seek = (!show.parts() && pos > 3.).then_some(pos);
        if show.parts() {
            pos = base
        }
        (real, jumped) = (None, false);
        tv.load(&server, &s.episode.title).map_err(|e| server.why(e))?;
        if !paused && !s.cancel.is_cancelled() {
            tv.start().map_err(|e| server.why(e))?
        }
        let mut heard = Instant::now();
        let mut asked = heard;
        let mut loaded = heard;
        let mut volume = None::<Instant>;
        let (mut started, mut tries) = (false, 0);
        let mut poll = heard;
        loop {
            if let Some(c) = s.command(poll.saturating_duration_since(Instant::now()).min(Duration::from_secs(1))) {
                match c {
                    Command::Stop => return Ok(()),
                    Command::Pause(p) => {
                        paused = p;
                        if p {
                            let _ = tv.call("Pause", &[]);
                        } else {
                            tv.start().map_err(|e| server.why(e))?;
                            loaded = Instant::now();
                        }
                        asked = Instant::now();
                    }
                    Command::Seek(to) if show.parts() => {
                        let i = show.index(to);
                        first = if to > pos && show.start(i) <= pos {
                            if i + 1 >= show.count() {
                                continue;
                            }
                            i + 1
                        } else {
                            i
                        };
                        pos = to;
                        continue 'load;
                    }
                    Command::Seek(to) => {
                        seek = Some(to);
                        tries = 0;
                        pos = to;
                        (real, jumped) = (None, false);
                        asked = Instant::now();
                        poll = asked;
                    }
                    Command::Volume(_) | Command::Mute(_) => {
                        let master = ("Channel", "Master");
                        let ok = if let Command::Volume(v) = c {
                            let _ = tv.call("SetMute", &[master, ("DesiredMute", "0")]);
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
            if Instant::now() < poll {
                continue;
            }
            poll = Instant::now() + POLL;
            if !paused {
                server.check(loaded)?
            }
            if heard.elapsed() > SILENCE {
                return Err(LOST);
            }
            let Ok(state) = tv.call("GetTransportInfo", &[]) else { continue };
            let Ok(at) = tv.call("GetPositionInfo", &[]) else { continue };
            heard = Instant::now();
            let uri = get(&at, "TrackURI");
            let foreign = uri.starts_with("http") && !server.owns(&uri);
            if started && foreign {
                *owns = false;
                return Err(REPLACED);
            }
            let settled = asked.elapsed() >= SETTLE;
            let state = get(&state, "CurrentTransportState");
            let mut sure = false;
            match state.as_str() {
                // Some are "paused" for a moment while they load.
                s if !foreign && s == "PLAYING" || started && s == "PAUSED_PLAYBACK" => {
                    started = true;
                    // At first it can still be the one of the video before.
                    if !show.parts()
                        && (settled || length <= 0.0)
                        && let Some(d) = time(&get(&at, "TrackDuration")).filter(|d| *d > 0.0)
                    {
                        length = d
                    }
                    if let Some(to) = seek {
                        if tv.call("Seek", &[("Unit", "REL_TIME"), ("Target", &clock(to))]).is_ok() {
                            seek = None;
                            jumped = true;
                            asked = Instant::now()
                        } else {
                            tries += 1;
                            if tries > 10 {
                                seek = None;
                                tell(Event::Note("This TV cannot seek in this file."))
                            }
                        }
                    } else {
                        if settled {
                            paused = state != "PLAYING";
                        }
                        // Before that it can be the place it was in; not if it is the one asked for.
                        if let Some(t) = time(&get(&at, "RelTime")).map(|t| position(t, base, pos))
                            && (settled || (-2.0..8.0).contains(&(t - pos)))
                        {
                            (pos, real, sure, jumped) = (t, Some(t), true, false);
                        }
                    }
                }
                "STOPPED" | "NO_MEDIA_PRESENT" if started && settled => {
                    // Sent close to the end, it can get there before it says so.
                    if real.or(jumped.then_some(pos)).is_some_and(|at| near_end(at, length)) {
                        tell(Event::Finished);
                        return Ok(());
                    }
                    return Err(server.why(STOPPED));
                }
                _ if !started && !paused && loaded.elapsed().as_secs() > 30 => return Err(server.why(REFUSED)),
                "TRANSITIONING" => server.starved()?,
                _ => {}
            }
            let busy = !paused && (!started || state == "TRANSITIONING" || seek.is_some());
            tell(Event::Time(Time { at: pos, length, paused, busy, sure }));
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

    #[test]
    fn times() {
        assert_eq!((time("1:02:03"), time("00:00:04.500"), time("0:00:00")), (Some(3723.0), Some(4.5), Some(0.0)));
        for no in ["NOT_IMPLEMENTED", "", "1:2", "0:60:00", "0:00:60", "0:00:-1", "1:2:3:4", "0:0:NaN"] {
            assert_eq!(time(no), None, "{no}");
        }
        assert_eq!((clock(3723.9), clock(0.0)), ("1:02:03".into(), "0:00:00".into()));
        // Some count from where the stream begins, some from the clock inside it.
        assert_eq!((position(5.0, 600.0, 604.0), position(605.0, 600.0, 604.0)), (605.0, 605.0));
        assert!(near_end(1195.0, 1200.0) && !near_end(1000.0, 1200.0) && !near_end(5.0, 0.0));
        assert_eq!(escape("a<b> & \"c\"\n'"), "a&lt;b&gt; &amp; &quot;c&quot;&apos;");
    }
}
