use super::*;
use rusqlite::Connection;
use serde_json::json;
use std::io::Read;

fn db() -> (tempfile::TempDir, Connection) {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("library.db");
    drop(crate::db::Db::open(&path).unwrap());
    (dir, Connection::open(path).unwrap())
}

fn fixture() -> Backup {
    let v = json!({
        "format": FORMAT,
        "manga": [{"source": i64::MAX,"url":"/series","title":"A","favorite":true,"dateAdded":55,"readerMode":"LONG_STRIP",
            "chapters":[{"url":"/a","name":"First","lastPage":8,"pageCount":20,"read":true,"lastReadAt":9}]}],
        "anime":[{"source":-2,"url":"/show","title":"B","episodes":[
            {"url":"/e","name":"One","positionMs":54678,"durationMs":1080123,"lastWatchedAt":10}]}],
        "settings":{"theme_picked":{"s":"plum"},"reader_mode":{"s":"LEFT_TO_RIGHT"},"player_sub_lang":{"s":"off"},
            "player_speed":{"f":1.25},"player_audio_lang":{"s":"ja"},"unknown":{"s":"ignore me"}},
        "somethingElse":{"nested":[42]}
    });
    read(v.to_string().as_bytes(), LIMIT).unwrap()
}

#[test]
fn android_merge_keeps_metadata_and_the_newer_position_even_if_smaller() {
    let (_dir, mut c) = db();
    let mut b = fixture();
    assert!(b.ignored);
    assert_eq!(store::restore(&mut c, &b, |_| {}).unwrap().added, 2);
    let s = &mut b.manga[0];
    s.title = "Different".into();
    s.favorite = false;
    s.date_added = 999;
    s.reader_mode = Some("RIGHT_TO_LEFT".into());
    let item = &mut s.chapters[0];
    item.read = false;
    item.last_page = 3;
    item.page_count = 10;
    item.last_read_at = 11;
    let e = &mut b.anime[0].episodes[0];
    e.seen = true;
    e.last_watched_at = 9;
    e.position_ms = 120000;
    e.duration_ms = 1200000;
    assert_eq!(store::restore(&mut c, &b, |_| {}).unwrap().updated, 2);
    let before = c.total_changes();
    assert_eq!(store::restore(&mut c, &b, |_| {}).unwrap().unchanged, 2);
    assert_eq!(before, c.total_changes());
    let saved = store::snapshot(&mut c, false, |_| {}).unwrap();
    let m = &saved.manga[0];
    assert!(m.favorite);
    assert_eq!((m.title.as_str(), m.date_added, m.reader_mode.as_deref()), ("A", 55, Some("LONG_STRIP")));
    let x = &m.chapters[0];
    assert_eq!((x.read, x.last_page, x.page_count, x.last_read_at), (true, 3, 20, 11));
    let y = &saved.anime[0].episodes[0];
    assert_eq!((y.seen, y.position_ms, y.duration_ms, y.last_watched_at), (true, 54000, 1200000, 10));
}

#[test]
fn history_without_a_date_survives_startup_and_a_tie_keeps_the_local_page() {
    let (dir, mut c) = db();
    let mut b = fixture();
    b.anime.clear();
    let m = &mut b.manga[0];
    m.favorite = false;
    m.chapters[0].read = false;
    m.chapters[0].last_read_at = 0;
    store::restore(&mut c, &b, |_| {}).unwrap();
    crate::db::Db::open(&dir.path().join("library.db")).unwrap().clean().unwrap();
    b.manga[0].chapters[0].last_page = 11;
    let changes = store::restore(&mut c, &b, |_| {}).unwrap();
    assert_eq!(changes.unchanged, 1);
    assert_eq!(store::snapshot(&mut c, false, |_| {}).unwrap().manga[0].chapters[0].last_page, 8);
}

#[test]
fn only_compatible_settings_and_media_types_change() {
    let (_dir, mut c) = db();
    store::restore(&mut c, &fixture(), |_| {}).unwrap();
    let json=br#"{"format":"sumika-backup","anime":[{"source":9223372036854775807,"url":"/series","title":"Wrong kind"}],
        "settings":{"theme_picked":{"s":"unknown"},"reader_mode":{"s":"UNKNOWN"},"player_speed":{"f":999},"player_audio_lang":{"s":"file:///bad"}}}"#;
    let b = read(json.as_slice(), LIMIT).unwrap();
    assert!(b.ignored);
    let changes = store::restore(&mut c, &b, |_| {}).unwrap();
    assert_eq!((changes.conflicts, changes.settings), (1, 0));
    let saved = store::snapshot(&mut c, false, |_| {}).unwrap();
    assert_eq!(saved.manga[0].title, "A");
    assert_eq!(saved.settings.values().count(), 5);
}

#[test]
fn settings_allowlist_and_opaque_cover() {
    let (dir, mut c) = db();
    store::restore(&mut c, &fixture(), |_| {}).unwrap();
    c.execute_batch(
        "INSERT INTO setting VALUES('window','private'),('site-session','private');
        UPDATE manga SET memo='private', cover='content://covers/1';
        INSERT INTO chapter(manga,url,name,pos,read) VALUES(1,'','invalid',1,1)",
    )
    .unwrap();
    let b = store::snapshot(&mut c, false, |_| {}).unwrap();
    assert_eq!(b.skipped, 1);
    let raw = serde_json::to_string(&b).unwrap();
    assert!(!raw.contains("private") && !raw.contains("unknown"));
    assert_eq!(b.settings.values().count(), 5);
    assert_eq!(b.manga[0].thumbnail_url.as_deref(), Some("content://covers/1"));
    let file = dir.path().join("copy.sumika");
    save(&file, &b, false).unwrap();
    let bytes = std::fs::read(&file).unwrap();
    let saved = read(bytes.as_slice(), LIMIT).unwrap();
    assert!(!saved.ignored);
    assert_eq!(serde_json::to_string(&saved).unwrap(), raw);
    assert!(save(&file, &Backup::new(), true).is_err());
    assert_eq!(std::fs::read(file).unwrap(), bytes);
}

#[test]
fn opaque_addresses_round_trip_and_bad_entries_are_counted() {
    let (dir, mut db) = db();
    let ids = [
        "?author=12",
        "?keyword=x",
        "/title/dungeons&monkeys",
        r#"{"path":"a\\b"}"#,
        "dir:a",
        "zip:b",
    ];
    let mut b = fixture();
    b.manga[0].url = "primary:Manga/X".into();
    b.manga[0].chapters = ids
        .iter()
        .map(|s| Chapter {
            url: s.to_string(),
            read: true,
            ..Default::default()
        })
        .collect();
    b.manga[0].chapters.push(Chapter {
        url: "bad\nid".into(),
        ..Default::default()
    });
    b.anime[0].episodes.push(Episode {
        url: "a".repeat(16385),
        ..Default::default()
    });
    b.manga.push(Series {
        source: 3,
        url: String::new(),
        ..Default::default()
    });
    let raw = serde_json::to_vec(&b).unwrap();
    let b = read(raw.as_slice(), LIMIT).unwrap();
    assert_eq!((b.count(), b.skipped, b.anime[0].episodes.len()), (2, 3, 1));
    store::restore(&mut db, &b, |_| {}).unwrap();
    let out = store::snapshot(&mut db, false, |_| {}).unwrap();
    let path = dir.path().join("ids.sumika");
    save(&path, &out, false).unwrap();
    let copy = read(std::fs::File::open(path).unwrap(), LIMIT).unwrap();
    assert_eq!(copy.manga[0].url, "primary:Manga/X");
    assert_eq!(copy.manga[0].chapters.iter().map(|c| c.url.as_str()).collect::<Vec<_>>(), ids);
}

#[test]
fn phone_files_do_not_count_as_restorable_series() {
    let v = json!({"format":FORMAT,"manga":[{"source":0,"url":"primary:Manga/X","title":"Local",
        "chapters":[{"url":"zip:one","name":"One"}]},{"source":2,"url":"/x","title":"Online"}]});
    let b = read(v.to_string().as_bytes(), LIMIT).unwrap();
    assert_eq!((b.count(), b.skipped), (1, 0));
    assert!(b.note().contains("1 series from files on the phone was left out"));
    assert!(!b.summary().contains("chapter"));
}

#[test]
fn refresh_keeps_undated_page_progress_when_a_chapter_disappears() {
    let (dir, mut c) = db();
    let mut b = fixture();
    b.manga[0].chapters[0].read = false;
    b.manga[0].chapters[0].last_read_at = 0;
    store::restore(&mut c, &b, |_| {}).unwrap();
    let mut d = crate::db::Db::open(&dir.path().join("library.db")).unwrap();
    d.update_manga(1, &json!({}), &[json!({"url":"/other","name":"Other"})]).unwrap();
    d.update_manga(1, &json!({}), &[json!({"url":"/a","name":"First"})]).unwrap();
    assert_eq!(d.chapters(1).unwrap()[0].page, 8);
}

#[test]
fn genres_keep_the_first_256_in_both_formats() {
    let mut b = fixture();
    let names: Vec<_> = (0..300).map(|i| format!("g{i}")).collect();
    b.manga[0].genres = Some(names.join("\n"));
    let mut pb = Vec::new();
    tachibk::write(&mut pb, &b).unwrap();
    for raw in [serde_json::to_vec(&b).unwrap(), pb] {
        let decoded = read(raw.as_slice(), LIMIT).unwrap();
        assert_eq!(decoded.manga[0].genres.as_deref().unwrap(), names[..256].join("\n"));
    }
    b.validate(false).unwrap();
    assert_eq!(b.manga[0].genres.as_deref().unwrap(), names[..256].join("\n"));
}

#[test]
fn unknown_protobuf_chapter_number_is_minus_one() {
    let mut pb = Vec::new();
    tachibk::write(&mut pb, &fixture()).unwrap();
    assert!(pb.windows(5).any(|w| w == [9 << 3 | 5, 0, 0, 128, 191]));
}

#[test]
fn length_123_is_protobuf_and_a_bom_can_prefix_json() {
    let mut pb = vec![10, 123, 8, 2, 18, 119];
    pb.resize(125, b'x');
    assert_eq!(read(pb.as_slice(), LIMIT).unwrap().manga[0].url.len(), 119);
    assert!(read("\u{feff}{\"format\":\"sumika-backup\"}".as_bytes(), LIMIT).is_ok());
}

#[test]
fn sheets_omit_zero_counts_and_describe_changes() {
    let mut b = fixture();
    b.anime.clear();
    assert_eq!(b.summary(), "Date unknown\n1 series · 1 chapter");
    b.manga[0].chapters.push(Chapter::default());
    assert!(b.summary().ends_with("2 chapters"));
    let changed = store::Changes {
        added: 2,
        updated: 1,
        unchanged: 3,
        settings: 5,
        ..Default::default()
    };
    assert_eq!(changed.summary(), "2 series added\n1 updated\n3 already up to date\n5 settings changed");
    assert_eq!(
        store::Changes {
            unchanged: 2,
            ..Default::default()
        }
        .summary(),
        "Everything was already here."
    );
    assert_eq!(
        store::Changes {
            settings: 1,
            ..Default::default()
        }
        .summary(),
        "1 setting changed"
    );
}

#[test]
fn late_failure_rolls_back_the_whole_transaction() {
    let (_dir, mut c) = db();
    c.execute_batch("CREATE TRIGGER reject_setting BEFORE INSERT ON setting BEGIN SELECT raise(ABORT,'full'); END;")
        .unwrap();
    assert!(store::restore(&mut c, &fixture(), |_| {}).is_err());
    for name in ["chapter", "manga", "setting"] {
        assert_eq!(
            c.query_row(&format!("SELECT count(*) FROM {name}"), [], |r| r.get::<_, i64>(0)).unwrap(),
            0
        );
    }
}

#[test]
fn malformed_cut_deep_oversize_and_wrong_versions_are_refused() {
    let raw = serde_json::to_vec(&fixture()).unwrap();
    let mut gz = GzEncoder::new(Vec::new(), Compression::fast());
    gz.write_all(&raw).unwrap();
    let mut compressed = gz.finish().unwrap();
    assert!(read(compressed.as_slice(), raw.len()).is_ok());
    assert_eq!(read(compressed.as_slice(), raw.len() - 1).err(), Some(SIZE));
    for n in [0, 1, 7, compressed.len() / 2, compressed.len() - 1] {
        assert!(read(&compressed[..n], LIMIT).is_err());
    }
    compressed.push(0);
    assert!(read(compressed.as_slice(), LIMIT).is_err());
    let deep = format!(r#"{{"format":"sumika-backup","new":{}0{}}}"#, "[".repeat(32), "]".repeat(32));
    for bad in [
        deep.as_str(),
        r#"{"other":"sumika-backup"}"#,
        r#"{"format":"other"}"#,
        r#"{"format":"sumika-backup","version":2}"#,
        r#"{"format":"sumika-backup"}{}"#,
        r#"{"format":"sumika-backup","manga":[{"title":"broken"}]}"#,
    ] {
        assert!(read(bad.as_bytes(), LIMIT).is_err());
    }
    let many = [10, 0].repeat(MAX_SERIES + 1);
    assert_eq!(read(many.as_slice(), LIMIT).err(), Some(COUNT));
}

#[test]
fn protobuf_history_fields_defaults_and_bad_wire_types() {
    let mut b = fixture();
    b.manga[0].source = -42;
    let mut raw = Vec::new();
    tachibk::write(&mut raw, &b).unwrap();
    let back = read(raw.as_slice(), LIMIT).unwrap();
    assert_eq!(back.manga[0].source, -42);
    assert_eq!(back.manga[0].chapters[0].last_read_at, 9);
    assert!(back.anime.is_empty());
    assert!(read(&raw[..raw.len() - 1], LIMIT).is_err());
    // Unknown top-level field, then a manga with no explicit favorite field.
    let m = read(&[32, 1, 10, 5, 8, 2, 18, 1, b'x'][..], LIMIT).unwrap();
    assert!(m.ignored && m.manga[0].favorite);
    for bytes in [&[10, 2, 16, 1][..], &[10, 3, 18, 1, 255], &[10, 7, 18, 1, b'x', 130, 1, 1, 0], &[8, 1]] {
        assert!(read(bytes, LIMIT).is_err());
    }
}

#[test]
fn accounts_and_links_stay_out() {
    use crate::tracking::store as track;
    let (_dir, mut c) = db();
    store::restore(&mut c, &fixture(), |_| {}).unwrap();
    let id: i64 = c.query_row("SELECT id FROM manga WHERE title='A'", [], |r| r.get(0)).unwrap();
    let session = track::Session { token: "TOKEN-x".into(), refresh: "TOKEN-y".into(), until: 0 };
    track::connect(&c, track::Service::Mal, 77_001, "OwnerName", &session.seal().unwrap()).unwrap();
    let link = track::Link {
        manga: id, anime: false, service: track::Service::Mal, owner: 77_001, remote: 88_002, title: "LinkTitle".into(),
        status: "reading".into(), progress: 1, score: 0.0, total: 0, pulled: -1, waiting: 0,
    };
    track::add(&c, &link).unwrap();
    let text = serde_json::to_string(&store::snapshot(&mut c, false, |_| {}).unwrap()).unwrap();
    assert!(text.contains("/series"));
    for secret in ["TOKEN", "OwnerName", "77001", "88002", "LinkTitle", "tracker", "MAL"] {
        assert!(!text.contains(secret), "{secret}");
    }
    // Restoring one leaves the account and the link alone.
    store::restore(&mut c, &fixture(), |_| {}).unwrap();
    let a = track::account(&c, track::Service::Mal).unwrap();
    assert_eq!(track::link_of(&c, id, &a).unwrap().remote, 88_002);
}

/// A library with categories of both kinds, one of them hidden on the phone, and one empty.
fn shelved() -> (tempfile::TempDir, Connection) {
    let (dir, mut c) = db();
    store::restore(&mut c, &fixture(), |_| {}).unwrap();
    c.execute_batch(
        "INSERT INTO category(anime,name,sort,hidden) VALUES(0,'Later',1,0),(0,'Favourites',0,1),(0,'Empty',2,0),(1,'Later',0,0);
         INSERT INTO manga_category SELECT m.id,k.id FROM manga m JOIN category k ON k.anime=m.anime WHERE k.name!='Empty';",
    )
    .unwrap();
    (dir, c)
}

fn links(c: &Connection) -> Vec<String> {
    c.prepare("SELECT m.url||' '||k.anime||' '||k.name FROM manga_category l JOIN manga m ON m.id=l.manga JOIN category k ON k.id=l.category ORDER BY 1")
        .unwrap()
        .query_map([], |r| r.get(0))
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap()
}

#[test]
fn categories_go_to_a_file_and_back() {
    let (dir, mut c) = shelved();
    let file = dir.path().join("copy.sumika");
    save(&file, &store::snapshot(&mut c, false, |_| {}).unwrap(), false).unwrap();
    // The names Android's Backup.kt reads.
    let mut raw = String::new();
    flate2::read::GzDecoder::new(std::fs::File::open(&file).unwrap()).read_to_string(&mut raw).unwrap();
    let v: serde_json::Value = serde_json::from_str(&raw).unwrap();
    assert_eq!(v["categories"], json!([{"name":"Favourites","order":0,"hidden":true},{"name":"Later","order":1},{"name":"Empty","order":2}]));
    assert_eq!(v["animeCategories"], json!([{"name":"Later","order":0}]));
    assert_eq!(v["manga"][0]["categories"], json!(["Favourites", "Later"]));
    assert_eq!(v["anime"][0]["categories"], json!(["Later"]));
    let b = read(std::fs::File::open(&file).unwrap(), LIMIT).unwrap();
    assert!(!b.ignored && b.summary().contains("4 categories"));
    let (_dir, mut other) = db();
    let changes = store::restore(&mut other, &b, |_| {}).unwrap();
    assert_eq!((changes.added, changes.categories, changes.left_out), (2, 4, 0));
    assert_eq!(links(&other), links(&c));
    let hidden: String = other.query_row("SELECT name FROM category WHERE hidden", [], |r| r.get(0)).unwrap();
    assert_eq!(hidden, "Favourites");
    let before = other.total_changes();
    assert_eq!(store::restore(&mut other, &b, |_| {}).unwrap().summary(), "Everything was already here.");
    assert_eq!(before, other.total_changes());
}

#[test]
fn restoring_merges_categories_by_name_and_removes_nothing() {
    let (_dir, mut c) = shelved();
    let before = links(&c);
    // As Android writes it: hidden left out, names as typed there.
    let raw = json!({"format": FORMAT,
        "categories":[{"name":" favourites ","order":5},{"name":"New","order":1},{"name":"NEW","order":2},{"name":"  ","order":3}],
        "manga":[{"source":i64::MAX,"url":"/series","title":"A","categories":["FAVOURITES","new","Nowhere",""]}]});
    let b = read(raw.to_string().as_bytes(), LIMIT).unwrap();
    assert!(!b.ignored);
    let changes = store::restore(&mut c, &b, |_| {}).unwrap();
    assert_eq!((changes.categories, changes.updated), (1, 1));
    assert_eq!(changes.summary(), "1 updated\n1 category added");
    let mut want = before;
    want.push("/series 0 New".into());
    want.sort();
    assert_eq!(links(&c), want);
}

#[test]
fn a_backup_from_before_categories_still_loads_and_leaves_them() {
    let (_dir, mut c) = shelved();
    let before = links(&c);
    let b = read(serde_json::to_vec(&fixture()).unwrap().as_slice(), LIMIT).unwrap();
    assert!(b.categories.is_empty() && b.manga[0].categories.is_empty());
    assert!(!String::from_utf8(serde_json::to_vec(&b).unwrap()).unwrap().contains("ategories"));
    let changes = store::restore(&mut c, &b, |_| {}).unwrap();
    assert_eq!((changes.categories, changes.unchanged), (0, 2));
    assert_eq!(links(&c), before);
}

#[test]
fn categories_go_through_the_other_apps_file() {
    let (dir, mut c) = shelved();
    let file = dir.path().join("copy.tachibk");
    let b = store::snapshot(&mut c, true, |_| {}).unwrap();
    assert!(b.anime_categories.is_empty());
    save(&file, &b, true).unwrap();
    let back = read(std::fs::File::open(&file).unwrap(), LIMIT).unwrap();
    assert_eq!(back.categories.iter().map(|k| (k.name.as_str(), k.order)).collect::<Vec<_>>(), [("Favourites", 0), ("Later", 1), ("Empty", 2)]);
    assert_eq!(back.manga[0].categories, ["Favourites", "Later"]);
    // Places written one after the other are read too.
    let pb = [10, 9, 8, 2, 18, 1, b'x', 138, 1, 1, 0, 18, 3, 10, 1, b'K'];
    let b = read(pb.as_slice(), LIMIT).unwrap();
    assert_eq!((b.manga[0].categories.clone(), b.categories.len()), (vec!["K".to_string()], 1));
}

#[test]
fn categories_have_the_same_limit_in_files_and_in_the_library() {
    let many = |n: usize| {
        let all: Vec<_> = (0..n).map(|i| json!({"name": i.to_string(), "order": i})).collect();
        read(json!({"format": FORMAT, "categories": all}).to_string().as_bytes(), LIMIT)
    };
    assert_eq!(many(MOST + 1).err(), Some(COUNT));
    let b = many(MOST).unwrap();
    // Those there is no room for are said, the rest is restored.
    let (_dir, mut c) = db();
    c.execute_batch("INSERT INTO category(anime,name,sort) VALUES(0,'Mine',0)").unwrap();
    let changes = store::restore(&mut c, &b, |_| {}).unwrap();
    assert_eq!((changes.categories, changes.left_out), (MOST - 1, 1));
    assert!(changes.summary().contains("left out"));
    store::snapshot(&mut c, false, |_| {}).unwrap().validate(false).unwrap();
}

#[test]
fn vertical_round_trips_for_series_and_default() {
    let (_dir, mut c) = db();
    let mut b = fixture();
    b.manga[0].reader_mode = Some("VERTICAL".into());
    b.settings = serde_json::from_str(r#"{"reader_mode":{"s":"VERTICAL"}}"#).unwrap();
    store::restore(&mut c, &b, |_| {}).unwrap();
    let saved = store::snapshot(&mut c, false, |_| {}).unwrap();
    assert_eq!(saved.manga[0].reader_mode.as_deref(), Some("VERTICAL"));
    assert_eq!(serde_json::to_value(saved.settings).unwrap()["reader_mode"]["s"], "VERTICAL");
}
