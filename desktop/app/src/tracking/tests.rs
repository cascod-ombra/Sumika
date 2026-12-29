use super::api::*;
use super::store::{self, *};
use super::*;
use crate::db::Db;
use serde_json::{Value, json};
use std::io::{BufRead, BufReader, Read, Write};
use std::net::TcpListener;
use std::sync::{Arc, Mutex};

fn book() -> Link {
    Link {
        manga: 1, anime: false, service: Service::Mal, owner: 4, remote: 5, title: "Book".into(), status: "reading".into(),
        progress: 2, score: 8.0, total: 10, pulled: -1, waiting: 0,
    }
}

/// One series with chapters 1 to `n`, newest first.
fn library(n: i64) -> (tempfile::TempDir, Db) {
    let dir = tempfile::tempdir().unwrap();
    let mut d = Db::open(&dir.path().join("library.db")).unwrap();
    let id = d.open_manga("1", false, &json!({ "url": "/a", "title": "A" })).unwrap().id;
    assert_eq!(id, 1);
    d.update_manga(1, &json!({}), &list(n)).unwrap();
    (dir, d)
}

fn list(n: i64) -> Vec<Value> {
    (1..=n).rev().map(|i| json!({ "url": format!("/{i}"), "name": format!("Chapter {i}"), "number": if i % 2 == 0 { json!(i) } else { json!(-1) } })).collect()
}

fn read(d: &Db, upto: i64) {
    d.raw().execute("UPDATE chapter SET read=1 WHERE pos>=(SELECT count(*) FROM chapter)-?1", [upto]).unwrap();
}

fn unread(d: &Db) -> i64 {
    d.raw().query_row("SELECT count(*) FROM chapter WHERE read=0", [], |r| r.get(0)).unwrap()
}

fn session(until: i64) -> Session {
    Session { token: "SECRET-one".into(), refresh: "SECRET-again".into(), until }
}

fn connect(d: &Db, s: Service, owner: i64, until: i64) {
    store::connect(d.raw(), s, owner, "Someone", &session(until).seal().unwrap()).unwrap();
}

#[test]
fn numbers_without_sense_are_nothing() {
    for n in [-1.0, 0.0, 0.5, f64::NAN, f64::INFINITY, 1e30] {
        assert_eq!(whole(n), 0, "{n}");
    }
    assert_eq!(whole(4.9), 4);
}

#[test]
fn progress_never_goes_down_and_is_told_once() {
    assert_eq!(advance(&book(), 2), None);
    assert_eq!(advance(&book(), 1), None);
    assert_eq!(advance(&Link { status: "COMPLETED".into(), ..book() }, 5), None);
    assert_eq!(advance(&book(), 6), Some(Link { progress: 6, ..book() }));
}

#[test]
fn only_a_known_end_completes() {
    assert_eq!(advance(&book(), 11), Some(Link { progress: 10, status: "completed".into(), ..book() }));
    let status = |l: Link, n| advance(&l, n).map(|l| l.status).unwrap();
    assert_eq!(status(Link { total: 0, ..book() }, 11), "reading");
    assert_eq!(status(Link { anime: true, ..book() }, 9), "watching");
    let show = Link { service: Service::AniList, anime: true, ..book() };
    assert_eq!((status(show.clone(), 3), status(show, 10)), ("CURRENT".into(), "COMPLETED".into()));
}

#[test]
fn started_again_on_the_site_is_not_overwritten() {
    let b = Link { progress: 3, total: 0, pulled: 50, ..book() };
    assert_eq!(advance(&b, 50), None);
    assert_eq!(advance(&b, 51).unwrap().progress, 51);
    assert_eq!(advance(&Link { progress: 50, total: 50, ..b }, 50).unwrap().status, "completed");
}

#[test]
fn waits_what_the_service_asks() {
    assert_eq!(retry_after(Some("120"), 0), 120);
    for bad in [None, Some("invalid"), Some("-5"), Some("0"), Some("Thu, 1 Foo 1970 00:01:30 GMT")] {
        assert_eq!(retry_after(bad, 0), 60, "{bad:?}");
    }
    assert_eq!(retry_after(Some("Thu, 1 Jan 1970 00:01:30 GMT"), 0), 90);
    assert_eq!(retry_after(Some("Thu, 24 Dec 2026 10:00:00 GMT"), 1_798_106_390_000), 10);
    assert_eq!(retry_after(Some("99999999999"), 0), 86_400);
}

#[test]
fn numbers_come_from_names() {
    for (name, n) in [
        ("Ch. 12.5", 12.5), ("Capitolo 3", 3.0), ("Vol. 2 Chapter 14: The 7", 14.0), ("Episode 9", 9.0), ("Ep.10", 10.0), ("#4", 4.0),
        ("2 Fast", 2.0), ("Extra", -1.0), ("ch 1,5", 1.5), ("", -1.0), ("Season 2 ep 6", 6.0), ("第5話", 5.0),
    ] {
        assert_eq!(guess(name), n, "{name}");
    }
}

#[test]
fn sign_in_comes_back_only_as_expected() {
    let ok = |s, url: &str| signin::parse(s, url, "s");
    assert_eq!(ok(Service::AniList, "sumika://anilist-auth#access_token=a%2Bb%3D&state=s").unwrap()["access_token"], "a+b=");
    assert_eq!(ok(Service::Mal, "sumika://mal-auth?code=x&state=s").unwrap()["code"], "x");
    for bad in [
        "mal-auth?code=x", "mal-auth?code=x&state=z", "mal-auth?state=s", "mal-auth?code=x&state=s&state=s", "mal-auth#code=x&state=s",
        "user@mal-auth?code=x&state=s", "mal-auth?code=x&state=s&error=denied", "anilist-auth?code=x&state=s", "mal-auth?code=&state=s",
        "mal-auth?code=x&state=s&odd", "mal-auth.com?code=x&state=s", "mal-auth/x?code=x&state=s", "",
    ] {
        assert!(ok(Service::Mal, &format!("sumika://{bad}")).is_none(), "{bad}");
    }
    assert!(ok(Service::AniList, "https://anilist-auth#access_token=a&state=s").is_none());
    assert!(ok(Service::AniList, "sumika://anilist-auth?access_token=a&state=s").is_none());
    assert!(signin::parse(Service::Mal, "sumika://mal-auth?code=x&state=", "").is_none());
}

#[test]
fn a_page_cannot_answer_for_another() {
    let start = Api { cancel: Default::default(), service: Service::Mal, db: Default::default(), at: None }.sign_in("st", "ve");
    let ok = |url: &str| signin::answers(Service::Mal, &start, url);
    assert!(ok("sumika://mal-auth?code=x&state=st") && ok("sumika://mal-auth?error=access_denied&state=st"));
    for bad in ["sumika://mal-auth?code=x", "sumika://mal-auth?code=x&state=", "sumika://mal-auth?code=x&state=other", "sumika://x", "sumika:", "sumika://anilist-auth#access_token=x&state=st", "https://mal-auth?code=x&state=st"] {
        assert!(!ok(bad), "{bad}");
    }
    assert!(!signin::answers(Service::Mal, "https://a/?state=", "sumika://mal-auth?code=x&state="));
}

#[test]
fn linked_series_are_not_forgotten() {
    let (_dir, d) = library(1);
    connect(&d, Service::Mal, 4, i64::MAX);
    let old = "UPDATE manga SET opened=1, favorite=0";
    add(d.raw(), &book()).unwrap();
    d.raw().execute(old, []).unwrap();
    d.clean().unwrap();
    assert!(d.manga(1).unwrap().is_some());
    remove(d.raw(), &book()).unwrap();
    d.clean().unwrap();
    assert!(d.manga(1).unwrap().is_none());
}

/// Also what was there before a renewal, which may have been moved in the file.
#[test]
fn nothing_of_an_account_stays_in_the_file() {
    for sizes in [[2100, 2132, 2100], [4500, 4600, 4500], [600, 700, 5000]] {
        let (dir, d) = library(1);
        let api = Api { cancel: Default::default(), service: Service::Mal, db: dir.path().join("library.db"), at: None };
        let secret = |i: usize| [b"PIECE".to_vec(), vec![b'0' + i as u8; sizes[i]], b"PIECE".to_vec()].concat();
        store::connect(d.raw(), Service::AniList, 1, "Neighbour", &[7; 1500]).unwrap();
        store::connect(d.raw(), Service::Mal, 4, "Mal", &secret(0)).unwrap();
        for i in 1..3 {
            assert!(swap(&api.library().unwrap(), Service::Mal, &secret(i - 1), Some(&secret(i))).unwrap());
        }
        disconnect(d.raw(), Service::Mal).unwrap();
        for f in ["library.db", "library.db-wal"] {
            let b = std::fs::read(dir.path().join(f)).unwrap_or_default();
            assert!(!b.windows(5).any(|w| w == b"PIECE") && !(0..3).any(|i| b.windows(40).any(|w| w == [b'0' + i; 40])), "{f} {sizes:?}");
        }
    }
}

#[test]
fn pages_open_at_the_services() {
    let a = |s| Api { cancel: Default::default(), service: s, db: Default::default(), at: None }.sign_in("st", "ve");
    assert_eq!(a(Service::AniList), "https://anilist.co/api/v2/oauth/authorize?client_id=60859&response_type=token&state=st");
    assert_eq!(
        a(Service::Mal),
        "https://myanimelist.net/v1/oauth2/authorize?response_type=code&client_id=dcc23320510808cbbd7f4053bb6a4d94&code_challenge=ve&code_challenge_method=plain&state=st"
    );
}

/// The normal build knows no other address.
#[cfg(not(feature = "testkit"))]
#[test]
fn the_services_cannot_be_moved() {
    unsafe { std::env::set_var("SUMIKA_TRACK", "http://localhost:1") };
    assert_eq!(other(), None);
    assert!(Api::new(Service::Mal, Default::default()).sign_in("a", "b").starts_with("https://myanimelist.net/"));
    unsafe { std::env::set_var("SUMIKA_TRACK_LIFE", "1") };
    assert_eq!(signin::life().as_secs(), 900);
}

#[test]
fn what_accounts_say_is_brought_once_and_forwards() {
    assert_eq!(to_mark(-1, 12), Some((-1, 12)));
    assert_eq!(to_mark(12, 15), Some((12, 15)));
    assert_eq!((to_mark(12, 12), to_mark(12, 3), to_mark(-1, 0)), (None, None, None));
    assert_eq!(to_mark(0, 2), Some((-1, 2)));

    let (_dir, d) = library(10);
    let c = d.raw();
    add(c, &book()).unwrap();
    assert_eq!(bring(c, &book(), 4, "reading").unwrap(), 4);
    c.execute("UPDATE chapter SET read=0 WHERE url='/3'", []).unwrap();
    assert_eq!(bring(c, &book(), 4, "reading").unwrap(), 0);
    assert_eq!(bring(c, &book(), 6, "reading").unwrap(), 2);
    assert_eq!(unread(&d), 5);
    assert_eq!(c.query_row("SELECT max(read_at) FROM chapter", [], |r| r.get::<_, i64>(0)).unwrap(), 0);
    // Linked to another title in the meantime.
    assert_eq!(bring(c, &Link { remote: 9, ..book() }, 10, "reading").unwrap(), 0);
}

#[test]
fn chapters_listed_later_follow_the_account() {
    let (_dir, mut d) = library(4);
    connect(&d, Service::Mal, 4, 0);
    add(d.raw(), &book()).unwrap();
    bring(d.raw(), &book(), 6, "reading").unwrap();
    d.raw().execute("UPDATE chapter SET read=0 WHERE url='/1'", []).unwrap();
    let last = last_chapter(d.raw(), 1);
    d.update_manga(1, &json!({}), &list(8)).unwrap();
    assert_eq!(reached(d.raw(), 1, last).unwrap(), 0); // not asked for
    set_pull(d.raw(), Service::Mal, true).unwrap();
    assert_eq!(reached(d.raw(), 1, last).unwrap(), 2);
    assert_eq!(unread(&d), 3); // 7, 8 and the one put back by hand
}

#[test]
fn reads_the_lists() {
    let v = json!({"Page":{"mediaList":[{"progress":7,"status":"CURRENT","media":{"id":21}},{"progress":null,"status":"PLANNING","media":{"id":5}},{"progress":3,"media":null}]}});
    let p = anilist_progress(&v).unwrap();
    assert_eq!((p.len(), p[&21].progress, p[&5].progress), (2, 7, 0));
    let m = json!({"data":[{"node":{"id":2},"list_status":{"status":"reading","num_chapters_read":40,"updated_at":"2026-12-20T10:00:00+00:00"}},
        {"node":{"id":3},"list_status":{"status":"completed","num_chapters_read":9,"updated_at":"2026-12-19T11:00:00+01:00"}}],"paging":{"next":"https://x"}});
    let p = mal_progress(&m, false).unwrap();
    assert_eq!((p.entries[&2].progress, p.oldest, p.more), (40, 1_797_674_400_000, true));
    let p = mal_progress(&json!({"data":[{"node":{"id":2},"list_status":{"status":"watching","num_episodes_watched":4}}],"paging":{}}), true).unwrap();
    assert_eq!((p.entries[&2].progress, p.oldest, p.more), (4, i64::MAX, false));
    assert!(mal_progress(&json!([]), true).is_err() && anilist_progress(&Value::Null).is_err());
}

#[test]
fn only_linked_series_of_the_account_now_connected_wait() {
    let (_dir, d) = library(10);
    let c = d.raw();
    read(&d, 5);
    assert_eq!(highest(c, 1), 5);
    assert!(!finished(c, 1).unwrap()); // not linked
    add(c, &book()).unwrap();
    assert!(!finished(c, 1).unwrap()); // no account
    connect(&d, Service::Mal, 4, 0);
    assert!(finished(c, 1).unwrap());
    let a = account(c, Service::Mal).unwrap();
    assert_eq!(links(c, &a, true).unwrap()[0].waiting, 5);

    // Somebody else on the same service: what waited for the first is not theirs, and is there when the first is back.
    connect(&d, Service::Mal, 7, 0);
    let b = account(c, Service::Mal).unwrap();
    assert!(links(c, &b, false).unwrap().is_empty() && link_of(c, 1, &b).is_none() && !finished(c, 1).unwrap());
    connect(&d, Service::Mal, 4, 0);
    assert_eq!(links(c, &a, true).unwrap().len(), 1);

    disconnect(c, Service::Mal).unwrap();
    assert!(account(c, Service::Mal).is_none());
    assert_eq!((links(c, &a, true).unwrap().len(), links(c, &a, false).unwrap().len()), (0, 1));
    // The series goes, and its links with it.
    c.execute("DELETE FROM manga", []).unwrap();
    assert!(links(c, &a, false).unwrap().is_empty());
}

#[test]
fn what_is_finished_while_sending_still_waits() {
    let (_dir, d) = library(10);
    let c = d.raw();
    add(c, &Link { pulled: 2, ..book() }).unwrap();
    connect(&d, Service::Mal, 4, 0);
    let a = account(c, Service::Mal).unwrap();
    set_waiting(c, &book(), 7).unwrap();
    synced(c, &Link { progress: 5, ..book() }, 2, 5).unwrap();
    let l = link_of(c, 1, &a).unwrap();
    assert_eq!((l.progress, l.waiting), (5, 7));
    synced(c, &Link { progress: 7, ..book() }, 5, 7).unwrap();
    // An older answer does not take it back.
    synced(c, &Link { progress: 3, ..book() }, 3, 7).unwrap();
    let l = link_of(c, 1, &a).unwrap();
    assert_eq!((l.progress, l.waiting), (7, 0));
}

#[test]
fn what_the_source_does_not_list_is_still_told() {
    // Moved from a source with more chapters, before the account could be told.
    let (_dir, mut d) = library(6);
    let c = d.raw();
    read(&d, 6);
    connect(&d, Service::Mal, 4, 0);
    add(c, &Link { total: 0, ..book() }).unwrap();
    let a = account(c, Service::Mal).unwrap();
    let now = || link_of(c, 1, &a).unwrap();
    set_waiting(c, &book(), 9).unwrap();
    assert_eq!(to_tell(c, &now()), 9);
    assert!(finished(c, 1).unwrap());
    assert_eq!(now().waiting, 9);
    // Told: from here on only what is read here counts.
    synced(c, &Link { progress: 9, ..book() }, 2, 9).unwrap();
    assert_eq!((now().waiting, to_tell(c, &now())), (0, 6));
    // The source lists more, not read here: what waits is still true.
    set_waiting(c, &book(), 9).unwrap();
    d.update_manga(1, &json!({}), &list(10)).unwrap();
    let c = d.raw();
    let now = || link_of(c, 1, &a).unwrap();
    assert_eq!(to_tell(c, &now()), 9);
    // Put back to unread by the person: not the furthest first, then the furthest, then all.
    let id = |n: i64| c.query_row("SELECT id FROM chapter WHERE name=?1", [format!("Chapter {n}")], |r| r.get::<_, i64>(0)).unwrap();
    d.set_read(1, id(3), false).unwrap();
    assert_eq!(to_tell(c, &now()), 9);
    d.set_read(1, id(6), false).unwrap();
    assert_eq!((now().waiting, to_tell(c, &now())), (5, 5));
    d.set_read_all(1, false).unwrap();
    assert_eq!((now().waiting, to_tell(c, &now())), (0, 0));
    // So it is when nothing was read here.
    set_waiting(c, &book(), 9).unwrap();
    d.set_read_all(1, true).unwrap();
    assert_eq!(now().waiting, 9);
    c.execute("UPDATE chapter SET read=0", []).unwrap();
    d.set_read_all(1, false).unwrap();
    assert_eq!((now().waiting, to_tell(c, &now())), (0, 0));
}

#[test]
fn accounts_are_shown_without_what_opens_them() {
    let (dir, d) = library(1);
    connect(&d, Service::Mal, 4, i64::MAX);
    let shown = format!("{:?}", account(d.raw(), Service::Mal).unwrap());
    assert!(!shown.contains("SECRET"));
    for f in std::fs::read_dir(dir.path()).unwrap().flatten() {
        // The lock file of SQLite cannot be read while it is open, and holds nothing.
        let Ok(b) = std::fs::read(f.path()) else { continue };
        assert!(!b.windows(6).any(|w| w == b"SECRET"), "{:?}", f.file_name());
    }
    let (_, s) = secret_of(d.raw(), Service::Mal).unwrap().unwrap();
    assert_eq!(Session::unseal(&s.unwrap()).unwrap().token, "SECRET-one");
}

type Reply = (u16, &'static str, String);

/// A small service: each request takes the next answer. What was asked is kept.
fn fake(answers: Vec<Reply>) -> (String, Arc<Mutex<Vec<String>>>) {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    // Not "localhost": Windows would try the other kind of address first, for two seconds.
    let at = format!("http://{}", l.local_addr().unwrap());
    let asked: Arc<Mutex<Vec<String>>> = Default::default();
    let log = asked.clone();
    std::thread::spawn(move || {
        for (code, more, body) in answers {
            let Ok((mut s, _)) = l.accept() else { return };
            let mut r = BufReader::new(s.try_clone().unwrap());
            let (mut head, mut len) = (String::new(), 0);
            loop {
                let mut line = String::new();
                r.read_line(&mut line).unwrap();
                if let Some(n) = line.to_lowercase().strip_prefix("content-length:") {
                    len = n.trim().parse().unwrap();
                }
                if line.trim().is_empty() {
                    break;
                }
                head += &line;
            }
            let mut b = vec![0; len];
            r.read_exact(&mut b).unwrap();
            log.lock().unwrap().push(format!("{head}\n{}", String::from_utf8_lossy(&b)));
            let _ = write!(s, "HTTP/1.1 {code} X\r\n{more}Content-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
        }
    });
    (at, asked)
}

/// Tests of the same service would wait for each other's turn: all in one for each.
#[test]
fn talks_to_myanimelist() {
    let (dir, d) = library(10);
    let db = dir.path().join("library.db");
    let far = now() + 3_600_000;
    let api = |at| Api { cancel: Default::default(), service: Service::Mal, db: db.clone(), at: Some(at) };
    let entry = |n| json!({ "id": 5, "num_chapters": 10, "my_list_status": { "status": "reading", "num_chapters_read": n, "score": 8 } }).to_string();
    let fresh = json!({ "access_token": "SECRET-two", "refresh_token": "SECRET-more", "expires_in": 3600 }).to_string();
    let read_token = || Session::unseal(&secret_of(d.raw(), Service::Mal).unwrap().unwrap().1.unwrap()).unwrap().token;

    // Refused, renewed, read, written.
    connect(&d, Service::Mal, 4, far);
    let written = json!({ "status": "reading", "num_chapters_read": 6 }).to_string();
    let (at, asked) = fake(vec![(401, "", "".into()), (200, "", fresh.clone()), (200, "", entry(3)), (200, "", written)]);
    let start = Instant::now();
    let (l, before) = api(at).sync(&book(), 6).unwrap();
    // The renewal counts too: four requests, three pauses.
    assert!(start.elapsed() > Duration::from_millis(6200), "{:?}", start.elapsed());
    assert_eq!((l.progress, before, l.total), (6, 3, 10));
    assert_eq!(read_token(), "SECRET-two");
    let a = asked.lock().unwrap().clone();
    assert!(a[0].starts_with("GET /mal/v2/manga/5?fields=my_list_status,num_chapters ") && a[0].to_lowercase().contains("authorization: bearer secret-one"));
    assert!(a[1].starts_with("POST /mal/token ") && a[1].contains("grant_type=refresh_token") && a[1].contains("refresh_token=SECRET-again"));
    assert!(a[3].starts_with("PUT /mal/v2/manga/5/my_list_status ") && a[3].ends_with("\n\nstatus=reading&num_chapters_read=6"), "{}", a[3]);

    // The site is further on: nothing is written.
    let (at, asked) = fake(vec![(200, "", entry(9))]);
    assert_eq!(api(at).sync(&book(), 6).unwrap().0.progress, 9);
    assert_eq!(asked.lock().unwrap().len(), 1);

    // Things that are not an answer, and a redirect, which is not followed.
    for (code, more, body, e) in [
        (200, "", "<html>", Oops::Broken), (200, "", "[]", Oops::Broken), (500, "", "{}", Oops::Broken), (404, "", "{}", Oops::Missing),
        (302, "Location: http://localhost:9/\r\n", "", Oops::Broken),
    ] {
        let (at, asked) = fake(vec![(code, more, body.into())]);
        assert_eq!(api(at).read(&book()), Err(e), "{code} {body}");
        assert_eq!(asked.lock().unwrap().len(), 1);
    }
    assert_eq!(api("http://localhost:9".into()).read(&book()), Err(Oops::Offline));

    // Another account, or none: nothing leaves.
    assert_eq!(api("http://localhost:9".into()).read(&Link { owner: 8, ..book() }), Err(Oops::Left));

    // Ended, and the renewal is refused: the account has to sign in again. What was there is gone.
    connect(&d, Service::Mal, 4, now() - 1);
    let (at, _) = fake(vec![(400, "", "{}".into())]);
    assert_eq!(api(at.clone()).read(&book()), Err(Oops::Login));
    assert!(!account(d.raw(), Service::Mal).unwrap().ready);
    assert_eq!(api(at).read(&book()), Err(Oops::Login));

    // Disconnected while it was being renewed: it does not come back.
    connect(&d, Service::Mal, 4, now() - 1);
    let old = secret_of(d.raw(), Service::Mal).unwrap().unwrap().1.unwrap();
    disconnect(d.raw(), Service::Mal).unwrap();
    assert!(!swap(d.raw(), Service::Mal, &old, Some(b"x")).unwrap());
    assert_eq!(api("http://localhost:9".into()).read(&book()), Err(Oops::Left));

    // The list, page after page, until all are found.
    connect(&d, Service::Mal, 4, far);
    let page = |id, more| json!({ "data": [{ "node": { "id": id }, "list_status": { "num_chapters_read": 2, "status": "reading", "updated_at": "2026-12-20T10:00:00Z" } }], "paging": if more { json!({ "next": "x" }) } else { json!({}) } }).to_string();
    let (at, asked) = fake(vec![(200, "", page(1, true)), (200, "", page(5, true)), (200, "", page(9, false))]);
    let p = api(at).progress(false, 4, &[5], 0).unwrap();
    assert!(p.len() == 1 && p[&5].progress == 2 && asked.lock().unwrap().len() == 2);

    // Too many: the next one does not even leave until the time has passed.
    let (at, asked) = fake(vec![(429, "Retry-After: 4\r\n", "{}".into())]);
    assert_eq!(api(at.clone()).read(&book()), Err(Oops::Slow(4)));
    assert!(matches!(api(at).read(&book()), Err(Oops::Slow(_))));
    assert_eq!(asked.lock().unwrap().len(), 1);
    std::thread::sleep(Duration::from_millis(4100));

    // Also when it is the renewal that it does not want now. The account stays.
    connect(&d, Service::Mal, 4, now() - 1);
    let (at, asked) = fake(vec![(429, "Retry-After: 120\r\n", "{}".into())]);
    assert_eq!(api(at.clone()).read(&book()), Err(Oops::Slow(120)));
    assert!(asked.lock().unwrap()[0].starts_with("POST /mal/token ") && account(d.raw(), Service::Mal).unwrap().ready);
    assert!(matches!(api(at).read(&book()), Err(Oops::Slow(n)) if n > 100));
    assert_eq!(asked.lock().unwrap().len(), 1);
}

#[test]
fn talks_to_anilist() {
    let (dir, d) = library(10);
    let db = dir.path().join("library.db");
    let api = |at| Api { cancel: Default::default(), service: Service::AniList, db: db.clone(), at: Some(at) };
    let link = Link { service: Service::AniList, status: "CURRENT".into(), ..book() };
    connect(&d, Service::AniList, 4, i64::MAX);

    let media = json!({ "data": { "Page": { "media": [
        { "id": 5, "title": { "userPreferred": "Book" }, "chapters": null, "mediaListEntry": null },
        { "id": 6, "title": { "userPreferred": "Other" }, "chapters": 12, "mediaListEntry": { "status": "CURRENT", "progress": 3, "score": 7.5 } } ] } } });
    let (at, asked) = fake(vec![(200, "", media.to_string())]);
    let r = api(at).search(1, false, 4, "a \"quoted\" title}").unwrap();
    assert_eq!((r.len(), r[0].total, r[0].status.as_str(), r[1].progress, r[1].score, r[1].total), (2, 0, "", 3, 7.5, 12));
    let sent: Value = serde_json::from_str(asked.lock().unwrap()[0].split_once("\n\n").unwrap().1).unwrap();
    assert_eq!(sent["variables"]["q"], "a \"quoted\" title}");
    assert!(!sent["query"].as_str().unwrap().contains("quoted"));

    let now = json!({ "data": { "Media": { "id": 5, "chapters": 6, "mediaListEntry": { "progress": 4, "status": "PLANNING", "score": 0 } } } }).to_string();
    let saved = json!({ "data": { "SaveMediaListEntry": { "progress": 6, "status": "COMPLETED" } } }).to_string();
    let (at, asked) = fake(vec![(200, "", now), (200, "", saved)]);
    let (l, before) = api(at).sync(&link, 6).unwrap();
    assert_eq!((l.progress, l.status.as_str(), before), (6, "COMPLETED", 4));
    assert!(asked.lock().unwrap()[1].contains("SaveMediaListEntry(mediaId:5,progress:6,status:COMPLETED)"));

    // An error with a good status is still an error.
    let (at, _) = fake(vec![(200, "", json!({ "data": null, "errors": [{ "message": "x", "status": 500 }] }).to_string())]);
    assert_eq!(api(at).read(&link), Err(Oops::Broken));

    // Neither another series, nor an entry without its progress, is a series at zero: nothing is sent.
    for media in [json!([]), json!({ "id": 6, "mediaListEntry": null }), json!({ "id": 5, "mediaListEntry": { "status": "CURRENT" } })] {
        let (at, asked) = fake(vec![(200, "", json!({ "data": { "Media": media } }).to_string())]);
        assert_eq!(api(at).sync(&link, 6).err(), Some(Oops::Broken));
        assert_eq!(asked.lock().unwrap().len(), 1);
    }

    // It says that there is no progress: the same as zero.
    let empty = json!({ "data": { "Media": { "id": 5, "mediaListEntry": { "status": "PLANNING", "progress": null } } } });
    let (at, _) = fake(vec![(200, "", empty.to_string())]);
    assert_eq!(api(at).read(&link).unwrap().progress, 0);

    // What was found of one kind is good even when the other could not be asked.
    let list = json!({ "data": { "Page": { "mediaList": [{ "progress": 3, "status": "CURRENT", "media": { "id": 5 } }] } } });
    let (at, _) = fake(vec![(200, "", list.to_string()), (500, "", "{}".into())]);
    let who = account(d.raw(), Service::AniList).unwrap();
    let (found, r) = look(&api(at), &who, vec![Link { anime: true, manga: 2, remote: 9, ..link.clone() }, link.clone()]);
    assert_eq!((found.links.len(), found.links[0].1.as_ref().unwrap().progress, r), (1, 3, Err(Oops::Broken)));

    // A token it no longer knows cannot be renewed.
    let (at, asked) = fake(vec![(400, "", json!({ "data": null, "errors": [{ "message": "Invalid token", "status": 400 }] }).to_string())]);
    assert_eq!(api(at).read(&link), Err(Oops::Login));
    assert!(asked.lock().unwrap().len() == 1 && !account(d.raw(), Service::AniList).unwrap().ready);
}
