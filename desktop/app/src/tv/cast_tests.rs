use super::super::cast::{decode, encode};
use super::*;
use native_tls::{Identity, TlsAcceptor, TlsStream};
use std::io::ErrorKind;

const CONTROL: &str = "urn:x-cast:com.google.cast.receiver";
const MEDIA: &str = "urn:x-cast:com.google.cast.media";
const HEART: &str = "urn:x-cast:com.google.cast.tp.heartbeat";

#[derive(Default)]
struct Tv {
    log: Vec<String>,
    lines: usize,
    app: Option<&'static str>,
    media: Value,
    state: &'static str,
    /// Why it is idle.
    why: &'static str,
    at: f64,
    volume: f64,
    /// Never comes for the video.
    deaf: bool,
    /// Cuts the line, once.
    cut: bool,
    pongs: usize,
}

type Shared = Arc<Mutex<Tv>>;

fn all(s: &mut TlsStream<TcpStream>, buf: &mut [u8], tv: &Shared) -> bool {
    let mut n = 0;
    while n < buf.len() {
        if std::mem::take(&mut tv.lock().unwrap().cut) {
            return false;
        }
        match s.read(&mut buf[n..]) {
            Ok(0) => return false,
            Ok(more) => n += more,
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
            Err(_) => return false,
        }
    }
    true
}

fn talk(mut s: TlsStream<TcpStream>, tv: &Shared) {
    s.get_ref().set_read_timeout(Some(Duration::from_millis(20))).unwrap();
    tv.lock().unwrap().lines += 1;
    let say = |s: &mut TlsStream<TcpStream>, src: &str, ns: &str, v: Value| drop(s.write_all(&encode(src, "sender-0", ns, &v).unwrap()));
    // Things that are not for us: bytes in place of a text, and a channel nobody knows.
    let odd = b"\0\0\0\x19\x08\0\x12\x01a\x1a\x08sender-0\x22\x01n\x28\x01\x3a\x03\xff\0\x01";
    s.write_all(odd).unwrap();
    say(&mut s, "x", "urn:x-cast:other", json!("hello"));
    say(&mut s, "receiver-0", HEART, json!({ "type": "PING" }));
    loop {
        let mut size = [0; 4];
        if !all(&mut s, &mut size, tv) {
            return;
        }
        let mut b = vec![0; u32::from_be_bytes(size) as usize];
        if !all(&mut s, &mut b, tv) {
            return;
        }
        let m = decode(&b).unwrap();
        let mut t = tv.lock().unwrap();
        let (kind, id) = (m.data["type"].as_str().unwrap().to_string(), m.data["requestId"].clone());
        if m.ns == HEART {
            t.pongs += (kind == "PONG") as usize;
            drop(t);
            if kind == "PING" {
                say(&mut s, &m.dst, HEART, json!({ "type": "PONG" }));
            }
            continue;
        }
        if !matches!(kind.as_str(), "GET_STATUS" | "CONNECT") {
            t.log.push(kind.clone());
        }
        match (m.ns.as_str(), kind.as_str()) {
            (CONTROL, "LAUNCH") => t.app = Some("CC1AD845"),
            (CONTROL, "STOP") => t.app = None,
            (CONTROL, "SET_VOLUME") => {
                if let Some(v) = m.data["volume"]["level"].as_f64() {
                    t.volume = v;
                }
            }
            (CONTROL, "GET_STATUS") => {}
            (MEDIA, "LOAD") => {
                assert_eq!((m.dst.as_str(), &m.data["sessionId"]), ("web-1", &json!("s-1")));
                t.at = m.data["currentTime"].as_f64().unwrap();
                t.state = if m.data["autoplay"] == true { "PLAYING" } else { "PAUSED" };
                t.media = m.data;
                if !t.deaf {
                    let url = t.media["media"]["contentId"].as_str().unwrap().to_string();
                    std::thread::spawn(move || load(&url));
                }
            }
            (MEDIA, "GET_STATUS") => {}
            (MEDIA, _) => {
                assert_eq!(m.data["mediaSessionId"], 7);
                match kind.as_str() {
                    "PLAY" => t.state = "PLAYING",
                    "PAUSE" => t.state = "PAUSED",
                    "SEEK" => t.at = m.data["currentTime"].as_f64().unwrap(),
                    "STOP" => (t.state, t.why) = ("IDLE", "CANCELLED"),
                    _ => panic!("{kind}"),
                }
            }
            _ => continue,
        }
        let (src, v) = if m.ns == CONTROL {
            let apps: Vec<Value> = t.app.iter().map(|a| json!({ "appId": a, "sessionId": "s-1", "transportId": "web-1" })).collect();
            ("receiver-0", json!({ "type": "RECEIVER_STATUS", "requestId": id, "status": { "applications": apps, "volume": { "level": t.volume, "muted": false } } }))
        } else {
            let mut one = json!({ "mediaSessionId": 7, "playerState": t.state, "currentTime": t.at, "media": { "contentId": t.media["media"]["contentId"], "duration": 1200.0 } });
            if t.state == "IDLE" {
                one["idleReason"] = json!(t.why);
            }
            let list = if t.media.is_null() || t.state.is_empty() { vec![] } else { vec![one] };
            ("web-1", json!({ "type": "MEDIA_STATUS", "requestId": id, "status": list }))
        };
        drop(t);
        say(&mut s, src, if m.ns == CONTROL { CONTROL } else { MEDIA }, v);
    }
}

fn tv() -> (Shared, Protocol) {
    // Made on each PC for these tests alone, and kept out of the repository. In src/tv/fake:
    // openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj "/CN=tv" -keyout tv.pem -out cert.pem
    let part = |name| std::fs::read(format!("{}/src/tv/fake/{name}", env!("CARGO_MANIFEST_DIR"))).expect("make the certificate of the pretend TV first: see tv() in cast_tests.rs");
    let id = Identity::from_pkcs8(&part("cert.pem"), &part("tv.pem")).unwrap();
    let tls = TlsAcceptor::new(id).unwrap();
    let listener = TcpListener::bind((HERE, 0)).unwrap();
    let port = listener.local_addr().unwrap().port();
    let tv: Shared = Default::default();
    let ours = tv.clone();
    std::thread::spawn(move || {
        for s in listener.incoming().flatten() {
            if let Ok(s) = tls.accept(s) {
                talk(s, &ours);
            }
        }
    });
    (tv, Protocol::Cast(port))
}

fn file_episode() -> Episode {
    episode(json!({ "url": format!("{}/v.mp4", site(vec![("/v.mp4", mp4())])) }))
}

/// The addresses of a list, as a TV reads them.
fn lines(base: &str, list: &[u8]) -> Vec<String> {
    let base = Url::parse(base).unwrap();
    std::str::from_utf8(list).unwrap().lines().filter(|l| !l.starts_with('#') && !l.is_empty()).map(|l| base.join(l).unwrap().into()).collect()
}

#[test]
fn an_episode_from_start_to_end() {
    let (tv, protocol) = tv();
    let mut e = film_episode();
    e.position = 5.0;
    let w = Watch::new(protocol, e);
    w.at(5.0, false);
    wait(|| tv.lock().unwrap().pongs > 0);

    let media = tv.lock().unwrap().media["media"].clone();
    let url = media["contentId"].as_str().unwrap();
    assert_eq!((media["contentType"].as_str().unwrap(), &media["duration"]), ("application/vnd.apple.mpegurl", &json!(12.0)));
    let (head, main) = get(HERE, "GET", url, "Origin: https://www.gstatic.com\r\n").unwrap();
    assert!(head.contains("Access-Control-Allow-Origin: *"));
    let text = String::from_utf8(main.clone()).unwrap();
    assert!(text.contains("TYPE=AUDIO") && !text.contains("http"));
    let pictures = &lines(url, &main)[0];
    let list = load(pictures);
    assert!(!String::from_utf8_lossy(&list).contains("http"));
    assert_eq!(lines(pictures, &list).iter().map(|u| load(u)).collect::<Vec<_>>(), parts('v', 3));
    let sound = pictures.replace("v.m3u8", "a.m3u8");
    assert_eq!(lines(&sound, &load(&sound)).iter().map(|u| load(u)).collect::<Vec<_>>(), parts('a', 5));
    let sub = media["tracks"][0]["trackContentId"].as_str().unwrap();
    assert!(load(sub).starts_with(b"WEBVTT\n") && tv.lock().unwrap().media["activeTrackIds"] == json!([1]));
    assert!(get(HERE, "OPTIONS", sub, "").unwrap().0.starts_with("HTTP/1.1 204"));
    assert!(get(Ipv4Addr::new(127, 0, 0, 2), "GET", url, "").is_err());

    w.send(Command::Pause(true));
    w.at(5.0, true);
    w.send(Command::Pause(false));
    w.at(5.0, false);
    w.send(Command::Seek(700.0));
    w.at(700.0, false);
    w.send(Command::Volume(30.0));
    w.until(|e| *e == Event::Volume(30.0, false));
    // The line drops, more than once: the same video goes on, never loaded again.
    for (n, at) in [(2, 710.0), (3, 720.0)] {
        {
            let mut t = tv.lock().unwrap();
            (t.cut, t.at) = (true, at);
        }
        w.at(at, false);
        wait(|| tv.lock().unwrap().lines == n);
        w.at(at, false);
    }
    let log = tv.lock().unwrap().log.clone();
    assert_eq!(log, ["LAUNCH", "LOAD", "PAUSE", "PLAY", "SEEK", "SET_VOLUME"]);
    let end = |t: &mut Tv| (t.state, t.why) = ("IDLE", "FINISHED");
    end(&mut tv.lock().unwrap());
    w.until(|e| *e == Event::Finished);
    w.over();
    assert!(get(HERE, "GET", url, "").is_err());
}

#[test]
fn how_it_can_end() {
    let cases: [(&str, fn(&mut Tv)); 6] = [
        (REFUSED, |t| (t.state, t.why) = ("IDLE", "ERROR")),
        (STOPPED, |t| (t.state, t.why) = ("IDLE", "CANCELLED")),
        (REPLACED, |t| (t.state, t.why) = ("IDLE", "INTERRUPTED")),
        (REPLACED, |t| t.app = Some("OTHER")),
        (STOPPED, |t| t.app = None),
        // It stopped while the line was down.
        (STOPPED, |t| (t.cut, t.state) = (true, "")),
    ];
    for (i, (why, happens)) in cases.into_iter().enumerate() {
        let (tv, protocol) = tv();
        let w = Watch::new(protocol, file_episode());
        w.at(0.0, false);
        happens(&mut tv.lock().unwrap());
        assert_eq!(w.error(), why, "{i}");
    }
}

#[test]
fn letting_go_stops_it() {
    let (tv, protocol) = tv();
    let mut e = file_episode();
    (e.paused, e.position) = (true, 50.0);
    let mut w = Watch::new(protocol, e);
    w.at(50.0, true);
    w.remote = None;
    w.over();
    assert_eq!(tv.lock().unwrap().log, ["LAUNCH", "LOAD", "STOP"]);
}

#[test]
fn letting_go_while_the_line_is_down_stops_it() {
    let (tv, protocol) = tv();
    let mut w = Watch::new(protocol, file_episode());
    w.at(0.0, false);
    tv.lock().unwrap().cut = true;
    wait(|| !tv.lock().unwrap().cut);
    w.remote = None;
    w.over();
    let t = tv.lock().unwrap();
    assert_eq!((&t.log[..], t.app, t.lines), (&["LAUNCH", "LOAD", "STOP"].map(String::from)[..], None, 2));
}

#[test]
fn an_address_that_expires() {
    let (e, _) = expiring(before(true));
    let (tv, protocol) = tv();
    let w = Watch::new(protocol, e);
    w.at(0.0, false);
    std::thread::sleep(Duration::from_millis(500));
    (tv.lock().unwrap().state, tv.lock().unwrap().why) = ("IDLE", "ERROR");
    assert_eq!(w.error(), media::FETCH);
}

#[test]
fn a_tv_that_never_comes() {
    let (tv, protocol) = tv();
    tv.lock().unwrap().deaf = true;
    assert_eq!(Watch::new(protocol, file_episode()).error(), FIREWALL);
    assert_eq!(tv.lock().unwrap().log.last().unwrap(), "STOP");
}

#[test]
fn a_saved_episode_becomes_a_list() {
    let dir = folder("cast");
    let own = saved(&dir);
    let (video, voice) = (std::fs::read(&own.video).unwrap(), std::fs::read(&own.audio[0].0).unwrap());
    let (tv, protocol) = tv();
    let mut e = episode(json!({ "title": "Saved on this PC" }));
    e.own = Some(own);
    let w = Watch::new(protocol, e);
    w.at(0.0, false);
    let url = tv.lock().unwrap().media["media"]["contentId"].as_str().unwrap().to_string();
    let pictures = lines(&url, &load(&url))[0].clone();
    for (list, whole) in [(pictures.clone(), video), (pictures.replace("v.m3u8", "a.m3u8"), voice)] {
        let pieces = lines(&list, &load(&list));
        assert!(pieces.len() > 1);
        assert_eq!(pieces.iter().flat_map(|u| load(u)).collect::<Vec<_>>(), whole);
        let (head, some) = get(HERE, "GET", &pieces[1], "Range: bytes=188-375\r\n").unwrap();
        assert!(head.starts_with("HTTP/1.1 206") && some[..] == load(&pieces[1])[188..376]);
    }
    drop(w);
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn pieces_dressed_as_pictures() {
    let dressed = |n: &str| [b"\x89PNG\r\n\x1a\nGIEND".to_vec(), part(n)].concat();
    let home = site(vec![("/v.m3u8", b"#EXTM3U\n#EXTINF:4,\n/0.png\n#EXTINF:4,\n/1.png\n#EXT-X-ENDLIST".to_vec()), ("/0.png", dressed("v0")), ("/1.png", dressed("v1"))]);
    let (tv, protocol) = tv();
    let w = Watch::new(protocol, episode(json!({ "url": format!("{home}/v.m3u8") })));
    w.at(0.0, false);
    let url = tv.lock().unwrap().media["media"]["contentId"].as_str().unwrap().to_string();
    assert_eq!(lines(&url, &load(&url)).iter().map(|u| load(u)).collect::<Vec<_>>(), parts('v', 2));
}

#[test]
fn mp4_pieces_are_said_to_be_so() {
    let home = site(vec![("/v.m3u8", b"#EXTM3U\n#EXT-X-MAP:URI=\"/i\"\n#EXTINF:4,\n/0.m4s\n#EXT-X-ENDLIST".to_vec()), ("/i", mp4()), ("/0.m4s", mp4())]);
    let (tv, protocol) = tv();
    let w = Watch::new(protocol, episode(json!({ "url": format!("{home}/v.m3u8") })));
    w.at(0.0, false);
    let media = tv.lock().unwrap().media["media"].clone();
    assert_eq!((&media["hlsVideoSegmentFormat"], &media["hlsSegmentFormat"]), (&json!("fmp4"), &json!("fmp4")));
}
