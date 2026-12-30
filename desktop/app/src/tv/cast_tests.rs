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
    cuts: usize,
    pongs: usize,
    withhold_status: bool,
    withheld: bool,
    reject_reloads: bool,
    fetch_before_reject: bool,
    fetched_reloads: usize,
    lose_load: bool,
    pending: Option<&'static str>,
    foreign_polls: usize,
    polls: usize,
}

type Shared = Arc<Mutex<Tv>>;

fn all(s: &mut TlsStream<TcpStream>, buf: &mut [u8], tv: &Shared) -> bool {
    let mut n = 0;
    while n < buf.len() {
        {
            let mut t = tv.lock().unwrap();
            if std::mem::take(&mut t.cut) || t.cuts > 0 {
                t.cuts = t.cuts.saturating_sub(1);
                return false;
            }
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
            (CONTROL, "STOP") => {
                assert_eq!(m.data["sessionId"], "s-1");
                t.app = None;
            }
            (CONTROL, "SET_VOLUME") => {
                if let Some(v) = m.data["volume"]["level"].as_f64() {
                    t.volume = v;
                }
            }
            (CONTROL, "GET_STATUS") if t.withhold_status && t.lines == 2 => {
                t.withheld = true;
                continue;
            }
            (CONTROL, "GET_STATUS") => {}
            (MEDIA, "LOAD") => {
                assert_eq!((m.dst.as_str(), &m.data["sessionId"]), ("web-1", &json!("s-1")));
                if t.lose_load {
                    // The preceding episode, if any, keeps playing.
                    continue;
                }
                t.at = m.data["currentTime"].as_f64().unwrap();
                t.state = if m.data["autoplay"] == true { "PLAYING" } else { "PAUSED" };
                t.media = m.data;
                if t.reject_reloads {
                    if t.fetch_before_reject {
                        let url = t.media["media"]["contentId"].as_str().unwrap().to_string();
                        drop(t);
                        assert_eq!(load(&url), mp4());
                        t = tv.lock().unwrap();
                        t.fetched_reloads += 1;
                    }
                    (t.state, t.why) = ("IDLE", "ERROR");
                }
                // Ordinary playback and status replies proceed independently.
                if !t.deaf && !t.reject_reloads {
                    let url = t.media["media"]["contentId"].as_str().unwrap().to_string();
                    std::thread::spawn(move || load(&url));
                }
                if t.pending.is_some() {
                    continue;
                }
            }
            (MEDIA, "GET_STATUS") if t.foreign_polls > 0 => {
                t.foreign_polls += 1;
                if t.foreign_polls > 2 {
                    continue;
                }
            }
            (MEDIA, "GET_STATUS") => t.polls += 1,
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
            let list = match t.pending {
                Some("empty") => vec![],
                Some("loading") => vec![json!({"mediaSessionId":7,"playerState":"IDLE","extendedStatus":{"playerState":"LOADING"}})],
                Some(_) => vec![json!({"mediaSessionId":7,"playerState":"BUFFERING"})],
                None if t.media.is_null() || t.state.is_empty() => vec![],
                None => vec![one],
            };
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
fn last_review_loading_without_contact_reports_firewall() {
    let (t, protocol) = tv();
    {
        let mut tv = t.lock().unwrap();
        tv.pending = Some("loading");
        tv.deaf = true;
    }
    let w = Watch::new(protocol, file_episode());
    wait(|| !t.lock().unwrap().media.is_null());
    let end = Instant::now() + CONTACT + Duration::from_secs(2);
    loop {
        let e = w.said.recv_timeout(end.saturating_duration_since(Instant::now())).expect("LOADING hid the firewall");
        if matches!(e, Event::Error(_)) {
            assert_eq!(e, Event::Error(FIREWALL));
            break;
        }
    }
    w.over();
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD", "STOP"]);
}

#[test]
fn second_review_cast_loading_without_content_id() {
    let (t, protocol) = tv();
    {
        let mut tv = t.lock().unwrap();
        tv.pending = Some("loading");
        tv.deaf = true;
    }
    let w = Watch::new(protocol, file_episode());
    wait(|| !t.lock().unwrap().media.is_null());
    let uri = t.lock().unwrap().media["media"]["contentId"].as_str().unwrap().to_string();
    assert_eq!(load(&uri), mp4());
    std::thread::sleep(CONTACT + SILENCE);
    t.lock().unwrap().pending = None;
    w.at(0., false);
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD"]);
}

#[test]
fn second_review_cast_slow_fetch_and_reconnect() {
    let (entered, waiting) = mpsc::channel();
    let (release, blocked) = mpsc::channel();
    let blocked = Mutex::new(blocked);
    let port = serve(move |mut ask| {
        if ask.headers.contains("range: bytes=") {
            let _ = entered.send(());
            let _ = blocked.lock().unwrap().recv_timeout(Duration::from_secs(8));
        }
        ask.reply("200 OK", &mp4());
    });
    let (t, protocol) = tv();
    t.lock().unwrap().pending = Some("empty");
    let w = Watch::new(protocol, episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })));
    waiting.recv_timeout(Duration::from_secs(5)).unwrap();
    std::thread::sleep(CONTACT + SILENCE);
    release.send(()).unwrap();
    {
        let mut tv = t.lock().unwrap();
        tv.pending = Some("buffering");
        tv.cut = true;
    }
    w.until(|e| matches!(e, Event::Note(_)));
    wait(|| t.lock().unwrap().lines == 2);
    std::thread::sleep(SILENCE);
    t.lock().unwrap().pending = None;
    w.at(0., false);
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD"]);
}

#[test]
fn last_review_cast_reports_unconfirmed_previous_load() {
    let (t, protocol) = tv();
    let mut a = Watch::new(protocol.clone(), file_episode());
    a.at(0., false);
    t.lock().unwrap().pending = Some("buffering");
    let mut b = Watch::after(a.set_aside(), protocol.clone(), file_episode(), "1");
    wait(|| t.lock().unwrap().log.len() == 3);
    let previous = t.lock().unwrap().media.clone();
    let c = Watch::after(b.set_aside(), protocol, file_episode(), "1");
    wait(|| t.lock().unwrap().log.len() == 4);
    let current = {
        let mut tv = t.lock().unwrap();
        tv.pending = None;
        tv.polls = 0;
        std::mem::replace(&mut tv.media, previous)
    };
    wait(|| t.lock().unwrap().polls >= 4 || c.said.try_iter().any(|e| e == Event::Error(REPLACED)));
    assert!(t.lock().unwrap().polls >= 4, "B was mistaken for another sender");
    t.lock().unwrap().media = current;
    c.at(0., false);
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD", "LOAD", "LOAD"]);
}

#[test]
fn second_review_cast_takeover_prevents_next_load() {
    let (t, protocol) = tv();
    let mut old = Watch::new(protocol.clone(), file_episode());
    old.at(0., false);
    let (e, entered, release) = blocked_episode();
    let next = Watch::after(old.set_aside(), protocol.clone(), e, "1");
    entered.recv_timeout(Duration::from_secs(5)).unwrap();
    t.lock().unwrap().media["media"]["contentId"] = json!("http://192.0.2.1/other");
    assert_eq!(old.error(), REPLACED);
    release.send(()).unwrap();
    assert_eq!(next.until(|e| matches!(e, Event::Time(_) | Event::Error(_))), Event::Error(REPLACED));
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD"]);
    Watch::new(protocol, file_episode()).at(0., false);
}

#[test]
fn second_review_cast_handover_before_confirmation() {
    let (t, protocol) = tv();
    let mut old = Watch::new(protocol.clone(), file_episode());
    old.at(0., false);
    {
        let mut tv = t.lock().unwrap();
        tv.media["media"]["contentId"] = json!("http://192.0.2.1/other");
        tv.foreign_polls = 1;
        tv.withhold_status = true;
    }
    // Exactly one foreign reply was delivered, the next poll is left unanswered.
    wait(|| t.lock().unwrap().foreign_polls >= 3);
    let mut next = Watch::after(old.set_aside(), protocol, file_episode(), "1");
    wait(|| t.lock().unwrap().withheld);
    next.remote = None;
    old.over();
    next.over();
    let t = t.lock().unwrap();
    assert_eq!(t.log, ["LAUNCH", "LOAD"]);
    assert_eq!((t.app, t.state), (Some("CC1AD845"), "PLAYING"));
}

#[test]
fn second_review_lost_next_load_stops_previous() {
    let (t, protocol) = tv();
    let mut old = Watch::new(protocol.clone(), file_episode());
    old.at(0., false);
    t.lock().unwrap().lose_load = true;
    let next = Watch::after(old.set_aside(), protocol, file_episode(), "1");
    assert_eq!(next.error(), REFUSED);
    old.over();
    let t = t.lock().unwrap();
    assert_eq!(t.log, ["LAUNCH", "LOAD", "LOAD", "STOP"]);
    assert!(t.app.is_none());
}

#[test]
fn second_review_lost_load_spares_another_sender() {
    let (t, protocol) = tv();
    let mut old = Watch::new(protocol.clone(), file_episode());
    old.at(0., false);
    t.lock().unwrap().lose_load = true;
    let next = Watch::after(old.set_aside(), protocol, file_episode(), "1");
    wait(|| t.lock().unwrap().log.len() == 3);
    t.lock().unwrap().media["media"]["contentId"] = json!("http://192.0.2.1/other");
    assert_eq!(next.error(), REPLACED);
    old.over();
    let t = t.lock().unwrap();
    assert_eq!(t.log, ["LAUNCH", "LOAD", "LOAD"]);
    assert_eq!(t.state, "PLAYING");
}

#[test]
fn regression_cast_controls_after_fetch() {
    let (t, protocol) = tv();
    let initial = before(true) + 1;
    let (e, asked) = expiring(initial);
    let mut w = Watch::new(protocol, e);
    w.at(0., false);
    wait(|| asked.load(Ordering::SeqCst) == initial);
    let uri = t.lock().unwrap().media["media"]["contentId"].as_str().unwrap().to_string();
    drop(get(HERE, "GET", &uri, "Range: bytes=1000-\r\n"));
    w.until(|e| *e == Event::Error(media::FETCH));
    let old = w.set_aside().unwrap();
    assert!(old.send(Command::Pause(true)));
    wait(|| t.lock().unwrap().state == "PAUSED");
    drop(old);
    w.over();
    assert_eq!(t.lock().unwrap().state, "IDLE");
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD", "PAUSE", "STOP"]);
}

#[test]
fn regression_cast_takeover_during_handover() {
    let (t, protocol) = tv();
    let mut old = Watch::new(protocol.clone(), file_episode());
    old.at(0., false);
    let (e, entered, release) = blocked_episode();
    let mut next = Watch::after(old.set_aside(), protocol, e, "1");
    entered.recv_timeout(Duration::from_secs(5)).unwrap();
    {
        let mut tv = t.lock().unwrap();
        tv.media["media"]["contentId"] = json!("http://192.0.2.1/other");
        tv.withhold_status = true;
    }
    assert_eq!(old.error(), REPLACED);
    release.send(()).unwrap();
    wait(|| t.lock().unwrap().withheld);
    next.remote = None;
    next.over();
    let t = t.lock().unwrap();
    assert_eq!(t.log, ["LAUNCH", "LOAD"]);
    assert_eq!((t.app, t.state), (Some("CC1AD845"), "PLAYING"));
}

#[test]
fn regression_empty_status_after_lost_load() {
    let (t, protocol) = tv();
    t.lock().unwrap().lose_load = true;
    let w = Watch::new(protocol, file_episode());
    wait(|| t.lock().unwrap().log.iter().any(|k| k == "LOAD"));
    let end = Instant::now() + PATIENCE + Duration::from_secs(2);
    loop {
        let e = w.said.recv_timeout(end.saturating_duration_since(Instant::now())).expect("empty replies kept the session alive");
        if matches!(e, Event::Error(_)) {
            assert_eq!(e, Event::Error(REFUSED));
            break;
        }
    }
    w.over();
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD"]);
}

#[test]
fn review_stop_during_cast_handover_before_receiver_status() {
    let (t, protocol) = tv();
    let mut old = Watch::new(protocol.clone(), file_episode());
    old.at(0., false);
    t.lock().unwrap().withhold_status = true;
    let mut next = Watch::after(old.set_aside(), protocol, file_episode(), "1");
    wait(|| t.lock().unwrap().withheld);
    next.remote = None;
    old.over();
    next.over();
    let t = t.lock().unwrap();
    assert_eq!(t.log, ["LAUNCH", "LOAD", "STOP"]);
    assert!(t.app.is_none() || t.state == "IDLE");
}

#[test]
fn review_eight_failed_cast_reloads_end_the_session() {
    failed_reloads(false);
}

#[test]
fn regression_cast_fetches_before_rejecting_reloads() {
    failed_reloads(true);
}

fn failed_reloads(fetch: bool) {
    let (t, protocol) = tv();
    let w = Watch::new(protocol, file_episode());
    for at in [0., 4., 8., 12.] {
        t.lock().unwrap().at = at;
        w.at(at, false);
    }
    {
        let mut t = t.lock().unwrap();
        (t.state, t.why, t.reject_reloads) = ("IDLE", "ERROR", true);
        t.fetch_before_reject = fetch;
    }
    wait(|| t.lock().unwrap().lines > 1 || w.said.try_iter().any(|e| e == Event::Error(LOST)));
    let t = t.lock().unwrap();
    assert_eq!(t.log.iter().filter(|k| *k == "LOAD").count(), 9);
    assert_eq!(t.lines, 1, "exhausting retries opened another Cast connection");
    assert_eq!(t.fetched_reloads, if fetch { 8 } else { 0 });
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
    let mut w = Watch::new(protocol, e);
    w.until(|e| *e == Event::Error(media::FETCH));
    assert_eq!(tv.lock().unwrap().log, ["LAUNCH", "LOAD"]);
    w.remote = None;
    w.over();
    assert_eq!(tv.lock().unwrap().log, ["LAUNCH", "LOAD", "STOP"]);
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

#[test]
fn three_broken_lines_in_a_row() {
    let (t, protocol) = tv();
    let w = Watch::new(protocol, file_episode());
    w.at(0., false);
    t.lock().unwrap().cuts = 3;
    wait(|| t.lock().unwrap().lines >= 4);
    t.lock().unwrap().at = 78.;
    w.at(78., false);
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD"]);
}

#[test]
fn an_error_after_playing() {
    let (t, protocol) = tv();
    let w = Watch::new(protocol, file_episode());
    w.at(0., false);
    for place in [4., 8., 12.] {
        t.lock().unwrap().at = place;
        w.at(place, false);
    }
    {
        let mut t = t.lock().unwrap();
        (t.state, t.why) = ("IDLE", "ERROR");
    }
    wait(|| t.lock().unwrap().log.len() >= 3);
    w.at(12., false);
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD", "LOAD"]);
}

#[test]
fn the_video_is_gone_after_a_pause() {
    let (t, protocol) = tv();
    let mut e = file_episode();
    e.position = 82.;
    let w = Watch::new(protocol, e);
    w.at(82., false);
    w.send(Command::Pause(true));
    w.at(82., true);
    t.lock().unwrap().state = "";
    std::thread::sleep(Duration::from_millis(650));
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD", "PAUSE"]);
    w.send(Command::Pause(false));
    w.at(82., false);
    assert_eq!(t.lock().unwrap().log, ["LAUNCH", "LOAD", "PAUSE", "LOAD"]);
}

#[test]
fn moved_from_the_remote_or_another_phone() {
    let (tv, protocol) = tv();
    let w = Watch::new(protocol, file_episode());
    w.at(0.0, false);
    for to in [700.0, 90.0] {
        tv.lock().unwrap().at = to;
        w.at(to, false);
    }
    assert_eq!(tv.lock().unwrap().log, ["LAUNCH", "LOAD"]);
}
