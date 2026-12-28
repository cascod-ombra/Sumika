use super::*;
fn piece(kind: char, i: usize) -> Vec<u8> {
    std::fs::read(format!("../../app/src/test/resources/tv/{kind}{i}.ts")).unwrap()
}
fn span(i: usize, secs: f64) -> Span {
    Span { start: i as f64 * secs, end: (i + 1) as f64 * secs, section: 0 }
}
fn beeps() -> Vec<Span> {
    (0..5).map(|i| span(i, 3.)).collect()
}
fn join(from: usize) -> Vec<u8> {
    let mut asked = vec![];
    let mut mixer = Mixer::new(beeps(), from as f64 * 4., |i| {
        asked.push(i);
        Ok(piece('a', i))
    });
    let mut out = vec![];
    for i in from..3 {
        out.extend(mixer.mix(&piece('v', i), span(i, 4.), i == 2).unwrap())
    }
    assert_eq!(asked, (from..5).collect::<Vec<_>>());
    let mut counter = 0;
    for p in out.chunks_exact(TS).filter(|p| pid(p) == 0x1f0 && p[3] & 16 != 0) {
        assert_eq!(p[3] & 15, counter);
        counter = (counter + 1) & 15;
        assert!(p[3] & 32 == 0 || p[4] == 0 || p[5] == 0)
    }
    out
}
fn data(d: &[u8], id: u16) -> Vec<u8> {
    d.chunks_exact(TS).filter(|p| pid(p) == id).filter_map(payload).flatten().copied().collect()
}
#[test]
fn packets_and_gap() {
    let out = join(0);
    let all = |k, n| (0..n).flat_map(|i| piece(k, i)).collect::<Vec<_>>();
    assert_eq!(data(&out, 256), data(&all('v', 3), 256));
    let before = data(&all('a', 5), 256);
    let after = data(&out, 0x1f0);
    assert!(after.len() * 100 > before.len() * 95 && before.ends_with(&after));
    let (mut gap, mut longest) = (0, 0);
    for p in out.chunks_exact(TS).filter(|p| first(p)) {
        assert_eq!(p[0], 0x47);
        match pid(p) {
            256 => gap += 1,
            0x1f0 => {
                longest = longest.max(gap);
                gap = 0
            }
            _ => {}
        }
    }
    assert!((1..=8).contains(&longest));
    assert!(has_sound(&join(1)))
}
#[test]
fn replaces_sound() {
    let out = join(0);
    assert!(has_sound(&out) && !has_sound(&piece('v', 0)));
    let again = Mixer::new(beeps(), 0., |i| Ok(piece('a', i))).mix(&out, span(0, 12.), true).unwrap();
    let t = again.chunks_exact(TS).find(|p| pid(p) == 0x1000).unwrap();
    assert_eq!(hls::checksum(&t[5..8 + length(&t[6..])]), [0; 4]);
    assert!(data(&again, 0x1f0).is_empty() && !data(&again, 0x1f1).is_empty())
}
fn aac(t: i64) -> Vec<u8> {
    let mut tag = b"ID3\x04\0\0\0\0\0\0PRIV\0\0\0\0\0\0com.apple.streaming.transportStreamTimestamp\0".to_vec();
    tag.extend(t.to_be_bytes());
    tag[9] = (tag.len() - 10) as u8;
    tag[17] = tag[9] - 10;
    let mut frame = vec![0; 100];
    frame[..7].copy_from_slice(&[255, 241, 80, 64, 12, 159, 252]);
    tag.extend(frame.repeat(40));
    tag
}
#[test]
fn bare_and_clocks() {
    let v = piece('v', 0);
    let s = span(0, 4.);
    let out = Mixer::new(vec![s], 0., |_| Ok(aac(144000))).mix(&v, s, true).unwrap();
    assert_eq!(data(&out, 0x1f0).len(), 4070);
    assert_eq!(out.chunks_exact(TS).filter(|p| pid(p) == 0x1f0 && first(p)).count(), 5);
    for h in [10, -10] {
        let mut m = Mixer::new((0..50).map(|i| span(i, 3.)).collect(), 0., |i| Ok(aac(h * 3600 * 90000 + i as i64 * 270000)));
        m.mix(&v, s, false).unwrap();
        assert!(m.next <= 3)
    }
    let b = Span { section: 1, ..span(1, 4.) };
    let mut m = Mixer::new(vec![s, b], 0., |_| Ok(aac(126000)));
    m.mix(&v, s, false).unwrap();
    assert_eq!(m.next, 1);
    m.mix(&v, b, true).unwrap();
    assert_eq!(m.next, 2);
    assert_eq!(distance(5, (1 << 33) - 5), 10);
    assert_eq!(distance((1 << 33) - 5, 5), -10)
}
#[test]
fn broken() {
    let v = piece('v', 0);
    let a = piece('a', 0);
    let run = |v: &[u8], a: &[u8]| Mixer::new(vec![span(0, 4.)], 0., |_| Ok(a.to_vec())).mix(v, span(0, 4.), false);
    for bad in [&[][..], &[7; 5000], &v] {
        assert!(run(&v, bad).is_err())
    }
    for bad in [&a[..], &[9; 188 * 4]] {
        assert!(run(bad, &a).is_err())
    }
    assert!(Mixer::new(vec![], 0., |_| Ok(a.clone())).mix(&v, span(0, 4.), false).is_err());
    for n in (0..a.len()).step_by(97) {
        let _ = run(&v, &a[..n]);
    }
}
