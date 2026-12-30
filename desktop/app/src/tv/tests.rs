//! Whole episodes on made-up TVs, all on this PC.
use super::*;
use serde_json::json;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::Arc;

#[path = "cast_tests.rs"]
mod cast_tests;
#[path = "dlna_tests.rs"]
mod dlna_tests;

const HERE: Ipv4Addr = Ipv4Addr::LOCALHOST;
const HOME: Home = Home { local: HERE, peer: HERE };

fn part(name: &str) -> Vec<u8> {
    std::fs::read(format!("../../app/src/test/resources/tv/{name}.ts")).unwrap()
}

fn parts(kind: char, n: usize) -> Vec<Vec<u8>> {
    (0..n).map(|i| part(&format!("{kind}{i}"))).collect()
}

fn mp4() -> Vec<u8> {
    let mut d = b"\0\0\0\x18ftypisom\0\0\0\0isomiso2".to_vec();
    d.extend((0..200_000u32).map(|i| i as u8));
    d
}

struct Ask {
    line: String,
    headers: String,
    body: String,
    socket: TcpStream,
}

impl Ask {
    fn path(&self) -> &str {
        self.line.split(' ').nth(1).unwrap_or_default()
    }
    fn reply(&mut self, status: &str, body: &[u8]) {
        let _ = write!(self.socket, "HTTP/1.1 {status}\r\ncontent-length: {}\r\nconnection: close\r\n\r\n", body.len());
        let _ = self.socket.write_all(body);
    }
}

/// A small web server, until the tests are over; gives its port.
fn serve(answer: impl Fn(Ask) + Send + Sync + 'static) -> u16 {
    let listener = TcpListener::bind((HERE, 0)).unwrap();
    let port = listener.local_addr().unwrap().port();
    let answer = Arc::new(answer);
    std::thread::spawn(move || {
        for socket in listener.incoming().flatten() {
            let answer = answer.clone();
            std::thread::spawn(move || {
                let mut r = BufReader::new(socket.try_clone().unwrap());
                let (mut line, mut headers) = (String::new(), String::new());
                r.read_line(&mut line).unwrap();
                while !headers.ends_with("\r\n\r\n") && r.read_line(&mut headers).unwrap() > 2 {}
                let headers = headers.to_ascii_lowercase();
                let n = headers.lines().find_map(|l| l.strip_prefix("content-length:")).map_or(0, |v| v.trim().parse().unwrap());
                let mut body = vec![0; n];
                r.read_exact(&mut body).unwrap();
                answer(Ask { line, headers, body: String::from_utf8(body).unwrap(), socket });
            });
        }
    });
    port
}

/// The site of a video.
fn site(files: Vec<(&'static str, Vec<u8>)>) -> String {
    let port = serve(move |mut ask| {
        let Some((_, d)) = files.iter().find(|f| f.0 == ask.path()) else { return ask.reply("404 Not Found", b"") };
        let range = ask.headers.lines().find_map(|l| l.strip_prefix("range: bytes=")).map(str::to_string);
        match range.as_deref().and_then(|r| r.split_once('-')) {
            Some((a, b)) => {
                let from: usize = a.parse().unwrap();
                let to = b.parse().map_or(d.len(), |b: usize| (b + 1).min(d.len()));
                ask.reply(&format!("206 Partial Content\r\ncontent-range: bytes {from}-{}/{}", to - 1, d.len()), &d[from..to]);
            }
            None => ask.reply("200 OK", d),
        }
    });
    format!("http://{HERE}:{port}")
}

/// Pictures without sound, two voices apart and subtitles.
fn film() -> String {
    let list = |kind: char, secs: &[&str]| {
        let lines: String = secs.iter().enumerate().map(|(i, s)| format!("#EXTINF:{s},\n/{kind}{i}.ts\n")).collect();
        format!("#EXTM3U\n#EXT-X-TARGETDURATION:4\n{lines}#EXT-X-ENDLIST\n").into_bytes()
    };
    let (v, a) = (parts('v', 3), parts('a', 5));
    let [v0, v1, v2] = v.try_into().unwrap();
    let [a0, a1, a2, a3, a4] = a.try_into().unwrap();
    site(vec![
        ("/all.m3u8", b"#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"s\",NAME=\"Japanese\",LANGUAGE=\"ja\",DEFAULT=YES,URI=\"/a.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"s\",NAME=\"English\",LANGUAGE=\"en\",URI=\"/a.m3u8?en\"\n#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1\",AUDIO=\"s\"\n/v.m3u8\n".to_vec()),
        ("/v.m3u8", list('v', &["4", "4", "4"])),
        ("/a.m3u8", list('a', &["3", "3", "3", "2.9", "0.1"])),
        ("/v0.ts", v0),
        ("/v1.ts", v1),
        ("/v2.ts", v2),
        ("/a0.ts", a0),
        ("/a1.ts", a1),
        ("/a2.ts", a2),
        ("/a3.ts", a3),
        ("/a4.ts", a4),
        ("/s.vtt", b"WEBVTT\n\n00:01.000 --> 00:02.000\nHello\n\n00:09.000 --> 00:10.000\nBye\n".to_vec()),
    ])
}

fn episode(video: Value) -> Episode {
    Episode { video, own: None, title: "A <film> – 1".into(), position: 0.0, duration: 0.0, paused: false, audio: String::new(), sub: String::new(), pick: [None; 2] }
}

pub(super) fn film_episode() -> Episode {
    let home = film();
    episode(json!({ "title": "V", "url": format!("{home}/all.m3u8"), "subtitles": [{ "url": format!("{home}/s.vtt"), "lang": "en" }] }))
}

/// A session and what it says.
struct Watch {
    remote: Option<Remote>,
    said: Receiver<Event>,
}

impl Watch {
    fn new(protocol: Protocol, episode: Episode) -> Watch {
        Self::named(protocol, episode, "1")
    }
    fn named(protocol: Protocol, episode: Episode, id: &str) -> Watch {
        Self::after(None, protocol, episode, id)
    }
    fn after(before: Option<Remote>, protocol: Protocol, episode: Episode, id: &str) -> Watch {
        let (tx, said) = mpsc::channel();
        let device = Device { home: HOME, name: "TV".into(), id: id.into(), protocol };
        Watch { remote: Some(start(device, episode, before, move |e| drop(tx.send(e)))), said }
    }
    /// As the player does before it asks for something else.
    fn set_aside(&mut self) -> Option<Remote> {
        self.remote.take().inspect(|r| r.aside.cancel())
    }
    fn send(&self, c: Command) {
        self.remote.as_ref().unwrap().tx.try_send(c).unwrap();
    }
    /// Waits for something said; an error or an end that is not it breaks the test.
    #[track_caller]
    fn until(&self, what: impl Fn(&Event) -> bool) -> Event {
        let mut first = None;
        loop {
            let e = self.said.recv_timeout(Duration::from_secs(60)).expect("the session is over");
            if what(&e) {
                return e;
            }
            // It may go on saying something else for ever.
            assert!(first.get_or_insert_with(Instant::now).elapsed() < Duration::from_secs(60), "{e:?}");
            assert!(!matches!(e, Event::Error(_) | Event::Finished), "{e:?}");
        }
    }
    #[track_caller]
    fn at(&self, place: f64, paused: bool) {
        self.until(|e| matches!(e, Event::Time(Time { at, paused: p, busy: false, sure: true, .. }) if (at - place).abs() < 1.0 && *p == paused));
    }
    #[track_caller]
    fn error(&self) -> &'static str {
        let Event::Error(e) = self.until(|e| matches!(e, Event::Error(_))) else { unreachable!() };
        self.over();
        e
    }
    /// The thread has ended, and said nothing else that matters.
    fn over(&self) {
        while let Ok(e) = self.said.recv_timeout(Duration::from_secs(20)) {
            assert!(!matches!(e, Event::Error(_) | Event::Finished), "{e:?}");
        }
    }
}

/// Asks this PC as a TV would, from an address of this PC.
fn get(from: Ipv4Addr, method: &str, url: &str, head: &str) -> std::io::Result<(String, Vec<u8>)> {
    let url = Url::parse(url).unwrap();
    let mut s = Home { local: from, peer: HERE }.connect(url.port().unwrap(), 10)?;
    write!(s, "{method} {} HTTP/1.1\r\nHost: x\r\n{head}\r\n", url.path())?;
    let mut all = vec![];
    s.read_to_end(&mut all)?;
    let end = all.windows(4).position(|w| w == b"\r\n\r\n").ok_or(std::io::ErrorKind::UnexpectedEof)?;
    Ok((String::from_utf8_lossy(&all[..end]).into_owned(), all[end + 4..].to_vec()))
}

fn load(url: &str) -> Vec<u8> {
    let (head, body) = get(HERE, "GET", url, "").unwrap();
    assert!(head.starts_with("HTTP/1.1 200"), "{head}");
    body
}

fn wait(what: impl Fn() -> bool) {
    let start = Instant::now();
    while !what() {
        assert!(start.elapsed() < Duration::from_secs(20), "it never happened");
        std::thread::sleep(Duration::from_millis(10));
    }
}

fn folder(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("sumika-tv-{name}-{}", std::process::id()));
    std::fs::create_dir_all(&d).unwrap();
    d
}

/// An episode saved here: pictures in one file, the voice in another.
fn saved(dir: &std::path::Path) -> Own {
    let (video, voice) = (dir.join("video.ts"), dir.join("audio.ts"));
    std::fs::write(&video, parts('v', 3).concat()).unwrap();
    std::fs::write(&voice, parts('a', 5).concat()).unwrap();
    Own { video, audio: vec![(voice, "ja".into())], subtitles: vec![], marks: Value::Null, silent: true }
}

#[test]
fn a_file_with_its_own_sound_keeps_it() {
    let home = site(vec![("/v.mp4", mp4())]);
    let mut e = episode(json!({ "url": format!("{home}/v.mp4"), "audio": [{ "url": format!("{home}/a.m4a"), "lang": "en" }] }));
    e.audio = "en".into();
    let show = media::prepare(&e, true, &Cancel::default()).unwrap();
    assert_eq!((show.main.as_str(), &show.tracks[0]["selected"], &show.tracks[1]["selected"]), ("video.mp4", &json!(true), &json!(false)));
    e.pick[0] = Some(1);
    assert!(media::prepare(&e, true, &Cancel::default()).is_err());
}

#[test]
fn what_is_not_a_video_is_refused() {
    let page = b"<html>Good day, this is not a video. GGGG</html>".to_vec();
    let live = b"#EXTM3U\n#EXTINF:4,\n/v0.ts\n".to_vec();
    let home = site(vec![("/page", page), ("/live.m3u8", live), ("/list.m3u8", b"#EXTM3U\n#EXTINF:4,\n/page\n#EXT-X-ENDLIST".to_vec())]);
    for cast in [true, false] {
        for path in ["page", "live.m3u8", "gone"] {
            assert!(media::prepare(&episode(json!({ "url": format!("{home}/{path}") })), cast, &Cancel::default()).is_err(), "{path}");
        }
    }
    assert!(media::prepare(&episode(json!({ "url": format!("{home}/list.m3u8") })), false, &Cancel::default()).is_err());
}

fn blocked_episode() -> (Episode, Receiver<()>, mpsc::Sender<()>) {
    let (entered, waiting) = mpsc::channel();
    let (release, blocked) = mpsc::channel();
    let blocked = Mutex::new(blocked);
    let port = serve(move |mut a| {
        let _ = entered.send(());
        let _ = blocked.lock().unwrap().recv_timeout(Duration::from_secs(10));
        a.reply("200 OK", &mp4());
    });
    (episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })), waiting, release)
}

/// The site of a video that gives it `n` times, and then says that the address is too old.
pub(super) fn expiring(n: usize) -> (Episode, Arc<std::sync::atomic::AtomicUsize>) {
    let asked = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let count = asked.clone();
    let port = serve(move |mut ask| {
        if count.fetch_add(1, std::sync::atomic::Ordering::SeqCst) >= n {
            return ask.reply("403 Forbidden", b"");
        }
        let d = mp4();
        let from = ask.headers.lines().find_map(|l| l.strip_prefix("range: bytes=")).and_then(|r| r.split_once('-')?.0.parse().ok());
        match from {
            Some(from) => ask.reply(&format!("206 Partial Content\r\ncontent-range: bytes {from}-{}/{}", d.len() - 1, d.len()), &d[from..]),
            None => ask.reply("200 OK", &d),
        }
    });
    (episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })), asked)
}

/// How many times the site is asked before the TV is.
pub(super) fn before(cast: bool) -> usize {
    let (e, asked) = expiring(usize::MAX);
    media::prepare(&e, cast, &Cancel::default()).unwrap();
    asked.load(std::sync::atomic::Ordering::SeqCst)
}

#[test]
fn slow_devices_do_not_hide_a_tv() {
    // They send a byte now and then, for ever.
    let slow = serve(|mut ask| {
        let _ = ask.socket.write_all(b"HTTP/1.1 200 OK\r\nX: ");
        while ask.socket.write_all(b"a").is_ok() {
            std::thread::sleep(Duration::from_millis(100));
        }
    });
    let good = serve(|mut ask| {
        ask.reply("200 OK", b"<root><device><friendlyName>Good</friendlyName><UDN>1</UDN><serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/c</controlURL></service></serviceList></device></root>")
    });
    let mut list: Vec<_> = (0..5).map(|i| (HOME, Url::parse(&format!("http://{HERE}:{slow}/{i}")).unwrap())).collect();
    list.push((HOME, Url::parse(&format!("http://{HERE}:{good}/")).unwrap()));
    let (start, found) = (Instant::now(), Mutex::new(vec![]));
    network::ask_all(list, |d| found.lock().unwrap().push((d.name, start.elapsed())));
    let found = found.into_inner().unwrap();
    assert!(found.len() == 1 && found[0].0 == "Good" && found[0].1 < Duration::from_secs(2), "{found:?}");
    assert!(start.elapsed() < Duration::from_secs(5), "{:?}", start.elapsed());
}

#[test]
fn one_row_for_each_tv() {
    let device = |ip: u8, id: &str, protocol: Protocol| Device { home: Home { local: HERE, peer: [192, 168, 0, ip].into() }, name: format!("TV {ip}"), id: id.into(), protocol };
    let dlna = || Protocol::Dlna { transport: Url::parse("http://192.168.0.3/").unwrap(), rendering: None };
    assert_eq!(ui::rows_of(vec![]), ["Play on", "No TV found"]);
    let both = vec![device(3, "a", dlna()), device(4, "b", dlna()), device(3, "c", Protocol::Cast(8009)), device(3, "a", dlna()), device(9, "b", dlna())];
    assert_eq!(ui::rows_of(both), ["Play on", "TV 3 Google Cast", "TV 9 DLNA"]);
}
