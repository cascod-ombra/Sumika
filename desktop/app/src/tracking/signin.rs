//! Signing in: the person does it on the service's own page, in a window of its own (WebView2), a separate process as
//! for the checks of sites. Its browser starts empty and is deleted afterwards. The service then sends to an address
//! of ours, `sumika://...`, which is caught there and comes back through the pipe: it opens the account, so it is
//! never on a command line, in a file or in a message. Nothing else of the pages is read.

use super::api::{self, Api, session};
use super::store::{Service, Session};
use crate::sitecheck::{environment, fit, no_browser, site};
use serde_json::{Value, json};
use std::cell::RefCell;
use std::collections::HashMap;
use std::io::{BufRead, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;
use webview2_com::Microsoft::Web::WebView2::Win32::*;
use webview2_com::*;
use windows::Win32::Foundation::*;
use windows::Win32::Graphics::Gdi::{COLOR_WINDOW, HBRUSH};
use windows::Win32::System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::Threading::{OpenProcess, PROCESS_SYNCHRONIZE, WaitForSingleObject};
use windows::Win32::UI::HiDpi::*;
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{HSTRING, Interface, PCWSTR, PWSTR, w};

/// How long a sign-in may take.
pub fn life() -> Duration {
    #[cfg(feature = "testkit")]
    if let Some(s) = std::env::var("SUMIKA_TRACK_LIFE").ok().and_then(|s| s.parse().ok()) {
        return Duration::from_secs(s);
    }
    Duration::from_secs(15 * 60)
}

/// Reads the address the service sent back to, if it is ours, for this sign-in, and good.
pub fn parse(service: Service, url: &str, state: &str) -> Option<HashMap<String, String>> {
    let rest = url.strip_prefix("sumika://")?.strip_prefix(service.back())?;
    let (query, fragment) = rest.split_once('#').map_or((rest, None), |(q, f)| (q, Some(f)));
    // Nothing between the name and the values.
    if !query.is_empty() && !query.starts_with('?') {
        return None;
    }
    let payload = if service == Service::Mal { query.strip_prefix('?')? } else { fragment? };
    let mut all = HashMap::new();
    for pair in payload.split('&') {
        let (k, v) = pair.split_once('=')?;
        let read = |s: &str| url::form_urlencoded::parse(format!("={s}").as_bytes()).next().map(|(_, v)| v.into_owned()).unwrap_or_default();
        if all.insert(read(k), read(v)).is_some() {
            return None;
        }
    }
    let has = |k: &str| all.get(k).is_some_and(|v| !v.trim().is_empty());
    let good = !state.is_empty()
        && all.get("state").is_some_and(|s| s == state)
        && !all.contains_key("error")
        && has(if service == Service::Mal { "code" } else { "access_token" });
    good.then_some(all)
}

/// The window, seen from the app. It closes when its input ends, so also when the app goes away.
#[derive(Clone, Default)]
pub struct Window(Arc<Mutex<Slot>>);

#[derive(Default)]
struct Slot {
    closed: bool,
    input: Option<ChildStdin>,
    child: Option<Child>,
}

impl Window {
    pub fn close(&self) {
        let mut s = self.lock();
        s.closed = true;
        // By itself its browser leaves nothing running. By force only if it does not answer.
        if s.input.take().is_some() {
            let w = self.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_secs(4));
                if let Some(c) = w.lock().child.as_mut() {
                    let _ = c.kill();
                }
            });
        }
    }

    fn lock(&self) -> MutexGuard<'_, Slot> {
        self.0.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn closed(&self) -> bool {
        self.lock().closed
    }

    /// Opens the page and waits for the person. Ok(None): closed before the end. Otherwise the address it came back to.
    fn open(&self, service: Service, start: &str, profile: &Path) -> std::result::Result<Option<String>, String> {
        let fail = |e: std::io::Error| format!("The sign-in could not be opened. {e}");
        let mut out = {
            let mut slot = self.lock();
            if slot.closed {
                return Ok(None);
            }
            let exe = std::env::current_exe().map_err(fail)?;
            let alone = crate::confine::starting();
            let child =
                Command::new(exe).arg("--track-login").arg(service.key()).arg(profile).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null()).spawn();
            drop(alone);
            let mut child = child.map_err(fail)?;
            let (input, out) = (child.stdin.take(), child.stdout.take());
            slot.child = Some(child);
            let (Some(mut input), Some(out)) = (input, out) else { return Err("The sign-in could not be opened.".into()) };
            input.write_all(format!("{start}\n").as_bytes()).map_err(fail)?;
            slot.input = Some(input);
            out
        };
        let mut text = Vec::new();
        let _ = out.by_ref().take(256 * 1024).read_to_end(&mut text);
        let child = {
            let mut slot = self.lock();
            slot.input = None;
            slot.child.take()
        };
        if let Some(mut c) = child {
            let _ = c.wait();
        }
        let Ok(v) = serde_json::from_slice::<Value>(&text) else { return Ok(None) };
        match v["error"].as_str() {
            Some(e) => Err(e.into()),
            None => Ok(v["to"].as_str().map(Into::into)),
        }
    }
}

/// Whose account it is, and what opens it.
pub struct Signed {
    pub owner: i64,
    pub name: String,
    pub session: Session,
}

/// The whole sign-in. Ok(None): the person closed the window.
pub fn run(api: &Api, window: &Window, profile: &Path) -> std::result::Result<Option<Signed>, String> {
    let label = api.service.label();
    let (Some(state), Some(verifier)) = (super::secret::nonce(), super::secret::nonce()) else { return Err("Windows gave no random numbers. Try again.".into()) };
    let begun = std::time::Instant::now();
    std::fs::create_dir_all(profile).map_err(|e| format!("The sign-in could not be opened. {e}"))?;
    let back = window.open(api.service, &api.sign_in(&state, &verifier), profile);
    let late = begun.elapsed() >= life();
    let Some(back) = back? else { return if late && !window.closed() { Err("The sign-in took too long. Try again.".into()) } else { Ok(None) } };
    if late {
        return Err("The sign-in took too long. Try again.".into());
    }
    let refused = || format!("{label} did not accept the sign-in. Try again.");
    let got = parse(api.service, &back, &state).ok_or_else(refused)?;
    let why = |e| match e {
        api::Oops::Login => refused(),
        api::Oops::Slow(s) => format!("{label} is busy. Try again in {s} seconds."),
        api::Oops::Offline => format!("{label} could not be reached. Check your connection and try again."),
        _ => format!("{label} did not answer as expected. Try again later."),
    };
    let new = match api.service {
        Service::Mal => api.exchange(&got["code"], &verifier).map_err(why)?,
        Service::AniList => {
            let v = json!({ "access_token": got["access_token"], "expires_in": got.get("expires_in") });
            session(&v).ok_or_else(refused)?
        }
    };
    if api.service == Service::Mal && new.refresh.is_empty() {
        return Err(refused());
    }
    // The page cannot be used twice: a short cut of the network must not waste it.
    let mut who = api.who(&new.token);
    for _ in 0..2 {
        if who == Err(api::Oops::Offline) && !window.closed() {
            std::thread::sleep(Duration::from_secs(2));
            who = api.who(&new.token);
        }
    }
    let (owner, name) = who.map_err(why)?;
    Ok((!window.closed()).then_some(Signed { owner, name, session: new }))
}

pub const PATIENCE: Duration = Duration::from_secs(10);

/// Deletes what the browser left: Windows frees its files a little after its end, and one stopped while it was
/// starting may still make some. So it has to stay gone for a second.
pub fn forget(profile: PathBuf, patience: Duration) {
    let start = std::time::Instant::now();
    let mut gone = 0;
    while start.elapsed() < patience {
        let _ = std::fs::remove_dir_all(&profile);
        gone = if profile.exists() { 0 } else { gone + 1 };
        if gone == 4 {
            return;
        }
        std::thread::sleep(Duration::from_millis(250));
    }
}

// From here on, the separate process.

/// `--track-login SERVICE PROFILE`, with the first address on the input: prints the address it came back to, or
/// nothing if closed. It ends with the input, that is with the app.
pub fn main(args: &[String]) {
    let [service, profile] = args else { return };
    let service = if service == Service::Mal.key() { Service::Mal } else { Service::AniList };
    let mut start = String::new();
    if std::io::stdin().lock().read_line(&mut start).is_err() || !web(start.trim()) {
        return;
    }
    let result = match show(service, start.trim(), profile) {
        Ok(None) => return,
        Ok(Some(to)) => json!({ "to": to }),
        Err(e) if no_browser(&e) => {
            json!({ "error": "Signing in needs Microsoft Edge WebView2, which is missing. Install it from Microsoft's site, then try again." })
        }
        Err(e) => json!({ "error": format!("The sign-in could not be opened. {}", e.message()) }),
    };
    println!("{result}");
}

/// Pages that may open: the service, and the ones it signs in with, always over https.
fn web(url: &str) -> bool {
    url == "about:blank" || (url.starts_with("https://") || cfg!(feature = "testkit") && url.starts_with("http://localhost:")) && site(url).is_some()
}

#[derive(Default)]
struct State {
    controller: Option<ICoreWebView2Controller>,
    result: Option<windows::core::Result<String>>,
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
            // The time is over.
            WM_TIMER => {
                let _ = DestroyWindow(window);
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

fn title(service: Service, url: &str) -> HSTRING {
    // Where the password is being typed must be plain to see.
    HSTRING::from(match site(url) {
        Some(host) => format!("{host} – sign in to {} for Sumika", service.label()),
        None => format!("Sign in to {} for Sumika", service.label()),
    })
}

fn show(service: Service, url: &str, profile: &str) -> R<Option<String>> {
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
            lpszClassName: w!("SumikaSignIn"),
            ..Default::default()
        };
        RegisterClassW(&class);
        let k = GetDpiForSystem() as i32;
        let size = (900 * k / 96, 760 * k / 96);
        let window = CreateWindowExW(
            WINDOW_EX_STYLE(0),
            class.lpszClassName,
            &title(service, url),
            WS_OVERLAPPEDWINDOW,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            size.0,
            size.1,
            None,
            None,
            Some(module),
            None,
        )?;
        let _ = ShowWindow(window, SW_SHOWNORMAL);
        let _ = SetForegroundWindow(window);
        SetTimer(Some(window), 1, life().as_millis() as u32, None);
        // The input ends when the app does.
        let at = window.0 as usize;
        std::thread::spawn(move || {
            let _ = std::io::copy(&mut std::io::stdin().lock(), &mut std::io::sink());
            let _ = PostMessageW(Some(HWND(at as _)), WM_CLOSE, WPARAM(0), LPARAM(0));
        });

        create(window, service, url.into(), profile)?;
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
            let mut id = 0;
            let _ = c.CoreWebView2().and_then(|v| v.BrowserProcessId(&mut id));
            let browser = OpenProcess(PROCESS_SYNCHRONIZE, false, id);
            let _ = c.Close();
            // Until the browser has ended its files cannot be deleted.
            if let Ok(b) = browser {
                WaitForSingleObject(b, 5000);
                let _ = CloseHandle(b);
            }
        }
        result.transpose()
    }
}

/// The first result counts; the window has no more to do.
fn done(window: HWND, r: R<String>) {
    STATE.with(|s| {
        s.borrow_mut().result.get_or_insert(r);
    });
    // Not from inside an event of the browser.
    let _ = unsafe { PostMessageW(Some(window), WM_CLOSE, WPARAM(0), LPARAM(0)) };
}

unsafe fn create(window: HWND, service: Service, url: String, profile: &str) -> R<()> {
    let then = move |env: R<ICoreWebView2Environment>| {
        let ok = env.and_then(|env| unsafe {
            let env: ICoreWebView2Environment10 = env.cast()?;
            let options = env.CreateCoreWebView2ControllerOptions()?;
            // In memory only, as far as the browser can.
            options.SetIsInPrivateModeEnabled(true)?;
            let made = CreateCoreWebView2ControllerCompletedHandler::create(Box::new(move |r, c| {
                if let Err(e) = r.and_then(|_| c.ok_or_else(|| E_FAIL.into())).and_then(|c| ready(window, service, c, &url)) {
                    done(window, Err(e));
                }
                Ok(())
            }));
            env.CreateCoreWebView2ControllerWithOptions(window, &options, &made)
        });
        if let Err(e) = ok {
            done(window, Err(e));
        }
    };
    unsafe { environment(profile, None, then) }
}

fn text(f: impl FnOnce(*mut PWSTR) -> R<()>) -> String {
    let mut s = PWSTR::null();
    if f(&mut s).is_err() { String::new() } else { take_pwstr(s) }
}

/// The `state` of an address, which says which sign-in it is about.
fn state_of(url: &str) -> Option<&str> {
    url.split(['?', '#', '&']).skip(1).find_map(|p| p.strip_prefix("state="))
}

/// The answer to the sign-in begun at `start`, good or not: that is for the app to say. Any page could send another one.
pub(super) fn answers(service: Service, start: &str, url: &str) -> bool {
    let to = url.strip_prefix("sumika://").and_then(|u| u.strip_prefix(service.back()));
    to.is_some_and(|rest| rest.starts_with(['?', '#'])) && state_of(start).is_some_and(|s| !s.is_empty() && state_of(url) == Some(s))
}

unsafe fn ready(window: HWND, service: Service, controller: ICoreWebView2Controller, url: &str) -> R<()> {
    unsafe {
        fit(window, &controller)?;
        let view = controller.CoreWebView2()?;
        STATE.with(|s| s.borrow_mut().controller = Some(controller));
        let settings = view.Settings()?;
        settings.SetAreDevToolsEnabled(false)?;
        settings.SetAreHostObjectsAllowed(false)?;
        settings.SetIsWebMessageEnabled(false)?;
        let s4 = settings.cast::<ICoreWebView2Settings4>()?;
        s4.SetIsPasswordAutosaveEnabled(false)?;
        s4.SetIsGeneralAutofillEnabled(false)?;
        let mut token = 0;
        // Our own address ends the sign-in, wherever it is seen first.
        let start = url.to_string();
        let caught = move |to: &str| {
            if answers(service, &start, to) {
                done(window, Ok(to.into()));
            }
        };
        let caught = std::rc::Rc::new(caught);
        let seen = caught.clone();
        view.add_NavigationStarting(
            &NavigationStartingEventHandler::create(Box::new(move |_, a| {
                let Some(a) = a else { return Ok(()) };
                let to = text(|p| a.Uri(p));
                seen(&to);
                a.SetCancel(!web(&to))
            })),
            &mut token,
        )?;
        let seen = caught.clone();
        view.cast::<ICoreWebView2_18>()?.add_LaunchingExternalUriScheme(
            &LaunchingExternalUriSchemeEventHandler::create(Box::new(move |_, a| {
                let Some(a) = a else { return Ok(()) };
                seen(&text(|p| a.Uri(p)));
                a.SetCancel(true)
            })),
            &mut token,
        )?;
        // One window: what would open another goes on in this one, if the person pressed something. A page that does it
        // by itself could put another one in the place where the password is typed.
        view.add_NewWindowRequested(
            &NewWindowRequestedEventHandler::create(Box::new(move |view, a| {
                let (Some(view), Some(a)) = (view, a) else { return Ok(()) };
                a.SetHandled(true)?;
                let to = text(|p| a.Uri(p));
                caught(&to);
                let mut pressed = Default::default();
                a.IsUserInitiated(&mut pressed)?;
                if pressed.as_bool() && web(&to) {
                    view.Navigate(&HSTRING::from(to))?;
                }
                Ok(())
            })),
            &mut token,
        )?;
        view.add_PermissionRequested(
            &PermissionRequestedEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetState(COREWEBVIEW2_PERMISSION_STATE_DENY)))),
            &mut token,
        )?;
        view.cast::<ICoreWebView2_4>()?
            .add_DownloadStarting(&DownloadStartingEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetCancel(true)))), &mut token)?;
        view.add_SourceChanged(
            &SourceChangedEventHandler::create(Box::new(move |view, _| {
                let Some(view) = view else { return Ok(()) };
                let _ = SetWindowTextW(window, &title(service, &text(|p| view.Source(p))));
                Ok(())
            })),
            &mut token,
        )?;
        view.Navigate(&HSTRING::from(url))
    }
}
