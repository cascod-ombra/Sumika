//! Interleave PES packets on their 90 kHz clock. Only the picture keeps its PCR.
use super::Result;
use crate::hls;
use std::collections::VecDeque;

pub(super) const AUDIO: &str = "The TV cannot play this audio track with the video.";
pub(super) const TS: usize = 188;
pub(super) const SOUND: [u8; 6] = [3, 4, 15, 17, 0x81, 0x87];
pub(super) const PICTURES: [u8; 5] = [1, 2, 16, 27, 36];
pub(super) const NONE: u16 = 0xffff;

#[derive(Clone, Copy)]
pub(super) struct Span {
    pub start: f64,
    pub end: f64,
    pub section: usize,
}
struct Slice {
    time: i64,
    span: Span,
    packets: Vec<u8>,
}
pub(super) struct Mixer<F> {
    sound: Vec<Span>,
    read: F,
    next: usize,
    waiting: VecDeque<Slice>,
    started: bool,
    entry: Vec<u8>,
    table: u16,
    video: u16,
    audio: u16,
    dropped: Vec<u16>,
    counter: u8,
}

fn word(b: &[u8]) -> u16 {
    u16::from_be_bytes([b[0], b[1]])
}
pub(super) fn pid(p: &[u8]) -> u16 {
    word(&p[1..]) & 0x1fff
}
fn length(b: &[u8]) -> usize {
    (word(b) & 0xfff) as usize
}
pub(super) fn first(p: &[u8]) -> bool {
    p[1] & 64 != 0
}
pub(super) fn payload(p: &[u8]) -> Option<&[u8]> {
    if p[3] & 16 == 0 {
        return None;
    }
    p.get(if p[3] & 32 != 0 { 5 + p[4] as usize } else { 4 }..)
}
fn table(p: &[u8]) -> Result<&[u8]> {
    let b = payload(p).ok_or(AUDIO)?;
    let t = b.get(1 + *b.first().ok_or(AUDIO)? as usize..).filter(|v| v.len() >= 3).ok_or(AUDIO)?;
    let end = 3 + length(&t[1..]);
    if end < 12 || end > t.len() {
        return Err(AUDIO);
    }
    Ok(&t[..end - 4])
}
pub(super) fn program(p: &[u8]) -> Result<u16> {
    table(p)?[8..].chunks_exact(4).find(|b| word(b) != 0).map(|b| word(&b[2..]) & 0x1fff).ok_or(AUDIO)
}
pub(super) fn streams(p: &[u8]) -> Result<(&[u8], Vec<&[u8]>)> {
    let t = table(p)?;
    if t.len() < 12 {
        return Err(AUDIO);
    }
    let start = 12 + length(&t[10..]);
    let mut rest = t.get(start..).ok_or(AUDIO)?;
    let mut entries = vec![];
    while !rest.is_empty() {
        if rest.len() < 5 {
            return Err(AUDIO);
        }
        let n = 5 + length(&rest[3..]);
        entries.push(rest.get(..n).ok_or(AUDIO)?);
        rest = &rest[n..];
    }
    Ok((&t[..start], entries))
}
pub(super) fn time(p: &[u8], decode: bool) -> Option<i64> {
    let b = payload(p)?;
    if b.len() < 14 || !b.starts_with(&[0, 0, 1]) || b[7] & 128 == 0 {
        return None;
    }
    let offset = if decode && b[7] & 64 != 0 && b.len() >= 19 { 14 } else { 9 };
    Some(hls::stamp(&b[offset..]))
}
pub(super) fn distance(a: i64, b: i64) -> i64 {
    ((a - b + (1 << 32)) & ((1 << 33) - 1)) - (1 << 32)
}

pub(super) fn has_sound(video: &[u8]) -> bool {
    let mut id = NONE;
    for p in video.chunks_exact(TS).filter(|p| first(p)) {
        if pid(p) == 0 {
            id = program(p).unwrap_or(NONE)
        } else if pid(p) == id {
            return streams(p).is_ok_and(|(_, v)| v.iter().any(|e| SOUND.contains(&e[0])));
        }
    }
    false
}

impl<F: FnMut(usize) -> Result<Vec<u8>>> Mixer<F> {
    pub fn new(sound: Vec<Span>, start: f64, read: F) -> Self {
        let next = sound.partition_point(|p| p.start <= start).saturating_sub(1);
        Self { sound, read, next, waiting: VecDeque::new(), started: false, entry: vec![], table: NONE, video: NONE, audio: NONE, dropped: vec![], counter: 0 }
    }

    fn load(&mut self) -> Result<()> {
        let span = *self.sound.get(self.next).ok_or(AUDIO)?;
        let mut bytes = (self.read)(self.next)?;
        self.next += 1;
        if bytes.first() != Some(&0x47) {
            let (at, Some(start)) = hls::adts(&bytes).ok_or(AUDIO)? else { return Err(AUDIO) };
            bytes = hls::packetize(&bytes[at..], start, 8).ok_or(AUDIO)?;
        }
        let (mut table, mut id, mut ready) = (NONE, NONE, false);
        for p in bytes.chunks_exact_mut(TS) {
            if p[0] != 0x47 {
                return Err(AUDIO);
            }
            if pid(p) == 0 && first(p) {
                table = program(p)?
            } else if pid(p) == table && first(p) {
                let e = streams(p)?.1.into_iter().find(|e| SOUND.contains(&e[0])).ok_or(AUDIO)?;
                id = pid(e);
                if self.entry.is_empty() {
                    self.entry = e.to_vec()
                }
            } else if pid(p) == id {
                if first(p) {
                    self.waiting.push_back(Slice { time: time(p, false).ok_or(AUDIO)?, span, packets: vec![] });
                    ready = true;
                }
                if !ready {
                    continue;
                }
                if p[3] & 32 != 0 && p[4] > 0 {
                    let end = (5 + p[4] as usize).min(TS);
                    p[5] = 0;
                    p[6..end].fill(255);
                }
                self.waiting.back_mut().ok_or(AUDIO)?.packets.extend_from_slice(p)
            }
        }
        if !ready {
            return Err(AUDIO);
        }
        Ok(())
    }

    fn announce(&mut self, p: &[u8]) -> Result<[u8; TS]> {
        let (head, entries) = streams(p)?;
        let clock = word(&head[8..]) & 0x1fff;
        self.dropped = entries.iter().filter(|e| SOUND.contains(&e[0])).map(|e| pid(e)).collect();
        if self.dropped.contains(&clock) {
            return Err(AUDIO);
        }
        self.video = pid(entries.iter().find(|e| PICTURES.contains(&e[0])).ok_or(AUDIO)?);
        if self.audio == NONE {
            self.audio = (0x1f0..0x1fff).find(|&n| n != clock && n != self.table && entries.iter().all(|e| pid(e) != n)).ok_or(AUDIO)?;
        }
        let mut body = head.to_vec();
        for e in entries {
            if !SOUND.contains(&e[0]) {
                body.extend(e)
            }
        }
        self.entry[1..3].copy_from_slice(&(self.audio | 0xe000).to_be_bytes());
        body.extend(&self.entry);
        if body.len() + 9 > TS {
            return Err(AUDIO);
        }
        body[1] &= 0xf0;
        body[2] = (body.len() + 1) as u8;
        body.extend(hls::checksum(&body));
        let mut out = [255; TS];
        out[..4].copy_from_slice(&p[..4]);
        out[3] = p[3] & !32 | 16;
        out[4] = 0;
        out[5..5 + body.len()].copy_from_slice(&body);
        Ok(out)
    }
    fn emit(&mut self, out: &mut Vec<u8>) -> Result<()> {
        let mut slice = self.waiting.pop_front().ok_or(AUDIO)?;
        if out.len() + slice.packets.len() > 128 << 20 {
            return Err(AUDIO);
        }
        for p in slice.packets.chunks_exact_mut(TS) {
            p[1] = p[1] & 0xe0 | (self.audio >> 8) as u8;
            p[2] = self.audio as u8;
            p[3] = p[3] & 0xf0 | self.counter;
            if p[3] & 16 != 0 {
                self.counter = (self.counter + 1) & 15
            }
        }
        out.extend(slice.packets);
        Ok(())
    }
    fn insert(&mut self, out: &mut Vec<u8>, now: i64, span: Span) -> Result<()> {
        loop {
            let Some(unit) = self.waiting.front() else {
                if self.sound.get(self.next).is_none_or(|s| s.start > span.end || s.section > span.section) {
                    break;
                }
                self.load()?;
                continue;
            };
            if unit.span.section > span.section {
                break;
            }
            if unit.span.section == span.section {
                let ahead = distance(unit.time, now);
                if ahead > 18000 {
                    break;
                }
                if !self.started && ahead < 0 {
                    self.waiting.pop_front();
                    continue;
                }
                self.started = true;
            }
            self.emit(out)?;
        }
        Ok(())
    }
    pub fn mix(&mut self, video: &[u8], span: Span, last: bool) -> Result<Vec<u8>> {
        if self.entry.is_empty() {
            self.load()?
        }
        let mut out = Vec::with_capacity(video.len());
        for p in video.chunks_exact(TS) {
            if p[0] != 0x47 {
                return Err(AUDIO);
            }
            let id = pid(p);
            if id == 0 && first(p) {
                self.table = program(p)?
            } else if id == self.table && first(p) {
                out.extend(self.announce(p)?);
                continue;
            } else if self.dropped.contains(&id) {
                continue;
            } else if id == self.video
                && first(p)
                && let Some(t) = time(p, true)
            {
                self.insert(&mut out, t, span)?
            }
            out.extend_from_slice(p)
        }
        if self.video == NONE {
            return Err(AUDIO);
        }
        while self.waiting.front().is_some_and(|s| last || s.span.end <= span.end) {
            self.emit(&mut out)?
        }
        Ok(out)
    }
}
#[cfg(test)]
#[path = "mixer_tests.rs"]
mod tests;
