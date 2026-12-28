use super::*;

const BASE: &str = "https://a.b/v/list.m3u8?k=1";

fn list(body: &str) -> Result<Media, String> {
    match read(&format!("#EXTM3U\n{body}\n#EXT-X-ENDLIST"), BASE)? {
        List::Media(m) => Ok(m),
        l => panic!("{l:?}"),
    }
}

#[test]
fn pieces_with_ranges_keys_and_cuts() {
    let m = list(
        "#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:4.5,a, title\n#EXT-X-BYTERANGE:100@0\nall.ts\n#EXTINF:4\n#EXT-X-BYTERANGE:50\nall.ts\n\
         #EXT-X-KEY:METHOD=AES-128,URI=\"key?a=1,2\"\n#EXTINF:3,\n/x.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"k2\",IV=0x0A\n#EXTINF:3,\r\nhttp://c.d/y.ts\r\n\
         #EXT-X-KEY:METHOD=NONE\n#EXT-X-DISCONTINUITY\n#EXTINF:1,\nz.ts",
    )
    .unwrap();
    let p = &m.pieces;
    assert_eq!(p.len(), 5);
    assert_eq!((p[0].at.url.as_str(), p[0].at.range, p[0].number, p[0].secs), ("https://a.b/v/all.ts", Some((0, 100)), 7, 4.5));
    assert_eq!((p[1].at.range, p[1].start), (Some((100, 50)), 4.5));
    assert_eq!(p[2].at.url, "https://a.b/x.ts");
    assert_eq!(p[2].at.key, Some(Key { url: "https://a.b/v/key?a=1,2".into(), iv: None }));
    let mut iv = [0; 16];
    iv[15] = 10;
    assert_eq!((p[3].at.key.as_ref().unwrap().iv, p[3].at.url.as_str(), p[3].number), (Some(iv), "http://c.d/y.ts", 10));
    assert_eq!((p[4].at.key.clone(), p[4].cut, p[3].cut, p[4].start), (None, true, false, 14.5));
}

#[test]
fn maps_are_shared() {
    let m = list("#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"30@5\"\n#EXTINF:1,\na\n#EXT-X-MAP:URI=\"j.mp4\"\n#EXTINF:1,\nb\n#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"30@5\"\n#EXTINF:1,\nc").unwrap();
    assert_eq!(m.maps.len(), 2);
    assert_eq!(m.maps[0].range, Some((5, 30)));
    assert_eq!(m.pieces.iter().map(|p| p.map).collect::<Vec<_>>(), [Some(0), Some(1), Some(0)]);
}

#[test]
fn what_cannot_be_saved_is_refused() {
    let e = |t: &str| read(t, BASE).unwrap_err();
    assert_eq!(e("#EXTM3U\n#EXTINF:1,\na.ts"), LIVE);
    for k in ["METHOD=SAMPLE-AES,URI=\"k\"", "METHOD=AES-128,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"", "METHOD=SAMPLE-AES-CTR"] {
        assert_eq!(list(&format!("#EXT-X-KEY:{k}\n#EXTINF:1,\na")).unwrap_err(), LOCKED, "{k}");
    }
    assert_eq!(e("<html>"), BROKEN);
    assert_eq!(e(""), BROKEN);
    assert_eq!(e("#EXTM3U\n#EXT-X-ENDLIST"), BROKEN);
    assert!(list("#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0xZZ\n#EXTINF:1,\na").is_err());
    assert!(list("#EXTINF:1,\n#EXT-X-BYTERANGE:18446744073709551615@9\na").is_err());
    assert!(list("#EXTINF:1,\n#EXT-X-BYTERANGE:0@9\na").is_err());
}

#[test]
fn only_the_web_everywhere() {
    for bad in ["file:///c:/windows/win.ini", "FILE:c:/x", "data:video/mp4,xx", "ftp://a/b", "concat:a|b", "c:\\x.ts", "javascript:1", "smb://a/b"] {
        assert!(address(BASE, bad).is_err(), "{bad}");
        assert!(list(&format!("#EXTINF:1,\n{bad}")).is_err(), "{bad}");
        assert!(list(&format!("#EXT-X-KEY:METHOD=AES-128,URI=\"{bad}\"\n#EXTINF:1,\na")).is_err(), "{bad}");
        assert!(list(&format!("#EXT-X-MAP:URI=\"{bad}\"\n#EXTINF:1,\na")).is_err(), "{bad}");
        assert!(read(&format!("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n{bad}"), BASE).is_err(), "{bad}");
        assert!(read(&format!("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"{bad}\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\na"), BASE).is_err(), "{bad}");
    }
    assert!(address("file:///c:/a.m3u8", "b.ts").is_err());
    assert_eq!(address(BASE, "//c.d/e").unwrap(), "https://c.d/e");
    // Backslashes of a share become part of a web address, never a path.
    assert!(address(BASE, "\\\\srv\\x").unwrap().starts_with("https://"));
}

#[test]
fn a_list_of_qualities() {
    let l = read(
        "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",URI=\"en.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Japanese\",DEFAULT=YES,URI=\"ja.m3u8\"\n\
         #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"b\",NAME=\"inside\"\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",LANGUAGE=\"it\",URI=\"it.m3u8\"\n\
         #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"i\"\n#EXT-X-STREAM-INF:BANDWIDTH=9,CODECS=\"mp4a.40.2\"\nsound.m3u8\n\
         #EXT-X-STREAM-INF:BANDWIDTH=100,RESOLUTION=640x360,CODECS=\"avc1,mp4a\",AUDIO=\"a\",SUBTITLES=\"s\"\n360.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=300,RESOLUTION=1280x720\n720.m3u8",
        BASE,
    );
    let Ok(List::Master(v, t)) = l else { panic!("{l:?}") };
    assert_eq!(v.iter().map(|v| (v.height, v.rate)).collect::<Vec<_>>(), [(Some(360), 100), (Some(720), 300)]);
    assert_eq!((v[0].audio.as_str(), v[0].subtitles.as_str(), v[0].url.as_str()), ("a", "s", "https://a.b/v/360.m3u8"));
    assert_eq!(t.iter().map(|t| (t.audio, t.lang.as_str())).collect::<Vec<_>>(), [(true, "Japanese"), (true, "English"), (false, "it")]);
}

#[test]
fn the_same_video_is_recognised() {
    let a = list("#EXTINF:1,\na.ts?key=1\n#EXTINF:2,\nb.ts").unwrap();
    let b = list("#EXTINF:1,\na.ts?key=2\n#EXTINF:2,\nb.ts").unwrap();
    let c = list("#EXTINF:1,\na.ts\n#EXTINF:3,\nb.ts").unwrap();
    assert_eq!(a.print(None), b.print(None));
    assert_ne!(a.print(None), c.print(None));
    let other = |body: &str| assert_ne!(a.print(None), list(body).unwrap().print(None), "{body}");
    other("#EXT-X-MEDIA-SEQUENCE:5\n#EXTINF:1,\na.ts\n#EXTINF:2,\nb.ts");
    other("#EXT-X-MAP:URI=\"m\"\n#EXTINF:1,\na.ts\n#EXTINF:2,\nb.ts");
    let part = |from: u32| list(&format!("#EXTINF:1,\n#EXT-X-BYTERANGE:10@{from}\na.ts")).unwrap().print(None);
    assert_ne!(part(0), part(10));
    let of = |rate: u64, codecs: &str| a.print(Some(&Variant { rate, codecs: codecs.into(), ..Default::default() }));
    assert!(of(1, "avc1") == of(1, "avc1") && of(1, "avc1") != of(2, "avc1") && of(1, "avc1") != of(1, "hvc1"));
}

#[test]
fn quality() {
    let c = |h: u32| Choice { height: (h > 0).then_some(h), ..Default::default() };
    let all = [c(360), c(1080), c(720)];
    assert_eq!(choose(&all, None), 1);
    assert_eq!(choose(&all, Some(720)), 2);
    assert_eq!(choose(&all, Some(480)), 0); // the best below
    assert_eq!(choose(&[c(1080), c(720)], Some(480)), 1); // nothing below: the smallest
    let own = Choice { preferred: true, ..c(720) };
    assert_eq!(choose(&[c(1080), own], None), 1);
    assert_eq!(choose(&[c(1080), own], Some(1080)), 0);
    let several = Choice { several: true, ..Default::default() };
    assert_eq!(choose(&[c(360), several], Some(720)), 1); // one of those inside may be right
    assert_eq!(choose(&[], None), 0);
    for (t, h) in [("Server 2 - 1080p", Some(1080)), ("1920x1080 HLS", Some(1080)), ("FHD 720", Some(720)), ("mp4 2024", None), ("1080p60", Some(1080)), ("x265", None), ("", None)] {
        assert_eq!(height(t), h, "{t}");
    }
}

#[test]
fn only_videos_are_videos() {
    assert_eq!(container(b"\0\0\0\x18ftypisom"), Some("mp4"));
    assert_eq!(container(&[0x1A, 0x45, 0xDF, 0xA3, 0]), Some("mkv"));
    let mut ts = vec![0; 188 * 3];
    (0..3).for_each(|i| ts[i * 188] = 0x47);
    assert_eq!(container(&ts), Some("ts"));
    for bad in [&b"#EXTM3U\n#EXTINF:1,\nfile:///c:/x"[..], b"\xEF\xBB\xBF#EXTM3U", b"ffconcat version 1.0", b"# mpv EDL v0\n", b"[playlist]", b"<?xml", b"<html>", b"G", b"", b"MZ\x90\0", b"v=0\r\no=-", b"RIFF\0\0\0\0WAVE"] {
        assert_eq!(container(bad), None, "{:?}", String::from_utf8_lossy(bad));
    }
}

fn mp4_box(kind: &[u8; 4], body: &[u8]) -> Vec<u8> {
    let mut b = ((body.len() + 8) as u32).to_be_bytes().to_vec();
    b.extend(kind);
    b.extend(body);
    b
}

/// The start of an MP4 with one track of pictures, `ticks` a second.
pub fn start_of(ticks: u32, codec: &[u8; 4]) -> Vec<u8> {
    let words = |w: &[u32]| w.iter().flat_map(|w| w.to_be_bytes()).collect::<Vec<u8>>();
    let hdlr = [words(&[0, 0]), b"vide".to_vec(), vec![0; 13]].concat();
    let stsd = [words(&[0, 1]), mp4_box(codec, &[0; 70])].concat();
    let stbl = mp4_box(b"stbl", &mp4_box(b"stsd", &stsd));
    let mdia = [mp4_box(b"mdhd", &words(&[0, 0, 0, ticks, 0, 0])), mp4_box(b"hdlr", &hdlr), mp4_box(b"minf", &stbl)].concat();
    let trak = [mp4_box(b"tkhd", &words(&[0, 0, 0, 1, 0])), mp4_box(b"mdia", &mdia)].concat();
    [mp4_box(b"ftyp", b"isom\0\0\0\0"), mp4_box(b"moov", &mp4_box(b"trak", &trak))].concat()
}

pub fn part_of(time: u32) -> Vec<u8> {
    let traf = [mp4_box(b"tfhd", &[0, 0, 0, 0, 0, 0, 0, 1]), mp4_box(b"tfdt", &[&[0; 4][..], &time.to_be_bytes()].concat())].concat();
    [mp4_box(b"styp", b"msdh"), mp4_box(b"moof", &mp4_box(b"traf", &traf)), mp4_box(b"mdat", b"pictures")].concat()
}

fn times_of(j: &Joiner, d: &[u8]) -> Vec<i64> {
    j.times(d).iter().map(|t| t.2 / 900).collect() // hundredths of a second
}

#[test]
fn an_mp4_in_pieces_gets_one_clock_and_an_index() {
    let map = start_of(1000, b"avc1");
    let (mut j, head) = Joiner::new(Some(&map), &part_of(5000), 3).unwrap();
    assert_eq!(head.len(), map.len() + 40 + 36);
    let a = j.add(part_of(5000), 0.0, false).unwrap();
    assert_eq!(times_of(&j, &a), [500]);
    // The clock starts again: the second piece belongs four seconds after the first.
    let b = j.add(part_of(0), 4.0, true).unwrap();
    assert_eq!(times_of(&j, &b), [900]);
    // Stopped here and started again from the journal.
    let mut k = Joiner::load(&serde_json::from_str(&j.save().to_string()).unwrap(), j.shift).unwrap();
    let c = k.add(part_of(4000), 8.0, false).unwrap();
    assert_eq!(times_of(&k, &c), [1300]);
    assert!(!c.windows(4).any(|w| w == b"styp"));
    let sizes = [a.len() as u64, b.len() as u64, c.len() as u64];
    let (at, index) = k.index(&sizes, &[4.0, 4.0, 2.5]).unwrap();
    assert_eq!((at as usize, index.len()), (map.len(), 76));
    assert_eq!(&index[4..8], b"sidx");
    assert_eq!(be(&index, 40 + 24 + 4, 4), Some(2500));
    assert!(k.index(&sizes[..2], &[4.0, 4.0]).is_none());
}

#[test]
fn a_protected_mp4_is_refused() {
    assert_eq!(Joiner::new(Some(&start_of(1000, b"encv")), &part_of(0), 1).unwrap_err(), LOCKED);
}

pub fn sound(frames: usize) -> Vec<u8> {
    // 44100, two channels, 20 bytes a frame.
    [0xFF, 0xF1, 0x50, 0x80, 20 >> 3, (20 << 5) as u8 | 0x1F, 0xFC].iter().copied().chain([7; 13]).collect::<Vec<u8>>().repeat(frames)
}

#[test]
fn broadcast_clocks_go_on_after_a_cut() {
    let piece = |t: f64| wrap(&sound(50), (t * CLOCK) as i64).unwrap();
    assert!(piece(1.0).len() % PACKET == 0 && container(&piece(1.0)) == Some("ts"));
    let first = piece(10.0);
    let (mut j, head) = Joiner::new(None, &first, 2).unwrap();
    assert!(head.is_empty() && j.extension() == "ts");
    let hundredths = |mut d: Vec<u8>| clocks(&mut d, 0).unwrap() / 900;
    assert_eq!(hundredths(j.add(first, 0.0, false).unwrap()), 1000);
    // With something before the packets, as some sites do, and the clock back at zero.
    let hidden = [b"\x89PNG not really".to_vec(), piece(0.0)].concat();
    assert_eq!(hundredths(j.add(hidden, 6.0, true).unwrap()), 1600);
    // Announced as a cut, but the clock goes on.
    assert_eq!((hundredths(j.add(piece(22.0), 12.0, true).unwrap()), j.shift), (2200, 0));
    // Around the end of the clock, after 26 hours.
    let mut d = piece(0.0);
    clocks(&mut d, -CLOCK as i64);
    assert_eq!(clocks(&mut d, 0), Some(ROUND - CLOCK as i64));
}

#[test]
fn sound_alone_becomes_a_stream() {
    let (mut j, _) = Joiner::new(None, &sound(10), 2).unwrap();
    let mut d = j.add(sound(10), 0.0, false).unwrap();
    assert_eq!(container(&d), Some("ts"));
    assert_eq!(clocks(&mut d, 0), Some(0));
    let mut d = j.add(sound(10), 6.0, false).unwrap();
    assert_eq!(clocks(&mut d, 0), Some(6 * CLOCK as i64));
    for (i, p) in d.chunks(PACKET).enumerate() {
        assert_eq!(p[0], 0x47, "packet {i}");
    }
}

#[test]
fn damaged_pieces_never_panic() {
    let all = [start_of(1000, b"avc1"), part_of(9), wrap(&sound(40), 5).unwrap(), sound(3), b"ID3\x04\0\0\x7f\x7f\x7f\x7f".to_vec()];
    for good in &all {
        for at in 0..good.len().min(600) {
            for v in [0, 0x47, 0xFF] {
                let mut d = good.clone();
                d[at] = v;
                for d in [d.clone(), d[..at].to_vec()] {
                    container(&d);
                    let map = start_of(1000, b"avc1");
                    for map in [None, Some(&map[..]), Some(&d[..])] {
                        if let Ok((mut j, _)) = Joiner::new(map, &d, 2) {
                            let _ = j.add(d.clone(), 1.0, true);
                        }
                    }
                }
            }
        }
    }
}

#[test]
fn subtitles_are_told_from_lists() {
    assert_eq!(subtitles("\u{feff}WEBVTT\n\n00:01.000 --> 00:02.000\nhi"), Some("vtt"));
    assert_eq!(subtitles("1\r\n00:00:01,000 --> 00:00:02,000\r\nhi"), Some("srt"));
    assert_eq!(subtitles("[Script Info]\nTitle: x"), Some("ass"));
    for bad in ["#EXTM3U\n", "ffconcat version 1.0\nfile 'c:/x' -->", "# mpv EDL v0", "[playlist]\nFile1=c:/x", "<html>-->", "", "{\\rtf"] {
        assert_eq!(subtitles(bad), None, "{bad}");
    }
}

#[test]
fn texts_in_pieces() {
    let p = |s: &str| format!("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n{s}");
    let t = join_texts(&[(0.0, p("1\n00:01.000 --> 00:07.000\none\n")), (6.0, p("1\n00:01.000 --> 00:07.000\none\n\n2\n00:08.000 --> 00:09.000\ntwo"))], &[]).unwrap();
    assert_eq!(t.matches("one").count(), 1);
    assert!(t.contains("two") && t.starts_with("WEBVTT\n\n"));
    assert!(join_texts(&[(0.0, "<html>".into())], &[]).is_none());
}

#[test]
fn texts_with_a_clock_of_their_own() {
    // Each piece counts from its own start, and says where that is on the clock of the video.
    let p = |clock: u64, local: &str, time: &str, s: &str| format!("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:{clock},LOCAL:{local}\n\n{time}\n{s}\n");
    let all = [
        (0.0, p(900_000, "00:00:00.000", "00:01.000 --> 00:02.500 line:80%", "one")),
        (6.0, p(1_440_000, "00:00:00.000", "00:01.000 --> 00:02.500", "two")),
        (12.0, p(1_980_000, "01:00:00.000", "01:00:03.000 --> 01:00:04.000", "three")),
    ];
    let t = join_texts(&all, &[]).unwrap();
    assert!(t.contains("00:00:01.000 --> 00:00:02.500 line:80%\none"), "{t}");
    assert!(t.contains("00:00:07.000 --> 00:00:08.500\ntwo"), "{t}");
    assert!(t.contains("00:00:15.000 --> 00:00:16.000\nthree"), "{t}");
    // The video begins at ten seconds on its clock, and starts again from zero after a cut at six.
    assert_eq!(join_texts(&all[..2], &[(0.0, -900_000)]).unwrap(), join_texts(&all[..2], &[]).unwrap());
    let cut = [all[0].clone(), (6.0, p(0, "00:00:00.000", "00:01.000 --> 00:02.500", "two"))];
    assert_eq!(join_texts(&cut, &[(0.0, -900_000), (6.0, 540_000)]).unwrap(), join_texts(&all[..2], &[]).unwrap());
    // Past the end of the clock, and before the start of the video.
    let t = join_texts(&[(0.0, p(ROUND as u64 - 90_000, "00:00:00.000", "00:03.000 --> 00:04.000", "x")), (6.0, p(450_000, "00:00:00.000", "00:01.000 --> 00:02.000", "y"))], &[(0.0, 90_000)]).unwrap();
    assert!(t.contains("00:00:03.000 --> 00:00:04.000\nx") && t.contains("00:00:07.000 --> 00:00:08.000\ny"), "{t}");
    let t = join_texts(&[(0.0, p(0, "00:00:00.000", "00:01.000 --> 00:02.000", "early\n\n00:09.500 --> 00:12.000\nhalf"))], &[(0.0, -900_000)]).unwrap();
    assert!(!t.contains("early") && t.contains("00:00:00.000 --> 00:00:02.000\nhalf"), "{t}");
    for odd in ["MPEGTS:x,LOCAL:0", "", "MPEGTS:9223372036854775807,LOCAL:99999999:00:00.000"] {
        assert!(join_texts(&[(0.0, format!("WEBVTT\nX-TIMESTAMP-MAP={odd}\n\n00:01.000 --> 00:02.000\nx"))], &[]).unwrap().contains("00:01.000 -->"));
    }
}
