//! The browser of the extensions, seen from the app: starts `Sumika.exe --pages` (`pages.rs`) when the process
//! that runs the extensions asks for a page, carries messages between the two, and ends it when nobody has used
//! it for a while. Each host process has its own: the pages of one are never seen by another.

use crate::confine::{self, Hidden};
use crate::pages::MAX_LINE;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::ffi::OsStr;
use std::io::{BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, AtomicUsize, Ordering};
use std::sync::mpsc::{Sender, channel};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

/// Two are open at once (`pages.rs`), the others wait.
const MAX_PAGES: usize = 20;
/// Of one extension.
const MAX_OF_ONE: usize = 12;
/// How long it stays with nothing to do: extensions often open a page after another.
const IDLE: Duration = Duration::from_secs(20);
/// The process ends its pages before this. One that does not is stuck.
const STUCK: Duration = Duration::from_secs(400);
const MEMORY: usize = 1536 << 20;
const PROCESSES: u32 = 40;
/// Orders waiting for a process that does not read them.
const MAX_QUEUED: usize = 64 << 20;

struct Running {
    /// Which start this is.
    number: u32,
    process: Hidden,
    lines: Sender<String>,
    queued: Arc<AtomicUsize>,
    profile: PathBuf,
}

#[derive(Default)]
struct Inner {
    running: Option<Running>,
    /// Since when, and of which extension.
    pages: HashMap<u64, (Instant, String)>,
    used: Option<Instant>,
    closed: bool,
}

/// Processes that have just ended, whose data is being deleted.
static ENDING: AtomicUsize = AtomicUsize::new(0);

/// For when the app has closed: gives the data of the pages the time to go, but not much.
pub fn settle() {
    let start = Instant::now();
    while ENDING.load(Ordering::SeqCst) > 0 && start.elapsed() < Duration::from_secs(2) {
        std::thread::sleep(Duration::from_millis(20));
    }
}

pub struct Browser {
    dir: PathBuf,
    /// The second value: whether to wait if the host is behind.
    to_host: Box<dyn Fn(Value, bool) -> bool + Send + Sync>,
    inner: Mutex<Inner>,
}

impl Browser {
    pub fn new(dir: PathBuf, to_host: impl Fn(Value, bool) -> bool + Send + Sync + 'static) -> Arc<Browser> {
        Arc::new(Browser { dir, to_host: Box::new(to_host), inner: Mutex::default() })
    }

    fn lock(&self) -> MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Carries an order of the host to the pages.
    pub fn order(self: &Arc<Self>, order: Value) {
        let Some(id) = order["page"].as_u64() else { return };
        let mut i = self.lock();
        if i.closed {
            return;
        }
        let whose = order["profile"].as_str().unwrap_or_default();
        match order["op"].as_str() {
            Some("open") if i.pages.contains_key(&id) => return,
            Some("open") if i.pages.len() >= MAX_PAGES || i.pages.values().filter(|p| p.1 == whose).count() >= MAX_OF_ONE => {
                drop(i);
                self.gone(&[id], "The extension opened too many pages.");
                return;
            }
            Some("open") => {
                if i.running.is_none() {
                    match self.start() {
                        Ok(r) => i.running = Some(r),
                        Err(e) => {
                            drop(i);
                            self.gone(&[id], &format!("The browser could not start ({e})."));
                            return;
                        }
                    }
                }
                i.pages.insert(id, (Instant::now(), whose.to_string()));
            }
            _ if !i.pages.contains_key(&id) => return,
            Some("close") => drop(i.pages.remove(&id)),
            _ => {}
        }
        i.used = Some(Instant::now());
        let Some(r) = &i.running else { return };
        let line = format!("{order}\n");
        if r.queued.fetch_add(line.len(), Ordering::Relaxed) > MAX_QUEUED || line.len() as u64 >= MAX_LINE {
            let pages = self.end(&mut i);
            drop(i);
            self.gone(&pages, "The extension asked too much of its pages.");
            return;
        }
        let _ = r.lines.send(line);
    }

    /// The host is going away: no more pages.
    pub fn close(&self) {
        let mut i = self.lock();
        i.closed = true;
        self.end(&mut i);
    }

    /// Ends the process, if any, and returns the pages that were open.
    fn end(&self, i: &mut Inner) -> Vec<u64> {
        if let Some(r) = i.running.take() {
            ENDING.fetch_add(1, Ordering::SeqCst);
            std::thread::spawn(move || {
                drop(r.lines);
                drop(r.process);
                forget(&r.profile);
                ENDING.fetch_sub(1, Ordering::SeqCst);
            });
        }
        i.pages.drain().map(|(id, _)| id).collect()
    }

    /// Never waits: called also by the thread that reads what the host writes, and each would wait for the other.
    fn gone(&self, pages: &[u64], why: &str) {
        for id in pages {
            (self.to_host)(json!({ "page": id, "event": "gone", "text": why }), false);
        }
    }

    fn start(self: &Arc<Self>) -> std::io::Result<Running> {
        static NUMBER: AtomicU32 = AtomicU32::new(0);
        let number = NUMBER.fetch_add(1, Ordering::Relaxed);
        let profile = self.dir.join(format!("{}-{number}", std::process::id()));
        std::fs::create_dir_all(&profile)?;
        let (process, mut stdin, stdout) =
            confine::hidden(&[OsStr::new("--pages"), profile.as_os_str()], PROCESSES, MEMORY).inspect_err(|_| forget(&profile))?;
        let (lines, orders) = channel::<String>();
        let queued = Arc::new(AtomicUsize::new(0));
        let left = queued.clone();
        std::thread::spawn(move || {
            for l in orders {
                left.fetch_sub(l.len(), Ordering::Relaxed);
                if stdin.write_all(l.as_bytes()).is_err() {
                    break;
                }
            }
        });
        let me = self.clone();
        std::thread::spawn(move || me.read(number, stdout));
        let me = Arc::downgrade(self);
        std::thread::spawn(move || {
            loop {
                std::thread::sleep(Duration::from_secs(2));
                if me.upgrade().is_none_or(|b| !b.watch(number)) {
                    return;
                }
            }
        });
        Ok(Running { number, process, lines, queued, profile })
    }

    /// Ends the process if it is not needed or stuck. False when it is no longer there.
    fn watch(&self, number: u32) -> bool {
        let mut i = self.lock();
        if i.running.as_ref().is_none_or(|r| r.number != number) {
            return false;
        }
        let idle = i.pages.is_empty() && i.used.is_none_or(|u| u.elapsed() > IDLE);
        if !idle && i.pages.values().all(|p| p.0.elapsed() < STUCK) {
            return true;
        }
        let pages = self.end(&mut i);
        drop(i);
        self.gone(&pages, "The browser stopped answering.");
        false
    }

    fn read(&self, number: u32, out: impl Read) {
        let mut out = BufReader::new(out);
        loop {
            let mut line = Vec::new();
            match (&mut out).take(MAX_LINE).read_until(b'\n', &mut line) {
                Ok(n) if n > 0 && (n as u64) < MAX_LINE => {}
                _ => break,
            }
            let Ok(event) = serde_json::from_slice::<Value>(&line) else { continue };
            let Some(id) = event["page"].as_u64() else { continue };
            let known = {
                let mut i = self.lock();
                i.used = Some(Instant::now());
                if event["event"] == "gone" { i.pages.remove(&id).is_some() } else { i.pages.contains_key(&id) }
            };
            if known && !(self.to_host)(event, true) {
                break;
            }
        }
        let mut i = self.lock();
        if i.running.as_ref().is_some_and(|r| r.number == number) {
            let pages = self.end(&mut i);
            drop(i);
            self.gone(&pages, "The browser stopped.");
        }
    }
}

/// Deletes the data of a process that has just ended: Windows frees its files a little later.
fn forget(profile: &Path) {
    for _ in 0..20 {
        if std::fs::remove_dir_all(profile).is_ok() || !profile.exists() {
            return;
        }
        std::thread::sleep(Duration::from_millis(250));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_known_pages_reach_the_browser() {
        let said = Arc::new(Mutex::new(Vec::new()));
        let s = said.clone();
        let b = Browser::new(std::env::temp_dir().join("br-none"), move |v, _| {
            s.lock().unwrap().push(v);
            true
        });
        for order in [json!({}), json!({ "op": "open" }), json!({ "op": "eval", "page": 1 }), json!({ "op": "close", "page": 1 }), json!([1])] {
            b.order(order);
        }
        assert!(b.lock().running.is_none());
        {
            let mut i = b.lock();
            i.pages.extend((0..MAX_OF_ONE as u64).map(|n| (n, (Instant::now(), "a".to_string()))));
        }
        b.order(json!({ "op": "open", "page": 99, "profile": "a" }));
        assert_eq!(said.lock().unwrap().len(), 1);
        b.lock().pages.extend((20..20 + (MAX_PAGES - MAX_OF_ONE) as u64).map(|n| (n, (Instant::now(), n.to_string()))));
        b.order(json!({ "op": "open", "page": 99, "profile": "b" }));
        assert_eq!(said.lock().unwrap().len(), 2);
        assert_eq!(said.lock().unwrap()[0]["event"], "gone");
        b.close();
        b.order(json!({ "op": "open", "page": 5 }));
        assert!(b.lock().running.is_none() && b.lock().pages.is_empty());
    }
}
