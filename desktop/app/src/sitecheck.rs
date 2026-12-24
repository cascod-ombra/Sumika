//! The "are you human?" check some sites ask for. The person passes it by hand, in a small browser
//! window (WebView2, part of Windows 11); Sumika then uses the cookies the site gave, with the same
//! browser name, as any browser would. The window is a separate process, `Sumika.exe --site-check`,
//! so nothing of the browser is loaded, or stays in memory, when it is not needed.

use serde_json::{Value, json};
use std::cell::RefCell;
use std::collections::HashMap;
use std::io::{Error, ErrorKind, Read};
use std::path::Path;
use std::process::{Child, Command, Stdio};
use std::sync::{Arc, Mutex};
use webview2_com::Microsoft::Web::WebView2::Win32::*;
use webview2_com::*;
use windows::Win32::Foundation::*;
use windows::Win32::Graphics::Gdi::{COLOR_WINDOW, HBRUSH};
use windows::Win32::System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx};
use windows::Win32::System::LibraryLoader::{GetModuleHandleW, GetProcAddress, LoadLibraryW};
use windows::Win32::UI::HiDpi::*;
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{HRESULT, HSTRING, Interface, PCWSTR, PWSTR, s, w};

/// A check a site asked for: its address and, if the extension calls itself something else, the name used.
#[derive(Clone, Debug, PartialEq)]
pub struct Check {
    pub url: String,
    pub agent: String,
}

static ASKED: Mutex<Option<HashMap<String, Check>>> = Mutex::new(None);

const ASK: &str = " wants to check that you are human.";

/// The host of an address extensions may send the person to: a site, not a device at home.
pub fn site(url: &str) -> Option<&str> {
    let rest = url.strip_prefix("https://").or_else(|| url.strip_prefix("http://"))?;
    let authority = rest.split(['/', '?', '#', '\\']).next()?;
    let (host, port) = authority.split_once(':').unwrap_or((authority, ""));
    // "trusted.com:x@other.com" opens other.com.
    if !port.chars().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let named = host.contains('.')
        && host.chars().all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-')
        // A name ends with letters, a number address does not.
        && host.rsplit('.').next().is_some_and(|t| t.starts_with(|c: char| c.is_ascii_alphabetic()))
        && ![".localhost", ".local", ".lan", ".home", ".internal", ".arpa"].iter().any(|t| host.to_ascii_lowercase().ends_with(t));
    (named || (cfg!(feature = "testkit") && host == "localhost")).then_some(host)
}

/// The message for an error of the host that asks for a check, if it is one.
pub fn message(error: &str) -> Option<String> {
    let rest = &error[error.find("SITE_CHECK ")? + 11..];
    let (url, agent) = rest.split_once(' ').unwrap_or((rest, ""));
    let host = site(url)?;
    let check = Check { url: url.into(), agent: agent.trim().into() };
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().insert(host.into(), check);
    Some(format!("{host}{ASK}"))
}

/// Whether a message shown to the person is one of the above.
pub fn is_check(message: &str) -> bool {
    message.ends_with(ASK)
}

pub fn asked(message: &str) -> Option<Check> {
    let host = message.strip_suffix(ASK)?;
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).as_ref()?.get(host).cloned()
}

/// The window, seen from the app. Closing the app closes it.
#[derive(Clone, Default)]
pub struct Window(Arc<Mutex<Option<Child>>>);

impl Window {
    pub fn close(&self) {
        if let Some(c) = self.0.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
            let _ = c.kill();
        }
    }

    /// Opens the window and waits for the person. Ok(None): closed before the end.
    /// Otherwise {"agent": "...", "cookies": [...]}.
    pub fn open(&self, check: &Check, profile: &Path) -> std::result::Result<Option<Value>, String> {
        let fail = |e: Error| format!("The check could not be opened. {e}");
        let mut out = {
            let mut slot = self.0.lock().unwrap_or_else(|e| e.into_inner());
            let exe = std::env::current_exe().map_err(fail)?;
            let alone = crate::confine::starting();
            let child = Command::new(exe)
                .arg("--site-check")
                .args([&check.url, &check.agent])
                .arg(profile)
                .stdin(Stdio::null())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .spawn();
            drop(alone);
            let mut child = child.map_err(fail)?;
            let out = child.stdout.take();
            *slot = Some(child);
            out.ok_or_else(|| fail(ErrorKind::BrokenPipe.into()))?
        };
        let mut text = Vec::new();
        let _ = out.read_to_end(&mut text);
        if let Some(mut c) = self.0.lock().unwrap_or_else(|e| e.into_inner()).take() {
            let _ = c.wait();
        }
        let Ok(v) = serde_json::from_slice::<Value>(&text) else { return Ok(None) };
        match v["error"].as_str() {
            Some(e) => Err(e.into()),
            None => Ok(Some(v)),
        }
    }
}

/// `cookies` after a check: the new ones of a site replace its old ones, and expired ones leave.
pub fn merge(old: &Value, new: &Value, now: f64) -> Value {
    let list = |v: &Value| v.as_array().cloned().unwrap_or_default();
    let key = |c: &Value| (c["domain"].to_string(), c["name"].to_string(), c["path"].to_string());
    let fresh = list(new);
    let mut all: Vec<Value> = list(old).into_iter().filter(|c| !fresh.iter().any(|f| key(f) == key(c))).collect();
    all.extend(fresh);
    all.retain(|c| c["expires"].as_f64().is_some_and(|e| e > now));
    Value::Array(all)
}

// From here on, the separate process.

/// `--site-check URL AGENT PROFILE`: shows the site and prints the result, or nothing if closed.
pub fn main(args: &[String]) {
    let [url, agent, profile] = args else { return };
    if site(url).is_none() {
        return;
    }
    let result = match show(url, agent, profile) {
        Ok(r) => r,
        Err(e) if no_browser(&e) => {
            Some(json!({ "error": "The check needs Microsoft Edge WebView2, which is missing. Install it from Microsoft's site, then try again." }))
        }
        Err(e) => Some(json!({ "error": format!("The check could not be opened. {}", e.message()) })),
    };
    if let Some(r) = result {
        println!("{r}");
    }
}

#[derive(Default)]
struct State {
    controller: Option<ICoreWebView2Controller>,
    result: Option<Value>,
    /// The clearances sites had given before: they were not enough, only a new one counts.
    old: Vec<String>,
    /// Status of the page now open.
    status: i32,
    asking: bool,
}

thread_local!(static STATE: RefCell<State> = RefCell::default());

type R<T> = windows::core::Result<T>;

unsafe extern "system" fn on_message(window: HWND, message: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    unsafe {
        match message {
            WM_SIZE => {
                let c = STATE.with(|s| s.try_borrow().ok().and_then(|s| s.controller.clone()));
                if let Some(c) = c {
                    let _ = fit(window, &c);
                }
                LRESULT(0)
            }
            WM_DPICHANGED => {
                let r = *(lp.0 as *const RECT);
                let _ = SetWindowPos(window, None, r.left, r.top, r.right - r.left, r.bottom - r.top, SWP_NOZORDER | SWP_NOACTIVATE);
                LRESULT(0)
            }
            // Some checks finish without loading the page again: look at the cookies every second.
            WM_TIMER => {
                let c = STATE.with(|s| s.try_borrow().ok().and_then(|s| s.controller.clone()));
                if let Some(view) = c.and_then(|c| c.CoreWebView2().ok()) {
                    look(window, &view);
                }
                LRESULT(0)
            }
            WM_DESTROY => {
                PostQuitMessage(0);
                LRESULT(0)
            }
            _ => DefWindowProcW(window, message, wp, lp),
        }
    }
}

pub unsafe fn fit(window: HWND, c: &ICoreWebView2Controller) -> R<()> {
    let mut r = RECT::default();
    unsafe {
        GetClientRect(window, &mut r)?;
        c.SetBounds(r)
    }
}

fn show(url: &str, agent: &str, profile: &str) -> R<Option<Value>> {
    unsafe {
        let _ = SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        CoInitializeEx(None, COINIT_APARTMENTTHREADED).ok()?;
        let module: HINSTANCE = GetModuleHandleW(None)?.into();
        let class = WNDCLASSW {
            lpfnWndProc: Some(on_message),
            hInstance: module,
            hIcon: LoadIconW(Some(module), PCWSTR(1 as _)).unwrap_or_default(),
            hCursor: LoadCursorW(None, IDC_ARROW)?,
            hbrBackground: HBRUSH((COLOR_WINDOW.0 + 1) as _),
            lpszClassName: w!("SumikaSiteCheck"),
            ..Default::default()
        };
        RegisterClassW(&class);
        let k = GetDpiForSystem() as i32;
        let title = HSTRING::from(format!("{} – pass the check, this window then closes by itself", site(url).unwrap_or_default()));
        let window = CreateWindowExW(
            WINDOW_EX_STYLE(0),
            class.lpszClassName,
            &title,
            WS_OVERLAPPEDWINDOW,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            900 * k / 96,
            700 * k / 96,
            None,
            None,
            Some(module),
            None,
        )?;
        let _ = ShowWindow(window, SW_SHOWNORMAL);
        let _ = SetForegroundWindow(window);

        create(window, url.into(), agent.into(), profile)?;
        let mut m = MSG::default();
        while GetMessageW(&mut m, None, 0, 0).0 > 0 {
            let _ = TranslateMessage(&m);
            DispatchMessageW(&m);
        }
        let (controller, result) = STATE.with(|s| {
            let mut s = s.borrow_mut();
            (s.controller.take(), s.result.take())
        });
        if let Some(c) = controller {
            let _ = c.Close();
        }
        Ok(result)
    }
}

fn failed(window: HWND, e: windows::core::Error) {
    STATE.with(|s| s.borrow_mut().result = Some(json!({ "error": format!("The check could not be opened. {}", e.message()) })));
    let _ = unsafe { DestroyWindow(window) };
}

/// The browser of Windows, with its data in `profile`. The loader is opened by hand: linked as usual,
/// Sumika itself would load it at every start.
pub unsafe fn environment(profile: &str, options: Option<ICoreWebView2EnvironmentOptions>, then: impl FnOnce(R<ICoreWebView2Environment>) + 'static) -> R<()> {
    type Create = unsafe extern "system" fn(PCWSTR, PCWSTR, *mut core::ffi::c_void, *mut core::ffi::c_void) -> HRESULT;
    let loader = std::env::current_exe()?.with_file_name("WebView2Loader.dll");
    unsafe {
        let loader = LoadLibraryW(&HSTRING::from(loader.as_path()))
            .map_err(|_| windows::core::Error::new(E_FAIL, "WebView2Loader.dll is missing from Sumika's folder."))?;
        let f = GetProcAddress(loader, s!("CreateCoreWebView2EnvironmentWithOptions")).ok_or_else(windows::core::Error::from_thread)?;
        let f: Create = std::mem::transmute(f);
        let done = CreateCoreWebView2EnvironmentCompletedHandler::create(Box::new(move |r, env| {
            then(r.and_then(|_| env.ok_or_else(|| E_FAIL.into())));
            Ok(())
        }));
        let options = options.as_ref().map_or(std::ptr::null_mut(), |o| o.as_raw());
        f(PCWSTR::null(), PCWSTR(HSTRING::from(profile).as_ptr()), options, done.as_raw()).ok()
    }
}

/// Whether an error says that Windows has no browser to offer.
pub fn no_browser(e: &windows::core::Error) -> bool {
    e.code() == HRESULT::from_win32(ERROR_FILE_NOT_FOUND.0)
}

unsafe fn create(window: HWND, url: String, agent: String, profile: &str) -> R<()> {
    let then = move |env: R<ICoreWebView2Environment>| {
        let ok = env.and_then(|env| {
            let done = CreateCoreWebView2ControllerCompletedHandler::create(Box::new(move |r, c| {
                if let Err(e) = r.and_then(|_| c.ok_or_else(|| E_FAIL.into())).and_then(|c| unsafe { ready(window, c, &url, &agent) }) {
                    failed(window, e);
                }
                Ok(())
            }));
            unsafe { env.CreateCoreWebView2Controller(window, &done) }
        });
        if let Err(e) = ok {
            failed(window, e);
        }
    };
    unsafe { environment(profile, None, then) }
}

unsafe fn ready(window: HWND, controller: ICoreWebView2Controller, url: &str, agent: &str) -> R<()> {
    unsafe {
        fit(window, &controller)?;
        let view = controller.CoreWebView2()?;
        STATE.with(|s| s.borrow_mut().controller = Some(controller));
        let settings = view.Settings()?;
        settings.SetAreDevToolsEnabled(false)?;
        if !agent.is_empty() {
            settings.cast::<ICoreWebView2Settings2>()?.SetUserAgent(&HSTRING::from(agent))?;
        }
        let mut token = 0;
        // Only this page, in this window: no pop-ups, no downloads, no camera or position.
        view.add_NewWindowRequested(&NewWindowRequestedEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetHandled(true)))), &mut token)?;
        view.add_PermissionRequested(
            &PermissionRequestedEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetState(COREWEBVIEW2_PERMISSION_STATE_DENY)))),
            &mut token,
        )?;
        view.cast::<ICoreWebView2_4>()?
            .add_DownloadStarting(&DownloadStartingEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetCancel(true)))), &mut token)?;
        view.add_NavigationCompleted(
            &NavigationCompletedEventHandler::create(Box::new(move |view, a| {
                let mut status = 0;
                if let Some(a) = a.and_then(|a| a.cast::<ICoreWebView2NavigationCompletedEventArgs2>().ok()) {
                    a.HttpStatusCode(&mut status)?;
                }
                STATE.with(|s| s.borrow_mut().status = status);
                if let Some(v) = view {
                    look(window, &v);
                }
                Ok(())
            })),
            &mut token,
        )?;
        // A site may send elsewhere, but not to a device at home.
        view.add_NavigationStarting(
            &NavigationStartingEventHandler::create(Box::new(|_, a| {
                let Some(a) = a else { return Ok(()) };
                let mut to = PWSTR::null();
                a.Uri(&mut to)?;
                a.SetCancel(site(&take_pwstr(to)).is_none())
            })),
            &mut token,
        )?;
        let url = HSTRING::from(url);
        let v = view.clone();
        // What was there before is noted first, then the page opens.
        cookies(&view, move |all| {
            STATE.with(|s| s.borrow_mut().old = clearances(&all));
            let _ = v.Navigate(&url);
            SetTimer(Some(window), 1, 1000, None);
        })
    }
}

fn clearances(all: &[Value]) -> Vec<String> {
    all.iter().filter(|c| c["name"] == "cf_clearance").filter_map(|c| c["value"].as_str().map(Into::into)).collect()
}

/// The cookies `url` would get.
fn of_page(all: Vec<Value>, url: &str) -> Vec<Value> {
    let host = site(url).unwrap_or_default().to_ascii_lowercase();
    let mine = |c: &Value| {
        let d = c["domain"].as_str().unwrap_or_default().to_ascii_lowercase();
        match d.strip_prefix('.') {
            Some(d) => host == d || host.ends_with(&format!(".{d}")),
            None => host == d,
        }
    };
    all.into_iter().filter(mine).collect()
}

/// Every cookie of the profile.
unsafe fn cookies(view: &ICoreWebView2, then: impl FnOnce(Vec<Value>) + 'static) -> R<()> {
    let done = CallDevToolsProtocolMethodCompletedHandler::create(Box::new(move |_, text| {
        let all: Value = serde_json::from_str(&text).unwrap_or_default();
        then(all["cookies"].as_array().cloned().unwrap_or_default());
        Ok(())
    }));
    unsafe { view.CallDevToolsProtocolMethod(w!("Storage.getCookies"), w!("{}"), &done) }
}

/// Ends if the check is passed: the site shows its page, or gave a new clearance.
unsafe fn look(window: HWND, view: &ICoreWebView2) {
    let busy = STATE.with(|s| {
        let mut s = s.borrow_mut();
        s.asking || s.status == 0 || { s.asking = true; false }
    });
    if busy {
        return;
    }
    let v = view.clone();
    let asked = unsafe {
        cookies(view, move |all| {
            let mut url = PWSTR::null();
            let _ = v.Source(&mut url);
            let all = of_page(all, &take_pwstr(url));
            let passed = STATE.with(|s| {
                let mut s = s.borrow_mut();
                s.asking = false;
                !matches!(s.status, 403 | 429 | 503) || clearances(&all).iter().any(|c| !s.old.contains(c))
            });
            if !passed {
                return;
            }
            let mut agent = PWSTR::null();
            let _ = v.Settings().and_then(|s| s.cast::<ICoreWebView2Settings2>()).and_then(|s| s.UserAgent(&mut agent));
            let day = now() + 86400.0;
            let list: Vec<Value> = all
                .iter()
                .map(|c| {
                    // Those meant to end with the browser are kept a day.
                    let expires = c["expires"].as_f64().filter(|e| *e > 0.0).unwrap_or(day);
                    json!({ "name": c["name"], "value": c["value"], "domain": c["domain"], "path": c["path"],
                        "secure": c["secure"], "httpOnly": c["httpOnly"], "expires": expires })
                })
                .collect();
            STATE.with(|s| s.borrow_mut().result = Some(json!({ "agent": take_pwstr(agent), "cookies": list })));
            let _ = DestroyWindow(window);
        })
    };
    if asked.is_err() {
        STATE.with(|s| s.borrow_mut().asking = false);
    }
}

pub fn now() -> f64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0.0, |d| d.as_secs_f64())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checks_open_only_sites() {
        assert_eq!(message("IOException: SITE_CHECK https://a.com/x?y=1").as_deref(), Some("a.com wants to check that you are human."));
        assert!(is_check("a.com wants to check that you are human."));
        assert_eq!(asked("a.com wants to check that you are human."), Some(Check { url: "https://a.com/x?y=1".into(), agent: "".into() }));
        message("SITE_CHECK https://b.com/ My Browser 1.0");
        assert_eq!(asked("b.com wants to check that you are human.").unwrap().agent, "My Browser 1.0");
        for bad in ["http://192.168.1.1/", "http://127.1/", "http://0x7f.0x1/", "file:///C:/x", "http://[::1]/", "http://router/", "http://nas.local/", "https://a.com@10.0.0.1/", "https://a.com:x@b.com/", "https://a.com:1@b.com/", "javascript:1", ""] {
            assert_eq!(site(bad), None, "{bad}");
        }
        assert!(!is_check("No connection.") && asked("No connection.").is_none());
    }

    #[test]
    fn cookies_of_a_new_check_replace_the_old() {
        let c = |n: &str, v: &str, e: f64| json!({ "name": n, "value": v, "domain": ".a.com", "path": "/", "expires": e });
        let old = json!([c("x", "1", 50.0), c("y", "1", 5.0), c("z", "1", 50.0)]);
        let all = merge(&old, &json!([c("x", "2", 60.0)]), 10.0);
        assert_eq!(all, json!([c("z", "1", 50.0), c("x", "2", 60.0)]));
        assert_eq!(merge(&Value::Null, &Value::Null, 0.0), json!([]));
    }
}
