//! The Java process that runs the extensions. It starts at the first request and leaves after a
//! minute without work, so it takes no memory while reading or browsing the library.

use crate::browser::Browser;
use crate::confine::{self, Confined, Folder};
use crate::local::{self, Locals};
use crate::paths::Paths;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::path::Path;
use std::io::{BufRead, BufReader, Read, Write};
use std::fs::File;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::mpsc::{RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Mutex, MutexGuard, TryLockError, Weak};
use std::time::{Duration, Instant};

const IDLE: Duration = Duration::from_secs(60);
const START: Duration = Duration::from_secs(30);
/// A little more than the host's own limit, which answers with a better message.
const ANSWER: Duration = Duration::from_secs(130);

/// Set by whoever asked, when the answer is no longer wanted.
#[derive(Clone, Default)]
pub struct Cancel(Arc<AtomicBool>);

impl Cancel {
    pub fn cancel(&self) {
        self.0.store(true, Ordering::Relaxed);
    }
    pub fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::Relaxed)
    }
}

/// What is needed to load an extension.
#[derive(Clone, Debug, Default)]
pub struct ExtFile {
    pub pkg: String,
    pub key: String,
    pub file: String,
}

type Answer = Result<Value, String>;
type Slot = Arc<Mutex<Option<String>>>;

struct Process {
    child: Confined,
    /// To the thread that writes to the process. Never the pipe itself: a stuck process does not
    /// read, and whoever writes would wait with it.
    stdin: Mutex<Option<Sender<String>>>,
    /// Bytes on their way to it.
    queued: Arc<AtomicUsize>,
    waiting: Mutex<HashMap<u64, Sender<Answer>>>,
    alive: AtomicBool,
    /// The extensions this process has. Each has its own lock, held while loading: nobody loads it
    /// twice, and a slow one does not stop the others.
    /// By package: the file loaded, if any, so an old version asked late never hides the new one.
    loaded: Mutex<HashMap<String, Slot>>,
    /// The pages its extensions open.
    browser: Arc<Browser>,
    /// The servers its extensions run.
    locals: Arc<Locals>,
}

pub struct Host {
    paths: Arc<Paths>,
    /// What the sites gave after a check: {"agent": "...", "cookies": [...]}.
    session: Mutex<Value>,
    process: Mutex<Option<Arc<Process>>>,
    next: AtomicU64,
    busy: AtomicUsize,
    last: Mutex<Instant>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Folders of the host it can write in: nothing else on the computer.
const WRITABLE: [&str; 6] = ["out", "tmp", "dex2jar", "prefs", "cache", "files"];

/// The longest answer accepted: a series with thousands of chapters takes one or two MB.
const MAX_LINE: u64 = 64 << 20;

/// What pages may leave waiting for a process that does not read.
const MAX_QUEUED: usize = 32 << 20;

const LATE: &str = "SocketTimeoutException";

impl Host {
    pub fn new(paths: Arc<Paths>) -> Arc<Host> {
        let host = Arc::new(Host {
            paths,
            session: Mutex::new(Value::Null),
            process: Mutex::new(None),
            next: AtomicU64::new(1),
            busy: AtomicUsize::new(0),
            last: Mutex::new(Instant::now()),
        });
        let weak = Arc::downgrade(&host);
        // The data of the pages open when the app closed: nobody uses it now.
        let left: Vec<_> = std::fs::read_dir(host.paths.dir("browser")).into_iter().flatten().flatten().map(|e| e.path()).collect();
        std::thread::spawn(move || {
            left.iter().for_each(|p| drop(std::fs::remove_dir_all(p)));
            loop {
                std::thread::sleep(Duration::from_secs(5));
                let Some(h) = weak.upgrade() else { return };
                h.stop_if_idle();
            }
        });
        host
    }

    fn stop_if_idle(&self) {
        let mut p = lock(&self.process);
        // Checked under the lock `process()` takes after raising `busy`: no request can slip in.
        if p.is_some() && self.busy.load(Ordering::SeqCst) == 0 && lock(&self.last).elapsed() > IDLE {
            // A video that goes through it, even paused: the minute starts again when it is over.
            if p.as_ref().is_some_and(|p| p.locals.busy()) {
                *lock(&self.last) = Instant::now();
            } else if let Some(p) = p.take() {
                p.stop();
            }
        }
    }

    /// For when the app closes: never waits. A process still starting sees its input end and leaves.
    pub fn stop(&self) {
        if let Some(p) = self.process.try_lock().ok().and_then(|mut p| p.take()) {
            p.stop();
        }
    }

    /// Browser name and cookies to use with the sites. A running process is replaced: extensions
    /// remember the name they started with. Its requests are made again by the new one. Waits if a
    /// process is starting: not for the thread of the window.
    pub fn set_session(&self, session: Value) {
        *lock(&self.session) = session;
        if let Some(p) = lock(&self.process).take() {
            p.stop();
        }
    }

    pub fn is_running(&self) -> bool {
        lock(&self.process).as_ref().is_some_and(|p| p.alive.load(Ordering::SeqCst))
    }

    /// Asks one source for something, loading its extension first if needed.
    pub fn ask(&self, ext: &ExtFile, source: &str, cmd: &str, mut params: Value, cancel: &Cancel) -> Answer {
        self.working(|| {
            params["source"] = json!(source);
            let mut p = self.process()?;
            let got = match self.load_in(&p, ext, cancel).and_then(|_| p.call(self.id(), cmd, params.clone(), cancel)) {
                // The process died half-way (killed, out of memory): once more, from scratch.
                // Not after a wait that was already too long.
                Err(e) if e != LATE && !p.alive.load(Ordering::SeqCst) && !cancel.is_cancelled() => {
                    p = self.process()?;
                    self.load_in(&p, ext, cancel)?;
                    p.call(self.id(), cmd, params, cancel)
                }
                // Let go by `unload` between the two: loaded again.
                Err(e) if e.contains("NO_SOURCE") => {
                    lock(&p.loaded).remove(&ext.pkg);
                    self.load_in(&p, ext, cancel)?;
                    p.call(self.id(), cmd, params, cancel)
                }
                r => r,
            };
            if cmd == "videos" { self.open_local(&p, ext, source, got?, cancel) } else { got }
        })
    }

    /// Videos that the extension serves by itself get the address of a door of the app that leads to it.
    fn open_local(&self, p: &Process, ext: &ExtFile, source: &str, mut videos: Value, cancel: &Cancel) -> Answer {
        let Some(list) = videos.as_array_mut().filter(|l| l.iter().any(|v| v["local"] == true)) else { return Ok(videos) };
        let gate = p.locals.gate(&ext.pkg, source).map_err(|e| format!("The server of this extension could not be reached ({e})."));
        match gate.and_then(|g| p.call(self.id(), "local", json!({ "source": source, "port": g.port }), cancel).map(|_| g)) {
            Ok(g) => list.iter_mut().filter(|v| v["local"] == true).for_each(|v| local::place(v, g.port)),
            // Those that come straight from the site are still good.
            Err(_) if list.iter().any(|v| v["local"] != true) => list.retain(|v| v["local"] != true),
            Err(e) => return Err(e),
        }
        Ok(videos)
    }

    /// Like `ask`, for requests that download a file: `to` appears only when it is complete.
    pub fn download(&self, ext: &ExtFile, source: &str, cmd: &str, mut params: Value, to: &Path, cancel: &Cancel) -> Answer {
        let dir = self.paths.dir("host").join("out");
        let file = dir.join(self.id().to_string());
        params["out"] = json!(file);
        let r = self.ask(ext, source, cmd, params.clone(), cancel)?;
        match confine::take(&dir, &file, to) {
            // A new process started in between and emptied the folder.
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                self.ask(ext, source, cmd, params, cancel)?;
                confine::take(&dir, &file, to)
            }
            r => r,
        }
        .map_err(|e| format!("The file could not be saved ({e})"))?;
        Ok(r)
    }

    /// Loads an extension just downloaded and returns what it contains.
    pub fn try_load(&self, ext: &ExtFile) -> Answer {
        let load = |p: &Process| {
            let slot = p.slot(ext);
            let mut loaded = lock(&slot);
            let r = p.call(self.id(), "load", self.load_params(ext), &Cancel::default())?;
            *loaded = Some(ext.file.clone());
            Ok(r)
        };
        self.working(|| {
            let p = self.process()?;
            match load(&p) {
                Err(e) if e != LATE && !p.alive.load(Ordering::SeqCst) => load(&*self.process()?),
                r => r,
            }
        })
    }

    /// Lets go of an extension's file, so it can be deleted or replaced.
    pub fn unload(&self, pkg: &str) {
        let _ = self.working(|| {
            let Some(p) = lock(&self.process).clone() else { return Ok(Value::Null) };
            lock(&p.loaded).remove(pkg);
            p.locals.forget(pkg);
            p.call(self.id(), "unload", json!({ "pkg": pkg }), &Cancel::default())
        });
    }

    fn load_in(&self, p: &Process, ext: &ExtFile, cancel: &Cancel) -> Result<(), String> {
        let slot = p.slot(ext);
        let mut loaded = loop {
            match slot.try_lock() {
                Ok(l) => break l,
                Err(TryLockError::Poisoned(e)) => break e.into_inner(),
                Err(TryLockError::WouldBlock) if cancel.is_cancelled() => return Err("CANCELLED".into()),
                Err(TryLockError::WouldBlock) => std::thread::sleep(Duration::from_millis(20)),
            }
        };
        if loaded.as_ref() != Some(&ext.file) {
            p.call(self.id(), "load", self.load_params(ext), &Cancel::default())?;
            *loaded = Some(ext.file.clone());
        }
        Ok(())
    }

    fn load_params(&self, ext: &ExtFile) -> Value {
        json!({ "path": self.paths.dir("extensions").join(&ext.file), "pkg": ext.pkg, "key": ext.key })
    }

    fn id(&self) -> u64 {
        self.next.fetch_add(1, Ordering::Relaxed)
    }

    fn working<T>(&self, f: impl FnOnce() -> T) -> T {
        struct Done<'a>(&'a Host);
        impl Drop for Done<'_> {
            fn drop(&mut self) {
                *lock(&self.0.last) = Instant::now();
                self.0.busy.fetch_sub(1, Ordering::SeqCst);
            }
        }
        self.busy.fetch_add(1, Ordering::SeqCst);
        let _done = Done(self);
        f()
    }

    fn process(&self) -> Result<Arc<Process>, String> {
        let mut slot = lock(&self.process);
        if let Some(p) = slot.as_ref() {
            if p.alive.load(Ordering::SeqCst) {
                return Ok(p.clone());
            }
            p.stop();
        }
        *slot = None;
        let p = Process::start(&self.paths)?;
        let session = lock(&self.session).clone();
        if session["cookies"].is_array() {
            p.send(&json!({ "id": 0, "cmd": "session", "agent": session["agent"], "cookies": session["cookies"] }));
        }
        *slot = Some(p.clone());
        Ok(p)
    }
}

impl Process {
    fn start(paths: &Paths) -> Result<Arc<Process>, String> {
        let err = |e: std::io::Error| format!("HOST {e}");
        let host = paths.dir("host");
        let _ = std::fs::remove_dir_all(host.join("tmp"));
        let _ = std::fs::remove_dir_all(host.join("out"));
        // The only places the process can see besides Windows itself. It writes only inside `host`.
        let mut folders = vec![Folder::read(paths.java.ancestors().nth(2).unwrap_or(&paths.java)), Folder::read(&paths.host_lib)];
        folders.push(Folder::read(&paths.dir("extensions")));
        folders.push(Folder::read(&host));
        for d in WRITABLE {
            std::fs::create_dir_all(host.join(d)).map_err(err)?;
            folders.push(Folder::write(&host.join(d)));
        }
        let log = File::create(host.join("host.log")).map_err(err)?;
        let args = [
            "-Djava.security.manager=allow".into(),
            "-Xms16m".into(),
            "-Xmx384m".into(),
            // Room for the scripts of extensions that run on their own threads; taken only if used.
            "-Xss2m".into(),
            // Small and quick to start, which matters more here than peak speed.
            "-XX:+UseSerialGC".into(),
            "-XX:TieredStopAtLevel=1".into(),
            "-XX:-UsePerfData".into(),
            "-Xshare:auto".into(),
            "-Dfile.encoding=UTF-8".into(),
            "-cp".into(),
            paths.host_lib.join("*"),
            "sumika.host.MainKt".into(),
            "--data".into(),
            host.clone(),
            "--extensions".into(),
            paths.dir("extensions"),
        ];
        let (child, stdin, stdout) =
            confine::spawn(&paths.java, &args, &host.join("tmp"), &folders, log).map_err(|e| format!("HOST {}: {e}", paths.java.display()))?;
        let (ready, is_ready) = channel();
        let (to_stdin, lines) = channel::<String>();
        let queued = Arc::new(AtomicUsize::new(0));
        let left = queued.clone();
        std::thread::spawn(move || {
            let mut stdin = stdin;
            for l in lines {
                left.fetch_sub(l.len(), Ordering::Relaxed);
                if stdin.write_all(l.as_bytes()).is_err() {
                    break;
                }
            }
        });
        let p = Arc::new_cyclic(|me: &Weak<Process>| Process {
            child,
            stdin: Mutex::new(Some(to_stdin)),
            queued,
            // The host announces itself with an answer to request 0.
            waiting: Mutex::new(HashMap::from([(0, ready)])),
            alive: AtomicBool::new(true),
            loaded: Mutex::new(HashMap::new()),
            browser: {
                let me = me.clone();
                Browser::new(paths.dir("browser"), move |event, wait| me.upgrade().is_some_and(|p| p.tell(event, wait)))
            },
            locals: {
                let me = me.clone();
                Locals::new(move |v| me.upgrade().is_some_and(|p| p.alive.load(Ordering::SeqCst) && p.send(&v)))
            },
        });
        let reader = p.clone();
        std::thread::spawn(move || reader.read(stdout));
        match is_ready.recv_timeout(START) {
            Ok(Ok(_)) => Ok(p),
            _ => {
                p.stop();
                Err("HOST the process that runs extensions did not start".into())
            }
        }
    }

    fn slot(&self, ext: &ExtFile) -> Slot {
        lock(&self.loaded).entry(ext.pkg.clone()).or_default().clone()
    }

    fn read(&self, out: impl std::io::Read) {
        let mut out = BufReader::new(out);
        loop {
            let mut line = Vec::new();
            match (&mut out).take(MAX_LINE).read_until(b'\n', &mut line) {
                Ok(n) if n > 0 && (n as u64) < MAX_LINE => {}
                _ => break,
            }
            let Ok(mut v) = serde_json::from_slice::<Value>(&line) else { continue };
            if v["browser"].is_object() {
                self.browser.order(v["browser"].take());
                continue;
            }
            if v["line"].is_u64() {
                self.locals.heard(&v);
                continue;
            }
            let Some(tx) = v["id"].as_u64().and_then(|id| lock(&self.waiting).remove(&id)) else { continue };
            let _ = tx.send(if v["ok"].as_bool() == Some(true) {
                Ok(v["result"].take())
            } else {
                Err(v["error"].as_str().unwrap_or("unknown error").to_string())
            });
        }
        // Order matters: whoever registers after this sees `alive` false and gives up by itself.
        self.alive.store(false, Ordering::SeqCst);
        lock(&self.waiting).clear();
        self.browser.close();
        self.locals.close();
        self.child.kill();
    }

    fn send(&self, v: &Value) -> bool {
        let line = format!("{v}\n");
        lock(&self.stdin).as_ref().is_some_and(|s| {
            self.queued.fetch_add(line.len(), Ordering::Relaxed);
            s.send(line).is_ok()
        })
    }

    /// Something that happened in a page. Can wait if the process is behind: pages can send a lot.
    fn tell(&self, mut event: Value, wait: bool) -> bool {
        while wait && self.queued.load(Ordering::Relaxed) > MAX_QUEUED && self.alive.load(Ordering::SeqCst) {
            std::thread::sleep(Duration::from_millis(5));
        }
        event["id"] = json!(0);
        event["cmd"] = json!("browser");
        self.alive.load(Ordering::SeqCst) && self.send(&event)
    }

    fn call(&self, id: u64, cmd: &str, mut params: Value, cancel: &Cancel) -> Answer {
        if cancel.is_cancelled() {
            return Err("CANCELLED".into());
        }
        let gone = || Err("HOST the process that runs extensions stopped".to_string());
        let (tx, rx) = channel();
        lock(&self.waiting).insert(id, tx);
        params["id"] = json!(id);
        params["cmd"] = json!(cmd);
        if !self.alive.load(Ordering::SeqCst) || !self.send(&params) {
            lock(&self.waiting).remove(&id);
            return gone();
        }
        let start = Instant::now();
        loop {
            match rx.recv_timeout(Duration::from_millis(100)) {
                Ok(r) => return r,
                Err(RecvTimeoutError::Disconnected) => return gone(),
                Err(RecvTimeoutError::Timeout) => {
                    let late = start.elapsed() > ANSWER;
                    if late || cancel.is_cancelled() {
                        lock(&self.waiting).remove(&id);
                        self.send(&json!({ "id": 0, "cmd": "cancel", "target": id }));
                        if late {
                            // The host has its own limit, shorter: an extension is stuck and holds one of
                            // its few workers for good. A new process will start at the next request.
                            self.alive.store(false, Ordering::SeqCst);
                            self.child.kill();
                        }
                        return Err(if late { LATE } else { "CANCELLED" }.into());
                    }
                }
            }
        }
    }

    /// Closing its input is enough: the host leaves by itself. If it does not, it is ended.
    fn stop(self: &Arc<Self>) {
        self.alive.store(false, Ordering::SeqCst);
        lock(&self.stdin).take();
        self.browser.close();
        self.locals.close();
        let me = self.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_secs(2));
            me.child.kill();
        });
    }
}

pub fn is_cancelled(e: &str) -> bool {
    e == "CANCELLED"
}

/// Turns the errors of the host into something worth reading.
pub fn friendly(e: &str) -> String {
    if let Some(m) = crate::sitecheck::message(e) {
        return m;
    }
    let has = |s: &str| e.contains(s);
    if has("UNTRUSTED_KEY") {
        "This extension is not signed with the key of its repository, so it was refused.".into()
    } else if has("UnknownHostException") || has("ConnectException") || has("NoRouteToHost") || has("SocketException") || e.starts_with("NETWORK") {
        "No connection. Check the network, then try again.".into()
    } else if has("Timeout") || has("timed out") {
        "The site took too long to answer.".into()
    } else if ["VerifyError", "NoClassDefFoundError", "NoSuchMethodError", "NoSuchFieldError", "AbstractMethodError", "ClassFormatError"].iter().any(|k| e.starts_with(k)) {
        "This extension does not work on Windows yet.".into()
    } else if has("NO_SOURCE") {
        "The extension of this series is not installed. Install it again from Explore › Extensions.".into()
    } else if has("HTTP 404") || has("HTTP error 404") {
        "The site no longer has this page.".into()
    } else if has("HTTP 403") || has("HTTP error 403") {
        "The site refused the connection (error 403). It may not accept your country or your network.".into()
    } else if has("HTTP 429") || has("HTTP error 429") {
        "The site asked to slow down. Try again in a few minutes.".into()
    } else if let Some(m) = e.strip_prefix("HOST ") {
        format!("The extension engine could not work: {m}")
    } else {
        // "SomeException: message" -> "message"
        let e: String = e.lines().next().unwrap_or_default().chars().take(300).collect();
        match e.split_once(": ") {
            Some((kind, m)) if !m.is_empty() && !kind.contains(' ') => m.to_string(),
            _ => e.trim_end_matches(": ").to_string(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn errors_are_readable() {
        assert!(friendly("IOException: SITE_CHECK https://a.com/b").starts_with("a.com wants"));
        assert!(friendly("UnknownHostException: x").starts_with("No connection"));
        assert_eq!(friendly("IllegalStateException: Log in first"), "Log in first");
        assert_eq!(friendly("NullPointerException: "), "NullPointerException");
        assert_eq!(friendly("plain"), "plain");
        assert_eq!(friendly("VerifyError: Bad type\nException Details"), "This extension does not work on Windows yet.");
        assert_eq!(friendly("SomeError: one\ntwo"), "one");
    }
}
