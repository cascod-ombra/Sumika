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
    got: Vec<u8>,
    seeks: bool,
    /// Says yes to a seek, and stays where it is.
    ignores: bool,
    length: &'static str,
}

type Shared = Arc<Mutex<Tv>>;

fn inside<'a>(s: &'a str, tag: &str) -> &'a str {
    s.split_once(&format!("<{tag}>")).and_then(|(_, r)| r.split_once(&format!("</{tag}>"))).map_or("", |v| v.0)
}

fn tv(comes: bool) -> (Shared, Protocol) {
    let tv = Arc::new(Mutex::new(Tv { log: vec![], uri: String::new(), about: String::new(), state: "NO_MEDIA_PRESENT", at: "0:00:00", comes, got: vec![], seeks: true, ignores: false, length: "0:20:00" }));
    let state = tv.clone();
    let port = serve(move |mut ask| {
        let action = ask.headers.lines().find_map(|l| l.strip_prefix("soapaction:")).unwrap_or_default().trim_matches(['"', ' ']).rsplit('#').next().unwrap().to_string();
        let mut t = state.lock().unwrap();
        let body = ask.body.clone();
        let mut answer = String::new();
        match action.as_str() {
            "gettransportinfo" => answer = format!("<CurrentTransportState>{}</CurrentTransportState>", t.state),
            "getpositioninfo" => answer = format!("<TrackDuration>{}</TrackDuration><TrackURI>{}</TrackURI><RelTime>{}</RelTime>", t.length, t.uri, t.at),
            "getvolume" => answer = "<CurrentVolume>40</CurrentVolume>".into(),
            "getmute" => answer = "<CurrentMute>1</CurrentMute>".into(),
            "setavtransporturi" => {
                t.uri = inside(&body, "CurrentURI").into();
                t.about = inside(&body, "CurrentURIMetaData").into();
                t.state = "STOPPED";
                t.at = "0:00:00";
                t.log.push("load".into());
            }
            "play" => {
                t.state = "PLAYING";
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
    assert!(head.starts_with("HTTP/1.1 206") && head.contains("Content-Range: bytes 1000-1999/200024") && head.contains("DLNA.ORG_OP=01"), "{head}");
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
    assert!(head.contains("DLNA.ORG_OP=00") && head.contains("CaptionInfo.sec: "), "{head}");
    let sub = load(&uri.replace("video.ts", "video.srt"));
    assert!(sub.starts_with(b"1\n00:00:01,000 --> 00:00:02,000\nHello"));

    // The TV cannot move inside it: it gets another one, from the piece asked for.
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
    // Before the TV comes: it is left without a video, and only says that it stopped.
    let (e, _) = expiring(before(false));
    let (tv1, protocol) = tv(true);
    let w = Watch::new(protocol, e);
    w.at(0.0, false);
    wait(|| has(&tv1, "play"));
    std::thread::sleep(Duration::from_millis(500));
    tv1.lock().unwrap().state = "STOPPED";
    assert_eq!(w.error(), media::FETCH);
    // Later: it goes on asking.
    let (e, _) = expiring(before(false) + 1);
    let (tv2, protocol) = tv(true);
    let w = Watch::new(protocol, e);
    w.at(0.0, false);
    wait(|| tv2.lock().unwrap().got == mp4());
    let uri = tv2.lock().unwrap().uri.clone();
    (0..3).for_each(|_| drop(get(HERE, "GET", &uri, "Range: bytes=1000-\r\n")));
    assert_eq!(w.error(), media::FETCH);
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
