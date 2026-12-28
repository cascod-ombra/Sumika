//! Backups made while the app is open, as Android's AutoBackup.kt: when one is due, a file with the date in its
//! name goes in a folder, and the oldest ones made this way are deleted. Nothing else in the folder is touched, not
//! even those of the phone, in a folder shared with it: the names are different.

use crate::app::{App, post, with};
use crate::db::now;
use crate::{AutoUi, BackupUi};
use slint::{ComponentHandle, Timer, TimerMode};
use std::path::{Path, PathBuf};
use std::time::Duration;
use windows::Win32::System::SystemInformation::GetLocalTime;

/// Hours between backups: 0 is never.
const HOURS: [i64; 3] = [0, 24, 168];
/// How many are kept, as on Android.
const KEEP: usize = 3;
const MOST_KEPT: usize = 10;
/// Not while the app is still starting, then now and then.
const FIRST: Duration = Duration::from_secs(20);
const LOOK: Duration = Duration::from_secs(1800);
const PREFIX: &str = "sumika_auto_pc_";
const SUFFIX: &str = ".sumika";

#[derive(Default)]
pub struct AutoBackup {
    running: bool,
    choosing: bool,
    first: Timer,
    timer: Timer,
}

/// Whether one has to be made. A clock set back before the last one counts too, or it would wait for years.
pub fn due(last: i64, now: i64, hours: i64) -> bool {
    hours > 0 && !(last..last.saturating_add(hours * 3_600_000)).contains(&now)
}

/// Whether the name is exactly one given here: "sumika_auto_pc_2026-12-25_14-03-59.sumika", of a day that exists.
pub fn ours(name: &str) -> bool {
    let Some(stamp) = name.strip_prefix(PREFIX).and_then(|n| n.strip_suffix(SUFFIX)) else { return false };
    let form = stamp.len() == 19
        && stamp.bytes().zip(b"0000-00-00_00-00-00").all(|(c, f)| if *f == b'0' { c.is_ascii_digit() } else { c == *f });
    if !form {
        return false;
    }
    let part = |from: usize, to: usize| stamp[from..to].parse::<u32>().unwrap_or(99);
    let (year, month, day) = (part(0, 4), part(5, 7), part(8, 10));
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days = match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => 28 + u32::from(leap),
        _ => 0,
    };
    (1..=days).contains(&day) && part(11, 13) < 24 && part(14, 16) < 60 && part(17, 19) < 60
}

/// The name of a backup made now, in the time of this PC.
fn name_now() -> String {
    // SAFETY: it only fills the structure it returns.
    let t = unsafe { GetLocalTime() };
    format!("{PREFIX}{:04}-{:02}-{:02}_{:02}-{:02}-{:02}{SUFFIX}", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute, t.wSecond)
}

/// Deletes the oldest of ours beyond `keep`, never `new`. Those dated after it come from a clock that was wrong:
/// they go first, or each new one would take the place of the last good one.
/// Returns how many could not be deleted.
pub fn prune(folder: &Path, keep: usize, new: &str) -> std::io::Result<usize> {
    let mut all = Vec::new();
    for entry in std::fs::read_dir(folder)? {
        let entry = entry?;
        if let Ok(name) = entry.file_name().into_string()
            && ours(&name)
            && entry.file_type()?.is_file()
        {
            all.push(name);
        }
    }
    all.sort_by_key(|n| (n.as_str() <= new, n.clone()));
    let extra = all.len().saturating_sub(keep.max(1));
    Ok(all.iter().filter(|n| *n != new).take(extra).filter(|n| std::fs::remove_file(folder.join(n)).is_err()).count())
}

/// One backup called `name` in the folder, then the old ones go. They stay if it could not be written.
/// The text is what went wrong with the old ones, if anything.
pub fn back_up(library: &Path, folder: &Path, keep: usize, name: &str) -> Result<Option<&'static str>, &'static str> {
    if !folder.is_dir() {
        return Err("The folder for backups is not there. Choose another one.");
    }
    crate::backup::write_library(library, &folder.join(name))?;
    let left = prune(folder, keep, name);
    Ok((!matches!(left, Ok(0))).then_some("The backup was made, but old ones could not be deleted."))
}

impl App {
    fn auto_number(&self, key: &str) -> Option<i64> {
        self.db.get(key).and_then(|s| s.parse().ok())
    }

    fn auto_hours(&self) -> i64 {
        self.auto_number("auto-backup").filter(|h| HOURS.contains(h)).unwrap_or(0)
    }

    fn auto_keep(&self) -> usize {
        self.auto_number("auto-backup-keep").map_or(KEEP, |k| k.clamp(1, MOST_KEPT as i64) as usize)
    }

    /// The folder, and whether it is the usual one.
    fn auto_folder(&self) -> (PathBuf, bool) {
        match self.db.get("auto-backup-folder").filter(|s| !s.is_empty()) {
            Some(f) => (f.into(), false),
            None => (self.paths.dir("Backups"), true),
        }
    }

    pub fn show_auto_backup(&self) {
        let ui = self.ui.global::<AutoUi>();
        let (folder, usual) = self.auto_folder();
        ui.set_every(HOURS.iter().position(|h| *h == self.auto_hours()).unwrap_or(0) as i32);
        ui.set_keep(self.auto_keep() as i32);
        ui.set_folder(folder.display().to_string().into());
        ui.set_usual(usual);
        ui.set_last(self.auto_number("auto-backup-last").and_then(crate::backup::day).unwrap_or_else(|| "Never".into()).into());
        ui.set_error(self.db.get("auto-backup-error").unwrap_or_default().into());
        ui.set_busy(self.auto.running);
    }

    fn back_up_if_due(&mut self) {
        let last = self.auto_number("auto-backup-last").unwrap_or(0);
        if due(last, now(), self.auto_hours()) {
            self.back_up_now();
        }
    }

    /// In the background. Not while a backup is being made or restored by hand: the next look will do.
    fn back_up_now(&mut self) {
        if self.auto.running || self.auto_hours() == 0 || self.ui.global::<BackupUi>().get_busy() {
            return;
        }
        // On a new PC, in the folder of the old one, it would push out the good ones.
        if self.db.is_empty() {
            return;
        }
        self.auto.running = true;
        let library = self.paths.dir("library.db");
        let (folder, usual) = self.auto_folder();
        let keep = self.auto_keep();
        self.show_auto_backup();
        self.cpu.run(move || {
            // Whatever happens in there, the next one must be possible.
            let r = std::panic::catch_unwind(|| {
                if usual {
                    let _ = std::fs::create_dir_all(&folder);
                }
                back_up(&library, &folder, keep, &name_now())
            });
            post(move |a| a.backed_up(r.unwrap_or(Err("Could not make the backup."))));
        });
    }

    fn backed_up(&mut self, r: Result<Option<&'static str>, &'static str>) {
        self.auto.running = false;
        let error = match r {
            Ok(note) => {
                let done = self.db.set("auto-backup-last", &now().to_string());
                self.check(done);
                note.unwrap_or("")
            }
            Err(e) => e,
        };
        let done = self.db.set("auto-backup-error", error);
        self.check(done);
        self.show_auto_backup();
    }

    fn set_auto(&mut self, key: &str, value: &str) {
        let r = self.db.set(key, value);
        self.check(r);
        self.show_auto_backup();
    }

    /// A folder chosen by the person, or the usual one (None). A backup goes there at once.
    fn set_auto_folder(&mut self, f: Option<PathBuf>) {
        let usual = self.paths.dir("Backups");
        let name = match &f {
            Some(f) if f.canonicalize().ok() != usual.canonicalize().ok() || !usual.exists() => {
                // A name that is not text could not be written in the library.
                let Some(name) = f.to_str() else { return self.toast("The name of this folder cannot be used.") };
                name.to_string()
            }
            _ => String::new(),
        };
        self.set_auto("auto-backup-error", "");
        self.set_auto("auto-backup-folder", &name);
        self.back_up_now();
    }

    fn pick_auto_folder(&mut self) {
        if std::mem::replace(&mut self.auto.choosing, true) {
            return;
        }
        let parent = self.window_id().unwrap_or(0);
        let data = self.paths.data.clone();
        // Its own thread: the window keeps drawing under the dialog.
        std::thread::spawn(move || {
            let usual = data.join("Backups").canonicalize().ok();
            let got = crate::downloads::choose_folder(parent, "Folder for backups").and_then(|f| match f {
                Some(f) if usual.is_none() || f.canonicalize().ok() != usual => crate::downloads::usable(&f, &data).map(|_| Some(f)),
                f => Ok(f),
            });
            post(move |a| {
                a.auto.choosing = false;
                match got {
                    Ok(Some(f)) => a.set_auto_folder(Some(f)),
                    Ok(None) => {}
                    Err(e) => a.toast(&e),
                }
            });
        });
    }

    pub fn begin_auto_backup(&mut self) {
        let ui = self.ui.global::<AutoUi>();
        ui.on_pick_every(|i| {
            with(move |a| {
                let Some(hours) = HOURS.get(i as usize) else { return };
                a.set_auto("auto-backup", &hours.to_string());
                if *hours == 0 {
                    a.set_auto("auto-backup-error", "");
                }
                a.back_up_if_due();
            })
        });
        ui.on_pick_keep(|i| with(move |a| a.set_auto("auto-backup-keep", &(i + 1).clamp(1, MOST_KEPT as i32).to_string())));
        ui.on_change_folder(|| with(App::pick_auto_folder));
        ui.on_usual_folder(|| with(|a| a.set_auto_folder(None)));
        self.show_auto_backup();
        self.auto.first.start(TimerMode::SingleShot, FIRST, || with(App::back_up_if_due));
        self.auto.timer.start(TimerMode::Repeated, LOOK, || with(App::back_up_if_due));
    }
}

#[cfg(feature = "testkit")]
pub fn testkit(ui: &crate::AppWindow, cmd: &str, rest: &str) -> Option<String> {
    let g = ui.global::<AutoUi>();
    match cmd {
        "auto-every" => g.invoke_pick_every(rest.parse().unwrap_or(0)),
        "auto-keep" => g.invoke_pick_keep(rest.parse::<i32>().unwrap_or(KEEP as i32) - 1),
        "auto-usual" => g.invoke_usual_folder(),
        // As while a backup is restored by hand.
        "auto-busy" => ui.global::<BackupUi>().set_busy(rest == "1"),
        // What the dialog would have answered.
        "auto-folder" => {
            let f = PathBuf::from(rest);
            with(move |a| a.set_auto_folder(Some(f)));
        }
        // The look the timer takes.
        "auto-look" => with(App::back_up_if_due),
        // The library says when the last one was made: "auto-last 0".
        "auto-last" => {
            let v = rest.to_string();
            with(move |a| a.set_auto("auto-backup-last", &v));
        }
        _ => return None,
    }
    Some("ok".into())
}

#[cfg(feature = "testkit")]
pub fn state(ui: &crate::AppWindow) -> serde_json::Value {
    let g = ui.global::<AutoUi>();
    serde_json::json!({
        "every": g.get_every(), "keep": g.get_keep(), "folder": g.get_folder().as_str(), "usual": g.get_usual(),
        "last": g.get_last().as_str(), "error": g.get_error().as_str(), "busy": g.get_busy(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOUR: i64 = 3_600_000;

    fn name(stamp: &str) -> String {
        format!("{PREFIX}{stamp}{SUFFIX}")
    }

    fn files(folder: &Path) -> Vec<String> {
        let mut all: Vec<String> = std::fs::read_dir(folder).unwrap().map(|e| e.unwrap().file_name().into_string().unwrap()).collect();
        all.sort();
        all
    }

    #[test]
    fn due_after_its_time_and_when_the_clock_went_back() {
        let now = 1_000_000 * HOUR;
        assert!(!due(0, now, 0) && !due(now - 1000 * HOUR, now, 0));
        assert!(due(0, now, 24));
        assert!(!due(now, now, 24));
        assert!(!due(now - 24 * HOUR + 1, now, 24));
        assert!(due(now - 24 * HOUR, now, 24));
        assert!(!due(now - 24 * HOUR, now, 168));
        assert!(due(now - 168 * HOUR, now, 168));
        // Set back: the last one is in the future.
        assert!(due(now + 1, now, 24));
        assert!(due(now + 10_000 * HOUR, now, 168));
        assert!(due(i64::MAX, now, 24));
    }

    #[test]
    fn only_the_exact_names_are_ours() {
        assert!(ours(&name("2026-12-25_14-03-59")) && ours(&name("2028-02-29_00-00-00")));
        assert!(ours(&name_now()));
        for other in [
            "2026-02-29_00-00-00",
            "2026-13-01_00-00-00",
            "2026-00-10_00-00-00",
            "2026-04-31_00-00-00",
            "2026-12-25_24-00-00",
            "2026-12-25_14-60-00",
            "2026-12-25_14-03-60",
            "2026-12-25 14-03-59",
            "2026-12-25_14-03-59 (1)",
            "2026-12-25_14-03",
            "+026-12-25_14-03-59",
            "2026-12-25_14-03-5é",
            "",
        ] {
            assert!(!ours(&name(other)), "{other}");
        }
        for other in ["sumika_2026-12-25.sumika", "SUMIKA_AUTO_PC_2026-12-25_14-03-59.sumika", "sumika_auto_pc_2026-12-25_14-03-59.SUMIKA", "sumika_auto_2026-12-25_14-03-59.sumika"] {
            assert!(!ours(other), "{other}");
        }
        assert!(!ours(&format!("{}.tmp", name("2026-12-25_14-03-59"))));
    }

    #[test]
    fn the_oldest_of_ours_go_and_nothing_else() {
        let dir = tempfile::tempdir().unwrap();
        let put = |n: &str| std::fs::write(dir.path().join(n), n).unwrap();
        let ours: Vec<String> = (1..=5).map(|d| name(&format!("2026-01-0{d}_10-00-00"))).collect();
        ours.iter().for_each(|n| put(n));
        let foreign = ["notes.txt", "sumika_2025-01-01.sumika", "sumika_auto_old.sumika", "sumika_auto_2020-01-01_00-00-00.sumika.bak", "sumika_auto_2020-01-01_00-00-00.sumika"];
        foreign.iter().for_each(|n| put(n));
        // A folder with one of the names is not a backup.
        let folder = name("2020-01-01_00-00-00");
        std::fs::create_dir(dir.path().join(&folder)).unwrap();
        assert_eq!(prune(dir.path(), 3, &ours[4]).unwrap(), 0);
        let mut want: Vec<String> = ours[2..].to_vec();
        want.extend(foreign.iter().map(|n| n.to_string()));
        want.push(folder.clone());
        want.sort();
        assert_eq!(files(dir.path()), want);
        // With the clock set back the new one is the oldest by name: it stays all the same.
        let back = name("2000-01-01_00-00-00");
        put(&back);
        assert_eq!(prune(dir.path(), 1, &back).unwrap(), 0);
        let left: Vec<String> = files(dir.path()).into_iter().filter(|n| super::ours(n) && *n != folder).collect();
        assert_eq!(left, [back]);
        // Three from the future, then two made now: the last good one stays.
        let dir = tempfile::tempdir().unwrap();
        for y in [2090, 2091, 2092] {
            std::fs::write(dir.path().join(name(&format!("{y}-01-01_00-00-00"))), "").unwrap();
        }
        let two = [name("2026-01-01_00-00-00"), name("2026-01-02_00-00-00")];
        for n in &two {
            std::fs::write(dir.path().join(n), "").unwrap();
            assert_eq!(prune(dir.path(), 3, n).unwrap(), 0);
        }
        assert_eq!(files(dir.path()), [two[0].clone(), two[1].clone(), name("2092-01-01_00-00-00")]);
        assert!(prune(&dir.path().join("missing"), 1, "x").is_err());
    }

    #[test]
    fn a_backup_that_fails_deletes_nothing() {
        let dir = tempfile::tempdir().unwrap();
        let library = dir.path().join("library.db");
        let db = crate::db::Db::open(&library).unwrap();
        db.add_category(false, "Kept").unwrap();
        let folder = dir.path().join("Backups");
        assert!(back_up(&library, &folder, 3, &name("2026-01-01_10-00-00")).is_err());
        std::fs::create_dir(&folder).unwrap();
        for day in 1..=3 {
            assert_eq!(back_up(&library, &folder, 2, &name(&format!("2026-01-0{day}_10-00-00"))).unwrap(), None);
        }
        let two = [name("2026-01-02_10-00-00"), name("2026-01-03_10-00-00")];
        // Written whole, with no temporary file left, and it can be read.
        assert_eq!(files(&folder), two);
        let raw = std::fs::read(folder.join(&two[1])).unwrap();
        assert_eq!(&raw[..2], [31, 139]);
        // No library to read: the old copies stay.
        assert!(back_up(&dir.path().join("gone.db"), &folder, 1, &name("2026-01-04_10-00-00")).is_err());
        // The name is taken by a folder: it cannot be written, and nothing goes.
        std::fs::create_dir(folder.join(name("2026-01-05_10-00-00"))).unwrap();
        assert!(back_up(&library, &folder, 1, &name("2026-01-05_10-00-00")).is_err());
        assert_eq!(files(&folder)[..2], two);
        assert_eq!(files(&folder).len(), 3);
    }
}
