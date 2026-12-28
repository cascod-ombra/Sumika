//! Drop styling and keep line breaks. A DLNA stream may start in the middle.
use std::collections::BTreeSet;

fn time(s: &str) -> Option<u64> {
    let s = s.trim().replace(',', ".");
    let mut parts = s.split(':').rev();
    let seconds = parts.next()?.parse::<f64>().ok()?;
    let minutes = parts.next()?.parse::<u32>().ok()?;
    let hours = parts.next().unwrap_or("0").parse::<u32>().ok()?;
    if parts.next().is_some() || !(0.0..60.).contains(&seconds) {
        return None;
    }
    Some((hours as u64 * 60 + minutes as u64) * 60000 + (seconds * 1000.).round() as u64)
}
fn plain(mut s: &str) -> String {
    let mut out = String::new();
    while let Some(c) = s.chars().next() {
        s = &s[c.len_utf8()..];
        let tag = c == '<' && s.starts_with(|c: char| c.is_ascii_alphanumeric() || c == '/');
        if (tag || c == '{' && s.starts_with('\\'))
            && let Some((_, tail)) = s.split_once(if tag { '>' } else { '}' })
        {
            s = tail;
            continue;
        }
        out.push(c)
    }
    out.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty())
        .collect::<Vec<_>>()
        .join("\n")
}
pub(super) fn convert(text: &str, base: f64, vtt: bool) -> Option<Vec<u8>> {
    let clean = text.trim_start_matches('\u{feff}').replace("\r\n", "\n").replace('\r', "\n");
    let shift = (base * 1000.).round() as u64;
    let mut cues = BTreeSet::new();
    let mut add = |a: &str, b: &str, s: String| {
        if let (Some(a), Some(b)) = (time(a), time(b))
            && b > a
            && b > shift
            && !s.is_empty()
        {
            cues.insert((a.saturating_sub(shift), b - shift, s));
        }
    };
    if let Some((_, events)) = clean.split_once("[Events]") {
        let columns = events.lines().find_map(|l| l.strip_prefix("Format:"))?.split(',').map(str::trim).collect::<Vec<_>>();
        let col = |name: &str| columns.iter().position(|c| c.eq_ignore_ascii_case(name));
        let (a, b, t) = (col("start")?, col("end")?, col("text")?);
        for l in events.lines().filter_map(|l| l.strip_prefix("Dialogue:")) {
            let cells = l.splitn(columns.len(), ',').collect::<Vec<_>>();
            if cells.len() != columns.len() || cells[t].as_bytes().windows(3).any(|w| &w[..2] == b"\\p" && (b'1'..=b'9').contains(&w[2])) {
                continue;
            }
            add(cells[a], cells[b], plain(&cells[t].replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")))
        }
    } else {
        let mut lines = clean.lines();
        while let Some(l) = lines.next() {
            if let Some((a, b)) = l.split_once("-->")
                && let Some(b) = b.split_whitespace().next()
            {
                let body = lines.by_ref().take_while(|l| !l.trim().is_empty()).collect::<Vec<_>>().join("\n");
                add(a, b, plain(&body))
            }
        }
    }
    if cues.is_empty() {
        return None;
    }
    let stamp = |t: u64| format!("{:02}:{:02}:{:02}{}{:03}", t / 3600000, t / 60000 % 60, t / 1000 % 60, if vtt { '.' } else { ',' }, t % 1000);
    let mut out = if vtt { "WEBVTT\n\n".to_string() } else { String::new() };
    for (i, (a, b, mut s)) in cues.into_iter().enumerate() {
        if vtt {
            s = s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
        }
        out += &format!("{}\n{} --> {}\n{s}\n\n", i + 1, stamp(a), stamp(b))
    }
    Some(out.into_bytes())
}
#[test]
fn formats() {
    let cue = "00:02.500 --> 00:04.000 line:2\n<b>Hello</b>\nWorld";
    let srt = convert(&format!("WEBVTT\n\n{cue}\n\n{cue}"), 3., false).unwrap();
    assert_eq!(srt, b"1\n00:00:00,000 --> 00:00:01,000\nHello\nWorld\n\n");
    assert_eq!(convert(std::str::from_utf8(&srt).unwrap(), 0., true).unwrap(), b"WEBVTT\n\n1\n00:00:00.000 --> 00:00:01.000\nHello\nWorld\n\n");
    assert_eq!(
        convert("[Events]\nFormat: Start, End, Text\nDialogue: 0:00:01.00,0:00:02.50,{\\i1}One, two\\Nthree", 0., false).unwrap(),
        b"1\n00:00:01,000 --> 00:00:02,500\nOne, two\nthree\n\n"
    );
    assert!(convert(cue, 5., true).is_none());
}
