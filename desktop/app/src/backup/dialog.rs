use super::*;
use crate::{
    Backend, BackupUi, Theme,
    app::{App, post, with},
    db::Db,
    layout::Mode,
};
use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use rusqlite::{Connection, OpenFlags};
use slint::ComponentHandle;
use std::os::windows::ffi::OsStringExt;
use std::path::PathBuf;
use windows::Win32::{
    Foundation::{ERROR_CANCELLED, FILETIME, HWND, SYSTEMTIME},
    System::{
        Com::*,
        SystemInformation::GetLocalTime,
        Time::{FileTimeToSystemTime, SystemTimeToTzSpecificLocalTime},
    },
    UI::Shell::{Common::COMDLG_FILTERSPEC, *},
};
use windows::core::{HSTRING, w};

pub(super) fn local_day(ms: i64) -> Option<String> {
    if ms <= 0 {
        return None;
    }
    // FILETIME counts 100 ns from 1601. Convert using the offset on the backup date.
    let ticks = ms.checked_add(11_644_473_600_000)?.checked_mul(10_000)?;
    let file = FILETIME {
        dwLowDateTime: ticks as u32,
        dwHighDateTime: (ticks >> 32) as u32,
    };
    let (mut utc, mut local) = (SYSTEMTIME::default(), SYSTEMTIME::default());
    unsafe {
        FileTimeToSystemTime(&file, &mut utc).ok()?;
        SystemTimeToTzSpecificLocalTime(None, &utc, &mut local).ok()?;
    }
    Some(crate::app::calendar_day(local.wDay.into(), local.wMonth.into(), local.wYear.into()))
}

fn choose(owner: isize, save: bool) -> windows::core::Result<Option<PathBuf>> {
    unsafe {
        let class = if save { FileSaveDialog } else { FileOpenDialog };
        let d: IFileDialog = CoCreateInstance(&class, None, CLSCTX_INPROC_SERVER)?;
        d.SetOptions(d.GetOptions()? | FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR | FOS_DONTADDTORECENT)?;
        if save {
            d.SetFileTypes(&[
                COMDLG_FILTERSPEC {
                    pszName: w!("Sumika backup"),
                    pszSpec: w!("*.sumika"),
                },
                COMDLG_FILTERSPEC {
                    pszName: w!("Manga library only"),
                    pszSpec: w!("*.tachibk"),
                },
            ])?;
            let t = GetLocalTime();
            d.SetDefaultExtension(w!("sumika"))?;
            d.SetFileName(&HSTRING::from(format!("sumika_{:04}-{:02}-{:02}.sumika", t.wYear, t.wMonth, t.wDay)))?;
        } else {
            d.SetFileTypes(&[
                COMDLG_FILTERSPEC {
                    pszName: w!("Backups"),
                    pszSpec: w!("*.sumika;*.tachibk"),
                },
                COMDLG_FILTERSPEC {
                    pszName: w!("All files"),
                    pszSpec: w!("*.*"),
                },
            ])?;
        }
        if let Err(e) = d.Show(Some(HWND(owner as _))) {
            if e.code() == ERROR_CANCELLED.to_hresult() {
                return Ok(None);
            }
            return Err(e);
        }
        let p = d.GetResult()?.GetDisplayName(SIGDN_FILESYSPATH)?;
        let path = std::ffi::OsString::from_wide(p.as_wide());
        CoTaskMemFree(Some(p.0.cast()));
        Ok(Some(path.into()))
    }
}

fn open_db(path: &Path) -> Result<Connection> {
    let c = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_WRITE).map_err(|_| "Could not open the library.")?;
    c.busy_timeout(std::time::Duration::from_secs(3))
        .map_err(|_| "Could not open the library.")?;
    Ok(c)
}

fn progress(done: usize) {
    post(move |a| {
        a.ui.global::<BackupUi>()
            .set_detail(format!("{done} chapters and episodes processed").into())
    });
}

fn failed(msg: &str) {
    let msg = msg.to_string();
    post(move |a| {
        a.backup_status("Backup error", &msg, false);
        a.ui.global::<BackupUi>().set_failed(true);
    });
}

fn process(path: PathBuf, db: PathBuf, create: bool) -> Result<()> {
    if create {
        let ext = path.extension().and_then(|e| e.to_str()).unwrap_or_default();
        let other = ext.eq_ignore_ascii_case("tachibk");
        if !other && !ext.eq_ignore_ascii_case("sumika") {
            return Err("Use a .sumika or .tachibk file name.");
        }
        let mut b =
            store::snapshot(&mut open_db(&db)?, other, progress).map_err(|_| "Could not read the library or it exceeds the backup limits.")?;
        b.validate(false)?;
        post(|a| a.backup_status("Saving backup…", "", true));
        save(&path, &b, other)?;
        let mut detail = b.summary();
        if other {
            detail.push_str("\nOnly manga in your library were exported.");
        }
        detail.push_str(&b.note());
        post(move |a| a.backup_status("Backup saved", &detail, false));
    } else {
        let file = std::fs::File::open(path).map_err(|_| "Could not open the backup. Check that the file is available.")?;
        if file.metadata().map_err(|_| INVALID)?.len() > (LIMIT + 1024 * 1024) as u64 {
            return Err(SIZE);
        }
        let b = read(file, LIMIT)?;
        let n = b.settings.values().filter(|(_, v)| v.is_some()).count();
        let mut detail = format!("{}\n\nYour library will be merged. Nothing will be deleted.", b.summary());
        if n > 0 {
            detail.push_str(&format!("\nShared settings to apply: {n}."));
        }
        detail.push_str(&b.note());
        post(move |a| {
            a.pending_backup = Some(b);
            a.backup_status("Restore this backup?", &detail, false);
        });
    }
    Ok(())
}

fn merge(db: PathBuf, b: Backup, anime: bool) -> Result<()> {
    let changes = store::restore(&mut open_db(&db)?, &b, progress).map_err(|e| match e.sqlite_error_code() {
        Some(rusqlite::ErrorCode::DatabaseBusy | rusqlite::ErrorCode::DatabaseLocked) => "The library is busy. Nothing was restored. Try again.",
        Some(rusqlite::ErrorCode::DiskFull) => "The disk is full. Nothing was restored. Free some space and try again.",
        _ => "Could not update the library. Nothing was restored.",
    })?;
    let mut detail = changes.summary();
    detail.push_str(&b.note());
    drop(b);
    let reload = "Backup restored. Reopen Sumika to refresh the library.";
    let db = Db::open(&db).map_err(|_| reload)?;
    let library = db.library().map_err(|_| reload)?;
    let recent = db.reading(anime, 8).map_err(|_| reload)?;
    let newest = db.newest(anime, 12).map_err(|_| reload)?;
    let theme = db.get("theme").and_then(|s| s.parse::<i32>().ok()).unwrap_or(0).clamp(0, 5);
    let mode = Mode::from_stored(db.get("mode").and_then(|s| s.parse().ok()).unwrap_or(3));
    post(move |a| {
        a.ui.global::<Theme>().set_choice(theme);
        a.default_mode = mode;
        a.ui.global::<Backend>().set_default_mode(mode.index());
        a.present_library(library, recent, newest);
        a.backup_status("Backup restored", &detail, false);
    });
    Ok(())
}

impl App {
    fn backup_status(&self, title: &str, detail: &str, busy: bool) {
        let ui = self.ui.global::<BackupUi>();
        ui.set_failed(false);
        ui.set_confirm(self.pending_backup.is_some());
        ui.set_busy(busy);
        ui.set_detail(detail.into());
        ui.set_title(title.into());
    }

    pub(crate) fn connect_backup(&self) {
        let ui = self.ui.global::<BackupUi>();
        ui.on_choose(|create| {
            with(move |a| {
                if !a.ui.global::<BackupUi>().get_title().is_empty() {
                    return;
                }
                let handle = a.ui.window().window_handle();
                let Some(RawWindowHandle::Win32(w)) = handle.window_handle().ok().map(|h| h.as_raw()) else {
                    return failed("Could not open the file dialog.");
                };
                let owner = w.hwnd.get();
                let db = a.paths.dir("library.db");
                a.backup_status("Choose a file", "", true);
                // The common dialog needs a single-threaded apartment and its own message loop.
                a.net.run(move || {
                    let picked = unsafe {
                        if CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_err() {
                            return failed("Could not open the file dialog.");
                        }
                        let result = choose(owner, create);
                        CoUninitialize();
                        result
                    };
                    match picked {
                        Err(_) => failed("Could not open the file dialog."),
                        Ok(None) => post(|a| a.backup_status("", "", false)),
                        Ok(Some(path)) => {
                            post(move |a| a.backup_status(if create { "Creating backup…" } else { "Checking backup…" }, "", true));
                            if let Err(e) = process(path, db, create) {
                                failed(e);
                            }
                        }
                    }
                });
            })
        });
        ui.on_restore(|| {
            with(|a| {
                let Some(b) = a.pending_backup.take() else { return };
                let db = a.paths.dir("library.db");
                let anime = a.ui.global::<Backend>().get_anime();
                a.backup_status("Restoring backup…", "", true);
                a.hold_downloads();
                a.cpu.run(move || {
                    // Whatever happens in there, what waits must go on.
                    let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| merge(db, b, anime)));
                    if let Err(e) = r.unwrap_or(Err("Could not restore this backup. Nothing was changed.")) {
                        failed(e);
                    }
                    post(App::release_downloads);
                });
            })
        });
        ui.on_dismiss(|| {
            with(|a| {
                if a.ui.global::<BackupUi>().get_busy() {
                    return;
                }
                if let Some(b) = a.pending_backup.take() {
                    a.cpu.run(move || drop(b));
                }
                a.backup_status("", "", false);
            })
        });
    }
}
