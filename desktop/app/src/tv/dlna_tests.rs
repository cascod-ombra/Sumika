use super::*;

/// A TV that does what it is told, and writes it down.
struct Tv {
    log: Vec<String>,
    uri: String,
    about: String,
    state: &'static str,
    at: &'static str,
    /// Comes for the video when told to play.
    comes: bool,
    silent: bool,
    once: bool,
    got: Vec<u8>,
    seeks: bool,
    /// Says yes to a seek, and stays where it is.
    ignores: bool,
    length: &'static str,
    /// Cannot do with a stream in which it could move: says so, or does nothing.
    old: Option<bool>,
    volume_delay: Duration,
    reading_volume: bool,
    track: Option<String>,
    polls: usize,
}

type Shared = Arc<Mutex<Tv>>;

fn inside<'a>(s: &'a str, tag: &str) -> &'a str {
    s.split_once(&format!("<{tag}>")).and_then(|(_, r)| r.split_once(&format!("</{tag}>"))).map_or("", |v| v.0)
}

fn tv(comes: bool) -> (Shared, Protocol) {
    let tv = Arc::new(Mutex::new(Tv { log: vec![], uri: String::new(), about: String::new(), state: "NO_MEDIA_PRESENT", at: "0:00:00", comes, got: vec![], silent: false, once: false, seeks: true, ignores: false, length: "0:20:00", old: None, volume_delay: Duration::ZERO, reading_volume: false, track: None, polls: 0 }));
    let state = tv.clone();
    let port = serve(move |mut ask| {
        let action = ask.headers.lines().find_map(|l| l.strip_prefix("soapaction:")).unwrap_or_default().trim_matches(['"', ' ']).rsplit('#').next().unwrap().to_string();
        let mut t = state.lock().unwrap();
        if t.silent {
            return;
        }
        let body = ask.body.clone();
        let mut answer = String::new();
        match action.as_str() {
            "gettransportinfo" => answer = format!("<CurrentTransportState>{}</CurrentTransportState>", t.state),
            "getpositioninfo" => {
                t.polls += 1;
                let uri = if std::mem::take(&mut t.once) { "http://192.0.2.1/other" } else { t.track.as_ref().unwrap_or(&t.uri) };
                answer = format!("<TrackDuration>{}</TrackDuration><TrackURI>{uri}</TrackURI><RelTime>{}</RelTime>", t.length, t.at)
            }
            "getvolume" if !t.volume_delay.is_zero() => {
                t.reading_volume = true;
                let delay = t.volume_delay;
                drop(t);
                std::thread::sleep(delay);
                return ask.reply("200 OK", b"<response><CurrentVolume>40</CurrentVolume></response>");
            }
            "getvolume" => answer = "<CurrentVolume>40</CurrentVolume>".into(),
            "getmute" => answer = "<CurrentMute>1</CurrentMute>".into(),
            "setavtransporturi" => {
                t.uri = inside(&body, "CurrentURI").into();
                t.about = inside(&body, "CurrentURIMetaData").into();
                t.state = "STOPPED";
                t.at = "0:00:00";
                t.log.push("load".into());
                if t.old == Some(true) && t.about.contains("DLNA.ORG_OP=10") {
                    return ask.reply("500 No", b"<s:Envelope xmlns:s=\"x\"><errorCode>714</errorCode></s:Envelope>");
                }
            }
            "play" => {
                t.state = if t.old == Some(false) && t.about.contains("DLNA.ORG_OP=10") { "STOPPED" } else { "PLAYING" };
                t.log.push("play".into());
                if t.comes {
                    let (uri, state) = (t.uri.clone(), state.clone());
                    std::thread::spawn(move || {
                        let got = get(HERE, "GET", &uri, "").map(|g| g.1).unwrap_or_default();
                        state.lock().unwrap().got = got;
                    });
                }
            }
            "pause" => {
                t.state = "PAUSED_PLAYBACK";
                t.log.push("pause".into());
            }
            "stop" => {
                t.state = "STOPPED";
                t.log.push("stop".into());
            }
            "seek" => {
                if !t.seeks {
                    return ask.reply("500 No", b"<s:Envelope xmlns:s=\"x\"><errorCode>710</errorCode></s:Envelope>");
                }
                if t.ignores {
                    t.log.push("ignored".into());
                    return ask.reply("200 OK", b"<s:Envelope xmlns:s=\"x\"></s:Envelope>");
                }
                t.at = Box::leak(inside(&body, "Target").to_string().into_boxed_str());
                let to = format!("seek {}", t.at);
                t.log.push(to);
            }
            "setvolume" => t.log.push(format!("volume {}", inside(&body, "DesiredVolume"))),
            "setmute" => t.log.push(format!("mute {}", inside(&body, "DesiredMute"))),
            other => panic!("{other}"),
        }
        drop(t);
        ask.reply("200 OK", format!("<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:R xmlns:u=\"x\">{answer}</u:R></s:Body></s:Envelope>").as_bytes());
    });
    let url = Url::parse(&format!("http://{HERE}:{port}/control")).unwrap();
    (tv, Protocol::Dlna { transport: url.clone(), rendering: Some(url) })
}

fn has(tv: &Shared, what: &str) -> bool {
    tv.lock().unwrap().log.iter().any(|l| l == what)
}

#[test]
fn a_file_from_start_to_end() {
    let (tv, protocol) = tv(true);
    let home = site(vec![("/v.mp4", mp4())]);
    let mut e = episode(json!({ "url": format!("{home}/v.mp4") }));
    (e.position, e.duration) = (100.0, 1200.0);
    let w = Watch::new(protocol, e);
    w.until(|e| *e == Event::Volume(40.0, true));
    w.at(100.0, false);
    assert!(tv.lock().unwrap().log.starts_with(&["stop".into(), "load".into(), "play".into(), "seek 0:01:40".into()]));
    wait(|| tv.lock().unwrap().got == mp4());

    let uri = tv.lock().unwrap().uri.clone();
    assert!(tv.lock().unwrap().about.contains("A &amp;lt;film&amp;gt;") && !tv.lock().unwrap().about.contains(&home));
    let (head, body) = get(HERE, "GET", &uri, "Range: bytes=1000-1999\r\n").unwrap();
    assert!(head.starts_with("HTTP/1.1 206") && head.contains("Content-Range: bytes 1000-1999/200024") && head.contains("DLNA.ORG_OP=01") && !head.contains("TimeSeekRange"), "{head}");
    assert_eq!(body, mp4()[1000..2000]);
    let (head, body) = get(HERE, "HEAD", &uri, "").unwrap();
    assert!(head.contains("Content-Length: 200024") && head.contains("Content-Type: video/mp4") && body.is_empty());
    assert!(get(HERE, "GET", &uri, "Range: bytes=900000-\r\n").unwrap().0.starts_with("HTTP/1.1 416"));
    assert!(get(HERE, "POST", &uri, "").unwrap().0.starts_with("HTTP/1.1 405"));
    let elsewhere = format!("{}/00000000000000000000000000000000/video.mp4", uri.split("/").take(3).collect::<Vec<_>>().join("/"));
    assert!(get(HERE, "GET", &elsewhere, "").unwrap().0.starts_with("HTTP/1.1 404"));
    // Any other device is shown the door, also with the right address.
    assert!(get(Ipv4Addr::new(127, 0, 0, 2), "GET", &uri, "").is_err());

    w.send(Command::Pause(true));
    w.at(100.0, true);
    w.send(Command::Pause(false));
    w.at(100.0, false);
    for s in [200.0, 300.0, 600.0] {
        w.send(Command::Seek(s));
    }
    w.at(600.0, false);
    w.send(Command::Volume(30.0));
    w.send(Command::Mute(true));
    wait(|| has(&tv, "volume 30") && has(&tv, "mute 1"));
    tv.lock().unwrap().at = "0:19:58";
    w.at(1198.0, false);
    tv.lock().unwrap().state = "STOPPED";
    w.until(|e| *e == Event::Finished);
    w.over();
    assert!(get(HERE, "GET", &uri, "").is_err());
}

#[test]
fn a_list_becomes_one_stream() {
    let (tv, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    let Event::Tracks(tracks) = w.until(|e| matches!(e, Event::Tracks(_))) else { unreachable!() };
    let names: Vec<_> = tracks.as_array().unwrap().iter().map(|t| (t["title"].as_str().unwrap(), t["selected"] == true)).collect();
    assert_eq!(names, [("Japanese", true), ("English", false), ("en", true)]);
    w.at(0.0, false);
    wait(|| tv.lock().unwrap().got.len() > parts('v', 3).concat().len());
    let got = tv.lock().unwrap().got.clone();
    assert!(got.len() % 188 == 0 && got.chunks(188).all(|p| p[0] == 0x47) && mixer::has_sound(&got));
    let uri = tv.lock().unwrap().uri.clone();
    let (head, _) = get(HERE, "HEAD", &uri, "").unwrap();
    assert!(head.contains("DLNA.ORG_OP=10") && head.contains("CaptionInfo.sec: "), "{head}");
    let sub = load(&uri.replace("video.ts", "video.srt"));
    assert!(sub.starts_with(b"1\n00:00:01,000 --> 00:00:02,000\nHello"));

    // For a place asked for here it gets another one, from the piece asked for.
    w.send(Command::Seek(9.0));
    w.until(|e| matches!(e, Event::Time(Time { at, paused: false, busy: false, .. }) if (8.0..9.5).contains(at)));
    let new = tv.lock().unwrap().uri.clone();
    assert!(new != uri && get(HERE, "GET", &uri, "").is_err());
    let sub = load(&new.replace("video.ts", "video.srt"));
    assert!(sub.starts_with(b"1\n00:00:01,000 --> 00:00:02,000\nBye"));

    // Letting go stops the TV, and closes everything here.
    let mut w = w;
    w.remote = None;
    w.over();
    assert_eq!(tv.lock().unwrap().log.last().unwrap(), "stop");
    assert!(get(HERE, "GET", &new, "").is_err());
}

#[test]
fn a_saved_episode_with_its_voice_apart() {
    let dir = folder("dlna");
    let (tv, protocol) = tv(true);
    let mut e = episode(json!({ "title": "Saved on this PC" }));
    e.own = Some(saved(&dir));
    let w = Watch::new(protocol, e);
    w.at(0.0, false);
    wait(|| tv.lock().unwrap().got.len() > parts('v', 3).concat().len());
    assert!(mixer::has_sound(&tv.lock().unwrap().got));
    drop(w);
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn a_place_only_asked_for_is_not_sure() {
    let home = site(vec![("/v.mp4", mp4())]);
    for refuses in [true, false] {
        let (tv, protocol) = tv(true);
        (tv.lock().unwrap().seeks, tv.lock().unwrap().ignores) = (!refuses, !refuses);
        let mut e = episode(json!({ "url": format!("{home}/v.mp4") }));
        e.position = 300.0;
        let w = Watch::new(protocol, e);
        let never = |place: f64| {
            let e = w.until(|e| matches!(e, Event::Time(Time { sure: true, .. })));
            assert!(matches!(e, Event::Time(Time { at, .. }) if at < 10.0), "{e:?} for {place}");
        };
        never(300.0);
        tv.lock().unwrap().at = "0:00:05";
        w.at(5.0, false);
        w.send(Command::Seek(1100.0));
        // What it says before it hears of it is about the place before.
        w.until(|e| matches!(e, Event::Time(Time { at: 1100.0, sure: false, .. })));
        never(1100.0);
        // Stopping there is not the end of the video.
        tv.lock().unwrap().state = "STOPPED";
        assert_eq!(w.error(), STOPPED);
    }
}

#[test]
fn stopping_after_a_slow_file_has_arrived() {
    let data = mp4();
    let port = serve(move |mut ask| {
        std::thread::sleep(Duration::from_millis(250));
        ask.reply("200 OK", &data);
    });
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })));
    w.at(0., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    t.lock().unwrap().state = "STOPPED";
    let e = w.until(|e| matches!(e, Event::Error(_) | Event::Note(_)));
    assert_eq!(e, Event::Error(STOPPED));
    w.over();
    assert_eq!(loads(&t), 1);
}

#[test]
fn stopping_after_a_slow_first_piece() {
    let data = part("v0");
    let port = serve(move |mut ask| {
        if ask.path() == "/v.m3u8" {
            return ask.reply("200 OK", b"#EXTM3U\n#EXT-X-TARGETDURATION:120\n#EXTINF:120,\n/v.ts\n#EXT-X-ENDLIST\n");
        }
        std::thread::sleep(Duration::from_millis(250));
        ask.reply("200 OK", &data);
    });
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, episode(json!({ "url": format!("http://{HERE}:{port}/v.m3u8") })));
    w.at(0., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    says(&t, 5.);
    w.at(5., false);
    t.lock().unwrap().state = "STOPPED";
    let e = w.until(|e| matches!(e, Event::Error(_) | Event::Note(_)));
    assert_eq!(e, Event::Error(STOPPED));
    w.over();
    assert_eq!(loads(&t), 1);
}

#[test]
fn the_length_of_the_video_before_goes_away() {
    let home = site(vec![("/v.mp4", mp4())]);
    let (tv, protocol) = tv(true);
    tv.lock().unwrap().length = "2:00:00";
    let w = Watch::new(protocol, episode(json!({ "url": format!("{home}/v.mp4") })));
    w.until(|e| matches!(e, Event::Time(Time { length: 7200.0, .. })));
    tv.lock().unwrap().length = "0:20:00";
    w.until(|e| matches!(e, Event::Time(Time { length: 1200.0, .. })));
}

#[test]
fn an_address_that_expires() {
    // A lasting refusal is enough, even before the TV reports a stop.
    let (e, asked) = expiring(before(false));
    let (tv1, protocol) = tv(true);
    let mut w = Watch::new(protocol, e);
    w.until(|e| *e == Event::Error(media::FETCH));
    assert!(has(&tv1, "play") && asked.load(Ordering::SeqCst) == before(false) + 1);
    assert_eq!(tv1.lock().unwrap().log.last().unwrap(), "play");
    // FETCH keeps the remote alive until we let go of it.
    w.remote = None;
    w.over();
    assert_eq!(stops(&tv1), 2);
    // Later: it goes on asking.
    let (e, _) = expiring(before(false) + 1);
    let (tv2, protocol) = tv(true);
    let mut w = Watch::new(protocol, e);
    w.at(0.0, false);
    wait(|| tv2.lock().unwrap().got == mp4());
    let uri = tv2.lock().unwrap().uri.clone();
    drop(get(HERE, "GET", &uri, "Range: bytes=1000-\r\n"));
    w.until(|e| *e == Event::Error(media::FETCH));
    w.remote = None;
    w.over();
    assert_eq!(stops(&tv2), 2);
}

#[test]
fn how_it_can_go_wrong() {
    let home = site(vec![("/v.mp4", mp4())]);
    let ask = || episode(json!({ "url": format!("{home}/v.mp4") }));
    // Never came for the video.
    let (tv1, protocol) = tv(false);
    assert_eq!(Watch::new(protocol, ask()).error(), FIREWALL);
    assert_eq!(tv1.lock().unwrap().log.last().unwrap(), "stop");
    // Stopped with the remote of the TV.
    let (tv2, protocol) = tv(true);
    let w = Watch::new(protocol, ask());
    w.at(0.0, false);
    tv2.lock().unwrap().state = "STOPPED";
    assert_eq!(w.error(), STOPPED);
    assert_eq!(loads(&tv2), 1);
    // Someone else's video: it is not ours to stop.
    let (tv3, protocol) = tv(true);
    let w = Watch::new(protocol, ask());
    w.at(0.0, false);
    tv3.lock().unwrap().uri = "http://192.0.2.1/other".into();
    assert_eq!(w.error(), REPLACED);
    assert_eq!(tv3.lock().unwrap().log.last().unwrap(), "play");
    // Not there.
    let port = TcpListener::bind((HERE, 0)).unwrap().local_addr().unwrap().port();
    let gone = Url::parse(&format!("http://{HERE}:{port}/")).unwrap();
    assert_eq!(Watch::new(Protocol::Dlna { transport: gone, rendering: None }, ask()).error(), LOST);
    // Cannot move: said once, and it plays on from where it is.
    let (tv4, protocol) = tv(true);
    tv4.lock().unwrap().seeks = false;
    let mut e = ask();
    e.position = 300.0;
    let w = Watch::new(protocol, e);
    w.until(|e| matches!(e, Event::Note(_)));
    w.at(0.0, false);
}

fn file() -> Episode {
    let mut e = episode(json!({ "url": format!("{}/v.mp4", site(vec![("/v.mp4", mp4())])) }));
    e.position = 120.;
    e
}

fn loads(t: &Shared) -> usize {
    t.lock().unwrap().log.iter().filter(|l| *l == "load").count()
}

#[test]
fn a_long_silence_and_a_wrong_address_once() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, file());
    w.at(120., false);
    t.lock().unwrap().once = true;
    wait(|| !t.lock().unwrap().once);
    w.at(120., false);
    t.lock().unwrap().silent = true;
    w.until(|e| matches!(e, Event::Time(Time { busy: true, sure: false, at: 120., .. })));
    std::thread::sleep(Duration::from_millis(4100));
    t.lock().unwrap().silent = false;
    w.at(120., false);
    assert_eq!(loads(&t), 1);
}

#[test]
fn switched_off_and_on() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, file());
    w.at(120., false);
    t.lock().unwrap().silent = true;
    w.until(|e| matches!(e, Event::Note(_)));
    std::thread::sleep(SILENCE);
    {
        let mut t = t.lock().unwrap();
        t.state = "NO_MEDIA_PRESENT";
        t.uri.clear();
        t.silent = false;
    }
    assert_eq!(w.error(), STOPPED);
    assert_eq!(loads(&t), 1);
}

#[test]
fn paused_until_play_even_when_the_tv_has_stopped() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, file());
    w.at(120., false);
    w.send(Command::Pause(true));
    w.at(120., true);
    t.lock().unwrap().state = "STOPPED";
    w.until(|e| matches!(e, Event::Time(Time { paused: true, sure: false, .. })));
    assert_eq!(loads(&t), 1);
    w.send(Command::Pause(false));
    w.at(120., false);
    assert_eq!(loads(&t), 2);
}

#[test]
fn an_order_while_the_tv_is_silent() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, file());
    w.at(120., false);
    t.lock().unwrap().silent = true;
    w.until(|e| matches!(e, Event::Note(_)));
    w.send(Command::Seek(360.));
    w.send(Command::Pause(true));
    w.until(|e| matches!(e, Event::Time(Time { busy: true, paused: true, at: 360., sure: false, .. })));
    t.lock().unwrap().silent = false;
    w.at(360., true);
    t.lock().unwrap().silent = true;
    w.until(|e| matches!(e, Event::Note(_)));
    t.lock().unwrap().silent = false;
    w.send(Command::Stop);
    w.over();
    assert_eq!(t.lock().unwrap().log.last().unwrap(), "stop");
}

#[test]
fn the_same_tv_at_another_port() {
    let (old, protocol) = tv(true);
    let (new, other) = tv(true);
    let w = Watch::named(protocol, file(), "moved");
    w.at(120., false);
    {
        let mut n = new.lock().unwrap();
        n.uri = old.lock().unwrap().uri.clone();
        n.state = "PLAYING";
        n.at = "0:02:05";
    }
    for id in ["", "wrong", "moved"] {
        PRETEND.lock().unwrap().push(Device { name: "TV".into(), id: id.into(), home: HOME, protocol: other.clone() });
    }
    old.lock().unwrap().silent = true;
    w.until(|e| matches!(e, Event::Device(d) if d.id == "moved" && d.protocol == other));
    w.at(125., false);
    assert_eq!(loads(&new), 0);
}

#[test]
fn the_end_without_a_length() {
    let (t, protocol) = tv(true);
    t.lock().unwrap().length = "";
    let w = Watch::new(protocol, file());
    w.at(120., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    t.lock().unwrap().state = "STOPPED";
    w.until(|e| *e == Event::Finished);
    w.over();
}

#[test]
fn asking_for_the_stream_again_starts_at_the_right_piece() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    t.lock().unwrap().at = "0:00:09";
    w.at(9., false);
    let uri = t.lock().unwrap().uri.clone();
    let (head, body) = get(HERE, "GET", &uri, "").unwrap();
    assert!(head.starts_with("HTTP/1.1 503") && head.contains("Retry-After: 1") && body.is_empty());
    wait(|| loads(&t) == 2);
    w.at(8., false);
    let new = t.lock().unwrap().uri.clone();
    let sub = load(&new.replace("video.ts", "video.srt"));
    assert!(sub.starts_with(b"1\n00:00:01,000 --> 00:00:02,000\nBye"));
}

#[test]
fn the_site_goes_away_in_the_middle_of_a_file() {
    let tries = Arc::new(AtomicUsize::new(0));
    let count = tries.clone();
    let port = serve(move |mut a| {
        let data = mp4();
        match count.fetch_add(1, Ordering::SeqCst) {
            0 => a.reply("200 OK", &data),
            1 => {
                write!(a.socket, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\n\r\n", data.len()).unwrap();
                a.socket.write_all(&data[..12345]).unwrap();
            }
            2..=8 => a.reply("503 Busy", b""),
            _ => a.reply("200 OK", &data), // The site ignores Range.
        }
    });
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })));
    w.at(0., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    assert_eq!(t.lock().unwrap().got, mp4());
    assert_eq!(tries.load(Ordering::SeqCst), 10);
    assert_eq!(loads(&t), 1);
}

#[test]
fn stopped_while_waiting_for_the_site() {
    let count = Arc::new(AtomicUsize::new(0));
    let asked = count.clone();
    let port = serve(move |mut a| {
        if matches!(asked.fetch_add(1, Ordering::SeqCst), 1..=8) {
            a.reply("503 Busy", b"");
        } else {
            a.reply("200 OK", &mp4());
        }
    });
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })));
    w.at(0., false);
    t.lock().unwrap().at = "0:03:00";
    w.at(180., false);
    wait(|| count.load(Ordering::SeqCst) >= 3);
    t.lock().unwrap().state = "STOPPED";
    wait(|| loads(&t) == 2);
    w.at(180., false);
    assert!(has(&t, "seek 0:03:00"));
}

#[test]
fn stopped_with_the_remote_in_the_middle_of_a_file() {
    let mut data = mp4();
    data.resize(32 << 20, 0);
    let (t, protocol) = tv(false);
    let w = Watch::new(protocol, episode(json!({ "url": format!("{}/v.mp4", site(vec![("/v.mp4", data)])) })));
    w.until(|e| matches!(e, Event::Time(_)));
    wait(|| has(&t, "play"));
    // A TV takes a little at a time, and hangs up when told to stop.
    let url = Url::parse(&t.lock().unwrap().uri).unwrap();
    let mut socket = HOME.connect(url.port().unwrap(), 10).unwrap();
    write!(socket, "GET {} HTTP/1.1\r\nHost: x\r\n\r\n", url.path()).unwrap();
    socket.read_exact(&mut [0; 65536]).unwrap();
    w.at(0., false);
    t.lock().unwrap().at = "0:03:00";
    w.at(180., false);
    drop(socket);
    t.lock().unwrap().state = "STOPPED";
    assert_eq!(w.error(), STOPPED);
    assert_eq!(loads(&t), 1);
}

fn stops(t: &Shared) -> usize {
    t.lock().unwrap().log.iter().filter(|l| *l == "stop").count()
}

#[test]
fn review_stop_reaches_the_old_episode_while_the_new_request_is_blocked() {
    let (t, protocol) = tv(true);
    let mut old = Watch::new(protocol.clone(), file());
    old.at(120., false);
    let (e, waiting, release) = blocked_episode();
    let mut next = Watch::after(old.set_aside(), protocol, e, "1");
    waiting.recv_timeout(Duration::from_secs(5)).unwrap();
    next.remote = None;
    let start = Instant::now();
    while stops(&t) < 2 && start.elapsed() < Duration::from_secs(2) {
        std::thread::sleep(Duration::from_millis(10));
    }
    let before_release = stops(&t);
    release.send(()).unwrap();
    old.over();
    next.over();
    assert_eq!(before_release, 2, "Stop waited for the next HTTP response");
    assert_eq!((loads(&t), stops(&t)), (1, 2));
}

#[test]
fn another_episode_takes_the_tv() {
    let (t, protocol) = tv(true);
    let mut w = Watch::new(protocol.clone(), file());
    w.at(120., false);
    let new = Watch::after(w.set_aside(), protocol.clone(), film_episode(), "1");
    new.at(0., false);
    w.over();
    // One before each load, as always, and none that lands on the new one.
    assert_eq!(t.lock().unwrap().log.iter().filter(|l| !l.starts_with("seek")).collect::<Vec<_>>(), ["stop", "load", "play", "stop", "load", "play"]);
    // Closed for good.
    let mut new = new;
    new.remote = None;
    new.over();
    assert_eq!(stops(&t), 3);
}

#[test]
fn another_episode_that_cannot_start_stops_the_tv() {
    let (t, protocol) = tv(true);
    let mut w = Watch::new(protocol.clone(), file());
    w.at(120., false);
    let new = Watch::after(w.set_aside(), protocol.clone(), episode(json!({ "url": format!("{}/gone", site(vec![])) })), "1");
    new.error();
    w.over();
    assert_eq!((loads(&t), stops(&t)), (1, 2));
    assert_eq!(t.lock().unwrap().log.last().unwrap(), "stop");
    // Nothing came after it at all.
    let mut w = Watch::new(protocol, file());
    w.at(120., false);
    drop(w.set_aside());
    w.over();
    assert_eq!((loads(&t), stops(&t)), (2, 4));
}

#[test]
fn a_video_no_longer_wanted_does_not_show_for_a_moment() {
    let port = serve(|mut a| {
        std::thread::sleep(Duration::from_millis(300));
        a.reply("200 OK", &mp4());
    });
    let (t, protocol) = tv(true);
    let mut w = Watch::new(protocol, episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })));
    let old = w.set_aside();
    std::thread::sleep(Duration::from_secs(2));
    assert_eq!(loads(&t), 0);
    drop(old);
    w.over();
    assert!(t.lock().unwrap().log.is_empty());
}

/// Twenty minutes in three pieces, too big to be sent at once.
fn long_film() -> Episode {
    let mut files = vec![("/v.m3u8", b"#EXTM3U\n#EXT-X-TARGETDURATION:400\n#EXTINF:400,\n/v0.ts\n#EXTINF:400,\n/v1.ts\n#EXTINF:400,\n/v2.ts\n#EXT-X-ENDLIST\n".to_vec())];
    let mut nothing = [0xff; 188];
    nothing[..4].copy_from_slice(&[0x47, 0x1f, 0xff, 0x10]);
    for (name, mut d) in ["/v0.ts", "/v1.ts", "/v2.ts"].into_iter().zip(parts('v', 3)) {
        d.extend(nothing.repeat(60_000));
        files.push((name, d));
    }
    episode(json!({ "url": format!("{}/v.m3u8", site(files)) }))
}

/// Asks for the video as a TV does: a little, and the rest when it needs it.
fn begin(t: &Shared, head: &str) -> (String, TcpStream) {
    let url = Url::parse(&t.lock().unwrap().uri).unwrap();
    let mut socket = HOME.connect(url.port().unwrap(), 10).unwrap();
    write!(socket, "GET {} HTTP/1.1\r\nHost: x\r\n{head}\r\n", url.path()).unwrap();
    let mut got = vec![];
    while !got.ends_with(b"\r\n\r\n") {
        let mut b = [0];
        socket.read_exact(&mut b).unwrap();
        got.push(b[0]);
    }
    if got.starts_with(b"HTTP/1.1 200") {
        socket.read_exact(&mut [0; 65536]).unwrap();
    }
    (String::from_utf8(got).unwrap(), socket)
}

fn says(t: &Shared, seconds: f64) {
    let s = seconds as u64;
    t.lock().unwrap().at = Box::leak(format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60).into_boxed_str());
}

/// A stream from a place, with the TV playing it.
fn streaming(id: &str, from: f64) -> (Shared, Watch, TcpStream) {
    let (t, protocol) = tv(false);
    let mut e = long_film();
    e.position = from;
    let w = Watch::named(protocol, e, id);
    w.until(|e| matches!(e, Event::Time(_)));
    wait(|| has(&t, "play"));
    let (head, socket) = begin(&t, "");
    assert!(head.starts_with("HTTP/1.1 200"), "{head}");
    (t, w, socket)
}

#[test]
fn the_tv_moves_by_itself_in_a_stream() {
    // From the start or from the middle; then the TV keeps its clock, or starts it again from the new place.
    for (from, base) in [(0., 0.), (500., 400.)] {
        for keeps in [true, false] {
            let (t, w, mut socket) = streaming("moves", from);
            says(&t, 5.);
            w.at(base + 5., false);
            if keeps {
                let uri = t.lock().unwrap().uri.clone();
                let about = t.lock().unwrap().about.clone();
                assert!(about.contains("DLNA.ORG_OP=10") && about.contains("duration=&quot;0:20:00.000&quot;"), "{about}");
                let (head, _) = get(HERE, "HEAD", &uri, "getMediaInfo.sec: 1\r\n").unwrap();
                assert!(head.contains("DLNA.ORG_OP=10") && head.contains(&format!("X-AvailableSeekRange: 1 npt=0-{:.3}", 1200. - base)) && head.contains("MediaInfo.sec: SEC_Duration=1200000;"), "{head}");
                assert!(!head.contains("TimeSeekRange.dlna.org") && head.contains("Accept-Ranges: none"), "{head}");
                // Only asking what it would get is not going there.
                let (head, _) = get(HERE, "HEAD", &uri, "TimeSeekRange.dlna.org: npt=0-\r\n").unwrap();
                assert!(head.contains(&format!("TimeSeekRange.dlna.org: npt=0.000-{:.3}/1200.000", 1200. - base)), "{head}");
                // It cannot know how much is left: past that, the last piece. Past the length it was told, nothing.
                let (head, _) = get(HERE, "HEAD", &uri, "TimeSeekRange.dlna.org: npt=1199-\r\n").unwrap();
                assert!(head.contains(&format!("TimeSeekRange.dlna.org: npt={:.3}-", 800. - base)), "{head}");
                assert!(get(HERE, "HEAD", &uri, "TimeSeekRange.dlna.org: npt=1200-\r\n").unwrap().0.starts_with("HTTP/1.1 416"));
            }
            // Forwards and, if its clock goes there, back. It asks by the clock it shows.
            let mut zero = base;
            for (to, piece) in [(430., 400.), (850., 800.), (440., 400.)] {
                if to < zero {
                    continue;
                }
                let own = to - zero;
                let ask = if piece == 800. { format!("npt={own:.3}-") } else { format!("npt=0:{:02}:{:02}.000-", own as u64 / 60, own as u64 % 60) };
                let (head, new) = begin(&t, &format!("TimeSeekRange.dlna.org: {ask}\r\n"));
                let range = format!("npt={:.3}-{:.3}/1200.000", piece - zero, 1200. - zero);
                assert!(head.starts_with("HTTP/1.1 200") && head.contains(&format!("TimeSeekRange.dlna.org: {range}")) && head.contains(&format!("X-Seek-Range: {range}")), "{ask} {head}");
                assert!(!head.contains("Accept-Ranges"), "{head}");
                socket = new;
                if !keeps {
                    zero = piece;
                }
                says(&t, piece - zero + 1.);
                w.at(piece + 1., false);
                says(&t, piece - zero + 9.);
                w.at(piece + 9., false);
            }
            // Longer than it takes to call it dry: the connection of before was not one that broke.
            std::thread::sleep(Duration::from_millis(700));
            assert_eq!(loads(&t), 1);
            // From here now: another stream, from the piece asked for.
            w.send(Command::Seek(900.));
            wait(|| loads(&t) == 2);
            drop(socket);
            let (_, socket) = begin(&t, "");
            says(&t, 2.);
            w.at(802., false);
            // Stopped with the remote.
            drop(socket);
            t.lock().unwrap().state = "STOPPED";
            assert_eq!(w.error(), STOPPED);
            assert_eq!(loads(&t), 2);
        }
    }
}

#[test]
fn regression_stream_seek_checks_the_current_uri() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    {
        let mut tv = t.lock().unwrap();
        tv.uri = "http://192.0.2.1/other".into();
        w.send(Command::Seek(9.));
    }
    wait(|| loads(&t) > 1 || w.said.try_iter().any(|e| e == Event::Error(REPLACED)));
    assert_eq!((loads(&t), stops(&t)), (1, 1));
}

#[test]
fn regression_dlna_controls_after_fetch() {
    let (t, protocol) = tv(true);
    let (e, _) = expiring(before(false) + 1);
    let mut w = Watch::new(protocol, e);
    w.at(0., false);
    wait(|| t.lock().unwrap().got == mp4());
    let uri = t.lock().unwrap().uri.clone();
    drop(get(HERE, "GET", &uri, "Range: bytes=1000-\r\n"));
    w.until(|e| *e == Event::Error(media::FETCH));
    let old = w.set_aside().unwrap();
    assert!(old.send(Command::Pause(true)));
    wait(|| has(&t, "pause"));
    drop(old);
    w.over();
    assert_eq!((loads(&t), stops(&t)), (1, 2));
}

#[test]
fn regression_exit_during_volume_and_handover() {
    let (t, protocol) = tv(true);
    t.lock().unwrap().volume_delay = Duration::from_secs(5);
    let mut old = Watch::new(protocol.clone(), film_episode());
    old.at(0., false);
    wait(|| t.lock().unwrap().reading_volume);
    let (e, entered, release) = blocked_episode();
    let mut next = Watch::after(old.set_aside(), protocol, e, "1");
    entered.recv_timeout(Duration::from_secs(5)).unwrap();
    let start = Instant::now();
    next.remote = None;
    while stops(&t) < 2 && start.elapsed() < Duration::from_secs(3) {
        std::thread::sleep(Duration::from_millis(10));
    }
    let stopped = stops(&t);
    release.send(()).unwrap();
    old.over();
    next.over();
    assert_eq!((loads(&t), stopped), (1, 2));
}

#[test]
fn second_review_volume_can_take_two_seconds() {
    let (t, protocol) = tv(true);
    t.lock().unwrap().volume_delay = Duration::from_secs(2);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    // Both GetVolume and GetMute must succeed on the first poll, before the next
    // Time event. Each request has its own five-second deadline.
    let first = w.said.recv_timeout(Duration::from_secs(10)).unwrap();
    assert_eq!(first, Event::Volume(40., true));
}

#[test]
fn second_review_two_seeks_with_lagging_uri() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    let original = t.lock().unwrap().uri.clone();
    w.send(Command::Seek(4.));
    w.at(4., false);
    {
        let mut tv = t.lock().unwrap();
        tv.uri = original;
        w.send(Command::Seek(9.));
    }
    w.at(8., false);
    assert_eq!(loads(&t), 3);
    t.lock().unwrap().uri = "http://192.0.2.1/other".into();
    assert_eq!(w.error(), REPLACED);
}

#[test]
fn second_review_latest_seek_after_failed_poll() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    w.until(|e| matches!(e, Event::Volume(..)));
    {
        let mut tv = t.lock().unwrap();
        tv.silent = true;
        w.send(Command::Seek(9.));
    }
    w.until(|e| matches!(e, Event::Time(Time { busy: true, at: 9., .. })));
    w.send(Command::Seek(0.));
    w.until(|e| matches!(e, Event::Time(Time { busy: true, at: 0., .. })));
    t.lock().unwrap().silent = false;
    let event = w.until(|e| matches!(e, Event::Time(Time { busy: false, sure: true, .. })));
    assert!(matches!(event, Event::Time(Time { at: 0., .. })), "{event:?}");
    assert_eq!(loads(&t), 2);
    // The TV clock reads zero even when the stream starts eight seconds late.
    let sub = t.lock().unwrap().uri.replace("video.ts", "video.srt");
    assert!(String::from_utf8(load(&sub)).unwrap().contains("Hello"));
}

#[test]
fn last_review_dlna_first_fetch_with_foreign_track() {
    let (t, protocol) = tv(true);
    t.lock().unwrap().track = Some("http://192.0.2.1/earlier".into());
    let (e, _) = expiring(before(false));
    let mut b = Watch::new(protocol.clone(), e);
    b.until(|e| *e == Event::Error(media::FETCH));
    renew_after_stale_track(t, protocol, &mut b);
}

#[test]
fn last_review_dlna_previous_episode_during_renewal() {
    let (t, protocol) = tv(false);
    let mut a = Watch::new(protocol.clone(), file());
    a.at(120., false);
    let previous = t.lock().unwrap().uri.clone();
    let (e, _) = expiring(before(false));
    let mut b = Watch::after(a.set_aside(), protocol.clone(), e, "1");
    b.at(0., false);
    let uri = t.lock().unwrap().uri.clone();
    t.lock().unwrap().track = Some(previous);
    drop(get(HERE, "GET", &uri, ""));
    b.until(|e| *e == Event::Error(media::FETCH));
    renew_after_stale_track(t, protocol, &mut b);
}

fn renew_after_stale_track(t: Shared, protocol: Protocol, b: &mut Watch) {
    t.lock().unwrap().polls = 0;
    wait(|| t.lock().unwrap().polls >= 3 || b.said.try_iter().any(|e| e == Event::Error(REPLACED)));
    let before = b.set_aside();
    {
        let mut tv = t.lock().unwrap();
        tv.track = None;
        tv.comes = true;
    }
    let renewed = Watch::after(before, protocol, file(), "1");
    renewed.at(120., false);
    b.over();
}

// Wait for confirmed playback before the first fetch fails. A takeover
// after playback began must still be detected during renewal.
fn renewing_after_start() -> (Shared, Protocol, Watch) {
    let (t, protocol) = tv(false);
    let (e, _) = expiring(before(false));
    let w = Watch::new(protocol.clone(), e);
    w.at(0., false);
    let uri = t.lock().unwrap().uri.clone();
    drop(get(HERE, "GET", &uri, ""));
    w.until(|e| *e == Event::Error(media::FETCH));
    t.lock().unwrap().comes = true;
    (t, protocol, w)
}

#[test]
fn second_review_dlna_takeover_during_renewal() {
    let (t, protocol, mut old) = renewing_after_start();
    let before = old.set_aside();
    t.lock().unwrap().uri = "http://192.0.2.1/other".into();
    assert_eq!(old.error(), REPLACED);
    let next = Watch::after(before, protocol.clone(), file(), "1");
    let event = next.until(|e| matches!(e, Event::Time(_) | Event::Error(_)));
    assert_eq!(event, Event::Error(REPLACED));
    assert_eq!((loads(&t), stops(&t)), (1, 1));
    Watch::new(protocol, file()).at(120., false);
    assert_eq!(loads(&t), 2);
}

#[test]
fn second_review_one_foreign_uri_during_renewal() {
    let (t, _, w) = renewing_after_start();
    t.lock().unwrap().once = true;
    wait(|| !t.lock().unwrap().once);
    w.send(Command::Pause(true));
    wait(|| has(&t, "pause") || w.said.try_iter().any(|e| e == Event::Error(REPLACED)));
    assert!(has(&t, "pause"));
    t.lock().unwrap().uri = "http://192.0.2.1/other".into();
    assert_eq!(w.error(), REPLACED);
    assert_eq!(stops(&t), 1);
}

#[test]
fn review_another_app_takes_over_before_a_stream_reload() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    let uri = {
        let mut tv = t.lock().unwrap();
        tv.silent = true;
        std::mem::replace(&mut tv.uri, "http://192.0.2.1/other".into())
    };
    w.until(|e| matches!(e, Event::Note(_)));
    // A repeat request makes the server require a new URL, as a change of IP does.
    assert!(get(HERE, "GET", &uri, "").unwrap().0.starts_with("HTTP/1.1 503"));
    t.lock().unwrap().silent = false;
    let event = w.until(|e| matches!(e, Event::Error(_) | Event::Time(Time { busy: false, .. })));
    assert_eq!(event, Event::Error(REPLACED));
    assert_eq!((loads(&t), stops(&t)), (1, 1));
}

#[test]
fn review_stop_during_an_outage_beats_a_queued_seek() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    t.lock().unwrap().silent = true;
    w.until(|e| matches!(e, Event::Note(_)));
    w.send(Command::Seek(9.));
    w.until(|e| matches!(e, Event::Time(Time { at: 9., busy: true, .. })));
    std::thread::sleep(SILENCE);
    {
        let mut tv = t.lock().unwrap();
        tv.state = "STOPPED";
        tv.silent = false;
    }
    let event = w.until(|e| matches!(e, Event::Error(_) | Event::Time(Time { busy: false, .. })));
    assert_eq!(event, Event::Error(STOPPED));
    assert_eq!((loads(&t), stops(&t)), (1, 1));
}

#[test]
fn another_app_took_the_tv_while_it_was_silent() {
    for order in [Command::Seek(360.), Command::Pause(true), Command::Pause(false)] {
        let (t, protocol) = tv(true);
        let w = Watch::new(protocol, file());
        w.at(120., false);
        if order == Command::Pause(false) {
            // Stopped while paused: the next Play sends the video again.
            w.send(Command::Pause(true));
            w.at(120., true);
            t.lock().unwrap().state = "STOPPED";
            w.until(|e| matches!(e, Event::Time(Time { paused: true, sure: false, .. })));
        }
        t.lock().unwrap().silent = true;
        w.until(|e| matches!(e, Event::Note(_)));
        w.send(order);
        w.until(|e| matches!(e, Event::Time(Time { busy: true, at, paused, .. }) if order == Command::Seek(*at) || order == Command::Pause(*paused)));
        let before = {
            let mut t = t.lock().unwrap();
            (t.uri, t.state, t.silent) = ("http://192.0.2.1/other".into(), "PLAYING", false);
            t.log.clone()
        };
        assert_eq!(w.error(), REPLACED, "{order:?}");
        assert_eq!(t.lock().unwrap().log, before, "{order:?}");
    }
}

#[test]
fn a_file_that_ran_out_while_the_tv_was_silent_goes_on() {
    // It has only the beginning, and what is at the end.
    let (t, protocol) = tv(false);
    let w = Watch::new(protocol, file());
    wait(|| has(&t, "play"));
    let uri = t.lock().unwrap().uri.clone();
    for range in ["0-999", "150000-"] {
        get(HERE, "GET", &uri, &format!("Range: bytes={range}\r\n")).unwrap();
    }
    w.at(120., false);
    t.lock().unwrap().silent = true;
    w.until(|e| matches!(e, Event::Note(_)));
    std::thread::sleep(SILENCE);
    {
        let mut t = t.lock().unwrap();
        (t.state, t.silent) = ("STOPPED", false);
    }
    wait(|| loads(&t) == 2);
}

#[test]
fn a_pause_reaches_the_episode_that_still_plays() {
    let (t, protocol) = tv(true);
    let mut old = Watch::new(protocol.clone(), file());
    old.at(120., false);
    let (release, blocked) = mpsc::channel::<()>();
    let blocked = Mutex::new(blocked);
    let port = serve(move |mut a| {
        let _ = blocked.lock().unwrap().recv_timeout(Duration::from_secs(10));
        a.reply("200 OK", &mp4());
    });
    let next = Watch::after(old.set_aside(), protocol, episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") })), "1");
    assert!(next.remote.as_ref().unwrap().send(Command::Pause(true)));
    wait(|| has(&t, "pause"));
    assert_eq!(loads(&t), 1);
    drop(release);
    next.at(0., true);
}

#[test]
fn stop_reaches_through_two_episodes_not_ready() {
    let (t, protocol) = tv(true);
    let mut old = Watch::new(protocol.clone(), file());
    old.at(120., false);
    let (release, blocked) = mpsc::channel::<()>();
    let blocked = Mutex::new(blocked);
    let port = serve(move |mut a| {
        let _ = blocked.lock().unwrap().recv_timeout(Duration::from_secs(10));
        a.reply("200 OK", &mp4());
    });
    let ask = || episode(json!({ "url": format!("http://{HERE}:{port}/v.mp4") }));
    let mut second = Watch::after(old.set_aside(), protocol.clone(), ask(), "1");
    let mut third = Watch::after(second.set_aside(), protocol, ask(), "1");
    let start = Instant::now();
    third.remote = None;
    wait(|| stops(&t) == 2);
    assert!(start.elapsed() < Duration::from_secs(2));
    drop(release);
    [old, second, third].iter().for_each(Watch::over);
    assert_eq!((loads(&t), stops(&t)), (1, 2));
}

#[test]
fn the_remote_chooses_the_nearest_piece() {
    let (t, protocol) = tv(true);
    let w = Watch::new(protocol, film_episode());
    w.at(0., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    let uri = t.lock().unwrap().uri.clone();
    for (time, start) in [("2", "0"), ("2.001", "4"), ("6", "4"), ("11.9", "8")] {
        let (head, _) = get(HERE, "HEAD", &uri, &format!("TimeSeekRange.dlna.org: npt={time}-\r\n")).unwrap();
        assert!(head.contains(&format!("TimeSeekRange.dlna.org: npt={start}.000-")), "{head}");
    }
    let (head, _) = get(HERE, "GET", &uri, "TimeSeekRange.dlna.org: npt=7-\r\n").unwrap();
    assert!(head.contains("TimeSeekRange.dlna.org: npt=8.000-"), "{head}");
    says(&t, 1.);
    w.at(9., false);
    assert_eq!(loads(&t), 1);
}

#[test]
fn back_just_after_resuming_reaches_an_earlier_piece() {
    let (t, protocol) = tv(true);
    let mut e = film_episode();
    e.position = 8.;
    let w = Watch::new(protocol, e);
    w.at(8., false);
    wait(|| !t.lock().unwrap().got.is_empty());
    says(&t, 1.);
    w.at(9., false);
    let uri = t.lock().unwrap().uri.clone();
    let (head, body) = get(HERE, "GET", &uri, "TimeSeekRange.dlna.org: npt=0-\r\n").unwrap();
    assert!(head.starts_with("HTTP/1.1 200") && body.len() > t.lock().unwrap().got.len());
    w.at(1., false);
    assert_eq!(loads(&t), 1);
}

#[test]
fn returning_to_zero_after_a_cut_reloads_at_the_last_position() {
    let (t, w, socket) = streaming("lost stream", 0.);
    says(&t, 430.);
    w.at(430., false);
    drop(socket);
    std::thread::sleep(Duration::from_millis(3600));
    let (head, _) = begin(&t, "TimeSeekRange.dlna.org: npt=0-\r\n");
    assert!(head.starts_with("HTTP/1.1 503") && head.contains("Retry-After: 1"), "{head}");
    wait(|| loads(&t) == 2);
    let (_, _socket) = begin(&t, "");
    says(&t, 3.);
    w.at(403., false);
}

#[test]
fn a_stream_cut_long_before_the_tv_stops() {
    let (t, w, socket) = streaming("dry", 0.);
    says(&t, 410.);
    w.at(410., false);
    // It plays on what it has.
    drop(socket);
    std::thread::sleep(Duration::from_millis(900));
    says(&t, 430.);
    w.at(430., false);
    t.lock().unwrap().state = "STOPPED";
    wait(|| loads(&t) == 2);
    let (_, socket) = begin(&t, "");
    says(&t, 3.);
    w.at(403., false);
    // Now somebody stops it.
    drop(socket);
    t.lock().unwrap().state = "STOPPED";
    assert_eq!(w.error(), STOPPED);
    assert_eq!(loads(&t), 2);
}

#[test]
fn stopped_with_the_remote_after_moving_with_it() {
    let (t, w, socket) = streaming("remote", 0.);
    says(&t, 10.);
    w.at(10., false);
    // It hangs up first, and thinks about it for a while.
    drop(socket);
    std::thread::sleep(Duration::from_millis(700));
    let (_, socket) = begin(&t, "TimeSeekRange.dlna.org: npt=900.0-\r\n");
    // Some are stopped for a moment.
    t.lock().unwrap().state = "STOPPED";
    std::thread::sleep(Duration::from_millis(250));
    t.lock().unwrap().state = "PLAYING";
    says(&t, 801.);
    w.at(801., false);
    drop(socket);
    t.lock().unwrap().state = "STOPPED";
    assert_eq!(w.error(), STOPPED);
    assert_eq!(loads(&t), 1);
}

#[test]
fn a_tv_that_cannot_do_with_moving() {
    for says_so in [true, false] {
        let (t, protocol) = tv(true);
        t.lock().unwrap().old = Some(says_so);
        let id = format!("old {says_so}");
        let w = Watch::named(protocol.clone(), film_episode(), &id);
        w.at(0., false);
        assert_eq!(loads(&t), 2);
        let uri = t.lock().unwrap().uri.clone();
        let (head, _) = get(HERE, "HEAD", &uri, "getMediaInfo.sec: 1\r\nTimeSeekRange.dlna.org: npt=8-\r\n").unwrap();
        assert!(head.contains("DLNA.ORG_OP=00") && !["TimeSeekRange", "X-AvailableSeekRange", "X-Seek-Range", "MediaInfo.sec"].iter().any(|h| head.contains(h)), "{head}");
        let about = t.lock().unwrap().about.clone();
        assert!(about.contains("DLNA.ORG_OP=00") && !about.contains("duration="), "{about}");
        drop(w);
        // It is known now.
        let w = Watch::named(protocol, film_episode(), &id);
        w.at(0., false);
        assert_eq!(loads(&t), 3);
    }
}
