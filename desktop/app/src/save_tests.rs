use super::*;

#[test]
fn names_windows_accepts() {
    let n = |s: &str| safe_name(s, 60, "Chapter");
    assert_eq!(n("Vol. 1: \"What?\" <a>/b\\c|d*"), "Vol. 1_ _What__ _a__b_c_d_");
    assert_eq!(n("..\\..\\Windows\\x"), ".._.._Windows_x");
    assert_eq!(n(".."), "Chapter");
    assert_eq!(n("   "), "Chapter");
    assert_eq!(n("One . . "), "One");
    for r in ["CON", "nul", "Com1", "LPT9.txt", "aux.tar.gz", "COM²", "con .x", "CONIN$"] {
        assert!(n(r).starts_with('_'), "{r}");
    }
    assert_eq!(n("Console"), "Console");
    assert_eq!(n("COM10"), "COM10");
    assert_eq!(n("a\u{202e}gpj.exe\0\n"), "agpj.exe");
    let long = n(&"漢😀".repeat(80));
    assert!(long.encode_utf16().count() <= 60 && !long.is_empty());
    // Cut right before a dot or a space.
    assert_eq!(safe_name("abc. def", 5, "x"), "abc");
}

#[test]
fn whole_paths_stay_short() {
    for len in [3, 20, 100, 150] {
        let root = PathBuf::from("C:\\").join("r".repeat(len));
        let n = name_room(&root).unwrap();
        // series \ name (999) \ audio1.part.part
        assert!(root.as_os_str().len() + 1 + n + 1 + n + 6 + 1 + 16 < 248, "{len}");
    }
    assert_eq!(name_room(&PathBuf::from("C:\\").join("r".repeat(230))), None);
}

#[test]
fn only_our_files() {
    for good in ["0001.jpg", "12345.part", "0001.part.part", "video.mp4", "video.journal", "audio2.ts", "sub11.vtt"] {
        assert!(ours(good), "{good}");
    }
    for bad in ["notes.txt", "pages.txt", "sumika-files.txt", "video", "sub.vtt", "..\\video.mp4", "0001.exe", "video.mp4.exe", "x/0001.jpg", "C:video.mp4", "subx.srt", "video.mp4:s"] {
        assert!(!ours(bad), "{bad}");
    }
}

#[test]
fn what_is_worth_trying_again() {
    let o = |s: &str| Oops::new(s.into());
    assert!(o("NETWORK reset").again && o("HTTP 503").again && o("HTTP 408").again && o("HTTP error 500").again);
    assert!(!o("HTTP 404").again && !o("HTTP error 403").again && !o("IOException: SITE_CHECK x").again);
    assert!(o("HTTP 429").again && o("HTTP 429").after.is_some());
    assert!(matches!(o("HTTP 404").stop(), Stop::Expired(_)));
    assert!(matches!(o("CANCELLED").stop(), Stop::Cancelled));
}

#[test]
fn pieces_are_unlocked() {
    // From openssl: "hello, pieces" with key 00..0f and vector 1.
    let key: [u8; 16] = std::array::from_fn(|i| i as u8);
    let iv = 1u128.to_be_bytes();
    let hex = "3e87588ba54db80d21b1f578fce75a14";
    let d: Vec<u8> = (0..hex.len() / 2).map(|i| u8::from_str_radix(&hex[2 * i..2 * i + 2], 16).unwrap()).collect();
    assert_eq!(unlock(d, &key, iv).unwrap(), b"hello, pieces");
    assert_eq!(unlock(vec![1; 15], &key, iv), None);
    assert_eq!(unlock(Vec::new(), &key, iv), None);
}

#[test]
fn a_journal_cut_half_way() {
    let dir = std::env::temp_dir().join(format!("sumika-journal-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let file = dir.join("video.journal");
    std::fs::write(&file, "{\"print\":\"x\"}\n10 10 0\n20 30 -5\n30 6").unwrap();
    let j = Journal::read(&file).unwrap();
    assert_eq!((j.head["print"].as_str(), j.lines), (Some("x"), vec![(10, 10, 0), (20, 30, -5)]));
    let who = json!({});
    let f = Files { part: dir.join("video.part"), journal: file.clone(), dir: &dir, who: &who, span: (0.0, 1.0), before: 0 };
    writeln!(Journal::cut(&f, 1).unwrap(), "7 17 0").unwrap();
    assert_eq!(std::fs::read_to_string(&file).unwrap(), "{\"print\":\"x\"}\n10 10 0\n7 17 0\n");
    std::fs::write(&file, "").unwrap();
    assert!(Journal::read(&file).is_none());
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn a_list_in_place_of_a_video_is_not_opened() {
    let dir = std::env::temp_dir().join(format!("sumika-own-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let mut d = Download { dir: dir.to_string_lossy().into_owned(), info: json!({ "video": "video.mp4", "audio": [], "subtitles": [{ "file": "sub1.srt", "lang": "en" }] }), ..Default::default() };
    std::fs::write(dir.join("video.mp4"), b"\0\0\0\x18ftypisom").unwrap();
    std::fs::write(dir.join("sub1.srt"), "#EXTM3U\nfile:///c:/x").unwrap();
    let own = own_video(&d).unwrap();
    assert!(own.subtitles.is_empty() && own.video.ends_with("video.mp4"));
    std::fs::write(dir.join("video.mp4"), "#EXTM3U\n#EXTINF:1,\nfile:///c:/x").unwrap();
    assert!(own_video(&d).is_none());
    for bad in ["..\\x.mp4", "C:\\x.mp4", "other.mp4"] {
        d.info["video"] = json!(bad);
        assert!(own_video(&d).is_none(), "{bad}");
    }
    std::fs::remove_dir_all(&dir).unwrap();
}

// Whole jobs, against a small site on this computer.

use crate::hls::tests::{part_of, sound, start_of};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex};

/// `answer` gets what was asked (path, then headers in small letters) and writes the whole reply.
fn site(answer: impl Fn(&str, &str, &mut TcpStream) + Send + Sync + 'static) -> String {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    let home = format!("http://{}", l.local_addr().unwrap());
    let answer = Arc::new(answer);
    std::thread::spawn(move || {
        for mut s in l.incoming().flatten() {
            let answer = answer.clone();
            std::thread::spawn(move || {
                let (mut ask, mut b) = (Vec::new(), [0]);
                while !ask.ends_with(b"\r\n\r\n") && s.read(&mut b).is_ok_and(|n| n == 1) {
                    ask.push(b[0]);
                }
                let ask = String::from_utf8_lossy(&ask).into_owned();
                let path = ask.split(' ').nth(1).unwrap_or_default().to_string();
                answer(&path, &ask.to_lowercase(), &mut s);
            });
        }
    });
    home
}

fn reply(s: &mut TcpStream, head: &str, body: &[u8]) {
    let _ = s.write_all(format!("HTTP/1.1 {head}\r\ncontent-length: {}\r\nconnection: close\r\n\r\n", body.len()).as_bytes());
    let _ = s.write_all(body);
}

/// A file served also in parts, without any mark of which version it is.
fn file(s: &mut TcpStream, ask: &str, body: &[u8]) {
    match ask.split("range: bytes=").nth(1).and_then(|r| r.lines().next()?.split_once('-')) {
        Some((from, to)) => {
            let from: usize = from.parse().unwrap();
            let to = to.trim().parse().map_or(body.len(), |t: usize| (t + 1).min(body.len()));
            reply(s, &format!("206 Partial Content\r\ncontent-range: bytes {from}-{}/{}", to - 1, body.len()), &body[from..to]);
        }
        None => reply(s, "200 OK", body),
    }
}

fn empty_folder(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("sumika-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn job(dir: &Path, anime: bool, ask: impl Fn(&str) -> Result<Value, String> + Send + 'static) -> Job {
    Job {
        chapter: Chapter { name: "One".into(), url: "/1".into(), ..Default::default() },
        anime,
        title: "Series".into(),
        dir: dir.to_string_lossy().into_owned(),
        taken: Default::default(),
        info: Value::Null,
        root: dir.to_path_buf(),
        standard: false,
        height: None,
        cancel: Cancel::default(),
        ask: Box::new(move |cmd, _| ask(cmd)),
        image: Box::new(|_, _| Err("no pages here".into())),
        tell: Box::new(|step| {
            if let Step::Folder(_, known) = step {
                known.send(()).unwrap();
            }
        }),
    }
}

/// An episode with one server and this one video.
fn episode(dir: &Path, video: Value) -> Job {
    job(dir, true, move |cmd| Ok(if cmd == "servers" { json!(["A"]) } else { json!([video]) }))
}

fn picture(to: &Path, width: u32) -> Result<(), String> {
    image::RgbImage::new(width, 10).save_with_format(to, image::ImageFormat::Png).map_err(|e| e.to_string())
}

fn film(fill: u8) -> Vec<u8> {
    let mut d = start_of(1000, b"avc1");
    d.extend((300_008u32).to_be_bytes());
    d.extend(b"mdat");
    d.resize(d.len() + 300_000, fill);
    d
}

fn say(r: &Result<(Value, i64), Stop>) -> String {
    match r {
        Ok((v, _)) => format!("saved {v}"),
        Err(Stop::Cancelled) => "cancelled".into(),
        Err(Stop::Trouble(e)) => format!("trouble: {e}"),
        Err(Stop::Expired(e)) => format!("expired: {e}"),
        Err(Stop::Failed(e)) => format!("failed: {e}"),
    }
}

#[test]
fn a_missing_folder_can_still_belong_to_another_download() {
    let root = tempfile::tempdir().unwrap();
    let mut j = job(root.path(), false, |_| unreachable!());
    j.dir.clear();
    let old = root.path().join("series").join("ONE");
    j.taken.push(old.to_string_lossy().into_owned());
    assert_eq!(folder(&j).ok(), Some(root.path().join("Series").join("One (2)")));
    j.dir = root.path().join("Series").join("One").to_string_lossy().into_owned();
    assert_eq!(folder(&j).ok(), Some(root.path().join("Series").join("One (3)")));
}

#[test]
fn a_file_in_place_of_the_folder_is_not_a_missing_folder() {
    let root = tempfile::tempdir().unwrap();
    let series = root.path().join("Series");
    std::fs::create_dir(&series).unwrap();
    let dir = series.join("One");
    std::fs::write(&dir, "mine").unwrap();
    assert!(matches!(remove(&dir, &Value::Null), Err(Stuck::Away(_))));
    assert!(matches!(remove(&series.join("bad\0name"), &Value::Null), Err(Stuck::Away(_))));
}

#[test]
fn a_shorter_list_of_servers_is_tried_by_name() {
    let dir = tempfile::tempdir().unwrap();
    let mut j = job(dir.path(), true, |_| unreachable!());
    let tried = Arc::new(Mutex::new(Vec::new()));
    let log = tried.clone();
    j.ask = Box::new(move |cmd, what| {
        let mut log = log.lock().unwrap();
        if cmd == "servers" {
            return Ok(if log.is_empty() { json!(["A", "B", "C", "D"]) } else { json!(["A", "C", "B"]) });
        }
        log.push(what["server"].as_u64().unwrap());
        if log.len() == 1 { Err("NO_SERVERS".into()) } else { Ok(json!([])) }
    });
    assert!(matches!(j.run(), Err(Stop::Failed(_))));
    assert_eq!(*tried.lock().unwrap(), [0, 0, 2, 1]);
}

/// The places asked for, when the first answer about the servers is `one`, the later ones are `two`,
/// and the first video asked for is no longer there.
fn places(one: &[&str], two: &[&str]) -> Vec<u64> {
    let dir = tempfile::tempdir().unwrap();
    let mut j = job(dir.path(), true, |_| unreachable!());
    let tried = Arc::new(Mutex::new(Vec::new()));
    let (log, one, two) = (tried.clone(), json!(one), json!(two));
    j.ask = Box::new(move |cmd, what| {
        let mut log = log.lock().unwrap();
        if cmd == "servers" {
            return Ok(if log.is_empty() { one.clone() } else { two.clone() });
        }
        log.push(what["server"].as_u64().unwrap());
        if log.len() == 1 { Err("NO_SERVERS".into()) } else { Ok(json!([])) }
    });
    assert!(matches!(j.run(), Err(Stop::Failed(_))));
    tried.lock().unwrap().clone()
}

#[test]
fn servers_with_the_same_name_or_a_new_one_are_all_tried() {
    assert_eq!(places(&["A", "A", "B"], &["A", "A", "B"]), [0, 0, 1, 2]);
    assert_eq!(places(&["A", "A", "B"], &["B", "A", "A"]), [0, 1, 2, 0]);
    assert_eq!(places(&["", ""], &["", ""]), [0, 0, 1]);
    assert_eq!(places(&["A 1", "B 1", "C 1"], &["A 2", "B 2"]), [0, 0, 1]);
    assert_eq!(places(&["A", "B"], &[]), [0]);
}

#[test]
fn a_page_that_comes_twice_does_not_start_the_chapter_over() {
    let dir = empty_folder("twice");
    let asked = Arc::new(Mutex::new(0));
    let saved = Arc::new(Mutex::new(Vec::new()));
    let (n, log) = (asked.clone(), saved.clone());
    let mut j = job(&dir, false, move |_| {
        *n.lock().unwrap() += 1;
        let key = *n.lock().unwrap();
        Ok(json!([10, 11, 12, 10].map(|u| json!({ "url": format!("/{u}?key={key}") }))))
    });
    j.image = Box::new(move |what, to| {
        if *asked.lock().unwrap() == 1 && what["index"] == 2 {
            return Err("HTTP error 403".into());
        }
        log.lock().unwrap().push(what["index"].as_u64().unwrap());
        picture(to, what["url"].as_str().unwrap()[1..3].parse().unwrap())
    });
    assert!(j.run().is_ok());
    assert_eq!(*saved.lock().unwrap(), [0, 1, 2, 3]);
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn a_pause_during_an_empty_answer_is_a_pause() {
    let dir = tempfile::tempdir().unwrap();
    let mut j = job(dir.path(), false, |_| unreachable!());
    let cancel = j.cancel.clone();
    j.ask = Box::new(move |_, _| {
        cancel.cancel();
        Ok(json!([]))
    });
    assert_eq!(say(&j.run()), "cancelled");
}

#[test]
fn files_of_the_person_stay() {
    let dir = empty_folder("mine");
    let list = |_: &str| Ok(json!([{ "url": "/a" }, { "url": "/b" }]));
    let mut j = job(&dir, false, list);
    // Paused after the first page.
    let cancel = j.cancel.clone();
    j.image = Box::new(move |what, to| if what["index"] == 0 { picture(to, 10) } else { cancel.cancel(); Err("CANCELLED".into()) });
    assert_eq!(say(&j.run()), "cancelled");
    let mine = ["2025.jpg", "video.mp4", "0007.part", "notes.txt"];
    mine.iter().for_each(|n| std::fs::write(dir.join(n), "mine").unwrap());
    let mut j = job(&dir, false, list);
    j.image = Box::new(|_, to| picture(to, 10));
    let (info, _) = j.run().unwrap_or_else(|_| panic!("not saved"));
    assert_eq!(info["pages"], json!(["0001.png", "0002.png"]));
    for n in mine {
        assert!(dir.join(n).is_file(), "{n} is gone after going on");
    }
    assert!(remove(&dir, &info).is_ok());
    for n in mine {
        assert!(dir.join(n).is_file(), "{n} is gone after deleting");
    }
    assert!(!dir.join("0001.png").exists() && !dir.join("0002.png").exists());
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn passwords_go_only_where_they_belong() {
    let seen = Arc::new(Mutex::new(Vec::new()));
    let log = seen.clone();
    let other = site(move |path, ask, s| {
        log.lock().unwrap().push(format!("{path} {ask}"));
        reply(s, "200 OK", &sound(50));
    });
    let (seen_home, there) = (Arc::new(Mutex::new(Vec::new())), other.clone());
    let log = seen_home.clone();
    let home = site(move |path, ask, s| {
        log.lock().unwrap().push(format!("{path} {ask}"));
        match path {
            "/list.m3u8" => reply(s, "200 OK", format!("#EXTM3U\n#EXTINF:1,\nown.aac\n#EXTINF:1,\n{there}/named.aac\n#EXTINF:1,\nmoved.aac\n#EXT-X-ENDLIST").as_bytes()),
            "/moved.aac" => reply(s, &format!("302 Found\r\nlocation: {there}/moved.aac"), b""),
            _ => reply(s, "200 OK", &sound(50)),
        }
    });
    let dir = empty_folder("secrets");
    let headers = json!({ "Authorization": "Bearer secret1", "Cookie": "s=secret2", "Referer": "https://site.example/", "Origin": "https://site.example", "User-Agent": "Agent/1" });
    let r = episode(&dir, json!({ "title": "V", "url": format!("{home}/list.m3u8"), "headers": headers })).run();
    assert!(r.is_ok(), "{}", say(&r));
    for ask in seen_home.lock().unwrap().iter() {
        assert!(ask.contains("secret1") && ask.contains("secret2"), "{ask}");
    }
    let seen = seen.lock().unwrap();
    assert_eq!(seen.len(), 2);
    for ask in seen.iter() {
        assert!(ask.contains("referer: https://site.example/") && ask.contains("origin: https://site.example") && ask.contains("agent/1"), "{ask}");
        assert!(!ask.contains("secret"), "{ask}");
    }
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn a_file_without_a_mark_is_compared() {
    for (what, now) in [("same", film(1)), ("other", film(2))] {
        let sent = Arc::new(Mutex::new(Vec::new()));
        let (log, body) = (sent.clone(), now.clone());
        let home = site(move |_, ask, s| {
            log.lock().unwrap().push(ask.split("range: ").nth(1).and_then(|r| r.lines().next()).unwrap_or("all").to_string());
            file(s, ask, &body);
        });
        let dir = empty_folder(&format!("unmarked-{what}"));
        std::fs::write(dir.join("video.part"), &film(1)[..200_000]).unwrap();
        let head = json!({ "server": "A", "title": "V", "wanted": null, "total": now.len(), "tag": "" });
        std::fs::write(dir.join("video.journal"), format!("{head}\n")).unwrap();
        std::fs::write(dir.join(NOTED), "video.part\nvideo.journal\n").unwrap();
        let r = episode(&dir, json!({ "title": "V", "url": format!("{home}/v.mp4") })).run();
        assert!(r.is_ok(), "{}", say(&r));
        assert!(std::fs::read(dir.join("video.mp4")).unwrap() == now, "{what}: the file is made of two");
        assert_eq!(sent.lock().unwrap().iter().any(|r| r == "bytes=200000-"), what == "same", "{what}");
        std::fs::remove_dir_all(&dir).unwrap();
    }
}

#[test]
fn another_quality_is_not_a_way_to_go_on() {
    let better = Arc::new(Mutex::new(false));
    let cancel = Arc::new(Mutex::new(Cancel::default()));
    let (b, c) = (better.clone(), cancel.clone());
    let home = site(move |path, _, s| {
        let better = *b.lock().unwrap();
        let list = "#EXTM3U\n#EXTINF:1,\n1.aac\n#EXTINF:1,\n2.aac\n#EXTINF:1,\n3.aac\n#EXT-X-ENDLIST";
        let low = "#EXT-X-STREAM-INF:BANDWIDTH=100,RESOLUTION=640x360,CODECS=\"avc1\"\nlow/i.m3u8\n";
        let high = "#EXT-X-STREAM-INF:BANDWIDTH=900,RESOLUTION=1920x1080,CODECS=\"avc1\"\nhigh/i.m3u8\n";
        match path {
            "/i.m3u8" => reply(s, "200 OK", format!("#EXTM3U\n{low}{}", if better { high } else { "" }).as_bytes()),
            "/low/i.m3u8" | "/high/i.m3u8" => reply(s, "200 OK", list.as_bytes()),
            _ => {
                if path == "/low/3.aac" && !better {
                    c.lock().unwrap().cancel();
                }
                let mut d = sound(50);
                if path.starts_with("/high") {
                    d.iter_mut().filter(|b| **b == 7).for_each(|b| *b = 9);
                }
                reply(s, "200 OK", &d);
            }
        }
    });
    let video = json!({ "title": "V", "url": format!("{home}/i.m3u8") });
    let (dir, whole) = (empty_folder("quality"), empty_folder("quality-whole"));
    let j = episode(&dir, video.clone());
    *cancel.lock().unwrap() = j.cancel.clone();
    assert_eq!(say(&j.run()), "cancelled");
    assert!(std::fs::metadata(dir.join("video.part")).unwrap().len() > 0);
    *better.lock().unwrap() = true;
    for d in [&dir, &whole] {
        let r = episode(d, video.clone()).run();
        assert!(r.is_ok(), "{}", say(&r));
    }
    assert!(std::fs::read(dir.join("video.ts")).unwrap() == std::fs::read(whole.join("video.ts")).unwrap(), "two qualities in one file");
    [dir, whole].iter().for_each(|d| std::fs::remove_dir_all(d).unwrap());
}

#[test]
fn a_list_of_pages_that_changed_starts_over() {
    for prefix in ["/", "/img?page="] {
        let dir = empty_folder("order");
        let asked = Arc::new(Mutex::new(0));
        let (n, m) = (asked.clone(), asked.clone());
        let mut j = job(&dir, false, move |_| {
            *n.lock().unwrap() += 1;
            let list = if *n.lock().unwrap() == 1 { [11, 12, 13] } else { [13, 11, 12] };
            Ok(json!(list.map(|u| json!({ "url": format!("{prefix}{u}") }))))
        });
        j.image = Box::new(move |what, to| {
            if *m.lock().unwrap() == 1 && what["index"] == 1 {
                return Err("HTTP error 403".into());
            }
            picture(to, what["url"].as_str().unwrap().strip_prefix(prefix).unwrap().parse().unwrap())
        });
        let r = j.run();
        let Ok((info, _)) = &r else { panic!("{}", say(&r)) };
        let widths: Vec<u32> = info["pages"].as_array().unwrap().iter().map(|p| pictures::size_of(&dir.join(p.as_str().unwrap())).unwrap().0).collect();
        assert_eq!(widths, [13, 11, 12]);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}

/// How a job ends when it is paused half a second after it began, and whether it did so soon.
fn paused(j: Job) -> String {
    let (tx, rx) = std::sync::mpsc::channel();
    let cancel = j.cancel.clone();
    std::thread::spawn(move || drop(tx.send(say(&j.run()))));
    std::thread::sleep(Duration::from_millis(500));
    cancel.cancel();
    rx.recv_timeout(Duration::from_secs(4)).unwrap_or("still waiting".into())
}

#[test]
fn a_pause_is_heard_while_waiting() {
    // A byte now and then, without an end.
    let home = site(|path, _, s| {
        let drip = |s: &mut TcpStream, first: &str| {
            let _ = s.write_all(format!("HTTP/1.1 200 OK\r\ncontent-length: 900000\r\n\r\n{first}").as_bytes());
            while s.write_all(b"\n").is_ok() {
                std::thread::sleep(Duration::from_millis(50));
            }
        };
        match path {
            "/ranges.m3u8" => reply(s, "200 OK", b"#EXTM3U\n#EXTINF:1,\n#EXT-X-BYTERANGE:1000@500000\nall.ts\n#EXT-X-ENDLIST"),
            "/list.m3u8" => drip(s, "#EXTM3U\n"),
            _ => drip(s, ""),
        }
    });
    for path in ["list.m3u8", "ranges.m3u8", "beginning.mp4"] {
        let dir = empty_folder(path);
        assert_eq!(paused(episode(&dir, json!({ "title": "V", "url": format!("{home}/{path}") }))), "cancelled", "{path}");
        let _ = std::fs::remove_dir_all(&dir);
    }
}

#[test]
fn a_pause_during_a_failure_is_a_pause() {
    let dir = empty_folder("pause");
    let mut j = job(&dir, false, |_| Ok(json!([{ "url": "/a" }])));
    let cancel = j.cancel.clone();
    j.image = Box::new(move |_, _| {
        cancel.cancel();
        Err("HTTP error 500".into())
    });
    assert_eq!(say(&j.run()), "cancelled");
    // While the subtitles fail: not "saved without them".
    let cancel = Arc::new(Mutex::new(Cancel::default()));
    let c = cancel.clone();
    let home = site(move |path, ask, s| {
        if path == "/v.mp4" {
            return file(s, ask, &film(1));
        }
        c.lock().unwrap().cancel();
        reply(s, "500 No", b"");
    });
    let j = episode(&dir, json!({ "title": "V", "url": format!("{home}/v.mp4"), "subtitles": [{ "url": format!("{home}/s.vtt"), "lang": "en" }] }));
    *cancel.lock().unwrap() = j.cancel.clone();
    assert_eq!(say(&j.run()), "cancelled");
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn a_change_of_format_is_refused() {
    let home = site(|path, _, s| match path {
        "/i.m3u8" => reply(s, "200 OK", b"#EXTM3U\n#EXT-X-MAP:URI=\"a\"\n#EXTINF:1,\n1.m4s\n#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"b\"\n#EXTINF:1,\n2.m4s\n#EXT-X-ENDLIST"),
        "/a" => reply(s, "200 OK", &start_of(1000, b"avc1")),
        "/b" => reply(s, "200 OK", &start_of(1000, b"hvc1")),
        _ => reply(s, "200 OK", &part_of(0)),
    });
    let dir = empty_folder("maps");
    let r = episode(&dir, json!({ "title": "V", "url": format!("{home}/i.m3u8") })).run();
    assert_eq!(say(&r), "failed: This video changes format half-way: it cannot be saved as one file.");
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn what_cannot_be_deleted_is_told_apart() {
    let root = empty_folder("stuck");
    let dir = root.join("Series").join("One");
    std::fs::create_dir_all(&dir).unwrap();
    let info = json!({ "pages": ["0001.png", "0002.png", "0003.png", "..\\x.png"] });
    (1..4).for_each(|i| std::fs::write(dir.join(format!("000{i}.png")), "x").unwrap());
    std::fs::write(root.join("Series").join("x.png"), "x").unwrap();
    {
        // As long as somebody keeps it open for themselves.
        use std::os::windows::fs::OpenOptionsExt;
        let _held = File::options().read(true).share_mode(1).open(dir.join("0002.png")).unwrap();
        let Err(Stuck::Files(_, left)) = remove(&dir, &info) else { panic!() };
        assert_eq!(left, ["0002.png"]);
        assert!(!dir.join("0001.png").exists() && !dir.join("0003.png").exists());
    }
    assert!(remove(&dir, &json!({ "left": ["0002.png"] })).is_ok() && !dir.exists());
    assert!(root.join("Series").join("x.png").exists());
    // Gone for good, then the disk itself.
    assert!(remove(&dir, &info).is_ok());
    std::fs::remove_dir_all(&root).unwrap();
    assert!(matches!(remove(&dir, &info), Err(Stuck::Away(_))));
}

#[test]
fn a_file_of_the_person_with_our_name_is_not_overwritten() {
    let dir = empty_folder("taken");
    std::fs::write(dir.join("video.mp4"), "mine").unwrap();
    let home = site(|_, ask, s| file(s, ask, &film(1)));
    let r = episode(&dir, json!({ "title": "V", "url": format!("{home}/v.mp4") })).run();
    assert!(say(&r).contains("another file called video.mp4"), "{}", say(&r));
    assert_eq!(std::fs::read(dir.join("video.mp4")).unwrap(), b"mine");
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn something_short_is_not_a_video() {
    let home = site(|path, ask, s| match path {
        "/short.mp4" => file(s, ask, b"\0\0\0\x10ftypisom\0\0\0\0\0\0\0\x10mdat12345678"),
        "/v.mp4" => file(s, ask, &film(1)),
        // EBML, then a segment with some empty space and its tracks, or none.
        "/v.mkv" => file(s, ask, b"\x1A\x45\xDF\xA3\x82ab\x18\x53\x80\x67\x01\xFF\xFF\xFF\xFF\xFF\xFF\xFF\xEC\x81x\x16\x54\xAE\x6B\x82ab"),
        _ => file(s, ask, b"\x1A\x45\xDF\xA3\x82ab\x18\x53\x80\x67\x86\xEC\x84xxxx"),
    });
    for (path, good) in [("short.mp4", false), ("v.mp4", true), ("v.mkv", true), ("empty.mkv", false)] {
        let dir = empty_folder(path);
        for _ in 0..2 {
            let r = episode(&dir, json!({ "title": "V", "url": format!("{home}/{path}") })).run();
            assert_eq!(r.is_ok(), good, "{path} {}", say(&r));
        }
        std::fs::remove_dir_all(&dir).unwrap();
    }
}

#[test]
fn whose_site_it_is() {
    let h = |url: &str| at_home("https://a.b/x.m3u8", url);
    assert!(h("https://a.b/y") && h("https://a.b:443/y") && h("https://A.B/y"));
    for no in ["http://a.b/y", "https://c.a.b/y", "https://a.b:8443/y", "https://a.b.c/y", "https://a.b@c.d/y", "file:///a.b/y", ""] {
        assert!(!h(no), "{no}");
    }
    assert!(at_home("http://a.b/x", "https://a.b/y"));

    let other = site(|_, _, s| reply(s, "200 OK", b"#EXTM3U\n#EXTINF:1,\nx.ts\n#EXT-X-ENDLIST"));
    let home = site(move |path, _, s| match path {
        "/file.mp4" => reply(s, "200 OK", &film(1)),
        "/own.m3u8" => reply(s, "200 OK", b"#EXTM3U\n#EXTINF:1,\nx.ts\n#EXT-X-ENDLIST"),
        "/all.m3u8" => reply(s, "200 OK", b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nown.m3u8\n"),
        "/some.m3u8" => reply(s, "200 OK", b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nown.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2\nnamed.m3u8\n"),
        "/named.m3u8" => reply(s, "200 OK", format!("#EXTM3U\n#EXTINF:1,\n{other}/x.ts\n#EXT-X-ENDLIST").as_bytes()),
        "/key.m3u8" => reply(s, "200 OK", format!("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"{other}/k\"\n#EXTINF:1,\nx.ts\n#EXT-X-ENDLIST").as_bytes()),
        "/moved.m3u8" => reply(s, &format!("302 Found\r\nlocation: {other}/x.m3u8"), b""),
        _ => reply(s, "404 No", b""),
    });
    for (path, own) in [("file.mp4", true), ("own.m3u8", true), ("all.m3u8", true), ("some.m3u8", false), ("named.m3u8", false), ("key.m3u8", false), ("moved.m3u8", false), ("none", false)] {
        assert_eq!(stays_home(&json!({}), &format!("{home}/{path}"), &Cancel::default()), own, "{path}");
    }
}
