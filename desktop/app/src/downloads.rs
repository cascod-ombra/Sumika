//! The queue of what is being saved to read or watch without network, and what is saved. The library
//! remembers it; the work itself is in `save`, on threads that exist only while there is some.

use crate::app::{App, post, with};
use crate::db::{Chapter, Download, Kept};
use crate::host::{Cancel, ExtFile, friendly};
use crate::save::{self, Job, Own, Step, Stop, Stuck};
use crate::{Backend, DownRow, sitecheck};
use serde_json::{Value, json};
use slint::{ComponentHandle, Model, ModelRc, VecModel};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::rc::Rc;
use windows::Win32::Foundation::HWND;
use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED, CoCreateInstance, CoInitializeEx, CoTaskMemFree, CoUninitialize};
use windows::Win32::UI::Shell::{FOS_FORCEFILESYSTEM, FOS_NOCHANGEDIR, FOS_PATHMUSTEXIST, FOS_PICKFOLDERS, FileOpenDialog, IFileOpenDialog, SIGDN_FILESYSPATH};
use windows::core::HSTRING;

/// Whatever the setting, one source works on two at most: each makes one request at a time.
const SAME_SOURCE: usize = 2;
const HEIGHTS: [Option<u32>; 5] = [None, Some(1080), Some(720), Some(480), Some(360)];

// States of a row, as the interface knows them.
const NONE: i32 = 0;
const WAITING: i32 = 1;
const SAVING: i32 = 2;
const SAVED: i32 = 3;
const FAILED: i32 = 4;

struct Running {
    cancel: Cancel,
    source: String,
    manga: i64,
    anime: bool,
    done: i64,
    total: i64,
    bytes: i64,
}

#[derive(Default)]
pub struct Downloads {
    running: HashMap<i64, Running>,
    /// While restore holds the library, the rows stay waiting or leaving for the next start.
    pending: Option<Vec<Box<dyn FnOnce(&mut App)>>>,
    paused: bool,
    /// Why the queue stopped by itself.
    trouble: String,
    /// Being deleted: not to be started, nor deleted twice.
    leaving: HashSet<i64>,
    /// What the question on screen is about, and whether it is what was saved or what was not.
    asked: (Vec<i64>, bool),
    picking: bool,
    rows: Rc<VecModel<DownRow>>,
}

fn size(bytes: i64) -> String {
    let mb = bytes as f64 / 1_048_576.0;
    if mb >= 1024.0 { format!("{:.1} GB", mb / 1024.0) } else if mb >= 10.0 || mb == 0.0 { format!("{mb:.0} MB") } else { format!("{mb:.1} MB") }
}

fn count(n: usize, anime: bool) -> String {
    format!("{n} {}{}", if anime { "episode" } else { "chapter" }, if n == 1 { "" } else { "s" })
}

fn progress(anime: bool, done: i64, total: i64, bytes: i64) -> String {
    match (anime, total) {
        (_, 0) if bytes == 0 => "Starting".into(),
        (_, 0) => size(bytes),
        (true, _) => format!("{}% · {}", (done * 100 / total).min(99), size(bytes)),
        (false, _) => format!("{done} of {total} pages · {}", size(bytes)),
    }
}

fn named(name: &str, anime: bool) -> &str {
    if name.trim().is_empty() { if anime { "Episode" } else { "Chapter" } } else { name.trim() }
}

/// What was found of something saved.
pub enum Found {
    Pages(Vec<PathBuf>),
    Video(Box<Own>),
    /// Already said to the person.
    Missing,
}

fn missing(d: &Download) -> String {
    if Path::new(&d.dir).is_dir() {
        format!("Some saved files of {} are missing or damaged. Delete it and download it again.", named(&d.name, d.anime))
    } else {
        format!("The folder {} cannot be reached: connect its disk to open what is saved there.", d.dir)
    }
}

/// What the menu of a series can ask for.
#[derive(Clone, Copy, PartialEq)]
enum Which {
    Next(usize),
    Unread,
    All,
}

/// The chapters to add, in the order they are read. `all` goes from the newest to the oldest. Other
/// versions of a chapter already taken (same name, other group) are left out.
fn wanted(all: &[Chapter], next: Option<&Chapter>, taken: &HashSet<i64>, which: Which) -> Vec<i64> {
    // Which groups each name is already taken from.
    let mut chosen: HashMap<&str, Vec<&str>> = HashMap::new();
    all.iter().filter(|c| taken.contains(&c.id)).for_each(|c| chosen.entry(&c.name).or_default().push(&c.scanlator));
    let mut out = Vec::new();
    let mut added = HashSet::new();
    let start = match which {
        Which::Next(_) => match next.and_then(|n| all.iter().rev().position(|c| c.id == n.id)) {
            Some(i) => i,
            None => return out,
        },
        _ => 0,
    };
    let group = next.map(|n| n.scanlator.as_str());
    // The version of the group being followed, if there is one.
    let mut followed: HashMap<&str, &Chapter> = HashMap::new();
    for c in all.iter().filter(|c| Some(c.scanlator.as_str()) == group) {
        followed.entry(&c.name).or_insert(c);
    }
    for c in all.iter().rev().skip(start) {
        if matches!(which, Which::Next(n) if out.len() >= n) {
            break;
        }
        let c = followed.get(c.name.as_str()).filter(|o| o.scanlator != c.scanlator).copied().unwrap_or(c);
        let other = !c.name.is_empty() && chosen.get(c.name.as_str()).is_some_and(|g| g.iter().any(|g| *g != c.scanlator));
        if other || (c.read && which != Which::All) || taken.contains(&c.id) || !added.insert(c.id) {
            continue;
        }
        chosen.entry(&c.name).or_default().push(&c.scanlator);
        out.push(c.id);
    }
    out
}

impl App {
    fn d(&self) -> Backend<'_> {
        self.ui.global::<Backend>()
    }

    pub fn begin_downloads(&mut self) {
        let b = self.d();
        b.set_downloads(ModelRc::from(self.downs.rows.clone()));
        b.on_download(|c| with(move |a| a.press_download(c as i64)));
        b.on_download_many(|i| {
            with(move |a| match i {
                0 => a.download_many(Which::Next(1)),
                1 => a.download_many(Which::Next(5)),
                2 => a.download_many(Which::Unread),
                3 => a.download_many(Which::All),
                _ => {
                    if let Some(id) = a.open_id() {
                        a.ask_delete(id);
                    }
                }
            })
        });
        b.on_download_cancel(|c| with(move |a| a.remove_downloads(vec![c as i64])));
        b.on_download_cancel_all(|| {
            with(|a| {
                let left: Vec<i64> = a.db.downloads().unwrap_or_default().iter().filter(|d| matches!(d.kept, Kept::Waiting | Kept::Failed)).map(|d| d.chapter).collect();
                a.ask("Cancel all downloads?", "What is waiting, half saved or failed goes away. What is already saved stays.", "Cancel all", (left, false));
            })
        });
        b.on_download_retry(|c| with(move |a| a.retry_downloads(|d| d.chapter == c as i64)));
        b.on_download_retry_all(|| with(|a| a.retry_downloads(|_| true)));
        b.on_download_pause(|| {
            with(|a| {
                let on = !a.downs.paused;
                a.pause_downloads(on, "");
                let _ = a.db.set("downloads-paused", if on { "1" } else { "0" });
            })
        });
        b.on_download_delete(|m| with(move |a| a.ask_delete(m as i64)));
        b.on_question_yes(|| {
            with(|a| {
                a.d().set_question("".into());
                let (list, saved) = std::mem::take(&mut a.downs.asked);
                // Some may have finished while the question was there.
                let now = a.db.downloads_in(&list).unwrap_or_default();
                a.remove_downloads(now.iter().filter(|d| (d.kept == Kept::Done) == saved).map(|d| d.chapter).collect());
            })
        });
        b.on_pick_downloads_folder(|| with(|a| a.pick_folder()));
        b.on_reset_downloads_folder(|| {
            with(|a| {
                let _ = a.db.set("downloads-folder", "");
                a.show_download_settings();
            })
        });
        b.on_pick_downloads_together(|i| {
            with(move |a| {
                let _ = a.db.set("downloads-together", &(i + 1).to_string());
                a.show_download_settings();
                a.pump_downloads();
            })
        });
        b.on_pick_downloads_quality(|i| {
            with(move |a| {
                let _ = a.db.set("downloads-quality", &i.to_string());
                a.show_download_settings();
            })
        });
        b.on_pick_downloads_after(|on| {
            with(move |a| {
                let _ = a.db.set("downloads-delete-read", if on { "1" } else { "0" });
                a.show_download_settings();
            })
        });
        self.downs.paused = self.db.get("downloads-paused").as_deref() == Some("1");
        self.show_download_settings();
        // Being deleted when the app ended.
        let left = self.db.downloads().unwrap_or_default().iter().filter(|d| d.kept == Kept::Leaving).map(|d| d.chapter).collect();
        self.remove_downloads(left);
    }

    /// Stops the work, which goes on from there the next time.
    pub fn end_downloads(&mut self) {
        self.downs.paused = true;
        self.downs.running.values().for_each(|r| r.cancel.cancel());
    }

    fn number(&self, k: &str, otherwise: i64) -> i64 {
        self.db.get(k).and_then(|v| v.parse().ok()).unwrap_or(otherwise)
    }

    /// Where new downloads go, and whether it is the usual place.
    fn downloads_folder(&self) -> (PathBuf, bool) {
        match self.db.get("downloads-folder").filter(|f| !f.is_empty()) {
            Some(f) => (PathBuf::from(f), false),
            None => (self.paths.dir("downloads"), true),
        }
    }

    fn quality(&self) -> usize {
        self.number("downloads-quality", 0).clamp(0, HEIGHTS.len() as i64 - 1) as usize
    }

    fn show_download_settings(&self) {
        let (folder, usual) = self.downloads_folder();
        let b = self.d();
        b.set_downloads_folder(folder.to_string_lossy().as_ref().into());
        b.set_downloads_usual(usual);
        b.set_downloads_together(self.number("downloads-together", 2).clamp(1, 3) as i32 - 1);
        b.set_downloads_quality(self.quality() as i32);
        b.set_downloads_after(self.number("downloads-delete-read", 0) == 1);
    }

    // The queue

    pub fn hold_downloads(&mut self) {
        self.downs.pending = Some(Vec::new());
    }

    fn write_download(&mut self, write: impl FnOnce(&mut App) + 'static) {
        match &mut self.downs.pending {
            Some(pending) => pending.push(Box::new(write)),
            None => write(self),
        }
    }

    pub fn release_downloads(&mut self) {
        // Start nothing until all the results are in, including any reason to pause.
        if let Some(pending) = &mut self.downs.pending {
            for write in std::mem::take(pending) {
                write(self);
            }
            self.downs.pending = None;
            self.pump_downloads();
        }
    }

    /// Starts what can be started. With nothing to do it leaves nothing behind.
    pub fn pump_downloads(&mut self) {
        if self.downs.pending.is_some() {
            return;
        }
        let together = self.number("downloads-together", 2).clamp(1, 3) as usize;
        if self.downs.paused || self.downs.running.len() >= together {
            return self.show_downloads();
        }
        for (id, source) in self.db.waiting_downloads().unwrap_or_default() {
            if self.downs.running.len() >= together {
                break;
            }
            let same = self.downs.running.values().filter(|r| r.source == source).count();
            if same >= SAME_SOURCE || self.downs.running.contains_key(&id) || self.downs.leaving.contains(&id) {
                continue;
            }
            let Ok(Some(mut d)) = self.db.download(id) else { continue };
            let Ok(Some(c)) = self.db.chapter(id) else { continue };
            match self.ext_of(&d.source).or_else(pretend) {
                Some(ext) => self.start_download(d, c, ext),
                None => {
                    (d.kept, d.error) = (Kept::Failed, friendly("NO_SOURCE"));
                    let r = self.db.save_download(&d);
                    if self.check(r).is_none() {
                        break;
                    }
                }
            }
        }
        self.show_downloads();
        self.show_series_downloads();
    }

    fn start_download(&mut self, d: Download, c: Chapter, ext: ExtFile) {
        let (cancel, id) = (Cancel::default(), d.chapter);
        let (root, standard) = self.downloads_folder();
        let Some(taken) = self.check(self.db.download_dirs(Some(id))) else { return };
        self.downs.running.insert(id, Running { cancel: cancel.clone(), source: d.source.clone(), manga: d.manga, anime: d.anime, done: 0, total: 0, bytes: 0 });
        let asker = (self.host.clone(), ext, d.source, cancel.clone());
        let painter = asker.clone();
        let job = Job {
            chapter: c,
            anime: d.anime,
            title: d.title,
            dir: d.dir,
            taken,
            info: d.info,
            root,
            standard,
            height: HEIGHTS[self.quality()],
            cancel,
            ask: Box::new(move |cmd, what| {
                #[cfg(feature = "testkit")]
                if let Some(r) = crate::testkit::pretend(cmd, &what, None) {
                    return r;
                }
                let (host, ext, source, cancel) = &asker;
                host.ask(ext, source, cmd, what, cancel)
            }),
            image: Box::new(move |what, to| {
                #[cfg(feature = "testkit")]
                if let Some(r) = crate::testkit::pretend("image", &what, Some(to)) {
                    return r.map(|_| ());
                }
                let (host, ext, source, cancel) = &painter;
                host.download(ext, source, "image", what, to, cancel).map(|_| ())
            }),
            tell: save::seldom(move |s| post(move |a| a.download_step(id, s))),
        };
        std::thread::spawn(move || {
            // A surprise in one of them must not leave it "saving" for good.
            let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| job.run()));
            let r = r.unwrap_or_else(|_| Err(Stop::Failed("Something went wrong while saving this.".into())));
            post(move |a| a.download_done(id, r));
        });
    }

    fn download_step(&mut self, id: i64, s: Step) {
        match s {
            Step::Folder(dir, known) => self.write_download(move |a| {
                if let Ok(Some(mut d)) = a.db.download(id) {
                    d.dir = dir;
                    if a.check(a.db.save_download(&d)).is_some() {
                        let _ = known.send(());
                    }
                }
            }),
            Step::Progress(done, total, bytes) => {
                let Some(r) = self.downs.running.get_mut(&id) else { return };
                (r.done, r.total, r.bytes) = (done, total, bytes);
                let (text, part) = (progress(r.anime, done, total, bytes), if total > 0 { done as f32 / total as f32 } else { 0.0 });
                let manga = r.manga;
                let rows = &self.downs.rows;
                if let Some(i) = rows.iter().position(|w| w.kind == 1 && w.id == id as i32) {
                    let mut w = rows.row_data(i).unwrap_or_default();
                    (w.note, w.part, w.state) = (text.into(), part, SAVING);
                    rows.set_row_data(i, w);
                }
                if self.open_id() == Some(manga) {
                    self.mark_chapter(id, SAVING, part);
                }
            }
        }
    }

    fn download_done(&mut self, id: i64, r: Result<(Value, i64), Stop>) {
        self.write_download(move |a| a.finish_download(id, r));
    }

    fn finish_download(&mut self, id: i64, r: Result<(Value, i64), Stop>) {
        let ran = self.downs.running.remove(&id);
        let Ok(Some(mut d)) = self.db.download(id) else { return self.pump_downloads() };
        if let Some(r) = ran {
            (d.done, d.total, d.bytes) = (r.done, r.total, r.bytes);
        }
        if self.downs.leaving.contains(&id) {
            self.erase(d);
            return self.pump_downloads();
        }
        match r {
            Ok((info, bytes)) => {
                let lost = info["lost"].as_str().unwrap_or_default();
                if !lost.is_empty() {
                    self.toast(&format!("{} was saved without {lost}: the site did not send it.", named(&d.name, d.anime)));
                }
                (d.kept, d.bytes, d.error, d.info) = (Kept::Done, bytes, String::new(), info);
            }
            // Paused, or the app is closing: it goes on from here.
            Err(Stop::Cancelled) => {}
            Err(Stop::Trouble(e)) => {
                if !self.downs.paused {
                    self.toast(&e);
                    self.pause_downloads(true, &e);
                }
            }
            Err(Stop::Failed(e) | Stop::Expired(e)) => {
                if sitecheck::is_check(&e) {
                    // The others of this source would only knock at the same door.
                    let mut others = self.db.downloads().unwrap_or_default();
                    others.retain(|o| o.kept == Kept::Waiting && o.source == d.source && o.chapter != id && !self.downs.running.contains_key(&o.chapter));
                    others.iter_mut().for_each(|o| (o.kept, o.error) = (Kept::Failed, e.clone()));
                    let _ = self.db.save_downloads(&others);
                }
                (d.kept, d.error) = (Kept::Failed, e);
            }
        }
        let r = self.db.save_download(&d);
        if self.check(r).is_none() {
            // It would start again and again without this being written.
            self.downs.paused = true;
        } else if d.kept == Kept::Done {
            let dir = PathBuf::from(&d.dir);
            self.cpu.run(move || save::settled(&dir));
        }
        self.pump_downloads();
        if d.kept == Kept::Done && self.open_id() == Some(d.manga) && !self.d().get_chapters().iter().any(|c| c.id as i64 == id) {
            // The source took it away meanwhile: it is listed only now that it is saved.
            return self.show_series();
        }
        self.show_series_downloads();
    }

    fn pause_downloads(&mut self, on: bool, why: &str) {
        self.downs.paused = on;
        self.downs.trouble = why.into();
        if on {
            self.downs.running.values().for_each(|r| r.cancel.cancel());
        }
        self.pump_downloads();
    }

    fn add_downloads(&mut self, list: &[i64]) -> bool {
        let list: Vec<i64> = list.iter().copied().filter(|c| !self.downs.leaving.contains(c)).collect();
        let r = self.db.add_downloads(&list);
        let ok = self.check(r).is_some();
        self.pump_downloads();
        self.show_series_downloads();
        ok
    }

    /// The button of a row: what it does depends on what it shows.
    fn press_download(&mut self, chapter: i64) {
        if self.downs.leaving.contains(&chapter) {
            return self.toast("Its files are still being deleted. Try again in a moment.");
        }
        match self.db.download(chapter).ok().flatten() {
            None => {
                if self.add_downloads(&[chapter]) && self.downs.paused {
                    self.toast("Added. Downloads are paused: resume them from the Downloads page.");
                }
            }
            Some(d) if d.kept == Kept::Waiting => self.remove_downloads(vec![chapter]),
            Some(d) if d.kept == Kept::Failed => self.retry_downloads(move |o| o.chapter == d.chapter),
            Some(d) => {
                let body = format!("{} · {}. It can be downloaded again as long as the source has it.", named(&d.name, d.anime), size(d.bytes));
                self.ask(if d.anime { "Delete this episode?" } else { "Delete this chapter?" }, &body, "Delete", (vec![chapter], true));
            }
        }
    }

    fn download_many(&mut self, which: Which) {
        let Some(id) = self.open_id() else { return };
        let (Ok(Some(m)), Ok(all), Ok(have)) = (self.db.manga(id), self.db.chapters(id), self.db.downloads_of(id)) else { return };
        let next = self.db.next_to_read(id).ok().flatten();
        let taken = have.iter().map(|d| d.chapter).collect();
        let list = wanted(&all, next.as_ref(), &taken, which);
        if list.is_empty() {
            return self.toast(if m.anime { "No other episodes to download" } else { "No other chapters to download" });
        }
        if self.add_downloads(&list) {
            let paused = if self.downs.paused { ". Downloads are paused" } else { "" };
            self.toast(&format!("{} added to downloads{paused}", count(list.len(), m.anime)));
        }
    }

    fn retry_downloads(&mut self, which: impl Fn(&Download) -> bool) {
        let mut again = self.db.downloads().unwrap_or_default();
        again.retain(|d| d.kept == Kept::Failed && which(d));
        again.iter_mut().for_each(|d| (d.kept, d.error) = (Kept::Waiting, String::new()));
        let r = self.db.save_downloads(&again);
        self.check(r);
        self.pump_downloads();
        self.show_series_downloads();
    }

    /// After a site's check: what it stopped goes on.
    pub fn retry_checked_downloads(&mut self) {
        self.write_download(|a| a.retry_downloads(|d| sitecheck::is_check(&d.error)));
    }

    // Deleting

    fn ask(&mut self, title: &str, body: &str, action: &str, list: (Vec<i64>, bool)) {
        if list.0.is_empty() {
            return self.toast("Nothing to delete");
        }
        self.downs.asked = list;
        let b = self.d();
        b.set_question_body(body.into());
        b.set_question_action(action.into());
        b.set_question(title.into());
    }

    fn ask_delete(&mut self, manga: i64) {
        let all = self.db.downloads_of(manga).unwrap_or_default();
        let list: Vec<&Download> = all.iter().filter(|d| d.kept == Kept::Done).collect();
        let Some(first) = list.first() else { return self.toast("Nothing is saved of this series") };
        let body = format!("{} · {} · {}", first.title, count(list.len(), first.anime), size(list.iter().map(|d| d.bytes).sum()));
        self.ask("Delete what is saved?", &body, "Delete", (list.iter().map(|d| d.chapter).collect(), true));
    }

    pub fn remove_downloads(&mut self, list: Vec<i64>) {
        let mut all = self.db.downloads_in(&list).unwrap_or_default();
        all.retain(|d| !self.downs.leaving.contains(&d.chapter));
        // The TV is reading that file.
        if let Some(playing) = self.saved_playing().filter(|c| all.iter().any(|d| d.chapter == *c)) {
            all.retain(|d| d.chapter != playing);
            self.toast("The episode playing on the TV was kept. Stop it first, then delete it.");
        }
        if all.iter().any(|d| !d.dir.is_empty()) {
            // Older versions could give two rows the same folder. Leave its files alone.
            let Some(dirs) = self.check(self.db.download_dirs(None)) else { return };
            let mut seen = HashSet::new();
            let shared: HashSet<_> = dirs.iter().map(|d| d.to_lowercase()).filter(|d| !seen.insert(d.clone())).collect();
            for d in &mut all {
                if shared.contains(&d.dir.to_lowercase()) {
                    d.dir.clear();
                }
            }
        }
        let (files, none): (Vec<_>, Vec<_>) = all.into_iter().partition(|d| !d.dir.is_empty() || self.downs.running.contains_key(&d.chapter));
        // First in the library: if the app ends before the files are gone, the next start goes on.
        let mut going = files.clone();
        going.iter_mut().for_each(|d| d.kept = Kept::Leaving);
        let r = self.db.remove_downloads(&none.iter().map(|d| d.chapter).collect::<Vec<_>>()).and_then(|_| self.db.save_downloads(&going));
        if self.check(r).is_some() {
            for d in going {
                self.downs.leaving.insert(d.chapter);
                match self.downs.running.get(&d.chapter) {
                    Some(r) => r.cancel.cancel(),
                    None => self.erase(d),
                }
            }
        }
        self.pump_downloads();
        self.show_series_downloads();
    }

    fn erase(&self, d: Download) {
        self.cpu.run(move || {
            let r = if d.dir.is_empty() { Ok(()) } else { save::remove(Path::new(&d.dir), &d.info) };
            post(move |a| a.write_download(move |a| a.erased(d, r)));
        });
    }

    fn erased(&mut self, mut d: Download, r: Result<(), Stuck>) {
        self.downs.leaving.remove(&d.chapter);
        let whole = d.info["pages"].is_array() || d.info["video"].is_string();
        let r = match r {
            Ok(()) => self.db.remove_downloads(&[d.chapter]),
            Err(Stuck::Away(e)) => {
                self.toast(&e);
                (d.kept, d.error) = if whole { (Kept::Done, String::new()) } else { (Kept::Failed, e) };
                self.db.save_download(&d)
            }
            Err(Stuck::Files(e, left)) => {
                self.toast(&e);
                (d.kept, d.error, d.info) = (Kept::Failed, e, json!({ "left": left }));
                self.db.save_download(&d)
            }
        };
        self.check(r);
        // Once, after the last one: those being deleted are not shown anyway.
        if self.downs.leaving.is_empty() {
            self.show_downloads();
            // Chapters the source no longer has were shown only because they were saved.
            self.show_series();
        }
    }

    /// Left behind after being read or seen to the end.
    pub fn after_saved(&mut self, manga: i64, chapter: i64, incognito: Option<u64>) {
        // A private completion never deletes a download, even after the session ends.
        if incognito.is_some() || !self.db.read_for_real(chapter) {
            return;
        }
        if self.number("downloads-delete-read", 0) == 1 && self.db.download(chapter).ok().flatten().is_some_and(|d| d.manga == manga && d.kept == Kept::Done) {
            self.remove_downloads(vec![chapter]);
        }
    }

    // What the reader and the player open

    /// Looks for the files of a chapter saved here, then goes on with them. Not on the thread of the
    /// window: they may be on a slow disk, or on one that is not there.
    /// `wanted` says if they are still of use when found.
    pub fn find_saved(&mut self, d: Download, wanted: impl FnOnce(&App) -> bool + Send + 'static, go: impl FnOnce(&mut App, Found) + Send + 'static) {
        self.net.run(move || {
            #[cfg(feature = "testkit")]
            std::thread::sleep(std::time::Duration::from_millis(save::pretend::SLOW.load(std::sync::atomic::Ordering::Relaxed)));
            let files = if d.anime { save::own_video(&d).map(|v| Found::Video(Box::new(v))) } else { save::own_pages(&d).map(Found::Pages) };
            let files = files.ok_or_else(|| missing(&d));
            post(move |a| {
                if !wanted(a) {
                    return;
                }
                let files = files.unwrap_or_else(|e| {
                    a.toast(&e);
                    Found::Missing
                });
                go(a, files);
            });
        });
    }

    pub fn saved(&self, chapter: i64) -> Option<Download> {
        self.db.download(chapter).ok().flatten().filter(|d| d.kept == Kept::Done && !self.downs.leaving.contains(&chapter))
    }

    // On screen

    pub fn open_id(&self) -> Option<i64> {
        self.d().get_series_open().then(|| self.series_id()).flatten()
    }

    /// State and part done of the chapters of a series.
    pub fn download_marks(&self, manga: i64) -> HashMap<i64, (i32, f32)> {
        let of = |d: &Download| match (self.downs.running.get(&d.chapter), d.kept) {
            (_, Kept::Leaving) => (NONE, 0.0),
            (Some(r), _) => (SAVING, if r.total > 0 { r.done as f32 / r.total as f32 } else { 0.0 }),
            (None, Kept::Waiting) => (WAITING, 0.0),
            (None, Kept::Done) => (SAVED, 1.0),
            (None, Kept::Failed) => (FAILED, 0.0),
        };
        self.db.downloads_of(manga).unwrap_or_default().iter().map(|d| (d.chapter, of(d))).collect()
    }

    fn show_series_downloads(&mut self) {
        let Some(id) = self.open_id() else { return };
        let marks = self.download_marks(id);
        self.d().set_series_saved(marks.values().filter(|m| m.0 == SAVED).count() as i32);
        let rows = self.d().get_chapters();
        for (i, mut c) in rows.iter().enumerate() {
            let mark = marks.get(&(c.id as i64)).copied().unwrap_or_default();
            if (c.down, c.part) != mark {
                (c.down, c.part) = mark;
                rows.set_row_data(i, c);
            }
        }
    }

    fn mark_chapter(&self, id: i64, state: i32, part: f32) {
        let rows = self.d().get_chapters();
        if let Some(i) = rows.iter().position(|c| c.id == id as i32) {
            let mut c = rows.row_data(i).unwrap_or_default();
            if (c.down, c.part) != (state, part) {
                (c.down, c.part) = (state, part);
                rows.set_row_data(i, c);
            }
        }
    }

    /// The page of downloads; nothing is prepared while it is not the one open.
    pub fn show_downloads(&mut self) {
        let b = self.d();
        b.set_downloads_paused(self.downs.paused);
        b.set_downloads_trouble(self.downs.trouble.as_str().into());
        if b.get_tab() != 4 {
            self.downs.rows.set_vec(Vec::new());
            return;
        }
        let all: Vec<Download> = self.db.downloads().unwrap_or_default().into_iter().filter(|d| !self.downs.leaving.contains(&d.chapter)).collect();
        let used: i64 = all.iter().filter(|d| d.kept == Kept::Done).map(|d| d.bytes).sum();
        let head = |t: String| DownRow { title: t.into(), ..Default::default() };
        let mut rows = Vec::new();
        let running = &self.downs.running;
        let queue = |failed: bool| {
            all.iter().filter(move |d| d.kept == if failed { Kept::Failed } else { Kept::Waiting }).map(move |d| {
                let r = running.get(&d.chapter);
                DownRow {
                    kind: 1,
                    id: d.chapter as i32,
                    series: d.manga as i32,
                    title: d.title.as_str().into(),
                    info: named(&d.name, d.anime).into(),
                    note: match r {
                        Some(r) => progress(d.anime, r.done, r.total, r.bytes),
                        None if failed => d.error.clone(),
                        None => "Waiting".into(),
                    }
                    .into(),
                    state: if failed { FAILED } else if r.is_some() { SAVING } else { WAITING },
                    part: r.filter(|r| r.total > 0).map_or(0.0, |r| r.done as f32 / r.total as f32),
                }
            })
        };
        let (mut saving, failed): (Vec<_>, Vec<_>) = (queue(false).collect(), queue(true).collect());
        saving.sort_by_key(|r| r.state != SAVING);
        b.set_downloads_waiting(saving.len() as i32);
        b.set_downloads_failed(failed.len() as i32);
        for (title, list) in [("In the queue", saving), ("Not saved", failed)] {
            if !list.is_empty() {
                rows.push(head(format!("{title} · {}", list.len())));
                rows.extend(list);
            }
        }
        let mut series: HashMap<i64, (i64, &Download, usize, i64)> = HashMap::new();
        for d in all.iter().filter(|d| d.kept == Kept::Done) {
            let s = &mut series.entry(d.manga).or_insert((d.manga, d, 0, 0));
            (s.2, s.3) = (s.2 + 1, s.3 + d.bytes);
        }
        let mut series: Vec<_> = series.into_values().collect();
        series.sort_by_cached_key(|s| (s.1.title.to_lowercase(), s.0));
        if !series.is_empty() {
            rows.push(head("Saved on this PC".into()));
        }
        rows.extend(series.iter().map(|(id, d, n, bytes)| DownRow {
            kind: 2,
            series: *id as i32,
            title: d.title.as_str().into(),
            info: format!("{} · {}", count(*n, d.anime), size(*bytes)).into(),
            state: SAVED,
            ..Default::default()
        }));
        // In place where possible: the list stays where it was scrolled.
        let old = &self.downs.rows;
        if old.row_count() == rows.len() {
            for (i, r) in rows.into_iter().enumerate() {
                if old.row_data(i).as_ref() != Some(&r) {
                    old.set_row_data(i, r);
                }
            }
        } else {
            old.set_vec(rows);
        }
        let (folder, _) = self.downloads_folder();
        self.cpu.run(move || {
            // The usual folder is there only after the first download.
            let free = folder.ancestors().find(|d| d.is_dir()).and_then(save::free);
            post(move |a| {
                let left = free.map_or_else(|| "the folder for downloads cannot be reached".into(), |f| format!("{} free on the disk", size(f.min(i64::MAX as u64) as i64)));
                a.d().set_downloads_space(format!("{} used · {left}", size(used)).into());
            });
        });
    }

    // The folder

    fn pick_folder(&mut self) {
        if std::mem::replace(&mut self.downs.picking, true) {
            return;
        }
        let parent = self.window_id().unwrap_or(0);
        let now = self.downloads_folder().0;
        let data = self.paths.data.clone();
        // Its own thread: the window keeps drawing under the dialog.
        std::thread::spawn(move || {
            let got = choose_folder(parent, "Folder for downloads").map(|f| f.map(|f| usable(&f, &data).map(|_| f)));
            post(move |a| {
                a.downs.picking = false;
                match got {
                    Ok(Some(Ok(f))) if f != now => a.set_folder(&f),
                    Ok(Some(Err(e))) | Err(e) => a.toast(&e),
                    _ => {}
                }
            });
        });
    }

    pub fn set_folder(&mut self, f: &Path) {
        // A name that is not text could not be written in the library.
        let Some(name) = f.to_str() else { return self.toast("The name of this folder cannot be used.") };
        let r = self.db.set("downloads-folder", name);
        if self.check(r).is_some() {
            self.toast("New downloads go there. What is already saved stays where it is.");
        }
        self.show_download_settings();
        self.show_downloads();
    }
}

#[cfg(feature = "testkit")]
pub fn pretend() -> Option<ExtFile> {
    std::env::var_os("SUMIKA_FAKE").map(|_| ExtFile::default())
}
#[cfg(not(feature = "testkit"))]
pub fn pretend() -> Option<ExtFile> {
    None
}

/// Whether files can really be made there, and nothing else of the app would delete them. `data` is
/// where the app keeps its own.
pub fn usable(dir: &Path, data: &Path) -> Result<(), String> {
    if let (Ok(dir), Ok(data)) = (dir.canonicalize(), data.canonicalize())
        && dir.starts_with(&data)
        && !dir.starts_with(data.join("downloads"))
    {
        return Err("Sumika keeps its own files in this folder, and deletes them when they are old. Choose another one.".into());
    }
    if save::name_room(dir).is_none() {
        return Err("The path of this folder is too long. Choose one closer to the start of the disk.".into());
    }
    let probe = dir.join(format!("sumika-{}.tmp", std::process::id()));
    std::fs::File::options().write(true).create_new(true).open(&probe).map_err(|e| format!("Sumika cannot write in {}: {e}", dir.display()))?;
    let _ = std::fs::remove_file(probe);
    Ok(())
}

/// The dialog of Windows. Nothing when it is closed without choosing.
pub(crate) fn choose_folder(parent: isize, title: &str) -> Result<Option<PathBuf>, String> {
    let err = |e: windows::core::Error| format!("The dialog to choose a folder did not open. {}", e.message());
    // SAFETY: COM is started and ended on this thread, and everything made of it goes in between.
    unsafe {
        CoInitializeEx(None, COINIT_APARTMENTTHREADED).ok().map_err(err)?;
        let r = (|| {
            let d: IFileOpenDialog = CoCreateInstance(&FileOpenDialog, None, CLSCTX_INPROC_SERVER).map_err(err)?;
            d.SetOptions(FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM | FOS_PATHMUSTEXIST | FOS_NOCHANGEDIR).map_err(err)?;
            d.SetTitle(&HSTRING::from(title)).map_err(err)?;
            if d.Show(Some(HWND(parent as *mut _))).is_err() {
                return Ok(None);
            }
            let name = d.GetResult().and_then(|i| i.GetDisplayName(SIGDN_FILESYSPATH)).map_err(err)?;
            let path = name.to_string().ok().map(PathBuf::from);
            CoTaskMemFree(Some(name.0 as *const _));
            Ok(path)
        })();
        CoUninitialize();
        r
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn chapter(id: i64, name: &str, group: &str, read: bool) -> Chapter {
        Chapter { id, name: name.into(), scanlator: group.into(), read, ..Default::default() }
    }

    fn headless() {
        use slint::platform::{Platform, WindowAdapter, software_renderer::MinimalSoftwareWindow};
        struct Headless;
        impl Platform for Headless {
            fn create_window_adapter(&self) -> Result<Rc<dyn WindowAdapter>, slint::PlatformError> {
                Ok(MinimalSoftwareWindow::new(Default::default()))
            }
        }
        slint::platform::set_platform(Box::new(Headless)).unwrap();
    }

    fn queued(root: &tempfile::TempDir) -> App {
        use crate::{AppWindow, db::Db, paths::Paths};
        let paths = Paths { data: root.path().into(), java: Default::default(), host_lib: Default::default(), video: Default::default(), notices: Default::default() };
        let file = paths.dir("library.db");
        let mut db = Db::open(&file).unwrap();
        db.raw().busy_timeout(std::time::Duration::ZERO).unwrap();
        let m = db.open_manga("s", false, &json!({"url": "/m"})).unwrap().id;
        db.update_manga(m, &json!({}), &[json!({"url": "/1"}), json!({"url": "/2"})]).unwrap();
        db.add_downloads(&[1, 2]).unwrap();
        App::new(AppWindow::new().unwrap(), paths.into(), db)
    }

    #[test]
    fn deleting_one_of_two_rows_sharing_a_folder_leaves_the_files() {
        headless();
        let root = tempfile::tempdir().unwrap();
        let mut a = queued(&root);
        let file = root.path().join("0001.png");
        std::fs::write(&file, "mine").unwrap();
        for mut d in a.db.downloads().unwrap() {
            d.dir = root.path().to_string_lossy().into_owned();
            if d.chapter == 2 {
                d.dir = d.dir.to_uppercase();
            }
            d.kept = Kept::Done;
            d.info = json!({"pages": ["0001.png"]});
            a.db.save_download(&d).unwrap();
        }
        a.remove_downloads(vec![1]);
        assert!(a.db.download(1).unwrap().is_none());
        assert_eq!(a.db.download(2).unwrap().unwrap().kept, Kept::Done);
        assert!(file.is_file());
    }

    #[test]
    fn download_writes_wait_for_restore() {
        headless();
        for end in ["COMMIT", "ROLLBACK", "close"] {
            let root = tempfile::tempdir().unwrap();
            let mut a = queued(&root);
            let file = a.paths.dir("library.db");
            let mut two = a.db.download(2).unwrap().unwrap();
            two.dir = root.path().join("Two").to_string_lossy().into_owned();
            a.db.save_download(&two).unwrap();
            let other = rusqlite::Connection::open(&file).unwrap();
            a.hold_downloads();
            other.execute_batch("BEGIN IMMEDIATE").unwrap();
            let dir = root.path().join("One").to_string_lossy().into_owned();
            let (known, wait) = std::sync::mpsc::channel();
            a.download_step(1, Step::Folder(dir.clone(), known));
            assert!(matches!(wait.try_recv(), Err(std::sync::mpsc::TryRecvError::Empty)));
            let result = if end == "ROLLBACK" { Err(Stop::Failed("No pages".into())) } else { Ok((json!({"pages": ["0001.png"]}), 100)) };
            a.download_done(2, result);
            a.pump_downloads();
            assert!(!a.downs.paused);
            assert!(a.db.download(1).unwrap().unwrap().dir.is_empty());
            assert_eq!(a.db.waiting_downloads().unwrap().len(), 2);
            if end == "close" {
                drop(a);
                drop(other);
                assert!(wait.recv().is_err());
                let db = crate::db::Db::open(&file).unwrap();
                assert_eq!(db.waiting_downloads().unwrap().len(), 2);
                continue;
            }
            other.execute_batch(end).unwrap();
            a.downs.paused = true;
            a.release_downloads();
            wait.try_recv().unwrap();
            assert_eq!(a.db.download(1).unwrap().unwrap().dir, dir);
            let saved = a.db.download(2).unwrap().unwrap();
            if end == "ROLLBACK" {
                assert_eq!((saved.kept, saved.error.as_str()), (Kept::Failed, "No pages"));
            } else {
                assert_eq!((saved.kept, saved.bytes, saved.dir), (Kept::Done, 100, two.dir));
            }
        }
    }

    #[test]
    fn what_the_menu_adds() {
        // Newest first: 5, 4 (two groups), 3, 2 (read), 1 (read).
        let all = [chapter(5, "5", "a", false), chapter(41, "4", "b", false), chapter(4, "4", "a", false), chapter(3, "3", "a", false), chapter(2, "2", "a", true), chapter(1, "1", "a", true)];
        let next = Some(&all[3]);
        let none = HashSet::new();
        assert_eq!(wanted(&all, next, &none, Which::Next(1)), [3]);
        assert_eq!(wanted(&all, next, &none, Which::Next(5)), [3, 4, 5]);
        assert_eq!(wanted(&all, next, &none, Which::Unread), [3, 4, 5]);
        assert_eq!(wanted(&all, next, &none, Which::All), [1, 2, 3, 4, 5]);
        // Already there, also as the version of another group.
        assert_eq!(wanted(&all, next, &HashSet::from([3, 41]), Which::Next(1)), [5]);
        assert_eq!(wanted(&all, next, &HashSet::from([1, 2, 3, 4, 5]), Which::All), Vec::<i64>::new());
        // Everything read: no next one.
        assert_eq!(wanted(&all, None, &none, Which::Next(5)), Vec::<i64>::new());
        assert_eq!(wanted(&[], None, &none, Which::All), Vec::<i64>::new());
        // Same name and same group are different chapters.
        let odd = [chapter(2, "Chapter", "", false), chapter(1, "Chapter", "", false)];
        assert_eq!(wanted(&odd, None, &none, Which::All), [1, 2]);
    }

    #[test]
    fn not_among_the_files_of_the_app() {
        let data = std::env::temp_dir().join(format!("sumika-usable-{}", std::process::id()));
        for d in ["pages/x", "downloads/mine", "../sumika-usable-other"] {
            std::fs::create_dir_all(data.join(d)).unwrap();
        }
        for bad in ["", "pages", "PAGES", "pages/x", "downloads/../pages"] {
            assert!(usable(&data.join(bad), &data).unwrap_err().contains("own files"), "{bad}");
        }
        for good in ["downloads", "downloads/mine", "../sumika-usable-other"] {
            assert_eq!(usable(&data.join(good), &data), Ok(()), "{good}");
        }
        std::fs::remove_dir_all(data.join("../sumika-usable-other")).unwrap();
        std::fs::remove_dir_all(&data).unwrap();
    }

    #[test]
    fn words() {
        assert_eq!((size(0), size(1_500_000), size(50 << 20), size(3 << 30)), ("0 MB".into(), "1.4 MB".into(), "50 MB".into(), "3.0 GB".into()));
        assert_eq!((count(1, false), count(2, true)), ("1 chapter".into(), "2 episodes".into()));
        assert_eq!(progress(true, 1000, 1000, 10 << 20), "99% · 10 MB");
        assert_eq!(progress(false, 3, 20, 0), "3 of 20 pages · 0 MB");
        assert_eq!(progress(true, 0, 0, 0), "Starting");
    }
}
