//! Saves one chapter or one episode in a folder of its own, on a thread that lives as long as the work.
//! What is already there is kept: pages by their number, videos by the bytes noted in a journal.
//! Everything that comes from a site is untrusted: it never chooses a name, and it is kept only if it
//! is a picture, a video or subtitles.

use crate::db::{Chapter, Download};
use crate::hls::{self, Choice, Joiner, List, Media, Place};
use crate::host::{Cancel, friendly, is_cancelled};
use crate::paths::short_hash;
use crate::pictures;
use serde_json::{Value, json};
use std::cell::{Cell, RefCell};
use std::collections::{BTreeSet, HashMap, HashSet};
use std::fs::File;
use std::io::{Error, ErrorKind, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};
use windows::Win32::NetworkManagement::IpHelper::GetNetworkConnectivityHint;
use windows::Win32::Networking::WinSock::{NL_NETWORK_CONNECTIVITY_HINT, NetworkConnectivityLevelHintLocalAccess, NetworkConnectivityLevelHintNone};
use windows::Win32::Security::Cryptography::{BCRYPT_AES_CBC_ALG_HANDLE, BCRYPT_FLAGS, BCRYPT_KEY_HANDLE, BCryptDecrypt, BCryptDestroyKey, BCryptGenerateSymmetricKey};
use windows::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
use windows::core::HSTRING;

/// Space never taken on a disk.
const LEAVE: u64 = 500 << 20;
const TRIES: u32 = 4;
const MAX_LIST: usize = 8 << 20;
const MAX_KEY: usize = 1024;
const MAX_PIECE: usize = 256 << 20;
const MAX_TEXT: usize = 10 << 20;
/// Compared before going on with a file that nothing else tells apart.
const SAMPLE: u64 = 64 << 10;
/// Servers tried, voices and subtitles saved with a video.
const SERVERS: usize = 8;
const VOICES: usize = 4;
const TEXTS: usize = 20;

pub enum Stop {
    Cancelled,
    /// The disk or the network of this computer: the others would stop too.
    Trouble(String),
    /// An address that no longer works: they often expire.
    Expired(String),
    Failed(String),
}

pub enum Step {
    Folder(String, std::sync::mpsc::Sender<()>),
    /// Done and total, in pages or in thousandths; bytes so far.
    Progress(i64, i64, i64),
}

pub struct Job {
    pub chapter: Chapter,
    pub anime: bool,
    pub title: String,
    /// Folder of an earlier try, or empty.
    pub dir: String,
    /// Folders may be missing from the disk but still in the library.
    pub taken: Vec<String>,
    /// What the library knows of it.
    pub info: Value,
    /// The folder for downloads, and whether it is the one inside the data of the app.
    pub root: PathBuf,
    pub standard: bool,
    pub height: Option<u32>,
    pub cancel: Cancel,
    pub ask: Box<dyn Fn(&str, Value) -> Result<Value, String> + Send>,
    pub image: Box<dyn Fn(Value, &Path) -> Result<(), String> + Send>,
    pub tell: Box<dyn Fn(Step) + Send>,
}

/// What went wrong once, and whether it is worth trying again.
pub(crate) struct Oops {
    text: String,
    again: bool,
    after: Option<Duration>,
}

impl Oops {
    fn new(text: String) -> Oops {
        let code = text.split("HTTP ").nth(1).map(|t| t.trim_start_matches("error ")).and_then(|t| t.get(..3)?.parse::<u16>().ok());
        let refused = code.is_some_and(|c| (400..500).contains(&c) && c != 408 && c != 429);
        let never = ["SITE_CHECK", "NO_SOURCE", "NO_SERVERS", "UNTRUSTED", "VerifyError", "NoClassDef", "NoSuch", "AbstractMethod", "ClassFormat"];
        let again = !refused && !never.iter().any(|n| text.contains(n));
        let after = (code == Some(429)).then_some(Duration::from_secs(10));
        Oops { text, again, after }
    }

    /// The site said no: asking again for the same address is of no use.
    pub(crate) fn lasting(&self) -> bool {
        !self.again
    }

    fn stop(self) -> Stop {
        let text = friendly(&self.text);
        if is_cancelled(&self.text) {
            Stop::Cancelled
        } else if text.starts_with("No connection") && offline() {
            Stop::Trouble("There is no network. Downloads go on from here when you resume them.".into())
        } else if ["HTTP 401", "HTTP 403", "HTTP 404", "HTTP 410", "HTTP error 403", "HTTP error 404", "HTTP error 410"].iter().any(|c| self.text.contains(c)) {
            Stop::Expired(text)
        } else {
            Stop::Failed(text)
        }
    }
}

#[cfg(feature = "testkit")]
pub mod pretend {
    use std::sync::atomic::{AtomicBool, AtomicU64};
    /// Free space and lack of network to believe in, for the tests.
    pub static FREE: AtomicU64 = AtomicU64::new(u64::MAX);
    pub static OFFLINE: AtomicBool = AtomicBool::new(false);
    /// How long a disk takes to answer, in milliseconds.
    pub static SLOW: AtomicU64 = AtomicU64::new(0);
}

/// Whether Windows itself says there is no network.
pub(crate) fn offline() -> bool {
    #[cfg(feature = "testkit")]
    if pretend::OFFLINE.load(std::sync::atomic::Ordering::Relaxed) {
        return true;
    }
    let mut h = NL_NETWORK_CONNECTIVITY_HINT::default();
    // SAFETY: writes the answer in `h`.
    let known = unsafe { GetNetworkConnectivityHint(&mut h) }.is_ok();
    known && (h.ConnectivityLevel == NetworkConnectivityLevelHintNone || h.ConnectivityLevel == NetworkConnectivityLevelHintLocalAccess)
}

/// Bytes free for this person on the disk of a folder.
pub fn free(dir: &Path) -> Option<u64> {
    #[cfg(feature = "testkit")]
    if let Some(v) = Some(pretend::FREE.load(std::sync::atomic::Ordering::Relaxed)).filter(|v| *v < u64::MAX) {
        return Some(v);
    }
    let mut n = 0;
    // SAFETY: writes one number.
    unsafe { GetDiskFreeSpaceExW(&HSTRING::from(dir), Some(&mut n), None, None) }.ok().map(|_| n)
}

fn disk(e: &Error, dir: &Path) -> Stop {
    let shown = dir.display();
    Stop::Trouble(match e.kind() {
        ErrorKind::StorageFull | ErrorKind::QuotaExceeded => "The disk is full. Make some room, then resume.".into(),
        ErrorKind::PermissionDenied | ErrorKind::ResourceBusy => format!("Windows does not let Sumika write in {shown}. Another program may be using a file there."),
        _ if !dir.is_dir() => away(dir),
        _ if e.raw_os_error() == Some(32) => format!("A file in {shown} is being used by another program."),
        _ => format!("{shown} cannot be written ({e})."),
    })
}

fn away(dir: &Path) -> String {
    format!("The folder {} cannot be reached. If it is on another disk, connect it, then resume.", dir.display())
}

fn room(dir: &Path, need: u64) -> Result<(), Stop> {
    match free(dir) {
        Some(n) if n < LEAVE.saturating_add(need) => Err(Stop::Trouble("The disk is almost full: at least 500 MB must stay free. Make some room, then resume.".into())),
        Some(_) => Ok(()),
        None if dir.is_dir() => Ok(()),
        None => Err(Stop::Trouble(away(dir))),
    }
}

/// An antivirus looks at every new file for a moment.
fn patiently<T>(mut f: impl FnMut() -> std::io::Result<T>) -> std::io::Result<T> {
    let mut tries = 0;
    loop {
        match f() {
            Err(e) if tries < 20 && (e.kind() == ErrorKind::PermissionDenied || e.raw_os_error() == Some(32)) => {
                tries += 1;
                std::thread::sleep(Duration::from_millis(100));
            }
            r => return r,
        }
    }
}

/// A name Windows accepts, no longer than `max`, from words written by a site.
pub fn safe_name(name: &str, max: usize, otherwise: &str) -> String {
    let hidden = |c: char| c.is_control() || matches!(c, '\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2060}'..='\u{2069}' | '\u{feff}');
    let clean: String = name.chars().filter(|c| !hidden(*c)).map(|c| if "<>:\"/\\|?*".contains(c) { '_' } else { c }).collect();
    let mut out = String::new();
    let mut len = 0;
    for c in clean.trim().chars() {
        len += c.len_utf16();
        if len > max {
            break;
        }
        out.push(c);
    }
    let out = out.trim_end_matches(['.', ' ']);
    if out.is_empty() {
        return otherwise.into();
    }
    // Names of devices, also with an extension.
    let stem = out.split('.').next().unwrap_or_default().trim_end().to_uppercase();
    let numbered = |p: &str| stem.strip_prefix(p).is_some_and(|n| n.chars().count() == 1 && n.chars().all(|c| "0123456789¹²³".contains(c)));
    if ["CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$"].contains(&stem.as_str()) || numbered("COM") || numbered("LPT") { format!("_{out}") } else { out.to_string() }
}

/// Room for each of the two names below a folder, so that whole paths stay under the 260 characters
/// many programs stop at. Nothing when the folder itself is too deep.
pub fn name_room(root: &Path) -> Option<usize> {
    let used = root.as_os_str().to_string_lossy().encode_utf16().count();
    // Two separators, " (999)" and the longest file name.
    Some(235usize.checked_sub(used + 28)? / 2).filter(|n| *n >= 16).map(|n| n.min(60))
}

fn folder(job: &Job) -> Result<PathBuf, Stop> {
    let taken: HashSet<_> = job.taken.iter().map(|d| d.to_lowercase()).collect();
    if !job.dir.is_empty() && !taken.contains(&job.dir.to_lowercase()) {
        let d = PathBuf::from(&job.dir);
        if !d.is_dir() {
            if !d.ancestors().nth(2).is_some_and(Path::is_dir) {
                return Err(Stop::Trouble(away(&d)));
            }
            std::fs::create_dir_all(&d).map_err(|e| disk(&e, &d))?;
        }
        return Ok(d);
    }
    let root = &job.root;
    if job.standard {
        std::fs::create_dir_all(root).map_err(|e| disk(&e, root))?;
    } else if !root.is_dir() {
        return Err(Stop::Trouble(away(root)));
    }
    let max = name_room(root).ok_or_else(|| Stop::Trouble("The path of the folder for downloads is too long. Choose another one in Settings.".into()))?;
    let series = root.join(safe_name(&job.title, max, "Series"));
    std::fs::create_dir_all(&series).map_err(|e| disk(&e, root))?;
    let name = safe_name(&job.chapter.name, max, if job.anime { "Episode" } else { "Chapter" });
    for n in 1..1000 {
        let d = series.join(if n == 1 { name.clone() } else { format!("{name} ({n})") });
        if taken.contains(&d.to_string_lossy().to_lowercase()) {
            continue;
        }
        match std::fs::create_dir(&d) {
            Ok(()) => {
                // Leave no files behind if the app closes before the library knows their folder.
                let (known, wait) = std::sync::mpsc::channel();
                (job.tell)(Step::Folder(d.to_string_lossy().into_owned(), known));
                if wait.recv().is_err() {
                    let _ = std::fs::remove_dir(&d);
                    return Err(Stop::Cancelled);
                }
                return Ok(d);
            }
            Err(e) if e.kind() == ErrorKind::AlreadyExists => {}
            Err(e) => return Err(disk(&e, root)),
        }
    }
    Err(Stop::Failed("Too many chapters have this name.".into()))
}

/// The names this module gives. Others may use them too: what is deleted is only what `Mine` knows.
fn ours(name: &str) -> bool {
    let Some((stem, kind)) = name.split_once('.') else { return false };
    let digits = |s: &str| !s.is_empty() && s.chars().all(|c| c.is_ascii_digit());
    let known = digits(stem) || stem == "video" || stem.strip_prefix("audio").or(stem.strip_prefix("sub")).is_some_and(digits);
    known && ["jpg", "png", "webp", "gif", "part", "part.part", "journal", "mp4", "mkv", "ts", "flv", "avi", "srt", "vtt", "ass"].contains(&kind)
}

/// Present only while a chapter is being saved: the names of its files, and which pages it has.
const NOTED: &str = "sumika-files.txt";
const PRINT: &str = "sumika-pages.txt";

/// The files made here by a download, noted before they are made. A person can put others in the same
/// folder, also with names like ours: those are never touched.
struct Mine<'a> {
    dir: &'a Path,
    names: RefCell<BTreeSet<String>>,
}

impl Mine<'_> {
    /// From the folder and from what the library knows of it.
    fn of<'a>(dir: &'a Path, info: &Value) -> Mine<'a> {
        let all = |k: &str| info[k].as_array().cloned().unwrap_or_default();
        let tracks = [all("audio"), all("subtitles")].concat().into_iter().map(|t| t["file"].clone());
        let known = [all("pages"), all("left"), vec![info["video"].clone()]].concat().into_iter().chain(tracks).filter_map(|n| n.as_str().map(String::from));
        let noted = std::fs::read_to_string(dir.join(NOTED)).unwrap_or_default();
        Mine { dir, names: RefCell::new(known.chain(noted.lines().map(String::from)).filter(|n| ours(n)).collect()) }
    }

    /// The place of a file about to be made.
    fn claim(&self, name: &str) -> Result<PathBuf, Stop> {
        let path = self.dir.join(name);
        if !self.names.borrow().contains(name) {
            if path.exists() {
                return Err(Stop::Failed(format!("There is already another file called {name} in {}. Move it, then try again.", self.dir.display())));
            }
            let mut f = File::options().create(true).append(true).open(self.dir.join(NOTED)).map_err(|e| disk(&e, self.dir))?;
            writeln!(f, "{name}").map_err(|e| disk(&e, self.dir))?;
            self.names.borrow_mut().insert(name.into());
        }
        Ok(path)
    }

    fn drop_those(&self, which: impl Fn(&str) -> bool) -> std::io::Result<()> {
        self.names.borrow().iter().filter(|n| which(n)).try_for_each(|n| patiently(|| gone(&self.dir.join(n))))
    }
}

fn gone(file: &Path) -> std::io::Result<()> {
    std::fs::remove_file(file).or_else(|e| if e.kind() == ErrorKind::NotFound { Ok(()) } else { Err(e) })
}

/// The library knows the files now: the notes in the folder can go.
pub fn settled(dir: &Path) {
    let _ = gone(&dir.join(NOTED));
    let _ = gone(&dir.join(PRINT));
}

pub enum Stuck {
    /// Nothing was touched: the disk is not there.
    Away(String),
    /// Some files are still there: why, and which.
    Files(String, Vec<String>),
}

/// Deletes a saved chapter, waiting for whoever still has a file open. The folders go if they are empty.
pub fn remove(dir: &Path, info: &Value) -> Result<(), Stuck> {
    match dir.metadata() {
        Ok(m) if m.is_dir() => {}
        Ok(_) => return Err(Stuck::Away(format!("{} is not a folder, so nothing was deleted.", dir.display()))),
        Err(e) if e.kind() == ErrorKind::NotFound && dir.ancestors().nth(2).is_some_and(Path::is_dir) => return Ok(()),
        Err(e) => return Err(Stuck::Away(format!("The folder {} cannot be reached ({e}). Nothing was deleted. Check the disk and folder permissions, then try again.", dir.display()))),
    }
    let (mut why, mut left) = (None, Vec::new());
    for name in Mine::of(dir, info).names.take() {
        let file = dir.join(&name);
        // The patience is for one: with something locked the others go at the first try or stay.
        let r = if why.is_none() { patiently(|| gone(&file)) } else { gone(&file) };
        if let Err(e) = r {
            why.get_or_insert(format!("Some files could not be deleted: {} ({e})", dir.display()));
            left.push(name);
        }
    }
    if let Some(why) = why {
        return Err(Stuck::Files(why, left));
    }
    settled(dir);
    let _ = std::fs::remove_dir(dir);
    if let Some(series) = dir.parent() {
        let _ = std::fs::remove_dir(series);
    }
    Ok(())
}

// Reading what was saved

/// The file of a name noted in the library, if it is one of ours and still there.
fn inside(dir: &Path, name: &Value) -> Option<PathBuf> {
    let name = name.as_str().filter(|n| ours(n))?;
    Some(dir.join(name)).filter(|f| f.is_file())
}

pub fn own_pages(d: &Download) -> Option<Vec<PathBuf>> {
    let dir = Path::new(&d.dir);
    let list = d.info["pages"].as_array()?;
    list.iter().map(|n| inside(dir, n)).collect::<Option<Vec<_>>>().filter(|l| !l.is_empty())
}

/// An episode saved here: the only files the engine may open.
#[derive(Clone, Debug, Default)]
pub struct Own {
    pub video: PathBuf,
    pub audio: Vec<(PathBuf, String)>,
    pub subtitles: Vec<(PathBuf, String)>,
    pub marks: Value,
    /// The first voice is the sound of the video, which has none inside.
    pub silent: bool,
}

/// Looks again at what the files are: a list in place of a video would send the engine elsewhere.
pub fn own_video(d: &Download) -> Option<Own> {
    let dir = Path::new(&d.dir);
    let video = |name: &Value| inside(dir, name).filter(|f| f.extension().and_then(|e| e.to_str()) == head(f).as_deref().and_then(hls::container));
    let text = |name: &Value| inside(dir, name).filter(|f| f.extension().and_then(|e| e.to_str()) == head(f).as_deref().and_then(|h| hls::subtitles(&String::from_utf8_lossy(h))));
    let all = |k: &str, open: &dyn Fn(&Value) -> Option<PathBuf>| {
        let list = d.info[k].as_array().into_iter().flatten();
        list.filter_map(|t| Some((open(&t["file"])?, t["lang"].as_str().unwrap_or_default().to_string()))).collect::<Vec<_>>()
    };
    let main = video(&d.info["video"])?;
    let audio = all("audio", &video);
    // Without its voices it would be a silent film.
    (audio.len() == d.info["audio"].as_array().map_or(0, Vec::len)).then(|| Own { video: main, audio, subtitles: all("subtitles", &text), marks: d.info["marks"].clone(), silent: d.info["silent"] == true })
}

fn head(f: &Path) -> Option<Vec<u8>> {
    let mut b = Vec::new();
    File::open(f).ok()?.take(4096).read_to_end(&mut b).ok()?;
    Some(b)
}

// The work

impl Job {
    pub fn run(&self) -> Result<(Value, i64), Stop> {
        let dir = folder(self)?;
        room(&dir, 0)?;
        let mine = Mine::of(&dir, &self.info);
        if self.anime { self.episode(&mine) } else { self.pages(&mine, self.asked("pages", self.who())?, false) }
    }

    /// The end of a try. What fails while it is being paused is only a pause.
    fn over(&self, e: Oops) -> Stop {
        if self.cancel.is_cancelled() { Stop::Cancelled } else { e.stop() }
    }

    fn alive(&self) -> Result<(), Stop> {
        if self.cancel.is_cancelled() { Err(Stop::Cancelled) } else { Ok(()) }
    }

    fn wait(&self, time: Duration) -> Result<(), Stop> {
        let end = Instant::now() + time;
        while Instant::now() < end {
            self.alive()?;
            std::thread::sleep(Duration::from_millis(100).min(end - Instant::now().min(end)));
        }
        self.alive()
    }

    /// How long before trying once more: longer each time, longer still when the site asked to slow down.
    fn pause(&self, tries: u32, e: &Oops) -> Result<(), Stop> {
        let time = e.after.unwrap_or(Duration::from_secs(1)) * 2u32.pow(tries.saturating_sub(1));
        self.wait(time.min(Duration::from_secs(120)))
    }

    fn patient<T>(&self, mut f: impl FnMut() -> Result<T, Oops>) -> Result<T, Stop> {
        let mut tries = 1;
        loop {
            self.alive()?;
            match f() {
                Ok(v) => return Ok(v),
                Err(e) if self.cancel.is_cancelled() || !e.again || tries >= TRIES => return Err(self.over(e)),
                Err(e) => self.pause(tries, &e)?,
            }
            tries += 1;
        }
    }

    fn asked(&self, cmd: &str, what: Value) -> Result<Vec<Value>, Stop> {
        let v = self.patient(|| (self.ask)(cmd, what.clone()).map_err(Oops::new))?;
        self.alive()?;
        Ok(v.as_array().cloned().unwrap_or_default())
    }

    fn who(&self) -> Value {
        let memo: Value = serde_json::from_str(&self.chapter.memo).unwrap_or(json!({}));
        json!({ "chapter": self.chapter.url, "name": self.chapter.name, "scanlator": self.chapter.scanlator, "memo": memo })
    }

    // Chapters

    fn pages(&self, mine: &Mine, mut list: Vec<Value>, mut refreshed: bool) -> Result<(Value, i64), Stop> {
        let dir = mine.dir;
        if list.is_empty() {
            return Err(Stop::Failed("This chapter has no pages.".into()));
        }
        let io = |e: Error| disk(&e, dir);
        // Pages are kept by number: if the site changed them, those already here are of no use.
        let print = |list: &[Value]| {
            let paths = crate::reader::addresses(&json!(list));
            // A page or two may come twice. When most do, only the query tells the pages apart.
            if paths.iter().collect::<HashSet<_>>().len() * 2 > paths.len() {
                short_hash(&paths.join("\n"))
            } else {
                let full: Vec<_> = list.iter().map(|p| (&p["url"], &p["imageUrl"])).collect();
                short_hash(&json!(full).to_string())
            }
        };
        let (note, now) = (dir.join(PRINT), print(&list));
        let same = std::fs::read_to_string(&note).is_ok_and(|p| p == now);
        let mut here: HashMap<usize, String> = HashMap::new();
        if same {
            for name in mine.names.borrow().iter() {
                // They have this name only once they are whole.
                if let Some((n, kind)) = name.split_once('.').and_then(|(n, k)| Some((n.parse().ok()?, k)))
                    && !kind.contains("part")
                    && pictures::size_of(&dir.join(name)).is_some()
                {
                    here.insert(n, name.clone());
                }
            }
        }
        mine.drop_those(|n| !here.values().any(|h| h == n)).map_err(io)?;
        std::fs::write(&note, &now).map_err(io)?;
        let (mut names, mut bytes) = (Vec::new(), 0);
        let total = list.len();
        let mut i = 0;
        while i < total {
            self.alive()?;
            let name = match here.remove(&(i + 1)) {
                Some(n) => n,
                None => {
                    room(dir, 0)?;
                    match self.page(mine, i, &list[i]) {
                        Ok(n) => n,
                        Err(Stop::Expired(_)) if !refreshed => {
                            refreshed = true;
                            let again = self.asked("pages", self.who())?;
                            if print(&again) != now {
                                // Not the same pages any more: those already here may belong elsewhere.
                                return self.pages(mine, again, true);
                            }
                            list = again;
                            continue;
                        }
                        Err(Stop::Failed(e) | Stop::Expired(e)) => return Err(Stop::Failed(format!("Page {} of {total}: {e}", i + 1))),
                        Err(e) => return Err(e),
                    }
                }
            };
            bytes += std::fs::metadata(dir.join(&name)).map_err(io)?.len() as i64;
            names.push(name);
            i += 1;
            (self.tell)(Step::Progress(i as i64, total as i64, bytes));
        }
        Ok((json!({ "pages": names }), bytes))
    }

    fn page(&self, mine: &Mine, i: usize, p: &Value) -> Result<String, Stop> {
        let (dir, part) = (mine.dir, mine.claim(&format!("{:04}.part", i + 1))?);
        // On another disk it is first copied under this name.
        mine.claim(&format!("{:04}.part.part", i + 1))?;
        let what = json!({ "chapter": self.chapter.url, "index": i, "url": p["url"], "imageUrl": p["imageUrl"] });
        let kind = self.patient(|| {
            (self.image)(what.clone(), &part).map_err(Oops::new)?;
            pictures::kind(&part).map_err(|e| Oops { text: e, again: true, after: None })
        });
        let kind = match kind {
            // Said by whoever writes the file: a full disk and a site that sends too much look the same.
            Err(Stop::Failed(e)) if e.starts_with("The file could not be saved") => {
                room(dir, 0)?;
                return Err(if dir.is_dir() { Stop::Failed(e) } else { Stop::Trouble(away(dir)) });
            }
            k => k?,
        };
        let name = format!("{:04}.{kind}", i + 1);
        let to = mine.claim(&name)?;
        patiently(|| std::fs::rename(&part, &to)).map_err(|e| disk(&e, dir))?;
        Ok(name)
    }

    // Episodes

    fn episode(&self, mine: &Mine) -> Result<(Value, i64), Stop> {
        let names = |l: Vec<Value>| l.iter().map(|s| s.as_str().unwrap_or_default().to_string()).collect::<Vec<_>>();
        let mut servers = names(self.asked("servers", self.who())?);
        if servers.is_empty() {
            return Err(Stop::Failed("This source has no videos for this episode.".into()));
        }
        // The one a first try was on goes first: its bytes are here.
        let old = Journal::read(&mine.dir.join("video.journal")).map(|j| j.head).unwrap_or_default();
        // By name, as the next answer may have another order; some have the same name, or none.
        let mut order: Vec<(String, usize, usize)> = Vec::new();
        for (at, name) in servers.iter().enumerate() {
            order.push((name.clone(), servers[..at].iter().filter(|s| *s == name).count(), at));
        }
        order.sort_by_key(|o| old["server"] != o.0.as_str());
        order.truncate(SERVERS);
        let find = |servers: &[String], (name, nth, at): &(String, usize, usize)| {
            let known = servers.iter().any(|s| order.iter().any(|o| o.0 == *s));
            // Names that change at every answer: by place.
            if known { servers.iter().enumerate().filter(|s| s.1 == name).nth(*nth).map(|s| s.0) } else { Some(*at).filter(|at| *at < servers.len()) }
        };
        let mut why = String::new();
        for one in &order {
            let mut fresh = false;
            while let Some(at) = find(&servers, one) {
                let name = servers[at].clone();
                match self.server(mine, at, &name, &old) {
                    Ok(done) => {
                        // What other servers left half-way.
                        let _ = mine.drop_those(|n| n.ends_with(".part") || n.ends_with(".journal"));
                        return Ok(done);
                    }
                    Err(Stop::Expired(_)) if !fresh => {
                        fresh = true;
                        servers = names(self.asked("servers", self.who())?);
                    }
                    Err(Stop::Failed(e) | Stop::Expired(e)) => {
                        // What the best server said matters more than the last.
                        if why.is_empty() {
                            why = e;
                        }
                        break;
                    }
                    Err(e) => return Err(e),
                }
            }
        }
        Err(Stop::Failed(if why.is_empty() { "No server has this episode any more.".into() } else { why }))
    }

    fn server(&self, mine: &Mine, at: usize, server: &str, old: &Value) -> Result<(Value, i64), Stop> {
        let dir = mine.dir;
        let text = |v: &Value| v.as_str().unwrap_or_default().to_string();
        let videos: Vec<Value> = match self.asked("videos", json!({ "chapter": self.chapter.url, "server": at })) {
            // The extension host was started again and forgot them.
            Err(Stop::Failed(e)) if e.contains("NO_SERVERS") => return Err(Stop::Expired("This server has no video.".into())),
            v => v?.into_iter().filter(|v| crate::player::on_the_web(&text(&v["url"]))).collect(),
        };
        if videos.is_empty() {
            return Err(Stop::Failed("This server has no video.".into()));
        }
        let choices: Vec<Choice> = videos
            .iter()
            .map(|v| {
                let height = v["height"].as_u64().map(|h| h as u32).filter(|h| *h > 0).or_else(|| hls::height(&text(&v["title"])));
                Choice { height, rate: 0, preferred: v["preferred"] == true, several: height.is_none() && text(&v["url"]).contains(".m3u8") }
            })
            .collect();
        let same = videos.iter().position(|v| old["server"] == server && old["title"] == v["title"] && old["wanted"] == json!(self.height));
        let v = &videos[same.unwrap_or_else(|| hls::choose(&choices, self.height))];
        // The way to the extension, when it serves the video by itself: open until the end of the work.
        let _gate = crate::local::hold(v);
        let web = Web::new(&v["headers"], &text(&v["url"]), &self.cancel);
        let who = json!({ "server": server, "title": v["title"], "wanted": self.height });

        let voices = v["audio"].as_array().map_or(0, Vec::len).min(VOICES);
        let share = |n: usize| if n == 0 { 1.0 } else { 0.9 };
        let main = self.stream(&web, &text(&v["url"]), mine, "video", &who, (0.0, share(voices)), 0)?;
        let mut bytes = main.bytes;
        let (mut audio, mut texts, mut lost) = (Vec::new(), Vec::new(), Vec::new());
        // Voices kept apart by the list of the video, then those the extension knows of.
        let own = main.tracks.iter().filter(|t| t.audio).map(|t| (t.url.clone(), t.lang.clone()));
        let own_count = main.tracks.iter().filter(|t| t.audio).count();
        let given = |k: &str| v[k].as_array().into_iter().flatten().map(|t| (text(&t["url"]), text(&t["lang"]))).filter(|t| crate::player::on_the_web(&t.0)).collect::<Vec<_>>();
        let list: Vec<(String, String)> = own.chain(given("audio")).take(VOICES).collect();
        for (i, (url, lang)) in list.iter().enumerate() {
            let part = 0.1 / list.len() as f64;
            match self.stream(&web, url, mine, &format!("audio{}", i + 1), &who, (0.9 + part * i as f64, part), bytes) {
                Ok(t) => {
                    bytes += t.bytes;
                    audio.push((format!("audio{}", i + 1), t.kind, lang.clone()));
                }
                // The first of the video's own is its sound.
                Err(Stop::Failed(_) | Stop::Expired(_)) if i > 0 || own_count == 0 => lost.push(if lang.is_empty() { "a second audio track".into() } else { format!("{lang} audio") }),
                Err(e) => return Err(e),
            }
        }
        let own = main.tracks.iter().filter(|t| !t.audio).map(|t| (t.url.clone(), t.lang.clone()));
        for (url, lang) in given("subtitles").into_iter().chain(own).take(TEXTS) {
            match self.subtitles(&web, &url, mine, texts.len() + 1, &main.clocks) {
                Ok((file, n)) => {
                    bytes += n;
                    texts.push(json!({ "file": file, "lang": lang }));
                }
                Err(Stop::Failed(_) | Stop::Expired(_)) => lost.push(if lang.is_empty() { "subtitles".into() } else { format!("{lang} subtitles") }),
                Err(e) => return Err(e),
            }
        }

        // Everything is here: the files take their names together.
        let named = |stem: &str, kind: &str| -> Result<String, Stop> {
            let name = format!("{stem}.{kind}");
            let to = mine.claim(&name)?;
            patiently(|| std::fs::rename(dir.join(format!("{stem}.part")), &to)).map_err(|e| disk(&e, dir))?;
            let _ = std::fs::remove_file(dir.join(format!("{stem}.journal")));
            Ok(name)
        };
        let audio = audio.iter().map(|(stem, kind, lang)| Ok(json!({ "file": named(stem, kind)?, "lang": lang }))).collect::<Result<Vec<_>, Stop>>()?;
        let info = json!({ "video": named("video", &main.kind)?, "audio": audio, "subtitles": texts, "marks": v["marks"], "silent": own_count > 0, "lost": lost.join(", ") });
        Ok((info, bytes as i64))
    }

    fn subtitles(&self, web: &Web, url: &str, mine: &Mine, n: usize, clocks: &[(f64, i64)]) -> Result<(String, u64), Stop> {
        let (base, mut data) = self.patient(|| web.whole(url, None, MAX_TEXT))?;
        let text = String::from_utf8_lossy(&data).into_owned();
        if is_list(&data) {
            let List::Media(m) = hls::read(&text, &base).map_err(Stop::Failed)? else { return Err(Stop::Failed("These subtitles are not a text.".into())) };
            let (mut parts, mut size, mut keys) = (Vec::new(), 0, HashMap::new());
            for p in &m.pieces {
                let d = self.fetch(web, &p.at, p.number, MAX_TEXT, &mut keys)?;
                size += d.len();
                if size > MAX_TEXT {
                    return Err(Stop::Failed("These subtitles are too long.".into()));
                }
                parts.push((p.start, String::from_utf8_lossy(&d).into_owned()));
            }
            data = hls::join_texts(&parts, clocks).ok_or_else(|| Stop::Failed("These subtitles are not a text.".into()))?.into_bytes();
        }
        let kind = hls::subtitles(&String::from_utf8_lossy(&data)).ok_or_else(|| Stop::Failed("These subtitles are not a text.".into()))?;
        let name = format!("sub{n}.{kind}");
        std::fs::write(mine.claim(&name)?, &data).map_err(|e| disk(&e, mine.dir))?;
        Ok((name, data.len() as u64))
    }

    /// Saves one video or voice in `<stem>.part`. `span` is its place in the whole work.
    #[allow(clippy::too_many_arguments)]
    fn stream(&self, web: &Web, url: &str, mine: &Mine, stem: &str, who: &Value, span: (f64, f64), before: u64) -> Result<Stream, Stop> {
        let dir = mine.dir;
        let file = Files { part: mine.claim(&format!("{stem}.part"))?, journal: mine.claim(&format!("{stem}.journal"))?, dir, who, span, before };
        let old = Journal::read(&file.journal).filter(|j| ["server", "title", "wanted"].iter().all(|k| j.head[k] == who[k]));
        let direct = old.as_ref().filter(|j| j.head["total"].is_u64() && file.part.is_file());
        // To go on with a file, a look at its beginning is enough.
        let look = direct.map(|_| (0, 4096));
        let mut first = self.patient(|| web.open(url, look, ""))?;
        let mut head = first.start(4096).map_err(|e| self.over(e))?;
        if is_list(&head) {
            if first.partial {
                first = self.patient(|| web.open(url, None, ""))?;
                head.clear();
            }
            first.rest(&mut head, MAX_LIST).map_err(|e| self.over(e))?;
            return self.pieces(web, &String::from_utf8_lossy(&head), &first.url, &file, old);
        }
        let Some(kind) = hls::container(&head) else { return Err(Stop::Failed("That server did not send a video that can be saved.".into())) };
        let known = direct.is_some_and(|j| first.partial && j.head["total"].as_u64() == first.total && j.head["tag"] == first.tag.as_str());
        let mut at = if known { std::fs::metadata(&file.part).map_or(0, |m| m.len()) } else { 0 };
        let total = first.total;
        if total.is_some_and(|t| at > t) {
            at = 0;
        }
        let tag = first.tag.clone();
        let io = |e: Error| disk(&e, dir);
        if at > 0 && tag.is_empty() {
            // Nothing says whether it is still the same file: the end of what is here does.
            let n = at.min(SAMPLE);
            let mut end = Vec::new();
            let mut f = File::open(&file.part).map_err(io)?;
            f.seek(SeekFrom::Start(at - n)).and_then(|_| f.take(n).read_to_end(&mut end)).map_err(io)?;
            if self.patient(|| web.whole(url, Some((at - n, n)), SAMPLE as usize))?.1 != end {
                at = 0;
            }
        }
        let mut out = File::options().create(true).write(true).truncate(false).open(&file.part).map_err(io)?;
        out.set_len(at).map_err(io)?;
        if at == 0 {
            Journal::begin(&file, json!({ "total": total, "tag": tag })).map_err(io)?;
        }
        room(dir, total.unwrap_or(0) - at)?;
        // What was already opened is used, when it is the whole file.
        let mut open = if at == 0 && !first.partial { Some((first, head)) } else { None };
        let (mut tries, mut best) = (0, at);
        while total.is_none_or(|t| at < t) {
            let got = match open.take() {
                Some(o) => Ok(o),
                None => web.open(url, Some((at, 0)), &tag).map(|a| (a, Vec::new())),
            };
            let oops = match got {
                Err(e) => e,
                Ok((mut a, head)) => {
                    if a.total != total || a.tag != tag {
                        return Err(Stop::Expired("The video changed while it was being saved.".into()));
                    }
                    if a.from != at {
                        // This server only starts from the beginning.
                        at = 0;
                        out.set_len(0).map_err(io)?;
                    }
                    out.seek(SeekFrom::Start(at)).map_err(io)?;
                    let done = self.copy(&mut a, head, &mut out, &mut at, &file, total)?;
                    match done {
                        None if total.is_none_or(|t| at == t) => break,
                        None => Oops::new("NETWORK the connection was cut".into()),
                        Some(e) => e,
                    }
                }
            };
            // Going further than ever before is progress; the same piece again and again is not.
            if at > best + (1 << 18) {
                (tries, best) = (0, at);
            }
            tries += 1;
            if !oops.again || tries >= TRIES {
                return Err(self.over(oops));
            }
            self.pause(tries, &oops)?;
        }
        if at == 0 {
            return Err(Stop::Failed("That server sent an empty video.".into()));
        }
        if !hls::has_tracks(&file.part, kind, stem == "video").map_err(io)? {
            // Nothing to go on from the next time.
            let _ = mine.drop_those(|n| n == format!("{stem}.part") || n == format!("{stem}.journal"));
            return Err(Stop::Failed("That server sent a file without a video in it.".into()));
        }
        Ok(Stream { kind: kind.into(), bytes: at, tracks: Vec::new(), clocks: Vec::new() })
    }

    /// From the network to the file, until it ends or breaks.
    fn copy(&self, a: &mut Answer, head: Vec<u8>, out: &mut File, at: &mut u64, file: &Files, total: Option<u64>) -> Result<Option<Oops>, Stop> {
        let io = |e: Error| disk(&e, file.dir);
        out.write_all(&head).map_err(io)?;
        *at += head.len() as u64;
        let mut buffer = vec![0; 1 << 16];
        let (mut told, mut checked) = (Instant::now(), *at);
        loop {
            self.alive()?;
            let n = match a.body.read(&mut buffer) {
                Ok(0) => return Ok(None),
                Ok(n) => n,
                Err(e) => return Ok(Some(Oops::new(format!("NETWORK {e}")))),
            };
            if total.is_some_and(|t| *at + n as u64 > t) {
                return Err(Stop::Failed("That server sent more than it said.".into()));
            }
            out.write_all(&buffer[..n]).map_err(io)?;
            *at += n as u64;
            if *at - checked > 16 << 20 {
                checked = *at;
                room(file.dir, 0)?;
            }
            if told.elapsed() > Duration::from_millis(250) {
                told = Instant::now();
                self.progress(file, total.map_or(0.0, |t| *at as f64 / t as f64), *at);
            }
        }
    }

    fn progress(&self, f: &Files, part: f64, bytes: u64) {
        let total = if part > 0.0 { 1000 } else { 0 };
        (self.tell)(Step::Progress(((f.span.0 + f.span.1 * part) * 1000.0) as i64, total, (f.before + bytes) as i64));
    }

    fn fetch(&self, web: &Web, at: &Place, number: u64, max: usize, keys: &mut HashMap<String, [u8; 16]>) -> Result<Vec<u8>, Stop> {
        let key = match &at.key {
            None => None,
            Some(k) => {
                if !keys.contains_key(&k.url) {
                    let got = self.patient(|| web.whole(&k.url, None, MAX_KEY))?.1;
                    keys.insert(k.url.clone(), got.try_into().map_err(|_| Stop::Failed("The key of this video is not right.".into()))?);
                }
                Some((keys[&k.url], k.iv.unwrap_or((number as u128).to_be_bytes())))
            }
        };
        let data = self.patient(|| web.whole(&at.url, at.range, max))?.1;
        match key {
            Some((k, iv)) => unlock(data, &k, iv).ok_or_else(|| Stop::Failed("A piece of this video could not be unlocked.".into())),
            None => Ok(data),
        }
    }

    /// A video in pieces, joined as they come.
    fn pieces(&self, web: &Web, text: &str, base: &str, file: &Files, old: Option<Journal>) -> Result<Stream, Stop> {
        let (mut tracks, mut of) = (Vec::new(), None);
        let media: Media = match hls::read(text, base).map_err(Stop::Failed)? {
            List::Media(m) => m,
            List::Master(variants, all) => {
                let choices: Vec<Choice> = variants.iter().map(|v| Choice { height: v.height, rate: v.rate, ..Default::default() }).collect();
                let v = &variants[hls::choose(&choices, self.height)];
                tracks = all.into_iter().filter(|t| t.url != v.url && t.group == if t.audio { &*v.audio } else { &*v.subtitles }).collect();
                of = Some(v.clone());
                let (base, list) = self.patient(|| web.whole(&v.url, None, MAX_LIST))?;
                match hls::read(&String::from_utf8_lossy(&list), &base).map_err(Stop::Failed)? {
                    List::Media(m) => m,
                    _ => return Err(Stop::Failed("The list of this video is damaged.".into())),
                }
            }
        };
        let io = |e: Error| disk(&e, file.dir);
        let mut out = File::options().create(true).read(true).write(true).truncate(false).open(&file.part).map_err(io)?;
        let print = media.print(of.as_ref());
        let long = out.metadata().map_err(io)?.len();
        let mut sizes: Vec<u64> = Vec::new();
        let mut clocks = Vec::new();
        let (mut join, mut at) = (None, 0);
        // The pieces the journal knows of and that are really in the file.
        if let Some(j) = old.filter(|j| j.head["print"] == print.as_str()) {
            let lines: Vec<_> = j.lines.into_iter().take_while(|l| l.1 <= long).take(media.pieces.len()).collect();
            if let Some((_, end, shift)) = lines.last() {
                join = Joiner::load(&j.head["join"], *shift);
                if join.is_some() {
                    at = *end;
                    sizes = lines.iter().map(|l| l.0).collect();
                    let moved = |shift: i64| Joiner::load(&j.head["join"], shift).map_or(0, |j| j.offset());
                    lines.iter().zip(&media.pieces).for_each(|(l, p)| clock(&mut clocks, p.start, moved(l.2)));
                }
            }
        }
        out.set_len(at).map_err(io)?;
        out.seek(SeekFrom::Start(at)).map_err(io)?;
        let mut journal = if at > 0 { Some(Journal::cut(file, sizes.len()).map_err(io)?) } else { None };
        let mut keys = HashMap::new();
        let mut maps: HashMap<usize, Vec<u8>> = HashMap::new();
        let first = media.pieces[0].map;
        for (i, p) in media.pieces.iter().enumerate().skip(sizes.len()) {
            self.alive()?;
            room(file.dir, 0)?;
            for m in [first, p.map].into_iter().flatten() {
                if (i == 0 || p.map != first) && !maps.contains_key(&m) {
                    maps.insert(m, self.fetch(web, &media.maps[m], 0, MAX_TEXT, &mut keys)?);
                }
            }
            if p.map != first && p.map.and_then(|m| maps.get(&m)) != first.and_then(|m| maps.get(&m)) {
                return Err(Stop::Failed("This video changes format half-way: it cannot be saved as one file.".into()));
            }
            let data = self.fetch(web, &p.at, p.number, MAX_PIECE, &mut keys)?;
            if join.is_none() {
                let (j, head) = Joiner::new(first.and_then(|m| maps.get(&m)).map(Vec::as_slice), &data, media.pieces.len()).map_err(Stop::Failed)?;
                out.write_all(&head).map_err(io)?;
                at = head.len() as u64;
                join = Some(j);
            }
            let Some(j) = &mut join else { continue };
            let data = j.add(data, p.start, p.cut).map_err(Stop::Failed)?;
            clock(&mut clocks, p.start, j.offset());
            room(file.dir, data.len() as u64)?;
            out.write_all(&data).map_err(io)?;
            at += data.len() as u64;
            sizes.push(data.len() as u64);
            let journal = match &mut journal {
                Some(f) => f,
                // Only now is the clock of the first piece known.
                None => journal.insert(Journal::begin(file, json!({ "print": print, "join": j.save() })).map_err(io)?),
            };
            writeln!(journal, "{} {at} {}", data.len(), j.shift).map_err(io)?;
            self.progress(file, sizes.len() as f64 / media.pieces.len() as f64, at);
        }
        let Some(j) = join else { return Err(Stop::Failed("This video has no pieces.".into())) };
        let secs: Vec<f64> = media.pieces.iter().map(|p| p.secs).collect();
        if let Some((from, index)) = j.index(&sizes, &secs) {
            out.seek(SeekFrom::Start(from)).map_err(io)?;
            out.write_all(&index).map_err(io)?;
        }
        Ok(Stream { kind: j.extension().into(), bytes: at, tracks, clocks })
    }
}

struct Stream {
    kind: String,
    bytes: u64,
    tracks: Vec<hls::Track>,
    /// From each moment on, what brings the clock of the pieces to the time in the video.
    clocks: Vec<(f64, i64)>,
}

fn clock(all: &mut Vec<(f64, i64)>, start: f64, offset: i64) {
    if all.last().is_none_or(|c| c.1 != offset) {
        all.push((start, offset));
    }
}

struct Files<'a> {
    part: PathBuf,
    journal: PathBuf,
    dir: &'a Path,
    who: &'a Value,
    span: (f64, f64),
    before: u64,
}

/// What a half-made video is, on the first line, and for each piece its size, where it ends in the
/// file and how much its clock was moved.
struct Journal {
    head: Value,
    lines: Vec<(u64, u64, i64)>,
}

impl Journal {
    fn read(path: &Path) -> Option<Journal> {
        let text = std::fs::read_to_string(path).ok()?;
        // The last line may have been cut by whatever stopped the work.
        let whole = &text[..text.rfind('\n')? + 1];
        let mut lines = whole.lines();
        let head = serde_json::from_str(lines.next()?).ok()?;
        let lines = lines.map_while(|l| {
            let mut n = l.split(' ');
            Some((n.next()?.parse().ok()?, n.next()?.parse().ok()?, n.next()?.parse().ok()?))
        });
        Some(Journal { head, lines: lines.collect() })
    }

    fn begin(f: &Files, more: Value) -> std::io::Result<File> {
        let mut head = f.who.clone();
        for (k, v) in more.as_object().into_iter().flatten() {
            head[k] = v.clone();
        }
        let mut file = File::create(&f.journal)?;
        writeln!(file, "{head}")?;
        Ok(file)
    }

    /// Goes on after the first `keep` pieces.
    fn cut(f: &Files, keep: usize) -> std::io::Result<File> {
        let text = std::fs::read_to_string(&f.journal)?;
        let end: usize = text.split_inclusive('\n').take(keep + 1).map(str::len).sum();
        let mut file = File::options().write(true).open(&f.journal)?;
        file.set_len(end as u64)?;
        file.seek(SeekFrom::End(0))?;
        Ok(file)
    }
}

pub(crate) fn is_list(d: &[u8]) -> bool {
    d.strip_prefix(b"\xEF\xBB\xBF").unwrap_or(d).trim_ascii_start().starts_with(b"#EXTM3U")
}

/// AES-128 in CBC, made by Windows. Nothing if the size cannot be right.
pub(crate) fn unlock(mut d: Vec<u8>, key: &[u8; 16], mut iv: [u8; 16]) -> Option<Vec<u8>> {
    if d.is_empty() || d.len() % 16 != 0 {
        return None;
    }
    let mut out = vec![0; d.len()];
    let (mut k, mut n) = (BCRYPT_KEY_HANDLE::default(), 0);
    // SAFETY: the buffers are as long as said and outlive the calls.
    let ok = unsafe {
        let made = BCryptGenerateSymmetricKey(BCRYPT_AES_CBC_ALG_HANDLE, &mut k, None, key, 0).is_ok();
        let done = made && BCryptDecrypt(k, Some(&d), None, Some(&mut iv), Some(&mut out), &mut n, BCRYPT_FLAGS(0)).is_ok();
        if made {
            let _ = BCryptDestroyKey(k);
        }
        done
    };
    d.clear();
    // The filling at the end; some sites leave it out.
    let fill = *out.last()? as usize;
    if (1..=16).contains(&fill) && out[out.len() - fill..].iter().all(|b| *b as usize == fill) {
        out.truncate(out.len() - fill);
    }
    ok.then_some(out)
}

// The network, for videos: extensions say which headers go with them

pub(crate) struct Web {
    agent: ureq::Agent,
    headers: Vec<(String, String)>,
    /// The address the headers were given for.
    home: String,
    cancel: Cancel,
}

/// Headers that are like a password: only for the site they were given for, not for others named by a
/// list or a redirect.
pub const SECRET: [&str; 2] = ["authorization", "cookie"];

/// Whether everything a video is made of is on its own site.
pub fn stays_home(headers: &Value, url: &str, cancel: &Cancel) -> bool {
    let web = Web::new(headers, url, cancel);
    // Its list, and those it names.
    let read = |url: &str| -> Option<Option<List>> {
        let mut a = web.open(url, None, "").ok().filter(|a| at_home(url, &a.url))?;
        let mut d = a.start(4096).ok()?;
        if !is_list(&d) {
            return Some(None);
        }
        a.rest(&mut d, MAX_LIST).ok()?;
        hls::read(&String::from_utf8_lossy(&d), &a.url).ok().map(Some)
    };
    let own = |m: &Media| m.pieces.iter().map(|p| &p.at).chain(&m.maps).all(|p| at_home(url, &p.url) && p.key.as_ref().is_none_or(|k| at_home(url, &k.url)));
    match read(url) {
        None => false,
        Some(None) => true,
        Some(Some(List::Media(m))) => own(&m),
        Some(Some(List::Master(v, t))) => {
            let all: BTreeSet<&str> = v.iter().map(|v| v.url.as_str()).chain(t.iter().map(|t| t.url.as_str())).collect();
            all.len() <= 30 && all.iter().all(|u| at_home(url, u) && matches!(read(u), Some(Some(List::Media(m))) if own(&m)))
        }
    }
}

/// Whether an address is on the same site as another: not less protected either.
pub fn at_home(home: &str, url: &str) -> bool {
    let (Ok(a), Ok(b)) = (url::Url::parse(home), url::Url::parse(url)) else { return false };
    let port = |u: &url::Url| u.port();
    a.host_str().is_some() && a.host_str() == b.host_str() && port(&a) == port(&b) && (a.scheme() == b.scheme() || b.scheme() == "https")
}

pub(crate) struct Answer {
    /// After the redirects.
    pub(crate) url: String,
    /// The first byte sent, and the size of the whole.
    pub(crate) from: u64,
    pub(crate) total: Option<u64>,
    partial: bool,
    tag: String,
    cancel: Cancel,
    pub(crate) body: ureq::BodyReader<'static>,
}

const AT_HOME: &str = "This video is on a private network, where Sumika does not go.";

/// Resolve once and check the addresses actually handed to the connector.
#[derive(Debug)]
struct Public;

impl ureq::unversioned::resolver::Resolver for Public {
    fn resolve(&self, uri: &ureq::http::Uri, config: &ureq::config::Config, timeout: ureq::unversioned::transport::NextTimeout)
        -> Result<ureq::unversioned::resolver::ResolvedSocketAddrs, ureq::Error> {
        use ureq::unversioned::resolver::DefaultResolver;
        let addresses = DefaultResolver::default().resolve(uri, config, timeout)?;
        if !addresses.iter().all(crate::proxy::reachable) {
            return Err(ureq::Error::Io(std::io::Error::other(AT_HOME)));
        }
        Ok(addresses)
    }
}

/// Whom to trust: the well-known names, and those added to Windows, as an antivirus does. Not Windows itself, which
/// looks for a missing link of the chain at the address written in the certificate, and that may be one at home.
fn roots() -> ureq::tls::RootCerts {
    use windows::Win32::Security::Cryptography::*;
    use std::sync::{Arc, OnceLock};
    static ALL: OnceLock<Arc<Vec<ureq::tls::Certificate<'static>>>> = OnceLock::new();
    let all = ALL.get_or_init(|| {
        let mut all: Vec<_> = webpki_root_certs::TLS_SERVER_ROOT_CERTS.iter().map(|c| ureq::tls::Certificate::from_der(c)).collect();
        // SAFETY: each certificate lives until the next is asked for, and is copied before.
        unsafe {
            if let Ok(store) = CertOpenSystemStoreW(None, windows::core::w!("ROOT")) {
                let mut at = std::ptr::null_mut();
                loop {
                    at = CertEnumCertificatesInStore(store, Some(at));
                    let Some(c) = at.as_ref() else { break };
                    all.push(ureq::tls::Certificate::from_der(std::slice::from_raw_parts(c.pbCertEncoded, c.cbCertEncoded as usize)).to_owned());
                }
                let _ = CertCloseStore(Some(store), 0);
            }
        }
        Arc::new(all)
    });
    ureq::tls::RootCerts::Specific(all.clone())
}

impl Web {
    pub(crate) fn new(headers: &Value, home: &str, cancel: &Cancel) -> Web {
        // It has no keys for the computers of the future; the other one of rustls needs more tools to be built.
        #[allow(deprecated)]
        let numbers = std::sync::Arc::new(rustls::crypto::ring::default_provider());
        let config = ureq::Agent::config_builder()
            .timeout_resolve(Some(Duration::from_secs(15)))
            .timeout_connect(Some(Duration::from_secs(15)))
            .timeout_recv_response(Some(Duration::from_secs(30)))
            .timeout_per_read(Some(Duration::from_secs(20)))
            // By hand, to look at each address.
            .max_redirects(0)
            .http_status_as_error(false)
            .tls_config(ureq::tls::TlsConfig::builder().provider(ureq::tls::TlsProvider::Rustls).unversioned_rustls_crypto_provider(numbers).root_certs(roots()).build())
            // One set on this PC would look up the names in place of `Public`.
            .proxy(None)
            .build();
        let agent = ureq::Agent::with_parts(config, ureq::unversioned::transport::DefaultConnector::default(), Public);
        let mut list: Vec<(String, String)> = Vec::new();
        for (k, v) in headers.as_object().into_iter().flatten() {
            let (name, v) = (k.to_ascii_lowercase(), v.as_str().unwrap_or_default());
            let good = ureq::http::HeaderName::from_bytes(name.as_bytes()).is_ok() && ureq::http::HeaderValue::from_str(v).is_ok();
            // These belong to the connection.
            if good && !["accept-encoding", "host", "range", "if-range", "connection", "content-length", "transfer-encoding"].contains(&name.as_str()) {
                list.push((name, v.to_string()));
            }
        }
        if !list.iter().any(|(k, _)| k == "user-agent") {
            list.push(("user-agent".into(), "Sumika".into()));
        }
        Web { agent, headers: list, home: home.into(), cancel: cancel.clone() }
    }

    /// `range` is the first byte and how many, 0 for all the rest.
    pub(crate) fn open(&self, url: &str, range: Option<(u64, u64)>, tag: &str) -> Result<Answer, Oops> {
        let refuse = |text: String| Oops { text, again: false, after: None };
        let mut at = hls::address(url, url).map_err(refuse)?;
        for _ in 0..10 {
            if self.cancel.is_cancelled() {
                return Err(refuse("CANCELLED".into()));
            }
            let mut ask = self.agent.get(&at);
            for (k, v) in &self.headers {
                if !SECRET.contains(&k.as_str()) || at_home(&self.home, &at) {
                    ask = ask.header(k, v);
                }
            }
            if let Some((from, n)) = range {
                ask = ask.header("range", if n == 0 { format!("bytes={from}-") } else { format!("bytes={from}-{}", from + n - 1) });
                if !tag.is_empty() {
                    ask = ask.header("if-range", tag);
                }
            }
            let got = ask.call().map_err(|e| match e {
                ureq::Error::BadUri(_) | ureq::Error::Http(_) => refuse("This video has an address that is not right.".into()),
                ureq::Error::Io(e) if e.to_string() == AT_HOME => refuse(AT_HOME.into()),
                ureq::Error::Io(e) if e.to_string().contains("peer certificate") => refuse("The site of this video cannot prove who it is, so nothing was downloaded.".into()),
                e => Oops::new(format!("NETWORK {e}")),
            })?;
            let code = got.status().as_u16();
            let header = |k: &str| got.headers().get(k).and_then(|v| v.to_str().ok()).unwrap_or_default().to_string();
            if matches!(code, 301 | 302 | 303 | 307 | 308) {
                at = hls::address(&at, &header("location")).map_err(refuse)?;
                continue;
            }
            if code != 200 && code != 206 {
                let mut e = Oops::new(format!("HTTP {code}"));
                if let Ok(s) = header("retry-after").parse::<u64>() {
                    e.after = Some(Duration::from_secs(s.clamp(1, 120)));
                }
                return Err(e);
            }
            let long = header("content-length").parse::<u64>().ok();
            let (mut from, mut total) = (0, long);
            if code == 206 {
                // "bytes 100-199/1000"
                let r = header("content-range");
                let r = r.trim_start_matches("bytes").trim();
                let (span, all) = r.split_once('/').unwrap_or((r, ""));
                from = span.split('-').next().and_then(|n| n.trim().parse().ok()).ok_or_else(|| refuse("That server sent a piece without saying which.".into()))?;
                total = all.trim().parse().ok();
                if range.is_none_or(|(want, _)| want != from) {
                    return Err(refuse("That server sent another piece than the one asked for.".into()));
                }
            }
            // A weak tag does not promise the same bytes.
            let tag = Some(header("etag")).filter(|t| t.starts_with('"')).unwrap_or_else(|| header("last-modified"));
            return Ok(Answer { url: at, from, total, partial: code == 206, tag, cancel: self.cancel.clone(), body: got.into_body().into_reader() });
        }
        Err(refuse("This video goes round in circles from one address to another.".into()))
    }

    /// A small file, or a part of one, in memory; also the address it came from in the end.
    pub(crate) fn whole(&self, url: &str, range: Option<(u64, u64)>, max: usize) -> Result<(String, Vec<u8>), Oops> {
        let mut a = self.open(url, range, "")?;
        let mut out = Vec::new();
        if let Some((from, n)) = range {
            // Without parts, the whole comes and what is before is thrown away.
            let mut skip = from - a.from;
            while skip > 0 && a.read(&mut out, skip.min(1 << 16) as usize)? {
                skip -= out.len() as u64;
                out.clear();
            }
            let n = (n as usize).min(max + 1);
            a.read(&mut out, n)?;
            if skip > 0 || out.len() < n {
                return Err(Oops::new("NETWORK the connection was cut".into()));
            }
        } else {
            let total = a.total;
            a.read(&mut out, max + 1)?;
            if total.is_some_and(|t| (out.len() as u64) < t.min(max as u64 + 1)) {
                return Err(Oops::new("NETWORK the connection was cut".into()));
            }
        }
        if out.len() > max {
            return Err(Oops { text: "That server sent something far too large.".into(), again: false, after: None });
        }
        Ok((a.url, out))
    }
}

impl Answer {
    /// Until `out` is that long, or the end; whether it got there.
    fn read(&mut self, out: &mut Vec<u8>, upto: usize) -> Result<bool, Oops> {
        let mut b = vec![0; 1 << 16];
        while out.len() < upto {
            if self.cancel.is_cancelled() {
                return Err(Oops { text: "CANCELLED".into(), again: false, after: None });
            }
            let room = b.len().min(upto - out.len());
            match self.body.read(&mut b[..room]) {
                Ok(0) => return Ok(false),
                Ok(n) => out.extend(&b[..n]),
                Err(e) => return Err(Oops::new(format!("NETWORK {e}"))),
            }
        }
        Ok(true)
    }

    pub(crate) fn start(&mut self, n: usize) -> Result<Vec<u8>, Oops> {
        let mut out = Vec::new();
        self.read(&mut out, n)?;
        Ok(out)
    }

    pub(crate) fn rest(&mut self, out: &mut Vec<u8>, max: usize) -> Result<(), Oops> {
        self.read(out, max + 1)?;
        let cut = self.total.is_some_and(|t| (out.len() as u64) < t.min(max as u64));
        if out.len() > max || cut {
            return Err(Oops::new(if cut { "NETWORK the connection was cut" } else { "The list of this video is too long." }.into()));
        }
        Ok(())
    }
}

/// Keeps an eye on how often the window is told.
pub fn seldom(tell: impl Fn(Step) + Send + 'static) -> Box<dyn Fn(Step) + Send> {
    let last = Cell::new(None::<Instant>);
    Box::new(move |s| {
        if matches!(s, Step::Progress(..)) {
            if last.get().is_some_and(|t| t.elapsed() < Duration::from_millis(200)) {
                return;
            }
            last.set(Some(Instant::now()));
        }
        tell(s);
    })
}

#[cfg(test)]
#[path = "save_tests.rs"]
mod tests;
