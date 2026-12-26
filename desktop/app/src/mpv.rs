//! The video engine (libmpv), loaded only when a video opens. It draws in a window of its own inside
//! ours. Every request is asynchronous: its window talks to ours, so ours must never wait for it.

use serde_json::Value;
use std::ffi::{CStr, CString, c_char, c_int, c_void};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::Graphics::Gdi::{BLACK_BRUSH, GetStockObject, HBRUSH};
use windows::Win32::System::LibraryLoader::{GetModuleHandleW, GetProcAddress, LOAD_WITH_ALTERED_SEARCH_PATH, LoadLibraryExW};
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{HSTRING, PCSTR, w};

type Handle = *mut c_void;

#[repr(C)]
struct RawEvent {
    id: c_int,
    error: c_int,
    user: u64,
    data: *mut c_void,
}

#[repr(C)]
struct RawProperty {
    name: *const c_char,
    format: c_int,
    data: *mut c_void,
}

#[repr(C)]
struct RawEnd {
    reason: c_int,
    error: c_int,
}

const REPLY: c_int = 5;
const SHUTDOWN: c_int = 1;
const END_FILE: c_int = 7;
const FILE_LOADED: c_int = 8;
const RESTART: c_int = 21;
const PROPERTY: c_int = 22;
const STRING: c_int = 1;
const DOUBLE: c_int = 5;

struct Api {
    create: unsafe extern "C" fn() -> Handle,
    initialize: unsafe extern "C" fn(Handle) -> c_int,
    set: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    get: unsafe extern "C" fn(Handle, *const c_char) -> *mut c_char,
    free: unsafe extern "C" fn(*mut c_void),
    command: unsafe extern "C" fn(Handle, *const *const c_char) -> c_int,
    command_async: unsafe extern "C" fn(Handle, u64, *const *const c_char) -> c_int,
    observe: unsafe extern "C" fn(Handle, u64, *const c_char, c_int) -> c_int,
    wait: unsafe extern "C" fn(Handle, f64) -> *mut RawEvent,
    wakeup: unsafe extern "C" fn(Handle),
    destroy: unsafe extern "C" fn(Handle),
    error: unsafe extern "C" fn(c_int) -> *const c_char,
}

/// The library stays loaded once used: its own threads do not survive being unloaded.
fn api(file: &Path) -> Result<&'static Api, String> {
    static API: OnceLock<Result<Api, String>> = OnceLock::new();
    let load = || unsafe {
        let lib = LoadLibraryExW(&HSTRING::from(file), None, LOAD_WITH_ALTERED_SEARCH_PATH)
            .map_err(|e| format!("The video engine could not be opened. {}", e.message()))?;
        macro_rules! f {
            ($n:literal) => {
                // SAFETY: names and signatures come from libmpv's client.h (client API 2).
                std::mem::transmute(GetProcAddress(lib, PCSTR(concat!($n, "\0").as_ptr())).ok_or("The video engine is not the right version.")?)
            };
        }
        Ok(Api {
            create: f!("mpv_create"),
            initialize: f!("mpv_initialize"),
            set: f!("mpv_set_property_string"),
            get: f!("mpv_get_property_string"),
            free: f!("mpv_free"),
            command: f!("mpv_command"),
            command_async: f!("mpv_command_async"),
            observe: f!("mpv_observe_property"),
            wait: f!("mpv_wait_event"),
            wakeup: f!("mpv_wakeup"),
            destroy: f!("mpv_terminate_destroy"),
            error: f!("mpv_error_string"),
        })
    };
    API.get_or_init(load).as_ref().map_err(Clone::clone)
}

#[derive(Debug)]
pub enum Event {
    Loaded,
    /// The first picture after opening or seeking is on screen.
    Shown,
    /// Stopped by an error, in the words of the engine.
    Failed(String),
    /// The engine itself did not start: nothing will play.
    Dead(String),
    Number(&'static str, Option<f64>),
    Text(&'static str, String),
}

/// What the player follows: numbers and texts (yes/no included).
const NUMBERS: [&str; 8] = ["frame-drop-count", "time-pos", "duration", "volume", "speed", "width", "height", "demuxer-cache-time"];
const TEXTS: [&str; 7] = ["pause", "mute", "paused-for-cache", "eof-reached", "hwdec-current", "track-list", "seeking"];

struct Shared {
    api: &'static Api,
    handle: Handle,
}
// SAFETY: every function of the client API may be called from any thread.
unsafe impl Send for Shared {}

/// The words of a command and the picture it carries.
struct Order(Vec<String>, Option<Vec<u8>>);

struct State {
    live: Option<Shared>,
    /// Asked before the engine was ready.
    waiting: Vec<Order>,
}

pub struct Mpv {
    state: Arc<Mutex<State>>,
    leaving: Arc<AtomicBool>,
    window: Window,
}

fn cstrings(words: &[String]) -> Vec<CString> {
    words.iter().map(|w| CString::new(w.replace('\0', "")).unwrap_or_default()).collect()
}

impl Shared {
    fn send(&self, order: Order) {
        let Order(words, pixels) = order;
        let words = cstrings(&words);
        let mut p: Vec<*const c_char> = words.iter().map(|w| w.as_ptr()).collect();
        p.push(std::ptr::null());
        // The picture must outlive the command: its reply gives it back.
        let user = pixels.map_or(0, |b| Box::into_raw(Box::new(b)) as u64);
        // SAFETY: the array ends with null and is copied before the call returns.
        unsafe {
            if (self.api.command_async)(self.handle, user, p.as_ptr()) < 0 && user != 0 {
                drop(Box::from_raw(user as *mut Vec<u8>));
            }
        }
    }
}

/// Options for every video. Addresses come from extensions: nothing on this computer may be read
/// through them, and nothing of the person's own mpv is used.
const OPTIONS: &[(&str, &str)] = &[
    ("config", "no"),
    ("load-scripts", "no"),
    ("ytdl", "no"),
    ("terminal", "no"),
    ("osc", "no"),
    ("osd-level", "0"),
    ("input-default-bindings", "no"),
    ("input-vo-keyboard", "no"),
    ("input-cursor", "no"),
    ("input-media-keys", "no"),
    ("cursor-autohide", "no"),
    ("sub-auto", "no"),
    ("audio-file-auto", "no"),
    ("cover-art-auto", "no"),
    // The small programs that come with the engine.
    ("load-auto-profiles", "no"),
    ("load-commands", "no"),
    ("load-osd-console", "no"),
    ("load-select", "no"),
    ("load-stats-overlay", "no"),
    // Needed by videos in pieces. What a site's list may point to is held by the protocols below.
    ("access-references", "yes"),
    ("load-unsafe-playlists", "no"),
    ("keep-open", "yes"),
    ("vo", "gpu-next"),
    ("gpu-api", "d3d11"),
    ("hwdec", "d3d11va"),
    ("network-timeout", "20"),
    ("cache", "yes"),
    ("demuxer-max-bytes", "96MiB"),
    ("demuxer-max-back-bytes", "32MiB"),
    // Many sites give pieces of video the name of pictures; "file" is left out of the protocols.
    ("demuxer-lavf-o", "allowed_extensions=ALL,allowed_segment_extensions=ALL,extension_picky=0,protocol_whitelist=[http,https,tcp,tls,crypto,data,httpproxy]"),
    ("sub-font-size", "42"),
    ("sub-bold", "yes"),
];

impl Mpv {
    /// Starts the engine; `tell` hears from it on another thread.
    pub fn new(file: &Path, parent: isize, options: Vec<(String, String)>, tell: impl Fn(Event) + Send + 'static) -> Result<Mpv, String> {
        let window = Window::inside(parent)?;
        let state = Arc::new(Mutex::new(State { live: None, waiting: Vec::new() }));
        let leaving = Arc::new(AtomicBool::new(false));
        let (file, shared, gone, wid) = (file.to_path_buf(), state.clone(), leaving.clone(), window.0);
        std::thread::spawn(move || {
            let started = start(&file, wid, &options);
            match started {
                Ok((api, handle)) => {
                    unsafe {
                        for n in NUMBERS {
                            (api.observe)(handle, 0, CString::new(n).unwrap_or_default().as_ptr(), DOUBLE);
                        }
                        for n in TEXTS {
                            (api.observe)(handle, 0, CString::new(n).unwrap_or_default().as_ptr(), STRING);
                        }
                    }
                    if let Ok(mut s) = shared.lock() {
                        let live = Shared { api, handle };
                        s.waiting.drain(..).for_each(|o| live.send(o));
                        s.live = Some(live);
                    }
                    listen(api, handle, &gone, &tell);
                    if let Ok(mut s) = shared.lock() {
                        s.live = None;
                    }
                    // SAFETY: nobody else can reach the handle any more.
                    unsafe { (api.destroy)(handle) };
                }
                Err(e) => tell(Event::Dead(e)),
            }
            // The window belongs to the thread of the interface.
            unsafe {
                let _ = PostMessageW(Some(HWND(wid as _)), WM_CLOSE, WPARAM(0), LPARAM(0));
            }
        });
        Ok(Mpv { state, leaving, window })
    }

    fn order(&self, o: Order) {
        if let Ok(mut s) = self.state.lock() {
            match &s.live {
                Some(l) => l.send(o),
                None => s.waiting.push(o),
            }
        }
    }

    pub fn command(&self, words: &[&str]) {
        self.order(Order(words.iter().map(|w| w.to_string()).collect(), None));
    }

    pub fn set(&self, name: &str, value: &str) {
        self.command(&["set", name, value]);
    }

    /// Puts a picture over the video: `pixels` are BGRA, already multiplied by their alpha.
    pub fn overlay(&self, id: usize, x: u32, y: u32, w: u32, h: u32, pixels: Vec<u8>) {
        let words = ["overlay-add", &id.to_string(), &x.to_string(), &y.to_string(), &format!("&{}", pixels.as_ptr() as usize), "0", "bgra", &w.to_string(), &h.to_string(), &(w * 4).to_string()]
            .map(String::from);
        self.order(Order(words.to_vec(), Some(pixels)));
    }

    pub fn overlay_off(&self, id: usize) {
        self.command(&["overlay-remove", &id.to_string()]);
    }

    pub fn place(&self, w: u32, h: u32) {
        self.window.place(w, h);
    }

    pub fn show(&self, on: bool) {
        self.window.show(on);
    }
}

#[cfg(feature = "testkit")]
impl Mpv {
    /// Asks the engine, waiting for it: never on the thread of the interface.
    pub fn asker(&self) -> impl Fn(&str) -> String + Send + use<> {
        let state = self.state.clone();
        move |name| {
            // Kept until the answer is read: the engine cannot leave meanwhile.
            let Ok(state) = state.lock() else { return String::new() };
            let Some((api, handle)) = state.live.as_ref().map(|l| (l.api, l.handle)) else { return String::new() };
            let name = CString::new(name).unwrap_or_default();
            // SAFETY: the handle is destroyed only after the lock is had.
            unsafe {
                let v = (api.get)(handle, name.as_ptr());
                if v.is_null() {
                    return String::new();
                }
                let s = CStr::from_ptr(v).to_string_lossy().into_owned();
                (api.free)(v as _);
                s
            }
        }
    }
}

impl Drop for Mpv {
    fn drop(&mut self) {
        self.window.show(false);
        self.leaving.store(true, Ordering::Release);
        if let Ok(s) = self.state.lock() {
            if let Some(l) = &s.live {
                // SAFETY: the handle is alive while it is in the state.
                unsafe { (l.api.wakeup)(l.handle) };
            }
        }
    }
}

fn start(file: &Path, wid: isize, options: &[(String, String)]) -> Result<(&'static Api, Handle), String> {
    let api = api(file)?;
    unsafe {
        let handle = (api.create)();
        if handle.is_null() {
            return Err("The video engine did not start.".into());
        }
        let set = |k: &str, v: &str| {
            let (k, v) = (CString::new(k).unwrap_or_default(), CString::new(v).unwrap_or_default());
            let r = (api.set)(handle, k.as_ptr(), v.as_ptr());
            if r < 0 && cfg!(feature = "testkit") {
                eprintln!("mpv option {k:?}={v:?}: {}", CStr::from_ptr((api.error)(r)).to_string_lossy());
            }
        };
        #[cfg(feature = "testkit")]
        if let Ok(log) = std::env::var("SUMIKA_MPV_LOG") {
            set("log-file", &log);
        }
        // Another graphics card of this PC.
        #[cfg(feature = "testkit")]
        if let Ok(card) = std::env::var("SUMIKA_CARD") {
            set("d3d11-adapter", &card);
        }
        set("wid", &(wid as u32).to_string());
        OPTIONS.iter().for_each(|(k, v)| set(k, v));
        options.iter().for_each(|(k, v)| set(k, v));
        let r = (api.initialize)(handle);
        if r < 0 {
            let e = CStr::from_ptr((api.error)(r)).to_string_lossy().into_owned();
            (api.destroy)(handle);
            return Err(format!("The video engine did not start: {e}"));
        }
        Ok((api, handle))
    }
}

fn listen(api: &Api, handle: Handle, leaving: &AtomicBool, tell: &impl Fn(Event)) {
    let mut second = i64::MIN;
    while !leaving.load(Ordering::Acquire) {
        // SAFETY: only this thread waits for events; what an event points to lives until the next call.
        unsafe {
            let e = &*(api.wait)(handle, 1.0);
            match e.id {
                SHUTDOWN => return,
                REPLY if e.user != 0 => drop(Box::from_raw(e.user as *mut Vec<u8>)),
                FILE_LOADED => tell(Event::Loaded),
                RESTART => tell(Event::Shown),
                END_FILE if !e.data.is_null() => {
                    let end = &*(e.data as *const RawEnd);
                    if end.reason == 4 {
                        tell(Event::Failed(CStr::from_ptr((api.error)(end.error)).to_string_lossy().into_owned()));
                    }
                }
                PROPERTY if !e.data.is_null() => {
                    let p = &*(e.data as *const RawProperty);
                    let name = CStr::from_ptr(p.name).to_string_lossy();
                    if let Some(n) = NUMBERS.iter().find(|n| **n == name) {
                        let v = (p.format == DOUBLE).then(|| *(p.data as *const f64));
                        // The time changes at every picture: the window needs it once a second.
                        if *n == "time-pos" {
                            let now = v.map_or(-1, |v| v.floor() as i64);
                            if now == second {
                                continue;
                            }
                            second = now;
                        }
                        tell(Event::Number(n, v));
                    } else if let Some(n) = TEXTS.iter().find(|n| **n == name) {
                        let v = if p.format == STRING { CStr::from_ptr(*(p.data as *const *const c_char)).to_string_lossy().into_owned() } else { String::new() };
                        tell(Event::Text(n, v));
                    }
                }
                _ => {}
            }
        }
    }
}

/// The window the video is drawn in. Disabled, so mouse and keys reach the one below.
struct Window(isize);

impl Window {
    fn inside(parent: isize) -> Result<Window, String> {
        unsafe extern "system" fn proc(h: HWND, m: u32, w: WPARAM, l: LPARAM) -> LRESULT {
            unsafe { DefWindowProcW(h, m, w, l) }
        }
        unsafe {
            let me = GetModuleHandleW(None).map_err(|e| e.message())?;
            let class = WNDCLASSW {
                lpfnWndProc: Some(proc),
                hInstance: me.into(),
                lpszClassName: w!("SumikaVideo"),
                hbrBackground: HBRUSH(GetStockObject(BLACK_BRUSH).0),
                ..Default::default()
            };
            // Fails when it is already there, which is fine.
            RegisterClassW(&class);
            let h = CreateWindowExW(
                WINDOW_EX_STYLE(0),
                w!("SumikaVideo"),
                None,
                WS_CHILD | WS_DISABLED | WS_CLIPCHILDREN,
                0,
                0,
                16,
                16,
                Some(HWND(parent as _)),
                None,
                Some(me.into()),
                None,
            )
            .map_err(|e| e.message())?;
            Ok(Window(h.0 as isize))
        }
    }

    fn place(&self, w: u32, h: u32) {
        unsafe {
            let _ = SetWindowPos(HWND(self.0 as _), Some(HWND_TOP), 0, 0, w as i32, h as i32, SWP_NOACTIVATE);
        }
    }

    fn show(&self, on: bool) {
        unsafe {
            let _ = ShowWindow(HWND(self.0 as _), if on { SW_SHOWNA } else { SW_HIDE });
        }
    }
}

// Is the graphics card really improving the picture?

/// A second of video made for this check, so it needs neither a site nor an episode.
const SAMPLE: &[u8] = include_bytes!("../assets/check.mp4");

/// Draws the same picture enlarged plainly and by the card's own upscaler: if nothing changes, the
/// card is not doing it. Slow (about two seconds): never on the thread of the interface.
pub fn card_works(file: &Path, dir: &Path, wid: isize, mode: &str) -> Result<bool, String> {
    let _ = std::fs::create_dir_all(dir);
    let sample = dir.join("check.mp4");
    std::fs::write(&sample, SAMPLE).map_err(|e| e.to_string())?;
    let options = [("pause", "yes"), ("ao", "null"), ("aid", "no")].map(|(k, v)| (k.to_string(), v.to_string()));
    let (api, handle) = start(file, wid, &options)?;
    let run = |words: &[&str]| -> Result<(), String> {
        let words = cstrings(&words.iter().map(|w| w.to_string()).collect::<Vec<_>>());
        let mut p: Vec<*const c_char> = words.iter().map(|w| w.as_ptr()).collect();
        p.push(std::ptr::null());
        match unsafe { (api.command)(handle, p.as_ptr()) } {
            r if r < 0 => Err(unsafe { CStr::from_ptr((api.error)(r)) }.to_string_lossy().into_owned()),
            _ => Ok(()),
        }
    };
    let get = |name: &CStr| unsafe {
        let v = (api.get)(handle, name.as_ptr());
        if v.is_null() {
            return String::new();
        }
        let s = CStr::from_ptr(v).to_string_lossy().into_owned();
        (api.free)(v as _);
        s
    };
    let wait = |id: c_int| {
        let end = std::time::Instant::now() + std::time::Duration::from_secs(8);
        while std::time::Instant::now() < end {
            match unsafe { (*(api.wait)(handle, 0.5)).id } {
                e if e == id => return Ok(()),
                END_FILE | SHUTDOWN => break,
                _ => {}
            }
        }
        Err("the check did not finish".to_string())
    };
    let shot = |mode: &str| -> Result<image::RgbImage, String> {
        let png = dir.join(format!("check-{mode}.png"));
        run(&["vf", "set", &format!("d3d11vpp=scale=2:scaling-mode={mode}")])?;
        run(&["seek", "0.5", "absolute+exact"])?;
        wait(RESTART)?;
        run(&["screenshot-to-file", &png.to_string_lossy(), "video"])?;
        let i = image::open(&png).map_err(|e| e.to_string())?.into_rgb8();
        let _ = std::fs::remove_file(png);
        Ok(i)
    };
    let result = (|| {
        run(&["loadfile", &sample.to_string_lossy()])?;
        wait(RESTART)?;
        if !get(c"hwdec-current").starts_with("d3d11va") {
            return Err("this graphics card cannot decode the video".into());
        }
        let (plain, card) = (shot("standard")?, shot(mode)?);
        Ok(differ(plain.as_raw(), card.as_raw()))
    })();
    unsafe { (api.destroy)(handle) };
    let _ = std::fs::remove_file(sample);
    result
}

/// More than rounding: one value in a hundred moved by over two levels.
fn differ(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).filter(|(a, b)| a.abs_diff(**b) > 2).count() * 100 > a.len()
}

/// The window for a check: hidden, and destroyed by `Hidden`'s drop on the thread that made it.
pub struct Hidden(Window);

impl Hidden {
    pub fn new(parent: isize) -> Result<Hidden, String> {
        let w = Window::inside(parent)?;
        unsafe {
            let _ = SetWindowPos(HWND(w.0 as _), None, 0, 0, 1280, 720, SWP_NOACTIVATE | SWP_NOZORDER);
        }
        Ok(Hidden(w))
    }

    pub fn id(&self) -> isize {
        self.0.0
    }
}

impl Drop for Hidden {
    fn drop(&mut self) {
        unsafe {
            let _ = DestroyWindow(HWND(self.0.0 as _));
        }
    }
}

/// Name of the main graphics card and its memory in MB.
pub fn card() -> (String, u32, u64) {
    use windows::Win32::Graphics::Dxgi::{CreateDXGIFactory1, IDXGIFactory1};
    let found = || unsafe {
        let f: IDXGIFactory1 = CreateDXGIFactory1()?;
        f.EnumAdapters1(0)?.GetDesc1()
    };
    let Ok(d) = found() else { return Default::default() };
    let name = String::from_utf16_lossy(&d.Description);
    (name.trim_end_matches('\0').to_string(), d.VendorId, (d.DedicatedVideoMemory >> 20) as u64)
}

/// Tracks of one kind ("audio", "sub") from the engine's list.
pub fn tracks<'a>(list: &'a Value, kind: &'a str) -> impl Iterator<Item = &'a Value> {
    list.as_array().into_iter().flatten().filter(move |t| t["type"] == kind)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_picture_must_really_change() {
        let a = vec![100u8; 1000];
        let mut b = a.clone();
        assert!(!differ(&a, &b));
        b.iter_mut().for_each(|v| *v += 1); // rounding
        assert!(!differ(&a, &b));
        b[..20].fill(140);
        assert!(differ(&a, &b));
        assert!(!differ(&a, &b[..999]));
    }
}
