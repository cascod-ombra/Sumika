//! Where things live. Everything the app writes is under one data folder.

use std::path::{Path, PathBuf};

#[derive(Debug, PartialEq)]
pub enum Startup {
    Here,
    Installed(PathBuf),
    Missing,
}

fn installed_dir() -> Option<PathBuf> {
    use std::os::windows::ffi::OsStringExt;
    use windows::Win32::System::Registry::{HKEY_CURRENT_USER, RRF_RT_REG_SZ, RegGetValueW};
    use windows::core::w;
    let key = w!("Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Sumika.Windows_is1");
    let mut buf = vec![0u16; 32768];
    let mut size = (buf.len() * 2) as u32;
    unsafe { RegGetValueW(HKEY_CURRENT_USER, key, w!("InstallLocation"), RRF_RT_REG_SZ, None, Some(buf.as_mut_ptr().cast()), Some(&mut size)) }.ok().ok()?;
    let dir = PathBuf::from(std::ffi::OsString::from_wide(&buf[..buf.iter().position(|&n| n == 0)?]));
    dir.is_absolute().then_some(dir)
}

fn complete(dir: &Path) -> bool {
    ["runtime/bin/java.exe", "runtime/lib/modules", "host/app.jar", "host/sumika_native.dll", "video/libmpv-2.dll", "WebView2Loader.dll"]
        .iter().all(|part| dir.join(part).is_file())
}

/// A shortcut, symlink or hard link can give one file several names.
fn identity(path: &Path) -> Option<(u32, u32, u32)> {
    use std::os::windows::io::AsRawHandle;
    use windows::Win32::{Foundation::HANDLE, Storage::FileSystem::*};
    let file = std::fs::File::open(path).ok()?;
    let mut info = BY_HANDLE_FILE_INFORMATION::default();
    unsafe { GetFileInformationByHandle(HANDLE(file.as_raw_handle()), &mut info) }.ok()?;
    Some((info.dwVolumeSerialNumber, info.nFileIndexHigh, info.nFileIndexLow))
}

fn decide(exe: &Path, development: bool, redirected: bool, dirs: impl IntoIterator<Item = PathBuf>) -> Startup {
    if development || exe.parent().is_some_and(complete) {
        return Startup::Here;
    }
    if !redirected && let Some(here) = identity(exe) {
        for dir in dirs {
            let other = dir.join("Sumika.exe");
            if complete(&dir) && identity(&other).is_some_and(|id| id != here) {
                return Startup::Installed(other);
            }
        }
    }
    Startup::Missing
}

/// Before making a data folder or taking the library lock.
pub fn startup(redirected: bool) -> Startup {
    let Ok(exe) = std::env::current_exe() else { return Startup::Missing };
    let development = ["SUMIKA_DATA", "SUMIKA_JAVA", "SUMIKA_HOST_LIB", "SUMIKA_VIDEO"].iter().any(|k| std::env::var_os(k).is_some());
    let default = std::env::var_os("LOCALAPPDATA").map(PathBuf::from).filter(|p| p.is_absolute()).map(|p| p.join("Programs/Sumika"));
    decide(&exe, development, redirected, default.into_iter().chain(std::iter::once_with(installed_dir).flatten()))
}

pub struct Paths {
    pub data: PathBuf,
    /// Java runtime and jars of the extension host.
    pub java: PathBuf,
    pub host_lib: PathBuf,
    /// The video engine and its shaders.
    pub video: PathBuf,
    /// Licences of the libraries, written by pack.sh beside the EXE.
    pub notices: PathBuf,
}

impl Paths {
    pub fn find() -> Result<Paths, String> {
        let data = match std::env::var_os("SUMIKA_DATA") {
            Some(d) => PathBuf::from(d),
            None => PathBuf::from(std::env::var_os("APPDATA").ok_or("APPDATA is not set")?).join("Sumika"),
        };
        for d in ["extensions", "covers", "pages", "index", "host"] {
            std::fs::create_dir_all(data.join(d)).map_err(|e| format!("{}: {e}", data.display()))?;
        }
        let exe = std::env::current_exe().map_err(|e| e.to_string())?;
        let here = exe.parent().unwrap_or(Path::new(".")).to_path_buf();
        // Beside the EXE in the packaged app; from the environment while developing.
        let java = match std::env::var_os("SUMIKA_JAVA") {
            Some(j) => PathBuf::from(j),
            None => here.join("runtime").join("bin").join("java.exe"),
        };
        let host_lib = match std::env::var_os("SUMIKA_HOST_LIB") {
            Some(j) => PathBuf::from(j),
            None => here.join("host"),
        };
        let video = match std::env::var_os("SUMIKA_VIDEO") {
            Some(v) => PathBuf::from(v),
            None => here.join("video"),
        };
        Ok(Paths { data, java, host_lib, video, notices: here.join("THIRD-PARTY.txt") })
    }

    pub fn dir(&self, name: &str) -> PathBuf {
        self.data.join(name)
    }

    /// Covers are kept by the address they came from.
    pub fn cover(&self, url: &str) -> PathBuf {
        self.data.join("covers").join(short_hash(url))
    }

    /// Folder with the pages of one chapter.
    pub fn chapter(&self, source: &str, url: &str) -> PathBuf {
        self.data.join("pages").join(short_hash(&format!("{source}|{url}")))
    }
}

/// Opens a file of the app with the program the person uses for it.
pub fn open(file: &Path) -> bool {
    use windows::Win32::UI::{Shell::ShellExecuteW, WindowsAndMessaging::SW_SHOWNORMAL};
    use windows::core::{HSTRING, w};
    // Above 32 means that it worked.
    file.is_file() && unsafe { ShellExecuteW(None, w!("open"), &HSTRING::from(file), None, None, SW_SHOWNORMAL) }.0 as usize > 32
}

/// Opens one of the app's own links in the browser.
pub fn open_site(url: &str) -> bool {
    use windows::Win32::UI::{Shell::ShellExecuteW, WindowsAndMessaging::SW_SHOWNORMAL};
    use windows::core::{HSTRING, w};
    url.starts_with("https://") && unsafe { ShellExecuteW(None, w!("open"), &HSTRING::from(url), None, None, SW_SHOWNORMAL) }.0 as usize > 32
}

/// Whether Windows shows apps in dark mode; light when it does not say.
pub fn system_dark() -> bool {
    use windows::Win32::System::Registry::{HKEY_CURRENT_USER, RRF_RT_REG_DWORD, RegGetValueW};
    use windows::core::w;
    let (mut light, mut size) = (1u32, 4u32);
    let key = w!("Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize");
    let r = unsafe { RegGetValueW(HKEY_CURRENT_USER, key, w!("AppsUseLightTheme"), RRF_RT_REG_DWORD, None, Some((&raw mut light).cast()), Some(&mut size)) };
    r.is_ok() && light == 0
}

/// The language of Windows, as "it-IT"; empty when it does not say.
pub fn system_language() -> &'static str {
    use windows::Win32::Globalization::GetUserDefaultLocaleName;
    static NAME: std::sync::OnceLock<String> = std::sync::OnceLock::new();
    NAME.get_or_init(|| {
        let mut b = [0u16; 85];
        let n = unsafe { GetUserDefaultLocaleName(&mut b) }.max(1) as usize - 1;
        String::from_utf16_lossy(&b[..n.min(b.len())])
    })
}

/// The name Windows gives to a language, in English or in the language itself.
pub fn locale_name(code: &str, own: bool) -> Option<String> {
    use windows::Win32::Globalization::{GetLocaleInfoEx, IsValidLocaleName, LOCALE_SENGLISHDISPLAYNAME, LOCALE_SNATIVEDISPLAYNAME};
    let name = windows::core::HSTRING::from(code);
    let mut b = [0u16; 128];
    let n = unsafe {
        if code.is_empty() || !IsValidLocaleName(&name).as_bool() {
            return None;
        }
        GetLocaleInfoEx(&name, if own { LOCALE_SNATIVEDISPLAYNAME } else { LOCALE_SENGLISHDISPLAYNAME }, Some(&mut b))
    };
    // For a code it does not know Windows makes up a name like "Unknown Locale (xx)".
    (n > 1).then(|| String::from_utf16_lossy(&b[..n as usize - 1])).filter(|s| !s.starts_with("Unknown "))
}

pub fn short_hash(s: &str) -> String {
    use sha2::{Digest, Sha256};
    Sha256::digest(s.as_bytes()).iter().take(16).map(|b| format!("{b:02x}")).collect()
}

pub fn dir_size(dir: &Path) -> u64 {
    let Ok(entries) = std::fs::read_dir(dir) else { return 0 };
    entries
        .flatten()
        .map(|e| match e.metadata() {
            Ok(m) if m.is_dir() => dir_size(&e.path()),
            Ok(m) => m.len(),
            Err(_) => 0,
        })
        .sum()
}

/// Deletes the oldest entries of `dir` until the rest fits in `max` bytes.
pub fn prune(dir: &Path, max: u64) {
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    let mut all: Vec<(std::time::SystemTime, u64, PathBuf, bool)> = entries
        .flatten()
        .filter_map(|e| {
            let m = e.metadata().ok()?;
            let size = if m.is_dir() { dir_size(&e.path()) } else { m.len() };
            Some((m.modified().ok()?, size, e.path(), m.is_dir()))
        })
        .collect();
    all.sort_by(|a, b| b.0.cmp(&a.0));
    let mut total = 0;
    for (_, size, path, is_dir) in all {
        total += size;
        if total > max {
            let _ = if is_dir { std::fs::remove_dir_all(&path) } else { std::fs::remove_file(&path) };
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_moved_program_can_redirect_only_once() {
        let tmp = tempfile::tempdir().unwrap();
        let exe = tmp.path().join("Sumika.exe");
        std::fs::write(&exe, []).unwrap();
        let dir = tmp.path().join("installed");
        let choose = |dev, again| decide(&exe, dev, again, [dir.clone()]);
        assert_eq!(choose(false, false), Startup::Missing);
        assert_eq!(choose(true, false), Startup::Here);
        for part in ["runtime/bin/java.exe", "runtime/lib/modules", "host/app.jar", "host/sumika_native.dll", "WebView2Loader.dll", "video/libmpv-2.dll"] {
            let file = dir.join(part);
            std::fs::create_dir_all(file.parent().unwrap()).unwrap();
            std::fs::write(file, []).unwrap();
        }
        let installed = dir.join("Sumika.exe");
        std::fs::hard_link(&exe, &installed).unwrap();
        assert_eq!(choose(false, false), Startup::Missing);
        std::fs::remove_file(&installed).unwrap();
        std::fs::write(&installed, []).unwrap();
        assert_eq!(choose(false, false), Startup::Installed(installed.clone()));
        assert_eq!(choose(false, true), Startup::Missing);
        assert_eq!(decide(&installed, false, true, []), Startup::Here);
        std::fs::remove_file(dir.join("host/app.jar")).unwrap();
        assert_eq!(choose(false, false), Startup::Missing);
    }

    #[test]
    fn prune_keeps_the_newest() {
        let d = std::env::temp_dir().join(format!("sumika-prune-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        for i in 0..4u64 {
            let p = d.join(i.to_string());
            std::fs::write(&p, vec![0u8; 100]).unwrap();
            let t = std::time::SystemTime::UNIX_EPOCH + std::time::Duration::from_secs(1000 + i);
            std::fs::File::options().write(true).open(&p).unwrap().set_modified(t).unwrap();
        }
        prune(&d, 250);
        let left: Vec<bool> = (0..4).map(|i| d.join(i.to_string()).exists()).collect();
        // Not all that is there: an antivirus may keep a deleted file for a moment, under another name.
        let _ = std::fs::remove_dir_all(&d);
        assert_eq!(left, [false, false, true, true]);
    }
}
