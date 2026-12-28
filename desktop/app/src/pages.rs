//! The pages extensions open, `Sumika.exe --pages PROFILE`: Android's WebView on top of the browser of Windows
//! (WebView2). A separate process that `browser.rs` starts at the first need, on a desktop that is never on
//! screen. It takes one order a line from its input and says what happens on its output, both JSON.
//!
//! The orders come from extensions, so from strangers, and so do the pages. The pages of an extension have a
//! profile of their own, deleted when the process ends. A page goes only to the internet, through `proxy.rs`; it
//! has no downloads, windows, dialogs, permissions or sound, and limits on time and on what it may send. Checks
//! that ask whether somebody is human are never passed here: the page stops, and the person is asked to do it
//! (`sitecheck.rs`).

use crate::proxy::{PROOF, Proxy};
use crate::sitecheck::{environment, no_browser};
use serde_json::{Value, json};
use std::cell::RefCell;
use std::collections::{BTreeMap, HashMap, VecDeque};
use std::io::{BufRead, BufReader, Read, Write};
use std::sync::mpsc::{Receiver, sync_channel};
use std::time::{Duration, Instant};
use webview2_com::Microsoft::Web::WebView2::Win32::*;
use webview2_com::*;
use windows::Win32::Foundation::*;
use windows::Win32::System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::UI::Shell::SHCreateMemStream;
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{BOOL, HSTRING, Interface, PWSTR, w};

/// Pages open at the same time; the others wait for their turn.
const AT_ONCE: usize = 2;
/// Longer than an extension may take to answer.
const MAX_LIFE: Duration = Duration::from_secs(150);
const MAX_ORDERS: usize = 5000;
/// The longest line accepted or sent.
pub const MAX_LINE: u64 = 48 << 20;
/// One message or result of a page, and all of them together.
const MAX_MESSAGE: usize = 16 << 20;
const MAX_SENT: usize = 192 << 20;
/// Messages a page may send in a burst, and then in a second.
const BURST: f64 = 3000.0;
const RATE: f64 = 500.0;
const MAX_WAITING: usize = 500;
const MAX_COOKIES: usize = 300;
/// Bytes of a page without an address: the browser takes no more.
const MAX_NAMELESS: usize = 2 << 20;

const MISSING: &str = "This source needs Microsoft Edge WebView2, which is missing. Install it from Microsoft's site, then try again.";

type R<T> = windows::core::Result<T>;

struct Page {
    order: u64,
    window: HWND,
    controller: Option<ICoreWebView2Controller>,
    view: Option<ICoreWebView2>,
    started: Option<Instant>,
    asked: Instant,
    /// Opening the address that proves the proxy is in use, before anything else.
    proving: bool,
    size: (i32, i32),
    /// Pages with the same one, of the same extension, share cookies and storage.
    profile: String,
    agent: String,
    orders: VecDeque<Value>,
    /// Orders not finished yet that must be before a page opens.
    busy: u32,
    block_images: bool,
    /// The extension wants to see every request, and may answer it.
    watch: bool,
    /// The address of the page, without what follows "#".
    at: String,
    /// What to show in place of the next page asked for: its address is only a name.
    data: Option<(Vec<u8>, String)>,
    /// Shown without an address.
    nameless: bool,
    bridges: HashMap<String, Vec<String>>,
    scripts: HashMap<String, String>,
    headers: Vec<(String, String, Vec<String>)>,
    waiting: HashMap<u64, (ICoreWebView2WebResourceRequestedEventArgs, ICoreWebView2Deferral)>,
    next: u64,
    sent: usize,
    left: f64,
    counted: Instant,
    checked: bool,
}

#[derive(Default)]
struct State {
    inbox: Option<Receiver<Value>>,
    environment: Option<ICoreWebView2Environment>,
    asked_environment: bool,
    profile: String,
    proxy: Option<Proxy>,
    pages: BTreeMap<u64, Page>,
    window: HWND,
    /// An empty page that stays. Without any, the browser ends by itself, and takes seconds to start again.
    keeper: Option<ICoreWebView2Controller>,
    /// Ended, but not closed yet.
    ended: Vec<Page>,
    orders: u64,
}

thread_local!(static STATE: RefCell<State> = RefCell::default());

/// Never call the browser from inside: it may call back at once.
fn state<T>(f: impl FnOnce(&mut State) -> T) -> T {
    STATE.with(|s| f(&mut s.borrow_mut()))
}

fn page<T>(id: u64, f: impl FnOnce(&mut Page) -> T) -> Option<T> {
    state(|s| s.pages.get_mut(&id).map(f))
}

fn say(id: u64, event: &str, mut v: Value) {
    v["page"] = json!(id);
    v["event"] = json!(event);
    let mut line = v.to_string();
    line.push('\n');
    let mut out = std::io::stdout().lock();
    if out.write_all(line.as_bytes()).and_then(|_| out.flush()).is_err() {
        std::process::exit(1);
    }
}

fn text(f: impl FnOnce(*mut PWSTR) -> R<()>) -> String {
    let mut p = PWSTR::null();
    if f(&mut p).is_err() || p.is_null() { String::new() } else { take_pwstr(p) }
}

fn str<'a>(v: &'a Value, k: &str) -> &'a str {
    v[k].as_str().unwrap_or_default()
}

fn list(v: &Value) -> Vec<String> {
    v.as_array().into_iter().flatten().filter_map(|x| x.as_str().map(Into::into)).collect()
}

pub fn main(args: &[String]) {
    let [profile] = args else { return };
    // Started by hand it would show the pages.
    if !crate::confine::is_hidden() {
        return;
    }
    // They could change the browser or the way out.
    let names: Vec<_> = std::env::vars_os().map(|(k, _)| k).filter(|k| k.to_string_lossy().to_ascii_uppercase().starts_with("WEBVIEW2_")).collect();
    // Nothing else runs yet.
    names.iter().for_each(|k| unsafe { std::env::remove_var(k) });
    let Ok(proxy) = Proxy::start(crate::proxy::Who::Pages) else { return };
    let (tx, rx) = sync_channel(256);
    state(|s| {
        s.inbox = Some(rx);
        s.profile = profile.clone();
        s.proxy = Some(proxy);
    });
    let _ = unsafe { run(tx) };
    let all: Vec<u64> = state(|s| s.pages.keys().copied().collect());
    all.into_iter().for_each(close);
    sweep();
}

unsafe fn run(tx: std::sync::mpsc::SyncSender<Value>) -> R<()> {
    unsafe {
        CoInitializeEx(None, COINIT_APARTMENTTHREADED).ok()?;
        let module: HINSTANCE = GetModuleHandleW(None)?.into();
        let class = WNDCLASSW { lpfnWndProc: Some(on_message), hInstance: module, lpszClassName: w!("SumikaPages"), ..Default::default() };
        RegisterClassW(&class);
        let window = CreateWindowExW(WINDOW_EX_STYLE(0), class.lpszClassName, None, WINDOW_STYLE(0), 0, 0, 0, 0, Some(HWND_MESSAGE), None, Some(module), None)?;
        state(|s| s.window = window);
        SetTimer(Some(window), 1, 1000, None);
        let to = window.0 as isize;
        std::thread::spawn(move || {
            let window = Some(HWND(to as _));
            let mut input = BufReader::new(std::io::stdin().lock());
            loop {
                let mut line = Vec::new();
                match (&mut input).take(MAX_LINE).read_until(b'\n', &mut line) {
                    Ok(n) if n > 0 && (n as u64) < MAX_LINE => {}
                    _ => break,
                }
                let Ok(v) = serde_json::from_slice(&line) else { continue };
                if tx.send(v).is_err() {
                    break;
                }
                let _ = PostMessageW(window, WM_APP, WPARAM(0), LPARAM(0));
            }
            // Sumika is gone, or needs this no more.
            let _ = PostMessageW(window, WM_APP + 1, WPARAM(0), LPARAM(0));
        });
        let mut m = MSG::default();
        while GetMessageW(&mut m, None, 0, 0).0 > 0 {
            let _ = TranslateMessage(&m);
            DispatchMessageW(&m);
        }
        Ok(())
    }
}

unsafe extern "system" fn on_message(window: HWND, message: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match message {
        WM_APP => {
            while let Some(v) = state(|s| s.inbox.as_ref().and_then(|i| i.try_recv().ok())) {
                order(v);
            }
        }
        m if m == WM_APP + 2 => sweep(),
        m if m == WM_APP + 1 => unsafe { PostQuitMessage(0) },
        WM_TIMER => late(),
        _ => return unsafe { DefWindowProcW(window, message, wp, lp) },
    }
    LRESULT(0)
}

fn order(v: Value) {
    let Some(id) = v["page"].as_u64() else { return };
    match str(&v, "op") {
        "open" => {
            let side = |k: &str| v[k].as_i64().unwrap_or(0).clamp(100, 4000) as i32;
            state(|s| {
                s.orders += 1;
                let order = s.orders;
                s.pages.entry(id).or_insert_with(|| Page {
                    order,
                    window: HWND::default(),
                    controller: None,
                    view: None,
                    started: None,
                    asked: Instant::now(),
                    proving: false,
                    size: (side("width"), side("height")),
                    profile: format!("p{}", str(&v, "profile").chars().filter(char::is_ascii_alphanumeric).take(40).collect::<String>()),
                    agent: str(&v, "agent").into(),
                    orders: VecDeque::new(),
                    busy: 0,
                    block_images: false,
                    watch: false,
                    at: String::new(),
                    data: None,
                    nameless: false,
                    bridges: HashMap::new(),
                    scripts: HashMap::new(),
                    headers: Vec::new(),
                    waiting: HashMap::new(),
                    next: 0,
                    sent: 0,
                    left: BURST,
                    counted: Instant::now(),
                    checked: false,
                });
            });
            admit();
        }
        "close" => close(id),
        _ => {
            let full = page(id, |p| {
                p.orders.push_back(v);
                p.orders.len() > MAX_ORDERS
            });
            match full {
                Some(true) => fail(id, "The extension asked too much of its page."),
                Some(false) => pump(id),
                None => {}
            }
        }
    }
}

/// Ends a page. It is closed a moment later: this may be called by the page itself, from an event.
fn close(id: u64) {
    let window = state(|s| {
        let p = s.pages.remove(&id)?;
        s.ended.push(p);
        Some(s.window)
    });
    if window.is_some() {
        let _ = unsafe { PostMessageW(window, WM_APP + 2, WPARAM(0), LPARAM(0)) };
    }
}

fn sweep() {
    for p in state(|s| std::mem::take(&mut s.ended)) {
        unsafe {
            if let Some(c) = p.controller {
                let _ = c.Close();
            }
            if !p.window.is_invalid() {
                let _ = DestroyWindow(p.window);
            }
        }
    }
    admit();
}

/// Ends a page that cannot go on, and says why.
fn fail(id: u64, why: &str) {
    if state(|s| s.pages.contains_key(&id)) {
        say(id, "gone", json!({ "text": why }));
        close(id);
    }
}

fn late() {
    let over: Vec<u64> = state(|s| s.pages.iter().filter(|(_, p)| p.started.unwrap_or(p.asked).elapsed() > MAX_LIFE).map(|(id, _)| *id).collect());
    over.into_iter().for_each(|id| fail(id, "The page took too long."));
}

/// Opens the pages whose turn has come.
fn admit() {
    let first = state(|s| {
        if s.environment.is_some() || s.asked_environment || s.pages.is_empty() {
            return None;
        }
        s.asked_environment = true;
        Some((s.profile.clone(), s.proxy.as_ref().map_or(0, |p| p.port)))
    });
    if let Some((profile, port)) = first {
        let options = CoreWebView2EnvironmentOptions::default();
        // The proxy also for this computer's own names, which the browser would open by itself; and nothing that
        // goes around it. The rest keeps a page that nobody sees working as if somebody did.
        let args = format!(
            "--proxy-server=http://127.0.0.1:{port} --proxy-bypass-list=<-loopback> --no-pings --disable-quic --dns-prefetch-disable \
             --force-webrtc-ip-handling-policy=disable_non_proxied_udp --webrtc-ip-handling-policy=disable_non_proxied_udp \
             --disable-background-networking --disable-component-update --disable-domain-reliability --disable-sync --no-first-run --mute-audio --disk-cache-size=67108864 \
             --disable-features=WebTransport,CalculateNativeWinOcclusion,msSmartScreenProtection,msEdgeSidebarV2 \
             --disable-background-timer-throttling --disable-renderer-backgrounding --disable-backgrounding-occluded-windows"
        );
        unsafe { options.set_additional_browser_arguments(args) };
        let then = |env: R<ICoreWebView2Environment>| match env {
            Ok(env) => {
                state(|s| s.environment = Some(env));
                admit();
            }
            Err(e) => broken(&e),
        };
        if let Err(e) = unsafe { environment(&profile, Some(options.into()), then) } {
            broken(&e);
        }
        return;
    }
    loop {
        let next = state(|s| {
            let env = s.environment.clone()?;
            if s.ended.len() + s.pages.values().filter(|p| p.started.is_some()).count() >= AT_ONCE {
                return None;
            }
            // First those of an extension that has none open, or one that opens many would keep the others waiting.
            let busy: Vec<String> = s.pages.values().filter(|p| p.started.is_some()).map(|p| p.profile.clone()).collect();
            let (id, p) = s.pages.iter_mut().filter(|(_, p)| p.started.is_none()).min_by_key(|(_, p)| (busy.contains(&p.profile), p.order))?;
            p.started = Some(Instant::now());
            Some((*id, env, p.size, p.profile.clone()))
        });
        let Some((id, env, size, profile)) = next else { return };
        if let Err(e) = unsafe { create(id, &env, size, &profile) } {
            fail(id, &format!("The page could not be opened. {}", e.message()));
        }
    }
}

/// There is no browser: nothing can be opened.
fn broken(e: &windows::core::Error) {
    state(|s| s.asked_environment = false);
    let why = if no_browser(e) { MISSING.into() } else { format!("The browser of Windows did not start. {}", e.message()) };
    // Taken out first: closing one makes room for the next, which would try again.
    let all = state(|s| std::mem::take(&mut s.pages));
    all.into_keys().for_each(|id| say(id, "gone", json!({ "text": why })));
}

unsafe fn create(id: u64, env: &ICoreWebView2Environment, (width, height): (i32, i32), profile: &str) -> R<()> {
    unsafe {
        let module: HINSTANCE = GetModuleHandleW(None)?.into();
        // Shown, but on a desktop nobody sees: a page believed to be hidden does not draw or runs slowly.
        let style = WS_POPUP | WS_VISIBLE;
        let window = CreateWindowExW(WS_EX_NOACTIVATE, w!("SumikaPages"), None, style, 0, 0, width, height, None, None, Some(module), None)?;
        page(id, |p| p.window = window);
        let env10: ICoreWebView2Environment10 = env.cast()?;
        let options = env10.CreateCoreWebView2ControllerOptions()?;
        options.SetProfileName(&HSTRING::from(profile))?;
        let done = CreateCoreWebView2ControllerCompletedHandler::create(Box::new(move |r, c| {
            let c = match r.and_then(|_| c.ok_or_else(|| E_FAIL.into())) {
                Ok(c) => c,
                Err(e) => {
                    fail(id, &format!("The page could not be opened. {}", e.message()));
                    return Ok(());
                }
            };
            if page(id, |p| p.controller = Some(c.clone())).is_none() {
                // Closed in the meantime.
                let _ = c.Close();
            } else if let Err(e) = ready(id, &c, (width, height)) {
                fail(id, &format!("The page could not be opened. {}", e.message()));
            }
            Ok(())
        }));
        env10.CreateCoreWebView2ControllerWithOptions(window, &options, &done)
    }
}

unsafe fn ready(id: u64, controller: &ICoreWebView2Controller, (width, height): (i32, i32)) -> R<()> {
    unsafe {
        controller.SetBounds(RECT { left: 0, top: 0, right: width, bottom: height })?;
        let view = controller.CoreWebView2()?;
        let s = view.Settings()?;
        s.SetAreDevToolsEnabled(false)?;
        s.SetAreDefaultScriptDialogsEnabled(false)?;
        s.SetAreDefaultContextMenusEnabled(false)?;
        s.SetAreHostObjectsAllowed(false)?;
        s.SetIsStatusBarEnabled(false)?;
        s.SetIsBuiltInErrorPageEnabled(false)?;
        // As on Android, until the extension asks for it.
        s.SetIsScriptEnabled(false)?;
        s.cast::<ICoreWebView2Settings3>()?.SetAreBrowserAcceleratorKeysEnabled(false)?;
        let s4 = s.cast::<ICoreWebView2Settings4>()?;
        s4.SetIsPasswordAutosaveEnabled(false)?;
        s4.SetIsGeneralAutofillEnabled(false)?;
        let agent = page(id, |p| p.agent.clone()).unwrap_or_default();
        set_agent(&view, &agent)?;
        view.cast::<ICoreWebView2_8>()?.SetIsMuted(true)?;
        fences(id, &view)?;
        events(id, &view)?;
        // Printing and keys (passkeys, Windows Hello) open windows of Windows.
        add_script(id, &view, "windows", NO_WINDOWS)?;

        let proved = state(|s| s.proxy.as_ref().is_some_and(|p| p.proved()));
        page(id, |p| {
            p.view = Some(view.clone());
            p.proving = !proved;
        });
        if state(|s| s.keeper.is_none()) {
            let env = view.cast::<ICoreWebView2_2>()?.Environment()?;
            let done = CreateCoreWebView2ControllerCompletedHandler::create(Box::new(|_, c| {
                state(|s| s.keeper = c);
                Ok(())
            }));
            // Not needed to go on.
            let _ = env.CreateCoreWebView2Controller(HWND_MESSAGE, &done);
        }
        if !proved {
            return view.Navigate(&HSTRING::from(format!("http://{PROOF}/")));
        }
    }
    pump(id);
    Ok(())
}

unsafe fn set_agent(view: &ICoreWebView2, agent: &str) -> R<()> {
    if agent.is_empty() {
        return Ok(());
    }
    unsafe { view.Settings()?.cast::<ICoreWebView2Settings2>()?.SetUserAgent(&HSTRING::from(agent)) }
}

/// What a page may never do.
unsafe fn fences(id: u64, view: &ICoreWebView2) -> R<()> {
    let mut token = 0;
    unsafe {
        view.add_NewWindowRequested(&NewWindowRequestedEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetHandled(true)))), &mut token)?;
        view.add_PermissionRequested(
            &PermissionRequestedEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetState(COREWEBVIEW2_PERMISSION_STATE_DENY)))),
            &mut token,
        )?;
        view.cast::<ICoreWebView2_4>()?.add_DownloadStarting(
            &DownloadStartingEventHandler::create(Box::new(|_, a| {
                a.map_or(Ok(()), |a| {
                    a.SetCancel(true)?;
                    a.SetHandled(true)
                })
            })),
            &mut token,
        )?;
        view.cast::<ICoreWebView2_5>()?.add_ClientCertificateRequested(
            &ClientCertificateRequestedEventHandler::create(Box::new(|_, a| {
                a.map_or(Ok(()), |a| {
                    a.SetCancel(true)?;
                    a.SetHandled(true)
                })
            })),
            &mut token,
        )?;
        view.cast::<ICoreWebView2_10>()?.add_BasicAuthenticationRequested(
            &BasicAuthenticationRequestedEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetCancel(true)))),
            &mut token,
        )?;
        // Addresses that open other programs.
        view.cast::<ICoreWebView2_18>()?.add_LaunchingExternalUriScheme(
            &LaunchingExternalUriSchemeEventHandler::create(Box::new(|_, a| a.map_or(Ok(()), |a| a.SetCancel(true)))),
            &mut token,
        )?;
        // Redirects come here too, one by one.
        view.add_NavigationStarting(
            &NavigationStartingEventHandler::create(Box::new(move |_, a| {
                let Some(a) = a else { return Ok(()) };
                let url = text(|p| a.Uri(p));
                let ok = page(id, |p| {
                    if p.proving {
                        return Some(url.contains(PROOF));
                    }
                    // Text without an address that moves on by itself has one from then on.
                    p.nameless &= !web(&url);
                    let ok = web(&url) || url == "about:blank" || (p.nameless && url.starts_with("data:text/html"));
                    if ok && !p.nameless {
                        p.at = bare(&url).into();
                    }
                    ok.then_some(true)
                });
                match ok {
                    Some(Some(ok)) => a.SetCancel(!ok),
                    _ => {
                        a.SetCancel(true)?;
                        refused(id, &url);
                        Ok(())
                    }
                }
            })),
            &mut token,
        )?;
        view.add_FrameNavigationStarting(
            &NavigationStartingEventHandler::create(Box::new(move |_, a| {
                let Some(a) = a else { return Ok(()) };
                let url = text(|p| a.Uri(p));
                a.SetCancel(!web(&url) && !["about:", "data:", "blob:"].iter().any(|s| url.starts_with(s)))
            })),
            &mut token,
        )
    }
}

/// In every document, before its own scripts.
const NO_WINDOWS: &str = "(()=>{const no=()=>Promise.reject(new DOMException('Not here.','NotAllowedError')),\
    set=(o,k,value)=>{if(o)Object.defineProperty(o,k,{value,writable:false,configurable:false})},\
    d=Document.prototype,run=d.execCommand;\
    set(window,'print',()=>{});\
    set(d,'execCommand',function(c,...a){return String(c).trim().toLowerCase()==='print'?false:run.call(this,c,...a)});\
    if(window.CredentialsContainer)for(const k of ['get','create','store'])set(CredentialsContainer.prototype,k,no);\
    delete window.PublicKeyCredential})()";

fn refused(id: u64, url: &str) {
    let url: String = url.chars().take(500).collect();
    say(id, "error", json!({ "url": url, "main": true, "code": -10, "text": "Pages can open only addresses of the internet." }));
    say(id, "finished", json!({ "url": url, "title": "" }));
}

/// Whether the browser may try an address. Where it leads is for the proxy to judge.
fn web(url: &str) -> bool {
    let start = url.get(..8).unwrap_or(url).to_ascii_lowercase();
    start.starts_with("http://") || start.starts_with("https://")
}

/// An address without what follows "#".
fn bare(url: &str) -> &str {
    url.split('#').next().unwrap_or_default()
}

/// Services that ask whether somebody is human. Their answer must come from a person.
fn human_check(url: &str) -> bool {
    let rest = url.split_once("://").map_or("", |(_, r)| r);
    let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let (host, path) = (rest[..end].split(':').next().unwrap_or_default().to_ascii_lowercase(), &rest[end..]);
    let of = |d: &str| host == d || host.strip_suffix(d).is_some_and(|h| h.ends_with('.'));
    of("challenges.cloudflare.com")
        || of("hcaptcha.com")
        || of("captcha-delivery.com")
        || of("geetest.com")
        || ((of("google.com") || of("recaptcha.net") || of("gstatic.com")) && path.starts_with("/recaptcha/"))
        || (path.starts_with("/cdn-cgi/challenge-platform/") && path.contains("/orchestrate/"))
        || path.starts_with("/.within.website/x/cmd/anubis/")
}

/// The page asks for a check: the person is told, once. With `stop` there is nothing else in the page.
fn check(id: u64, stop: bool) {
    let told = page(id, |p| (std::mem::replace(&mut p.checked, true) && !stop, p.at.clone(), p.agent.clone(), p.view.clone()));
    let Some((false, at, agent, view)) = told else { return };
    say(id, "check", json!({ "url": at, "agent": agent, "stop": stop }));
    if let (true, Some(v)) = (stop, view) {
        let _ = unsafe { v.Stop() };
    }
}

/// Whether a page may still send something this long. If not, it ends.
fn may_send(id: u64, bytes: usize) -> bool {
    let ok = page(id, |p| {
        p.left = (p.left + p.counted.elapsed().as_secs_f64() * RATE).min(BURST) - 1.0;
        p.counted = Instant::now();
        p.sent += bytes;
        p.left >= 0.0 && p.sent <= MAX_SENT
    });
    if ok == Some(false) {
        fail(id, "The page sent too much.");
    }
    ok == Some(true)
}

unsafe fn events(id: u64, view: &ICoreWebView2) -> R<()> {
    let mut token = 0;
    unsafe {
        view.add_ContentLoading(
            &ContentLoadingEventHandler::create(Box::new(move |view, a| {
                let mut broken = BOOL(0);
                if let Some(a) = a {
                    a.IsErrorPage(&mut broken)?;
                }
                if !broken.as_bool() && page(id, |p| !p.proving) == Some(true) {
                    say(id, "started", json!({ "url": address(id, view.as_ref()) }));
                }
                Ok(())
            })),
            &mut token,
        )?;
        view.add_NavigationCompleted(&NavigationCompletedEventHandler::create(Box::new(move |view, a| completed(id, view, a))), &mut token)?;
        view.add_ProcessFailed(
            &ProcessFailedEventHandler::create(Box::new(move |_, a| {
                let mut kind = COREWEBVIEW2_PROCESS_FAILED_KIND::default();
                if let Some(a) = a {
                    a.ProcessFailedKind(&mut kind)?;
                }
                if kind == COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED {
                    // Nothing here works any more: the app tells the extensions, and starts another when needed.
                    std::process::exit(1);
                }
                let whole = [
                    COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED,
                    COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_UNRESPONSIVE,
                ];
                if whole.contains(&kind) {
                    fail(id, "The page stopped working.");
                }
                Ok(())
            })),
            &mut token,
        )?;
        // Only of the page itself: those of the frames inside it do not come here.
        view.add_WebMessageReceived(
            &WebMessageReceivedEventHandler::create(Box::new(move |_, a| {
                let Some(a) = a else { return Ok(()) };
                let m = text(|p| a.TryGetWebMessageAsString(p));
                if m.len() > MAX_MESSAGE || !may_send(id, m.len()) {
                    return Ok(());
                }
                let Ok(Value::Array(m)) = serde_json::from_str::<Value>(&m) else { return Ok(()) };
                let [Value::String(name), Value::String(method), args @ Value::Array(_)] = m.as_slice() else { return Ok(()) };
                if page(id, |p| p.bridges.get(name).is_some_and(|b| b.contains(method))) == Some(true) {
                    say(id, "message", json!({ "name": name, "method": method, "args": args }));
                }
                Ok(())
            })),
            &mut token,
        )?;
        view.cast::<ICoreWebView2_22>()?.AddWebResourceRequestedFilterWithRequestSourceKinds(
            w!("*"),
            COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL,
            COREWEBVIEW2_WEB_RESOURCE_REQUEST_SOURCE_KINDS_ALL,
        )?;
        view.add_WebResourceRequested(
            &WebResourceRequestedEventHandler::create(Box::new(move |_, a| a.map_or(Ok(()), |a| requested(id, a)))),
            &mut token,
        )?;
        view.cast::<ICoreWebView2_2>()?.add_WebResourceResponseReceived(
            &WebResourceResponseReceivedEventHandler::create(Box::new(move |_, a| a.map_or(Ok(()), |a| answered(id, a)))),
            &mut token,
        )
    }
}

/// The address to tell the extension.
fn address(id: u64, view: Option<&ICoreWebView2>) -> String {
    if page(id, |p| p.nameless) == Some(true) {
        return "about:blank".into();
    }
    view.map_or(String::new(), |v| text(|p| unsafe { v.Source(p) }))
}

unsafe fn completed(id: u64, view: Option<ICoreWebView2>, a: Option<ICoreWebView2NavigationCompletedEventArgs>) -> R<()> {
    let Some(a) = a else { return Ok(()) };
    if page(id, |p| p.proving) == Some(true) {
        if !state(|s| s.proxy.as_ref().is_some_and(|p| p.proved())) {
            // Something on this computer decides for the browser: its pages could reach the network at home.
            page(id, |p| p.orders.clear());
            fail(id, "The browser of Windows does not accept Sumika's limits, so pages stay closed.");
            return Ok(());
        }
        page(id, |p| p.proving = false);
        pump(id);
        return Ok(());
    }
    let (mut ok, mut status, mut why) = (BOOL(0), 0, COREWEBVIEW2_WEB_ERROR_STATUS::default());
    unsafe {
        a.IsSuccess(&mut ok)?;
        a.WebErrorStatus(&mut why)?;
        if let Ok(a) = a.cast::<ICoreWebView2NavigationCompletedEventArgs2>() {
            a.HttpStatusCode(&mut status)?;
        }
    }
    // Left for another page, or stopped.
    if !ok.as_bool() && status < 400 && why == COREWEBVIEW2_WEB_ERROR_STATUS_OPERATION_CANCELED {
        return Ok(());
    }
    let url = address(id, view.as_ref());
    // With an error of the site there is a page all the same.
    if !ok.as_bool() && status < 400 {
        // Android's own numbers.
        let (code, why) = match why {
            COREWEBVIEW2_WEB_ERROR_STATUS_HOST_NAME_NOT_RESOLVED => (-2, "The site was not found."),
            COREWEBVIEW2_WEB_ERROR_STATUS_TIMEOUT => (-8, "The site took too long to answer."),
            COREWEBVIEW2_WEB_ERROR_STATUS_CERTIFICATE_COMMON_NAME_IS_INCORRECT
            | COREWEBVIEW2_WEB_ERROR_STATUS_CERTIFICATE_EXPIRED
            | COREWEBVIEW2_WEB_ERROR_STATUS_CERTIFICATE_IS_INVALID
            | COREWEBVIEW2_WEB_ERROR_STATUS_CERTIFICATE_REVOKED => (-11, "The site's certificate is not valid."),
            _ => (-6, "The page could not be opened."),
        };
        say(id, "error", json!({ "url": url, "main": true, "code": code, "text": why }));
    }
    let title: String = view.map_or(String::new(), |v| text(|p| unsafe { v.DocumentTitle(p) })).chars().take(500).collect();
    say(id, "finished", json!({ "url": url, "title": title }));
    Ok(())
}

/// Every request of a page, before it leaves.
unsafe fn requested(id: u64, a: ICoreWebView2WebResourceRequestedEventArgs) -> R<()> {
    unsafe {
        let request = a.Request()?;
        let url = text(|p| request.Uri(p));
        let mut kind = COREWEBVIEW2_WEB_RESOURCE_CONTEXT::default();
        a.ResourceContext(&mut kind)?;
        if !url.starts_with("http") {
            return Ok(());
        }
        enum Now {
            Leave,
            Refuse,
            Check,
            Show(Vec<u8>, String),
            Ask(bool),
        }
        let document = kind == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT;
        let now = page(id, |p| {
            if p.proving {
                return Now::Leave;
            }
            if document && let Some((body, kind)) = p.data.take() {
                return Now::Show(body, kind);
            }
            if human_check(&url) {
                return Now::Check;
            }
            if p.block_images && kind == COREWEBVIEW2_WEB_RESOURCE_CONTEXT_IMAGE {
                return Now::Refuse;
            }
            if p.watch && p.waiting.len() < MAX_WAITING { Now::Ask(document && bare(&url) == p.at) } else { Now::Leave }
        });
        match now {
            Some(Now::Leave) => own_headers(id, &request, &url),
            Some(Now::Ask(main)) => {
                own_headers(id, &request, &url)?;
                let method = text(|p| request.Method(p));
                let mut headers = serde_json::Map::new();
                let all = request.Headers()?.GetIterator()?;
                let mut more = BOOL(0);
                all.HasCurrentHeader(&mut more)?;
                while more.as_bool() {
                    let (mut k, mut v) = (PWSTR::null(), PWSTR::null());
                    all.GetCurrentHeader(&mut k, &mut v)?;
                    let (k, v) = (take_pwstr(k), take_pwstr(v));
                    // As on Android, which gives them only through the cookie manager.
                    if !k.eq_ignore_ascii_case("cookie") {
                        headers.insert(k, v.into());
                    }
                    all.MoveNext(&mut more)?;
                }
                if !may_send(id, url.len()) {
                    return Ok(());
                }
                let later = a.GetDeferral()?;
                let n = page(id, |p| {
                    p.next += 1;
                    p.waiting.insert(p.next, (a, later));
                    p.next
                });
                say(id, "request", json!({ "n": n, "url": url, "method": method, "headers": headers, "main": main }));
                Ok(())
            }
            Some(Now::Show(body, kind)) => respond(&a, 200, "OK", &format!("Content-Type: {kind}"), Some(&body)),
            Some(Now::Check) => {
                check(id, false);
                respond(&a, 403, "Forbidden", "", None)
            }
            Some(Now::Refuse) | None => respond(&a, 403, "Forbidden", "", None),
        }
    }
}

/// The headers the extension wants on the requests to some sites.
unsafe fn own_headers(id: u64, request: &ICoreWebView2WebResourceRequest, url: &str) -> R<()> {
    let mine = page(id, |p| p.headers.iter().filter(|h| origin_in(url, &h.2)).map(|h| (h.0.clone(), h.1.clone())).collect::<Vec<_>>());
    for (k, v) in mine.unwrap_or_default() {
        unsafe { request.Headers()?.SetHeader(&HSTRING::from(k), &HSTRING::from(v))? };
    }
    Ok(())
}

/// Android's rules for origins: "*", "https://site" or "https://*.site".
fn origin_in(url: &str, rules: &[String]) -> bool {
    let Some((scheme, rest)) = url.split_once("://") else { return rules.iter().any(|r| r == "*") };
    let host = rest.split(['/', '?', '#']).next().unwrap_or_default().to_ascii_lowercase();
    rules.iter().any(|r| {
        r == "*"
            || r.trim_end_matches('/').to_ascii_lowercase().split_once("://").is_some_and(|(s, h)| {
                s == scheme && h.strip_prefix("*.").map_or(host == h, |d| host.strip_suffix(d).is_some_and(|x| x.ends_with('.')))
            })
    })
}

unsafe fn respond(a: &ICoreWebView2WebResourceRequestedEventArgs, status: i32, reason: &str, headers: &str, body: Option<&[u8]>) -> R<()> {
    let env = state(|s| s.environment.clone()).ok_or(E_FAIL)?;
    unsafe {
        let stream = body.and_then(|b| SHCreateMemStream(Some(b)));
        let r = env.CreateWebResourceResponse(stream.as_ref(), status, &HSTRING::from(reason), &HSTRING::from(headers))?;
        a.SetResponse(&r)
    }
}

/// Every answer a page gets.
unsafe fn answered(id: u64, a: ICoreWebView2WebResourceResponseReceivedEventArgs) -> R<()> {
    unsafe {
        let url = text(|p| a.Request().and_then(|r| r.Uri(p)));
        let response = a.Response()?;
        let mut status = 0;
        response.StatusCode(&mut status)?;
        if status < 400 || !url.starts_with("http") {
            return Ok(());
        }
        let main = page(id, |p| !p.proving && bare(&url) == p.at) == Some(true);
        let challenged = text(|p| response.Headers().and_then(|h| h.GetHeader(w!("cf-mitigated"), p))) == "challenge";
        if main && challenged {
            check(id, true);
        } else if may_send(id, url.len()) {
            say(id, "status", json!({ "url": url, "main": main, "status": status }));
        }
        Ok(())
    }
}

/// Carries out the orders of a page, in the order they came.
fn pump(id: u64) {
    loop {
        let next = page(id, |p| {
            let view = p.view.clone().filter(|_| !p.proving)?;
            // These need what came before to be in place: a script has no name until the browser has taken it.
            let waits = p.orders.front().is_some_and(|o| matches!(str(o, "op"), "load" | "data" | "reload" | "bridge" | "unbridge" | "unscript"));
            if waits && p.busy > 0 {
                return None;
            }
            Some((view, p.orders.pop_front()?))
        });
        let Some(Some((view, o))) = next else { return };
        if let Err(e) = unsafe { carry_out(id, &view, o) } {
            fail(id, &format!("The page stopped working. {}", e.message()));
        }
    }
}

fn done(id: u64) {
    page(id, |p| p.busy -= 1);
    pump(id);
}

unsafe fn carry_out(id: u64, view: &ICoreWebView2, mut o: Value) -> R<()> {
    let op = str(&o, "op").to_string();
    unsafe {
        match op.as_str() {
            "settings" => {
                view.Settings()?.SetIsScriptEnabled(o["js"] == true)?;
                let agent = str(&o, "agent").to_string();
                set_agent(view, &agent)?;
                page(id, |p| {
                    p.block_images = o["images"] == false;
                    if !agent.is_empty() {
                        p.agent = agent;
                    }
                });
            }
            "size" => {
                let side = |k: &str| o[k].as_i64().unwrap_or(0).clamp(100, 4000) as i32;
                let (width, height) = (side("width"), side("height"));
                if let Some((window, Some(c))) = page(id, |p| (p.window, p.controller.clone())) {
                    let _ = SetWindowPos(window, None, 0, 0, width, height, SWP_NOZORDER | SWP_NOACTIVATE);
                    c.SetBounds(RECT { left: 0, top: 0, right: width, bottom: height })?;
                }
            }
            "watch" => drop(page(id, |p| p.watch = o["on"] == true)),
            "bridge" => {
                let (name, methods) = (str(&o, "name").to_string(), list(&o["methods"]));
                let script = bridge(&name, &methods);
                remove_script(id, view, &format!("bridge {name}"))?;
                page(id, |p| p.bridges.insert(name.clone(), methods));
                add_script(id, view, &format!("bridge {name}"), &script)?;
            }
            "unbridge" => {
                page(id, |p| p.bridges.remove(str(&o, "name")));
                remove_script(id, view, &format!("bridge {}", str(&o, "name")))?;
            }
            "script" => add_script(id, view, &format!("script {}", o["n"]), &only_in(&list(&o["origins"]), str(&o, "script")))?,
            "unscript" => remove_script(id, view, &format!("script {}", o["n"]))?,
            "header" => drop(page(id, |p| {
                let name = str(&o, "name");
                // The same one again replaces it; without a value it only goes away.
                let old = o["value"].as_str().or(o["old"].as_str());
                p.headers.retain(|h| !h.0.eq_ignore_ascii_case(name) || old.is_some_and(|v| v != h.1));
                if let (Some(v), true) = (o["value"].as_str(), p.headers.len() < 50) {
                    p.headers.push((name.into(), v.into(), list(&o["origins"])));
                }
            })),
            "load" | "data" => {
                let jar = o["cookies"].take();
                if let Some(jar) = jar.as_array().filter(|j| !j.is_empty()) {
                    set_cookies(id, view, jar)?;
                    page(id, |p| p.orders.push_front(o));
                    return Ok(());
                }
                open(id, view, &o, op == "data")?;
            }
            "eval" => {
                let n = o["n"].clone();
                let then = ExecuteScriptCompletedHandler::create(Box::new(move |r, value| {
                    if !n.is_null() && may_send(id, value.len()) {
                        let fine = r.is_ok() && !value.is_empty() && value.len() <= MAX_MESSAGE;
                        say(id, "result", json!({ "n": n, "value": if fine { value.as_str() } else { "null" } }));
                    }
                    Ok(())
                }));
                view.ExecuteScript(&HSTRING::from(str(&o, "script")), &then)?;
            }
            "answer" => {
                let Some(Some((a, later))) = page(id, |p| o["n"].as_u64().and_then(|n| p.waiting.remove(&n))) else { return Ok(()) };
                // A request that has waited loses this one, unless it is written again.
                let headers = a.Request()?.Headers()?;
                let from = text(|p| headers.GetHeader(w!("Referer"), p));
                if !from.is_empty() {
                    headers.SetHeader(w!("Referer"), &HSTRING::from(from))?;
                }
                if let Some(status) = o["status"].as_i64() {
                    let body = webview_bytes(&o);
                    // A response that WebView2 does not accept is an error of the request, not of the page.
                    if respond(&a, status.clamp(200, 599) as i32, &clean(str(&o, "reason")), &header_lines(&o), Some(&body)).is_err() {
                        let _ = respond(&a, 502, "Bad Gateway", "", None);
                    }
                }
                let _ = later.Complete();
            }
            "cookies" => {
                let n = o["n"].clone();
                // Those of this page's profile only.
                let then = CallDevToolsProtocolMethodCompletedHandler::create(Box::new(move |_, all| {
                    let mut all: Value = serde_json::from_str(&all).unwrap_or_default();
                    let mut all = all["cookies"].as_array_mut().map(std::mem::take).unwrap_or_default();
                    all.truncate(MAX_COOKIES);
                    if may_send(id, 0) {
                        say(id, "cookies", json!({ "n": n, "cookies": all }));
                    }
                    Ok(())
                }));
                view.CallDevToolsProtocolMethod(w!("Network.getAllCookies"), w!("{}"), &then)?;
            }
            "stop" => drop(view.Stop()),
            "reload" => drop(view.Reload()),
            _ => {}
        }
    }
    Ok(())
}

unsafe fn open(id: u64, view: &ICoreWebView2, o: &Value, data: bool) -> R<()> {
    let url = str(o, "url");
    let headers = header_lines(o);
    unsafe {
        if data && (url.is_empty() || url.starts_with("about:")) {
            page(id, |p| {
                p.nameless = true;
                p.at.clear();
                p.data = None;
            });
            let text = HSTRING::from(str(o, "data"));
            if text.len() * 2 >= MAX_NAMELESS {
                say(id, "error", json!({ "url": "about:blank", "main": true, "code": -14, "text": "A page without an address can be 2 MB at most." }));
                say(id, "finished", json!({ "url": "about:blank", "title": "" }));
                return Ok(());
            }
            return view.NavigateToString(&text);
        }
        page(id, |p| {
            p.nameless = false;
            p.data = data.then(|| (str(o, "data").as_bytes().to_vec(), format!("{}; charset=utf-8", clean(str(o, "mime")))));
        });
        if url != "about:blank" && !web(url) {
            page(id, |p| p.data = None);
            refused(id, url);
            return Ok(());
        }
        let post = o["post"].is_string();
        if headers.is_empty() && !post {
            return view.Navigate(&HSTRING::from(url));
        }
        let env: ICoreWebView2Environment2 = state(|s| s.environment.clone()).ok_or(E_FAIL)?.cast()?;
        let body = if post { SHCreateMemStream(Some(&unbase64(str(o, "post")))) } else { None };
        let method = if post { w!("POST") } else { w!("GET") };
        let request = env.CreateWebResourceRequest(&HSTRING::from(url), method, body.as_ref(), &HSTRING::from(headers))?;
        view.cast::<ICoreWebView2_2>()?.NavigateWithWebResourceRequest(&request)
    }
}

unsafe fn add_script(id: u64, view: &ICoreWebView2, key: &str, script: &str) -> R<()> {
    let key = key.to_string();
    page(id, |p| p.busy += 1);
    let then = AddScriptToExecuteOnDocumentCreatedCompletedHandler::create(Box::new(move |_, script| {
        page(id, |p| p.scripts.insert(key, script));
        done(id);
        Ok(())
    }));
    unsafe { view.AddScriptToExecuteOnDocumentCreated(&HSTRING::from(script), &then) }
}

unsafe fn remove_script(id: u64, view: &ICoreWebView2, key: &str) -> R<()> {
    match page(id, |p| p.scripts.remove(key)) {
        Some(Some(s)) => unsafe { view.RemoveScriptToExecuteOnDocumentCreated(&HSTRING::from(s)) },
        _ => Ok(()),
    }
}

/// Puts the object of an extension in the page. Its methods only send: a page cannot wait for their answer.
fn bridge(name: &str, methods: &[String]) -> String {
    format!(
        "(()=>{{if(window!==window.top)return;const w=chrome.webview,p=w.postMessage.bind(w),s=JSON.stringify,n={},o={{}};\
         for(const m of {})o[m]=(...a)=>{{p(s([n,m,a.map(x=>x===undefined?null:x)]))}};window[n]=o}})()",
        json!(name),
        json!(methods)
    )
}

fn only_in(origins: &[String], script: &str) -> String {
    if origins.iter().any(|o| o == "*") {
        return script.into();
    }
    let rules: Vec<_> = origins.iter().map(|o| o.trim_end_matches('/').to_ascii_lowercase()).collect();
    format!(
        "if({}.some(r=>{{const i=r.indexOf('://*.');return i<0?r===location.origin:location.protocol===r.slice(0,i+1)&&location.host.endsWith(r.slice(i+4))}})){{{script}\n}}",
        json!(rules),
    )
}

unsafe fn set_cookies(id: u64, view: &ICoreWebView2, jar: &[Value]) -> R<()> {
    for c in jar.iter().take(MAX_COOKIES) {
        page(id, |p| p.busy += 1);
        // One by one: a cookie the browser does not accept is only left out.
        let then = CallDevToolsProtocolMethodCompletedHandler::create(Box::new(move |_, _| {
            done(id);
            Ok(())
        }));
        unsafe { view.CallDevToolsProtocolMethod(w!("Network.setCookie"), &HSTRING::from(c.to_string()), &then)? };
    }
    Ok(())
}

/// No new lines: a value cannot become another header.
fn clean(s: &str) -> String {
    s.chars().filter(|c| !c.is_control()).collect()
}

fn header_lines(o: &Value) -> String {
    let mut all = String::new();
    for (k, v) in o["headers"].as_object().into_iter().flatten() {
        let k = clean(k);
        if !k.is_empty() && !k.contains([':', ' ']) {
            all.push_str(&format!("{k}: {}\r\n", clean(v.as_str().unwrap_or_default())));
        }
    }
    all.trim_end().into()
}

fn webview_bytes(o: &Value) -> Vec<u8> {
    unbase64(str(o, "body"))
}

pub(crate) fn unbase64(s: &str) -> Vec<u8> {
    let mut out = Vec::with_capacity(s.len() / 4 * 3);
    let (mut bits, mut n) = (0u32, 0);
    for c in s.bytes() {
        let v = match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => continue,
        };
        bits = bits << 6 | u32::from(v);
        n += 6;
        if n >= 8 {
            n -= 8;
            out.push((bits >> n) as u8);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checks_for_humans_are_known() {
        for yes in [
            "https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit",
            "https://a.com/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1?ray=1",
            "https://js.hcaptcha.com/1/api.js",
            "https://www.google.com/recaptcha/api.js",
            "https://www.gstatic.com/recaptcha/releases/x/recaptcha__en.js",
            "https://geo.captcha-delivery.com/captcha/",
            "https://a.com/.within.website/x/cmd/anubis/static/js/main.mjs",
        ] {
            assert!(human_check(yes), "{yes}");
        }
        for no in ["https://www.google.com/search?q=/recaptcha/", "https://nothcaptcha.com/", "https://a.com/?u=https://hcaptcha.com/", "https://a.com/cdn-cgi/challenge-platform/scripts/jsd/main.js", ""] {
            assert!(!human_check(no), "{no}");
        }
    }

    #[test]
    fn origins_follow_the_rules_of_android() {
        let r = |r: &str| vec![r.to_string()];
        assert!(origin_in("https://a.com/x", &r("*")));
        assert!(origin_in("https://a.com/x", &r("https://a.com")));
        assert!(origin_in("https://b.a.com:81/x", &r("https://*.a.com:81")));
        for bad in ["http://a.com/", "https://xa.com/", "https://a.com.evil.com/", "https://evil.com/https://a.com", "data:text/html,x"] {
            assert!(!origin_in(bad, &r("https://a.com")) && !origin_in(bad, &r("https://*.a.com")), "{bad}");
        }
    }

    #[test]
    fn nothing_escapes_from_headers_and_scripts() {
        let h = header_lines(&json!({ "headers": { "A": "1\r\nB: 2", "C\r\nD": "x", "E F": "y", "": "z", "G": 3 } }));
        assert_eq!(h, "A: 1B: 2\r\nCD: x\r\nG:");
        assert!(bridge("a\"];alert(1)//", &["b".into()]).contains(r#"n="a\"];alert(1)//""#));
        assert_eq!(unbase64("SGVsbG8="), b"Hello");
        assert_eq!(unbase64("!!"), b"");
        assert_eq!(bare("https://a.com/x#y#z"), "https://a.com/x");
    }
}
