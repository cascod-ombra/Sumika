//! Windows releases come from the public GitHub feed. Only the installer needs a download.

use crate::app::{App, post, with};
use crate::db::now;
use crate::host::Cancel;
use serde_json::Value;
use sha2::{Digest, Sha256};
use slint::{Timer, TimerMode};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::os::windows::fs::{MetadataExt, OpenOptionsExt};
use std::path::Path;
use std::time::Duration;
use windows::Win32::Storage::FileSystem::{FILE_ATTRIBUTE_REPARSE_POINT, FILE_FLAG_BACKUP_SEMANTICS, FILE_FLAG_OPEN_REPARSE_POINT, FILE_SHARE_READ, FILE_SHARE_WRITE};

const FEED: &str = "https://api.github.com/repos/cascod-ombra/Sumika/releases?per_page=100";
/// Both apps publish there: a release of ours may be behind many of the other.
const PAGES: u32 = 5;
const DOWNLOADS: &str = "https://github.com/cascod-ombra/Sumika/releases/download/";
const MAX_SIZE: u64 = 400 << 20;
const INTERVAL: i64 = 12 * 60 * 60 * 1000;
/// After a check that failed, for example without a connection.
const RETRY: Duration = Duration::from_secs(30 * 60);
const INVALID: &str = "GitHub sent an unreadable list of releases. Try again later.";
const NETWORK: &str = "Could not reach GitHub. Check your connection and try again.";
const DISK: &str = "Could not save the update. Check that you have enough free space and try again.";
const DAMAGED: &str = "The file does not match the release on GitHub. Nothing was installed.";
const CANCELLED: &str = "Download cancelled.";
type Result<T> = std::result::Result<T, &'static str>;
type Version = (u32, u32, u32);

fn version(text: &str) -> Option<Version> {
    let number = if let Some((n, channel)) = text.split_once(['-', '(']) {
        let channel = if text.as_bytes()[n.len()] == b'(' { channel.strip_suffix(')')? } else { channel };
        if channel.is_empty() || !channel.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-') { return None; }
        n
    } else { text };
    let mut parts = number.split('.');
    let part = |s: &str| s.bytes().all(|c| c.is_ascii_digit()).then(|| s.parse::<u32>().ok()).flatten();
    let v = (part(parts.next()?)?, part(parts.next()?)?, part(parts.next().unwrap_or("0"))?);
    parts.next().is_none().then_some(v)
}

fn notes(body: &str) -> String {
    body.lines().map(str::trim).filter(|s| !s.starts_with("<!--"))
        .map(|s| s.trim_start_matches('#').trim_start().replace("**", "").replace('`', ""))
        .collect::<Vec<_>>().join("\n").trim().chars().take(32_768).collect()
}

#[derive(Clone, Debug)]
struct Asset {
    url: String,
    size: u64,
    hash: String,
}

fn asset(a: &Value, prefix: &str) -> Option<Asset> {
    let url = a["browser_download_url"].as_str()?;
    let size = a["size"].as_u64()?;
    let hash = a["digest"].as_str()?.strip_prefix("sha256:")?;
    if !a["name"].as_str()?.to_ascii_lowercase().ends_with("-setup.exe") || !(1..=MAX_SIZE).contains(&size)
        || !url.starts_with(prefix) || !url::Url::parse(url).ok()?.as_str().starts_with(prefix)
        || hash.len() != 64 || !hash.bytes().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    Some(Asset { url: url.into(), size, hash: hash.to_ascii_lowercase() })
}

#[derive(Debug)]
struct Release {
    label: String,
    notes: String,
    asset: Asset,
}

fn pick(list: &Value, current: Version, prefix: &str) -> Result<Option<Release>> {
    let mut best = current;
    let mut found = None;
    for r in list.as_array().ok_or(INVALID)? {
        if !matches!(r.get("draft"), None | Some(Value::Bool(false))) {
            continue;
        }
        let Some(tag) = r["tag_name"].as_str().and_then(|s| s.strip_prefix("windows-")) else { continue };
        let Some(v) = version(tag).filter(|v| *v > best) else { continue };
        let Some(asset) = r["assets"].as_array().and_then(|files| files.iter().find_map(|a| asset(a, prefix))) else { continue };
        best = v;
        let label = tag.split_once('-').map_or_else(|| tag.into(), |(n, channel)| format!("{n}({channel})"));
        found = Some(Release { label, notes: notes(r["body"].as_str().unwrap_or_default()), asset });
    }
    Ok(found)
}

fn addresses() -> (String, String) {
    #[cfg(feature = "testkit")]
    if let Ok(feed) = std::env::var("SUMIKA_UPDATE_FEED")
        && let Ok(url) = url::Url::parse(&feed)
        && let Ok(base) = url.join(".") {
        return (feed, base.to_string());
    }
    (FEED.into(), DOWNLOADS.into())
}

fn get(url: &str, seconds: u64) -> Result<impl Read> {
    use ureq::tls::{RootCerts, TlsConfig, TlsProvider};
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .https_only(!cfg!(feature = "testkit") || !url.starts_with("http://"))
        .proxy(None)
        .user_agent("Sumika")
        .timeout_global(Some(Duration::from_secs(seconds)))
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_per_read(Some(Duration::from_secs(20)))
        .tls_config(TlsConfig::builder().provider(TlsProvider::NativeTls).root_certs(RootCerts::PlatformVerifier).build())
        .build().into();
    let response = agent.get(url).call().map_err(|e| match e {
        ureq::Error::StatusCode(403 | 429) => "GitHub is limiting requests. Try again later.",
        ureq::Error::StatusCode(_) => "GitHub could not provide the requested file. Try again later.",
        _ => NETWORK,
    })?;
    if response.status() != 200 {
        return Err(NETWORK);
    }
    Ok(response.into_body().into_reader())
}

/// The newest come first: the pages after one with a release of ours have nothing to add.
fn search(current: Version, prefix: &str, page: impl Fn(u32) -> Result<Value>) -> Result<Option<Release>> {
    for n in 1..=PAGES {
        let list = page(n)?;
        let found = pick(&list, current, prefix)?;
        let rows = list.as_array().ok_or(INVALID)?;
        if found.is_some() || rows.len() < 100 || rows.iter().any(|r| r["tag_name"].as_str().is_some_and(|t| t.starts_with("windows-"))) {
            return Ok(found);
        }
    }
    Ok(None)
}

fn check() -> Result<Option<Release>> {
    let (feed, prefix) = addresses();
    search(version(crate::VERSION).ok_or(INVALID)?, &prefix, |n| {
        let mut body = Vec::new();
        let url = if n == 1 { feed.clone() } else { format!("{feed}&page={n}") };
        get(&url, 40)?.take((16 << 20) + 1).read_to_end(&mut body).map_err(|_| NETWORK)?;
        if body.len() > 16 << 20 {
            return Err(INVALID);
        }
        serde_json::from_slice(&body).map_err(|_| INVALID)
    })
}

const PREFIX: &str = "sumika-update-";
const SUFFIX: &str = "-setup.exe";

/// Keep the folder in place too. Never follow a junction out of the data folder.
fn folder(dir: &Path) -> Result<File> {
    let handle = File::options().read(true).share_mode((FILE_SHARE_READ | FILE_SHARE_WRITE).0)
        .custom_flags((FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT).0).open(dir).map_err(|_| DISK)?;
    let info = handle.metadata().map_err(|_| DISK)?;
    if !info.is_dir() || info.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT.0 != 0 {
        return Err(DISK);
    }
    Ok(handle)
}

fn clean(dir: &Path) {
    let Ok(_folder) = folder(dir) else { return };
    let Ok(files) = fs::read_dir(dir) else { return };
    for f in files.flatten() {
        let name = f.file_name();
        if let Some(id) = name.to_str().and_then(|s| s.strip_prefix(PREFIX)).and_then(|s| s.strip_suffix(SUFFIX))
            && id.len() == 16 && id.bytes().all(|c| c.is_ascii_alphanumeric()) && f.file_type().is_ok_and(|t| t.is_file()) {
            let _ = fs::remove_file(f.path());
        }
    }
}

struct Verified {
    _folder: File,
    _file: File,
    path: tempfile::TempPath,
}

impl Verified {
    fn launch(mut self) -> Result<()> {
        let _alone = crate::confine::starting();
        std::process::Command::new(&self.path)
            .args(["/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/CLOSEAPPLICATIONS"])
            .spawn().map_err(|_| "Windows could not start the installer. Try again or download it from GitHub.")?;
        self.path.disable_cleanup(true);
        Ok(())
    }
}

fn download(dir: &Path, asset: &Asset, mut input: impl Read, cancel: &Cancel, progress: impl Fn(i32)) -> Result<Verified> {
    fs::create_dir_all(dir).map_err(|_| DISK)?;
    let guard = folder(dir)?;
    let mut out = tempfile::Builder::new().prefix(PREFIX).rand_bytes(16).suffix(SUFFIX).tempfile_in(dir).map_err(|_| DISK)?;
    let mut buf = vec![0; 128 << 10];
    let (mut total, mut last) = (0u64, 0);
    loop {
        if cancel.is_cancelled() { return Err(CANCELLED); }
        let n = input.read(&mut buf).map_err(|_| "The download stopped. Check your connection and try again.")?;
        if n == 0 { break; }
        total += n as u64;
        if total > asset.size { return Err(DAMAGED); }
        out.write_all(&buf[..n]).map_err(|_| DISK)?;
        let percent = (total * 100 / asset.size) as i32;
        if percent != last {
            progress(percent);
            last = percent;
        }
    }
    if total != asset.size { return Err(DAMAGED); }
    out.as_file().sync_all().map_err(|_| DISK)?;
    let path = out.into_temp_path();
    // Close the writer first. Verify the bytes on disk with writes and replacement denied through CreateProcess.
    let mut file = File::options().read(true).share_mode(FILE_SHARE_READ.0).custom_flags(FILE_FLAG_OPEN_REPARSE_POINT.0)
        .open(&path).map_err(|_| DISK)?;
    let info = file.metadata().map_err(|_| DISK)?;
    if info.len() != asset.size || info.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT.0 != 0 { return Err(DAMAGED); }
    let mut hash = Sha256::new();
    loop {
        if cancel.is_cancelled() { return Err(CANCELLED); }
        let n = file.read(&mut buf).map_err(|_| DISK)?;
        if n == 0 { break; }
        hash.update(&buf[..n]);
    }
    let actual: String = hash.finalize().iter().map(|b| format!("{b:02x}")).collect();
    if actual != asset.hash { return Err(DAMAGED); }
    Ok(Verified { _folder: guard, _file: file, path })
}

#[derive(Default)]
pub struct Updates {
    timer: Timer,
    asset: Option<Asset>,
    cancel: Option<Cancel>,
}

impl App {
    pub fn begin_updates(&mut self) {
        let b = self.b();
        b.on_check_update(|| with(|a| a.check_update(true)));
        b.on_update_shown(|| with(|a| {
            let _ = a.db.set("update-shown", &a.b().get_new_version());
        }));
        b.on_install_update(|| with(App::install_update));
        b.on_cancel_update(|| with(App::end_update));
        // Only cache what we show. The address and digest always come from GitHub.
        if let Some(label) = self.db.get("update-label").filter(|s| version(s) > version(crate::VERSION)) {
            if version(&label) > self.db.get("update-shown").and_then(|s| version(&s)) {
                Timer::single_shot(Duration::from_secs(5), || with(|a| {
                    let b = a.b();
                    if version(&b.get_new_version()) > a.db.get("update-shown").and_then(|s| version(&s)) {
                        b.set_update_open(true);
                    }
                }));
            }
            b.set_new_version(label.into());
            b.set_update_notes(self.db.get("update-notes").unwrap_or_default().into());
        }
        clean(&self.paths.dir("updates"));
        // Setup is silent: if it did not make it, only we can say so.
        if let Some(label) = self.db.get("update-started").filter(|s| !s.is_empty()) {
            let _ = self.db.set("update-started", "");
            if version(&label) > version(crate::VERSION) {
                b.set_new_version(label.as_str().into());
                b.set_update_error(format!("Sumika {label} could not be installed, and nothing was changed. Try again, or download it from GitHub.").into());
                b.set_update_open(true);
            }
        }
        self.schedule_update();
    }

    fn schedule_update(&self) {
        let last = self.db.get("update-checked").and_then(|s| s.parse().ok()).unwrap_or(0);
        let elapsed = now().saturating_sub(last);
        let delay = if (0..INTERVAL).contains(&elapsed) { INTERVAL - elapsed } else { 0 };
        self.update.timer.start(TimerMode::SingleShot, Duration::from_millis(delay.max(5000) as u64), || with(|a| a.check_update(false)));
    }

    fn check_update(&mut self, manual: bool) {
        if self.b().get_update_checking() || self.update.cancel.is_some() || (!manual && self.b().get_update_open()) {
            self.update.timer.start(TimerMode::SingleShot, Duration::from_secs(60), || with(|a| a.check_update(false)));
            return;
        }
        self.b().set_update_checking(true);
        self.b().set_update_status("".into());
        self.net.run(move || {
            let result = check();
            post(move |a| {
                a.b().set_update_checking(false);
                match result {
                    Ok(release) => {
                        let _ = a.db.set("update-checked", &now().to_string());
                        a.schedule_update();
                        a.offer(release, manual);
                    }
                    Err(e) => {
                        a.b().set_update_status(e.into());
                        a.update.timer.start(TimerMode::SingleShot, RETRY, || with(|a| a.check_update(false)));
                    }
                }
            });
        });
    }

    fn offer(&mut self, release: Option<Release>, manual: bool) {
        let (label, notes, asset) = match release {
            Some(r) => (r.label, r.notes, Some(r.asset)),
            None => (String::new(), String::new(), None),
        };
        self.update.asset = asset;
        let _ = self.db.set("update-label", &label);
        let _ = self.db.set("update-notes", &notes);
        let b = self.b();
        b.set_update_status(if label.is_empty() { "You have the latest version" } else { "An update is available." }.into());
        b.set_update_error("".into());
        b.set_update_notes(notes.into());
        b.set_new_version(label.as_str().into());
        let seen = self.db.get("update-shown").and_then(|s| version(&s));
        b.set_update_open(!label.is_empty() && (manual || version(&label) > seen));
    }

    pub fn end_update(&mut self) {
        if let Some(cancel) = self.update.cancel.take() {
            cancel.cancel();
            self.b().set_update_progress(-1);
        }
    }

    fn install_update(&mut self) {
        if self.update.cancel.is_some() || self.b().get_update_checking() { return; }
        let label = self.b().get_new_version().to_string();
        let asset = self.update.asset.clone();
        let dir = self.paths.dir("updates");
        let cancel = Cancel::default();
        self.update.cancel = Some(cancel.clone());
        self.b().set_update_progress(0);
        self.b().set_update_error("".into());
        self.net.run(move || {
            let got = (|| {
                let asset = match asset {
                    Some(asset) => asset,
                    None => check()?.filter(|r| r.label == label).ok_or("This release has changed. Check for updates again in About.")?.asset,
                };
                if cancel.is_cancelled() { return Err(CANCELLED); }
                download(&dir, &asset, get(&asset.url, 1800)?, &cancel, |percent| {
                    let cancel = cancel.clone();
                    post(move |a| if !cancel.is_cancelled() { a.b().set_update_progress(percent); });
                })
            })();
            post(move |a| {
                if cancel.is_cancelled() { return; }
                a.update.cancel = None;
                let label = a.b().get_new_version().to_string();
                let _ = a.db.set("update-started", &label);
                match got.and_then(Verified::launch) {
                    Ok(()) => { let _ = slint::quit_event_loop(); }
                    Err(e) => {
                        let _ = a.db.set("update-started", "");
                        a.b().set_update_progress(-1);
                        a.b().set_update_error(e.into());
                    }
                }
            });
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const ABC: &str = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    fn setup() -> Value {
        json!({"name":"Sumika-0.10-alpha-setup.exe", "size":3, "digest":format!("sha256:{ABC}"),
            "browser_download_url":format!("{DOWNLOADS}windows-0.10-alpha/Sumika-0.10-alpha-setup.exe")})
    }

    #[test]
    fn versions_are_numbers_independent_of_channel() {
        assert_eq!(version("0.02(alpha)"), Some((0, 2, 0)));
        assert_eq!(version("0.02-alpha"), version("0.2"));
        assert!(version("0.10") > version("0.09.99"));
        assert!(version("1.2.3-beta") > version("1.2"));
        for bad in ["", "v2.3", "windows-2.3", "1", "2..1", "1.2.3.4", "1.2.", "1.2-", "1.2(alpha", "1.+2", "99999999999.0"] {
            assert_eq!(version(bad), None, "{bad}");
        }
    }

    #[test]
    fn only_a_newer_windows_release_with_a_usable_setup() {
        let releases = json!([
            null, {"tag_name":"v9.99-alpha","assets":[setup()]},
            {"tag_name":"windows-3.0","draft":true,"assets":[setup()]},
            {"tag_name":"windows-broken","assets":[setup()]},
            {"tag_name":"windows-2.0","assets":[null,{}]},
            {"tag_name":"windows-0.10-alpha","assets":[{"name":"note.txt"},setup()],
             "body":"<!-- hidden -->\n## News\n\n**Better** downloads\n"},
            {"tag_name":"windows-0.09","assets":[setup()]}
        ]);
        let r = pick(&releases, (0, 2, 0), DOWNLOADS).unwrap().unwrap();
        assert_eq!(r.label, "0.10(alpha)");
        assert_eq!(r.notes, "News\n\nBetter downloads");
        assert_eq!(r.asset.hash, ABC);
        assert!(pick(&releases, (0, 10, 0), DOWNLOADS).unwrap().is_none());
        assert!(pick(&json!({}), (0, 0, 0), DOWNLOADS).is_err());
    }

    #[test]
    fn our_release_behind_many_others() {
        let others = json!(vec![json!({"tag_name":"v0.10-alpha","assets":[]}); 100]);
        let ours = json!([{"tag_name":"windows-0.10-alpha","assets":[setup()]}]);
        let asked = std::cell::Cell::new(0);
        let run = |current, pages: &[&Value]| {
            asked.set(0);
            search(current, DOWNLOADS, |n| {
                asked.set(n);
                pages.get(n as usize - 1).map(|p| (*p).clone()).ok_or(NETWORK)
            })
        };
        assert_eq!(run((0, 2, 0), &[&others, &others, &ours]).unwrap().unwrap().label, "0.10(alpha)");
        assert_eq!(asked.get(), 3);
        assert!(run((0, 10, 0), &[&ours]).unwrap().is_none());
        assert_eq!(asked.get(), 1);
        assert!(run((0, 2, 0), &[&others; 9]).unwrap().is_none());
        assert_eq!(asked.get(), PAGES);
        assert_eq!(run((0, 2, 0), &[&others]).err(), Some(NETWORK));
    }

    #[test]
    fn setup_limits_and_origin() {
        for (k, bad) in [
            ("size", json!(0)), ("size", json!(-1)), ("size", json!(MAX_SIZE + 1)),
            ("name", json!("Sumika.exe")), ("name", json!("x-setup.exe.zip")),
            ("digest", Value::Null), ("digest", json!("sha256:0123")),
            ("digest", json!(format!("sha256:{}", "x".repeat(64)))), ("digest", json!(format!("sha1:{ABC}"))),
            ("browser_download_url", json!("https://github.com/other/Sumika/releases/download/x")),
            ("browser_download_url", json!(format!("{DOWNLOADS}../other"))),
            ("browser_download_url", json!("http://github.com/cascod-ombra/Sumika/releases/download/x")),
        ] {
            let mut a = setup();
            a[k] = bad;
            assert!(asset(&a, DOWNLOADS).is_none(), "{a}");
        }
        for size in [1, MAX_SIZE] {
            let mut a = setup();
            a["size"] = json!(size);
            a["digest"] = json!(format!("sha256:{}", ABC.to_uppercase()));
            assert_eq!(asset(&a, DOWNLOADS).unwrap().hash, ABC);
        }
    }

    #[test]
    fn verify_the_locked_file_and_clean_only_our_downloads() {
        let temp = tempfile::tempdir().unwrap();
        let dir = temp.path();
        let asset = asset(&setup(), DOWNLOADS).unwrap();
        let cancel = Cancel::default();
        for wrong in [b"ab".as_slice(), b"abcd", b"abd"] {
            assert_eq!(download(dir, &asset, wrong, &cancel, |_| {}).err(), Some(DAMAGED));
        }
        let mut ok = download(dir, &asset, b"abc".as_slice(), &cancel, |p| assert_eq!(p, 100)).unwrap();
        assert!(File::options().write(true).open(&ok.path).is_err());
        assert!(fs::rename(&ok.path, dir.join("other")).is_err());
        assert!(fs::remove_file(&ok.path).is_err());
        ok.path.disable_cleanup(true);
        drop(ok);
        cancel.cancel();
        assert_eq!(download(dir, &asset, b"abc".as_slice(), &cancel, |_| {}).err(), Some(CANCELLED));
        let other = dir.join("someone-else-setup.exe");
        fs::write(&other, b"other").unwrap();
        clean(dir);
        clean(dir);
        assert_eq!(fs::read_dir(dir).unwrap().count(), 1);
        assert_eq!(fs::read(other).unwrap(), b"other");
    }
}
