//! Extension repositories: reads the three published formats (index.pb, index.json and the older
//! repo.json + index.min.json) and downloads extensions. Same rules as the Android app.

use crate::db::Repo;
use serde_json::Value;
use std::io::Read;
use std::time::Duration;

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Available {
    pub key: String,
    pub name: String,
    pub pkg: String,
    /// The desktop JAR when the repository has one, otherwise the Android package.
    pub file_url: String,
    pub code: i64,
    pub version: String,
    pub langs: Vec<String>,
    pub source_ids: Vec<i64>,
    pub nsfw: bool,
    /// Address of its logo; may be empty.
    pub icon: String,
}

const MAX_ICON: u64 = 2 * 1024 * 1024;
const MAX_COVER: u64 = 8 * 1024 * 1024;
const MAX_INDEX: u64 = 32 * 1024 * 1024;
const MAX_EXTENSION: u64 = 100 * 1024 * 1024;

fn agent() -> ureq::Agent {
    ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(90)))
        .timeout_connect(Some(Duration::from_secs(15)))
        .https_only(true)
        .tls_config(ureq::tls::TlsConfig::builder().provider(ureq::tls::TlsProvider::NativeTls).root_certs(ureq::tls::RootCerts::PlatformVerifier).build())
        .build()
        .into()
}

fn get(url: &str, max: u64) -> Result<Vec<u8>, String> {
    get_through(url, max, 10)
}

/// `hops`: how many times the site may send elsewhere.
fn get_through(url: &str, max: u64, hops: u32) -> Result<Vec<u8>, String> {
    let mut answer = agent().get(url).config().max_redirects(hops).build().header("User-Agent", "Sumika").call().map_err(|e| match e {
        ureq::Error::StatusCode(code) => format!("HTTP {code}"),
        e => format!("NETWORK {e}"),
    })?;
    let bytes = read_at_most(answer.body_mut().as_reader(), max)?;
    if bytes.starts_with(&[0x1f, 0x8b]) { read_at_most(flate2::read::GzDecoder::new(&bytes[..]), max) } else { Ok(bytes) }
}

/// Stops a hostile repository from filling memory (also after unzipping).
fn read_at_most(r: impl Read, max: u64) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    r.take(max + 1).read_to_end(&mut out).map_err(|e| format!("NETWORK {e}"))?;
    if out.len() as u64 > max { Err("the repository sent a file that is too large".into()) } else { Ok(out) }
}

/// A cover from AniList's own servers; nowhere else.
pub fn cover(url: &str) -> Result<Vec<u8>, String> {
    let host = url.strip_prefix("https://").and_then(|u| u.split(['/', '?', '#', '@', ':', '\\']).next()).unwrap_or_default();
    if host.ends_with(".anilist.co") { get_through(url, MAX_COVER, 0) } else { Err("not a cover of AniList".into()) }
}

/// Cleans a pasted link: no spaces, https only, GitHub "blob" pages become the file itself.
pub fn normalize(input: &str) -> Result<String, String> {
    let url = input.trim();
    let Some(rest) = url.strip_prefix("https://") else { return Err("The link must start with https://".into()) };
    if rest.is_empty() || rest.contains(char::is_whitespace) {
        return Err("This is not a link".into());
    }
    let parts: Vec<&str> = rest.splitn(5, '/').collect();
    if let ["github.com", owner, name, "blob", path] = parts[..] {
        return Ok(format!("https://github.com/{owner}/{name}/raw/{path}"));
    }
    Ok(url.to_string())
}

/// Community repositories offered in the Add sheet, the same as on Android.
/// Never added on their own: the user picks one, then checks its key.
pub struct Suggested {
    pub name: &'static str,
    pub kind: &'static str,
    pub url: &'static str,
    /// Whose repository it is: the address kept may be another file than the one offered.
    owner: &'static str,
}

pub const SUGGESTED: [Suggested; 2] = [
    Suggested {
        name: "Keiyoushi",
        kind: "Manga · the most used community repository",
        url: "https://github.com/keiyoushi/extensions/raw/repo/index.pb",
        owner: "keiyoushi",
    },
    Suggested {
        name: "Yuzono",
        kind: "Anime · many sources in many languages",
        url: "https://raw.githubusercontent.com/yuzono/anime-repo/repo/index.min.json",
        owner: "yuzono/anime-repo",
    },
];

impl Suggested {
    /// Whether the repository kept at `url` is this one.
    pub fn is(&self, url: &str) -> bool {
        ["https://github.com/", "https://raw.githubusercontent.com/"]
            .iter()
            .any(|h| url.strip_prefix(h).and_then(|r| r.strip_prefix(self.owner)).is_some_and(|r| r.starts_with('/')))
    }
}

pub fn fetch_repo(input: &str) -> Result<Repo, String> {
    let mut url = normalize(input)?;
    for _ in 0..3 {
        match parse_repo(&url, &get(&url, MAX_INDEX)?)? {
            Parsed::Repo(r) => return Ok(r),
            Parsed::Moved(next) => url = normalize(&next)?,
        }
    }
    Err("This is not an extension repository".into())
}

#[derive(Debug)]
enum Parsed {
    Repo(Repo),
    Moved(String),
}

fn parse_repo(url: &str, bytes: &[u8]) -> Result<Parsed, String> {
    let not_a_repo = || "This is not an extension repository".to_string();
    let repo = match first_byte(bytes) {
        Some(b'[') => {
            let base = url.strip_suffix("/index.min.json").ok_or_else(not_a_repo)?;
            return Ok(Parsed::Moved(format!("{base}/repo.json")));
        }
        Some(b'{') => {
            let v: Value = serde_json::from_slice(bytes).map_err(|_| not_a_repo())?;
            if let Some(next) = v["index_v2"].as_str() {
                return Ok(Parsed::Moved(next.to_string()));
            }
            let s = |v: &Value| v.as_str().unwrap_or_default().to_string();
            if v["meta"].is_object() {
                let m = &v["meta"];
                Repo { url: url.into(), name: s(&m["name"]), key: s(&m["signingKeyFingerprint"]), website: s(&m["website"]) }
            } else {
                Repo { url: url.into(), name: s(&v["name"]), key: s(&v["signingKey"]), website: s(&v["contact"]["website"]) }
            }
        }
        // A web page instead of a repository is the most common wrong link.
        Some(b'<') | None => return Err(not_a_repo()),
        Some(_) => {
            let mut r = Repo { url: url.into(), ..Default::default() };
            for f in fields(bytes) {
                match f.map_err(|_| not_a_repo())? {
                    (1, Wire::Bytes(b)) => r.name = utf8(b),
                    (3, Wire::Bytes(b)) => r.key = utf8(b),
                    (4, Wire::Bytes(b)) => {
                        for c in fields(b).flatten() {
                            if let (1, Wire::Bytes(b)) = c {
                                r.website = utf8(b);
                            }
                        }
                    }
                    _ => {}
                }
            }
            r
        }
    };
    let repo = Repo { key: repo.key.to_lowercase(), ..repo };
    if repo.key.len() != 64 || !repo.key.bytes().all(|b| b.is_ascii_hexdigit()) || repo.name.trim().is_empty() {
        return Err("This repository has no valid signing key".into());
    }
    Ok(Parsed::Repo(repo))
}

/// Extensions of anime say so in their name.
pub fn is_anime(pkg: &str) -> bool {
    pkg.contains(".animeextension.")
}

pub fn missing_extension(offers: &[Available], source: &str, anime: bool) -> String {
    if let Ok(id) = source.parse::<i64>() {
        if let Some(e) = offers.iter().find(|e| is_anime(&e.pkg) == anime && e.source_ids.contains(&id) && !e.name.trim().is_empty()) {
            return format!("Install {} in Explore to open this series.", e.name.trim());
        }
    }
    format!("The extension of this series is not installed. Its source number is {source}.")
}

/// Everything a repository offers.
pub fn fetch_extensions(repo: &Repo) -> Result<Vec<Available>, String> {
    let list = if let Some(base) = repo.url.strip_suffix("/repo.json") {
        let bytes = get(&format!("{base}/index.min.json"), MAX_INDEX)?;
        parse_legacy(base, &bytes)?
    } else {
        match parse_list(&get(&repo.url, MAX_INDEX)?)? {
            List::Here(l) => l,
            List::At(url) => match parse_list(&get(&url, MAX_INDEX)?)? {
                List::Here(l) => l,
                List::At(_) => return Err("the repository's list was not found".into()),
            },
        }
    };
    Ok(list
        .into_iter()
        .filter(|e| valid_pkg(&e.pkg) && e.file_url.starts_with("https://"))
        .map(|e| Available { key: repo.key.clone(), ..e })
        .collect())
}

pub fn download(url: &str) -> Result<Vec<u8>, String> {
    get(url, MAX_EXTENSION)
}

pub fn icon(url: &str) -> Result<Vec<u8>, String> {
    get(url, MAX_ICON)
}

/// A Java package name: it also becomes a file name, so nothing else may pass.
pub fn valid_pkg(pkg: &str) -> bool {
    pkg.len() <= 200
        && pkg.contains('.')
        && pkg.split('.').all(|p| {
            p.starts_with(|c: char| c.is_ascii_alphabetic()) && p.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
        })
}

fn source_ids(e: &Value) -> Vec<i64> {
    e["sources"].as_array().into_iter().flatten()
        .filter_map(|s| s["id"].as_i64().or_else(|| s["id"].as_str()?.parse().ok())).collect()
}

fn parse_legacy(base: &str, bytes: &[u8]) -> Result<Vec<Available>, String> {
    let v: Value = serde_json::from_slice(bytes).map_err(|e| e.to_string())?;
    let s = |v: &Value| v.as_str().unwrap_or_default().to_string();
    Ok(v.as_array()
        .into_iter()
        .flatten()
        .map(|e| {
            let mut langs: Vec<String> = e["sources"].as_array().into_iter().flatten().map(|x| s(&x["lang"])).collect();
            if langs.is_empty() {
                langs.push(s(&e["lang"]));
            }
            Available {
                key: String::new(),
                name: s(&e["name"]).trim_start_matches("Tachiyomi: ").trim_start_matches("Aniyomi: ").to_string(),
                pkg: s(&e["pkg"]),
                file_url: format!("{base}/apk/{}", s(&e["apk"])),
                code: e["code"].as_i64().unwrap_or(0),
                version: s(&e["version"]),
                langs: unique(langs),
                source_ids: source_ids(e),
                nsfw: e["nsfw"].as_i64() == Some(1),
                icon: format!("{base}/icon/{}.png", s(&e["pkg"])),
            }
        })
        .collect())
}

enum List {
    Here(Vec<Available>),
    At(String),
}

fn parse_list(bytes: &[u8]) -> Result<List, String> {
    if first_byte(bytes) == Some(b'{') {
        let v: Value = serde_json::from_slice(bytes).map_err(|e| e.to_string())?;
        if let Some(url) = v["extensionListUrl"].as_str() {
            return Ok(List::At(url.to_string()));
        }
        let list = if v["extensionList"].is_object() { &v["extensionList"]["extensions"] } else { &v["extensions"] };
        return Ok(List::Here(list.as_array().into_iter().flatten().map(json_entry).collect()));
    }
    let bad = |_| "the repository's list is damaged".to_string();
    let mut out = Vec::new();
    for f in fields(bytes) {
        match f.map_err(bad)? {
            (101, Wire::Bytes(b)) => {
                for e in fields(b) {
                    if let (1, Wire::Bytes(b)) = e.map_err(bad)? {
                        out.push(proto_entry(b).map_err(bad)?);
                    }
                }
            }
            (102, Wire::Bytes(b)) => return Ok(List::At(utf8(b))),
            // The separate list file has the entries at the top level.
            (1, Wire::Bytes(b)) if b.first() == Some(&0x0a) => {
                if let Ok(e) = proto_entry(b) {
                    if valid_pkg(&e.pkg) {
                        out.push(e);
                    }
                }
            }
            _ => {}
        }
    }
    Ok(List::Here(out))
}

fn json_entry(e: &Value) -> Available {
    let s = |v: &Value| v.as_str().unwrap_or_default().to_string();
    let r = &e["resources"];
    let jar = s(&r["jarUrl"]);
    Available {
        key: String::new(),
        name: s(&e["name"]),
        pkg: s(&e["packageName"]),
        file_url: if jar.is_empty() { s(&r["apkUrl"]) } else { jar },
        // Protobuf's JSON writes 64-bit numbers as text.
        code: e["versionCode"].as_i64().or_else(|| e["versionCode"].as_str()?.parse().ok()).unwrap_or(0),
        version: s(&e["versionName"]),
        langs: unique(e["sources"].as_array().into_iter().flatten().map(|x| s(&x["language"])).collect()),
        source_ids: source_ids(e),
        nsfw: e["contentWarning"].as_str() == Some("CONTENT_WARNING_NSFW") || e["contentWarning"].as_i64() == Some(3),
        icon: s(&r["iconUrl"]),
    }
}

fn proto_entry(b: &[u8]) -> Result<Available, ()> {
    let mut a = Available::default();
    let (mut apk, mut jar, mut langs) = (String::new(), String::new(), Vec::new());
    for f in fields(b) {
        match f? {
            (1, Wire::Bytes(b)) => a.name = utf8(b),
            (2, Wire::Bytes(b)) => a.pkg = utf8(b),
            (3, Wire::Bytes(b)) => {
                for r in fields(b) {
                    match r? {
                        (1, Wire::Bytes(b)) => apk = utf8(b),
                        (2, Wire::Bytes(b)) => a.icon = utf8(b),
                        (501, Wire::Bytes(b)) => jar = utf8(b),
                        _ => {}
                    }
                }
            }
            (5, Wire::Int(n)) => a.code = n as i64,
            (6, Wire::Bytes(b)) => a.version = utf8(b),
            (7, Wire::Int(n)) => a.nsfw = n == 3,
            // Repositories disagree on the number of this field.
            (8 | 9, Wire::Bytes(b)) => {
                for s in fields(b) {
                    match s? {
                        (1, Wire::Int(n)) => a.source_ids.push(n as i64),
                        (3, Wire::Bytes(b)) => langs.push(utf8(b)),
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }
    a.file_url = if jar.is_empty() { apk } else { jar };
    a.langs = unique(langs);
    Ok(a)
}

fn unique(mut v: Vec<String>) -> Vec<String> {
    v.retain(|s| !s.is_empty());
    v.sort();
    v.dedup();
    v
}

fn first_byte(b: &[u8]) -> Option<u8> {
    b.iter().copied().find(|c| !b" \r\n\t".contains(c))
}

fn utf8(b: &[u8]) -> String {
    String::from_utf8_lossy(b).into_owned()
}

pub(crate) enum Wire<'a> {
    Int(u64),
    Bytes(&'a [u8]),
    Other,
}

/// Minimal protobuf reader: unknown fields come through and are ignored by the callers.
pub(crate) fn fields(b: &[u8]) -> impl Iterator<Item = Result<(u32, Wire<'_>), ()>> {
    let mut rest = b;
    let mut failed = false;
    std::iter::from_fn(move || {
        if rest.is_empty() || failed {
            return None;
        }
        let r = field(&mut rest);
        failed = r.is_err();
        Some(r)
    })
}

fn varint(b: &mut &[u8]) -> Result<u64, ()> {
    let mut out = 0u64;
    for shift in (0..64).step_by(7) {
        let (&c, rest) = b.split_first().ok_or(())?;
        *b = rest;
        if shift == 63 && c > 1 {
            return Err(());
        }
        out |= ((c & 0x7f) as u64) << shift;
        if c & 0x80 == 0 {
            return Ok(out);
        }
    }
    Err(())
}

fn field<'a>(b: &mut &'a [u8]) -> Result<(u32, Wire<'a>), ()> {
    let tag = varint(b)?;
    let number = u32::try_from(tag >> 3).ok().filter(|n| (1..1 << 29).contains(n)).ok_or(())?;
    let mut take = |n: usize| -> Result<&'a [u8], ()> {
        let (a, rest) = b.split_at_checked(n).ok_or(())?;
        *b = rest;
        Ok(a)
    };
    let value = match tag & 7 {
        1 => take(8).map(|_| Wire::Other)?,
        5 => take(4).map(|_| Wire::Other)?,
        0 => Wire::Int(varint(b)?),
        2 => {
            let n = usize::try_from(varint(b)?).map_err(|_| ())?;
            let (a, rest) = b.split_at_checked(n).ok_or(())?;
            *b = rest;
            Wire::Bytes(a)
        }
        _ => return Err(()),
    };
    Ok((number, value))
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: &str = "9ADD655A78E96C4EC7A53EF89DCCB557CB5D767489FAC5E785D671A5A75D4DA2";

    #[test]
    fn suggested_repositories_are_known_once_added() {
        let of = |url: &str| SUGGESTED.iter().filter(|s| s.is(url)).map(|s| s.name).collect::<Vec<_>>();
        for s in &SUGGESTED {
            assert_eq!(normalize(s.url).unwrap(), s.url);
            assert_eq!(of(s.url), [s.name]);
        }
        assert_eq!(of("https://raw.githubusercontent.com/yuzono/anime-repo/repo/repo.json"), ["Yuzono"]);
        for other in ["https://raw.githubusercontent.com/yuzono/manga-repo/repo/repo.json", "https://github.com/keiyoushi-fake/x/index.pb", "https://example.com/keiyoushi/index.pb"] {
            assert!(of(other).is_empty(), "{other}");
        }
    }

    fn put(n: u32, b: &[u8]) -> Vec<u8> {
        let mut o = vec![];
        for mut v in [(n as u64) << 3 | 2, b.len() as u64] {
            loop {
                let c = (v & 0x7f) as u8;
                v >>= 7;
                o.push(if v > 0 { c | 0x80 } else { c });
                if v == 0 { break }
            }
        }
        o.extend_from_slice(b);
        o
    }

    fn sample() -> Vec<u8> {
        let res = [put(1, b"https://x/a.apk"), put(2, b"https://x/a.png"), put(501, b"https://x/a.jar")].concat();
        let entry = [put(1, b"Site"), put(2, b"a.b.site"), put(3, &res), vec![5 << 3, 7], put(6, b"1.6.7"), put(8, &put(3, b"en"))].concat();
        [put(1, b"Repo"), put(3, KEY.as_bytes()), put(4, &put(1, b"https://site")), put(101, &put(1, &entry))].concat()
    }

    #[test]
    fn reads_the_binary_index_and_prefers_the_desktop_file() {
        let Parsed::Repo(r) = parse_repo("https://x/index.pb", &sample()).unwrap() else { panic!() };
        assert_eq!((r.name.as_str(), r.key.as_str(), r.website.as_str()), ("Repo", KEY.to_lowercase().as_str(), "https://site"));
        let List::Here(l) = parse_list(&sample()).unwrap() else { panic!() };
        assert_eq!(l.len(), 1);
        assert_eq!((l[0].pkg.as_str(), l[0].file_url.as_str(), l[0].code), ("a.b.site", "https://x/a.jar", 7));
        assert_eq!((l[0].langs.as_slice(), l[0].icon.as_str()), (["en".to_string()].as_slice(), "https://x/a.png"));
    }

    #[test]
    fn logos_in_the_other_two_indexes() {
        assert_eq!(parse_legacy("https://x/repo", br#"[{"pkg":"a.b.site"}]"#).unwrap()[0].icon, "https://x/repo/icon/a.b.site.png");
        let List::Here(l) = parse_list(br#"{"extensions":[{"resources":{"iconUrl":"https://x/i.png"}},{"name":"None"}]}"#).unwrap() else { panic!() };
        assert_eq!([l[0].icon.as_str(), l[1].icon.as_str()], ["https://x/i.png", ""]);
    }

    #[test]
    fn missing_sources_match_the_right_kind_in_all_three_indexes() {
        let legacy = parse_legacy("https://x", br#"[{"name":"Book","sources":[{"id":123}]}]"#).unwrap();
        let List::Here(json) = parse_list(br#"{"extensions":[{"name":"Book","sources":[{"id":"123"}]}]}"#).unwrap() else { panic!() };
        let binary = vec![proto_entry(&[put(1, b"Book"), put(8, &[8,123])].concat()).unwrap()];
        for offers in [legacy, json, binary] {
            assert_eq!(missing_extension(&offers,"123",false),"Install Book in Explore to open this series.");
            assert!(missing_extension(&offers,"123",true).ends_with("source number is 123."));
            assert!(missing_extension(&offers,"12",false).ends_with("source number is 12."));
        }
    }

    #[test]
    fn a_cut_index_is_an_error_not_a_panic() {
        let full = sample();
        for n in 0..full.len() {
            let _ = parse_repo("https://x/index.pb", &full[..n]);
            let _ = parse_list(&full[..n]);
        }
        assert!(parse_list(&full[..full.len() - 3]).is_err());
    }

    #[test]
    fn covers_come_only_from_anilist() {
        for bad in ["https://example.com/a.jpg", "http://s4.anilist.co/a.jpg", "https://anilist.co.example.com/a", "https://x@example.com/.anilist.co", "https://example.com\\.anilist.co/", ""] {
            assert_eq!(cover(bad), Err("not a cover of AniList".into()), "{bad}");
        }
    }

    #[test]
    fn wrong_links_are_explained() {
        assert!(normalize("http://x/index.pb").is_err());
        assert!(normalize("https://").is_err());
        assert_eq!(normalize(" https://github.com/a/b/blob/repo/index.pb\n").unwrap(), "https://github.com/a/b/raw/repo/index.pb");
        assert!(parse_repo("https://x", b"<!doctype html><html>").is_err());
        assert!(parse_repo("https://x", b"").is_err());
        assert!(parse_repo("https://x", br#"{"name":"x","signingKey":"abc"}"#).is_err());
        assert!(matches!(parse_repo("https://x/index.min.json", b"[]"), Ok(Parsed::Moved(u)) if u == "https://x/repo.json"));
    }

    #[test]
    fn package_names_cannot_leave_the_folder() {
        assert!(valid_pkg("eu.kanade.tachiyomi.extension.en.weebcentral"));
        for bad in ["", "a", "..", "a..b", "a/../b.c", "a.b\\c", "a.b c", "1a.b", "a.b:c"] {
            assert!(!valid_pkg(bad), "{bad}");
        }
    }
}
