//! Saved broadcast streams, cut into pieces again: Cast takes such a file only as a list, and a voice
//! kept apart can only be mixed in piece by piece.
use super::{Result, media::FORMAT, mixer::*};
use crate::hls::{Media, Piece, Place};
use crate::host::Cancel;
use std::fs::File;
use std::io::Read;
use std::path::Path;

const LENGTH: i64 = 6 * 90_000;
/// Out of this after the packet before, the clock has started again.
const STEP: std::ops::Range<i64> = -90_000..30 * 90_000;

/// Whether the pictures can start from here: the stream says so, or the first frame does.
fn key(p: &[u8], kind: u8) -> bool {
    if p[3] & 32 != 0 && p[4] > 0 && p[5] & 64 != 0 {
        return true;
    }
    let Some(b) = payload(p) else { return false };
    b.windows(4).filter(|w| w[..3] == [0, 0, 1]).skip(1).any(|w| match kind {
        27 => matches!(w[3] & 31, 5 | 7),
        36 => matches!(w[3] >> 1 & 63, 16..=21 | 32 | 33),
        _ => false,
    })
}

/// The pieces of a file of pictures, or of sound, each one starting with its own tables.
pub(super) fn cut(path: &Path, sound: bool, cancel: &Cancel) -> Result<Media> {
    let mut file = File::open(path).map_err(|_| FORMAT)?;
    let mut buf = vec![0; TS * 5000];
    let (mut at, mut map, mut id, mut kind) = (0u64, NONE, NONE, 0);
    // The last tables seen, unless something of the track has come after them.
    let mut tables = None;
    let mut pieces: Vec<Piece> = vec![];
    let (mut from, mut begin, mut last, mut start) = (0, 0, None::<i64>, 0.0);
    let mut open = false;
    let mut add = |from: u64, to: u64, secs: f64, jumped: bool| {
        let number = pieces.len() as u64;
        pieces.push(Piece { at: Place { url: String::new(), range: Some((from, to - from)), key: None }, start, secs, number, cut: jumped, map: None });
        start += secs;
    };
    // Where the old clock stopped, and whether the open piece begins with a new one.
    let (mut stopped, mut after) = (None, false);
    loop {
        if cancel.is_cancelled() {
            return Err(FORMAT);
        }
        let mut n = 0;
        while n < buf.len() {
            match file.read(&mut buf[n..]).map_err(|_| FORMAT)? {
                0 => break,
                more => n += more,
            }
        }
        for p in buf[..n].chunks_exact(TS) {
            let here = at;
            at += TS as u64;
            // Damaged: the next good packet will do.
            if p[0] != 0x47 {
                continue;
            }
            let who = pid(p);
            if who == 0 && first(p) {
                map = program(p).unwrap_or(map);
                tables = Some(here);
            } else if who == map && first(p) {
                if let Ok((_, entries)) = streams(p)
                    && let Some(e) = entries.iter().find(|e| if sound { SOUND.contains(&e[0]) } else { PICTURES.contains(&e[0]) })
                {
                    (id, kind) = (pid(e), e[0]);
                }
            } else if who == id && first(p) {
                let entry = tables.take();
                let Some(t) = time(p, true) else { continue };
                stopped = stopped.or(last.filter(|l| !STEP.contains(&distance(t, *l))));
                if let Some(entry) = entry.filter(|_| sound || key(p, kind)) {
                    if !open {
                        (open, begin) = (true, t);
                    } else if stopped.is_some() || distance(t, begin) >= LENGTH {
                        add(from, entry, distance(stopped.unwrap_or(t), begin).max(1) as f64 / 90_000.0, after);
                        after = stopped.take().is_some();
                        (from, begin) = (entry, t);
                    }
                }
                last = Some(t);
            } else if who == id {
                tables = None;
            }
        }
        if n < buf.len() {
            break;
        }
    }
    let Some(end) = last.filter(|_| open) else { return Err(FORMAT) };
    add(from, at - at % TS as u64, distance(stopped.unwrap_or(end), begin).max(1) as f64 / 90_000.0, after);
    Ok(Media { pieces, maps: vec![] })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_saved_file_becomes_pieces_again() {
        let part = |n: &str| std::fs::read(format!("../../app/src/test/resources/tv/{n}.ts")).unwrap();
        let path = std::env::temp_dir().join(format!("sumika-cut-{}.ts", std::process::id()));
        for (sound, names) in [(false, &["v0", "v1", "v2"][..]), (true, &["a0", "a1", "a2", "a3", "a4"])] {
            let all: Vec<u8> = names.iter().flat_map(|n| part(n)).collect();
            std::fs::write(&path, &all).unwrap();
            let m = cut(&path, sound, &Cancel::default()).unwrap();
            assert!(m.pieces.len() >= 2, "{sound} {:?}", m.pieces);
            let (mut at, mut time) = (0, 0.0);
            for p in &m.pieces {
                let (from, n) = p.at.range.unwrap();
                assert_eq!((from, p.start, n % 188, p.cut), (at, time, 0, false));
                assert!(from == 0 || pid(&all[from as usize..]) == 0);
                at += n;
                time += p.secs;
            }
            assert_eq!(at, all.len() as u64);
            assert!((11.0..13.0).contains(&time), "{time}");
        }
        // The clock starts again half-way: a new piece there, said so.
        let twice: Vec<u8> = ["v0", "v1", "v2", "v0", "v1", "v2"].into_iter().flat_map(part).collect();
        std::fs::write(&path, &twice).unwrap();
        let m = cut(&path, false, &Cancel::default()).unwrap();
        let again: Vec<_> = m.pieces.iter().filter(|p| p.cut).map(|p| p.at.range.unwrap().0).collect();
        assert_eq!(again, [twice.len() as u64 / 2 + 188]); // after the packet with its name
        assert!(m.pieces.iter().all(|p| p.secs < 13.0));
        for bad in [vec![], vec![7; 5000], part("a0")] {
            std::fs::write(&path, bad).unwrap();
            assert!(cut(&path, false, &Cancel::default()).is_err());
        }
        std::fs::remove_file(&path).unwrap();
    }
}
