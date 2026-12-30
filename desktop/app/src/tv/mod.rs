//! Episodes on a TV: finds the TVs at home, and plays on one of them whatever it speaks, DLNA or Google
//! Cast. A session is one thread and one small server for the length of one episode; without a session or
//! an open list nothing here runs.

mod cast;
mod cut;
mod dlna;
mod dns;
mod media;
mod mixer;
mod network;
mod recovery;
use recovery::*;
mod server;
mod subtitles;
#[cfg(all(test, debug_assertions))]
mod tests;
mod ui;

pub(super) use ui::Link;

use crate::host::Cancel;
use crate::save::Own;
use serde_json::Value;
use std::cell::RefCell;
use std::mem::discriminant;
use std::net::Ipv4Addr;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::{self, Receiver, SyncSender};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};
use url::Url;


/// This PC and the TV, on the network of the house.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Home {
    local: Ipv4Addr,
    peer: Ipv4Addr,
}

#[derive(Clone, Debug, PartialEq)]
enum Protocol {
    Cast(u16),
    Dlna { transport: Url, rendering: Option<Url> },
}

#[derive(Clone, Debug, PartialEq)]
pub(super) struct Device {
    home: Home,
    name: String,
    id: String,
    protocol: Protocol,
}

impl Device {
    fn cast(&self) -> bool {
        matches!(self.protocol, Protocol::Cast(_))
    }

    fn same(&self, other: &Self) -> bool {
        self.home.peer == other.home.peer || !self.id.is_empty() && self.id == other.id
    }
}

struct Episode {
    video: Value,
    own: Option<Own>,
    title: String,
    position: f64,
    duration: f64,
    paused: bool,
    /// Languages chosen before, and the tracks chosen now: audio, then subtitles.
    audio: String,
    sub: String,
    pick: [Option<usize>; 2],
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) enum Command {
    Pause(bool),
    Seek(f64),
    Volume(f64),
    Mute(bool),
    Stop,
}

#[derive(Debug, PartialEq)]
enum Event {
    Device(Device),
    Tracks(Value),
    Time(Time),
    Volume(f64, bool),
    Note(&'static str),
    Finished,
    Error(&'static str),
}

#[derive(Clone, Copy, Debug, PartialEq)]
struct Time {
    at: f64,
    length: f64,
    paused: bool,
    busy: bool,
    /// The TV said it is there; if not, it is only where it was told to go.
    sure: bool,
}

type Result<T> = std::result::Result<T, &'static str>;

const LOST: &str = "The TV stopped responding.";
const FIREWALL: &str = "The TV did not reach this PC. Windows Firewall may be blocking Sumika.";
const REFUSED: &str = "The TV could not play this video.";
pub(super) const STOPPED: &str = "Playback stopped on the TV.";
const REPLACED: &str = "Something else took over on the TV.";

/// Made-up TVs and sites on this PC, for the tests: never in what is released.
pub(crate) const LOCAL: bool = cfg!(all(debug_assertions, any(test, feature = "testkit")));

/// How long the TV may take to ask for the video, and to say anything at all.
const CONTACT: Duration = Duration::from_secs(if cfg!(test) { 3 } else { 15 });
const SILENCE: Duration = Duration::from_millis(if cfg!(test) { 500 } else { 5000 });
const PATIENCE: Duration = Duration::from_secs(if cfg!(test) { 7 } else { 600 });

pub(super) fn retry_after(tries: usize) -> Duration {
    Duration::from_secs([2, 5, 10, 20, 30][tries.min(4)])
}

/// Televisions say "stopped" both at the end and when someone stops them.
fn near_end(at: f64, length: f64) -> bool {
    length > 0.0 && at >= length - (length / 50.0).max(10.0)
}

/// What the player holds: letting go of it stops the TV.
struct Remote {
    /// Another one takes its place: the TV is not to be stopped.
    replacing: Cancel,
    /// Set aside, to go on only with what it was already playing.
    aside: Cancel,
    tx: SyncSender<Command>,
    cancel: Cancel,
    /// Shared with the session, which can be busy asking for its video while this one still plays.
    before: Before,
    receiver: Receiving,
}

type Before = Arc<Mutex<Option<Remote>>>;
/// Shared only by consecutive attempts on the same TV. A fresh start gets a new one.
#[derive(Default)]
struct Handover {
    session: String,
    /// The TV may still report a URL sent before a seek, renewal or episode change.
    addresses: std::collections::HashSet<String>,
    replaced: bool,
}
type Receiving = Arc<Mutex<Handover>>;

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Only takes it: letting go of it here, under the lock, would stop the TV.
fn take(before: &Before) -> Option<Remote> {
    lock(before).take()
}

impl Remote {
    /// False when nobody listens any more. A full queue is still a TV at work.
    fn send(&self, c: Command) -> bool {
        if matches!(c, Command::Pause(_))
            && let Some(b) = &*lock(&self.before)
        {
            b.send(c);
        }
        !matches!(self.tx.try_send(c), Err(mpsc::TrySendError::Disconnected(_)))
    }
}

impl Drop for Remote {
    fn drop(&mut self) {
        // Before looking for the other: if the session took it first, stopping the TV is up to the session.
        self.cancel.cancel();
        let _ = self.tx.try_send(Command::Stop);
        let before = take(&self.before);
        if let Some(b) = before.filter(|_| self.replacing.is_cancelled()) {
            b.replacing.cancel();
        }
    }
}

/// One session at a time, also across episodes: the "stop" of one must not land on the next.
#[cfg(not(test))]
static LINE: Mutex<()> = Mutex::new(());

// Each test drives its own TV. Only its successive episodes must wait for one another.
#[cfg(test)]
thread_local! {
    static LINE: Arc<Mutex<()>> = Arc::default();
}

/// Sessions not over yet.
static OPEN: AtomicUsize = AtomicUsize::new(0);

struct Open;

impl Drop for Open {
    fn drop(&mut self) {
        OPEN.fetch_sub(1, Ordering::SeqCst);
    }
}

/// For when the app has closed: gives the TV the time to hear "stop", but not much.
pub fn settle() {
    let start = Instant::now();
    while OPEN.load(Ordering::SeqCst) > 0 && start.elapsed() < Duration::from_secs(3) {
        std::thread::sleep(Duration::from_millis(20));
    }
}

struct Session<'a> {
    device: RefCell<Device>,
    episode: Episode,
    rx: Receiver<Command>,
    replacing: Cancel,
    aside: Cancel,
    /// The session of before: it plays until this one has something to show, and stops the TV if this never has.
    before: Before,
    receiver: Receiving,
    /// A command read too early.
    next: RefCell<Option<Command>>,
    cancel: Cancel,
    tell: &'a (dyn Fn(Event) + Sync),
}

impl Session<'_> {
    fn run(&self, line: &Mutex<()>) -> Result<()> {
        let cast = self.device.borrow().cast();
        let start = Instant::now();
        let mut tries = 0;
        let show = loop {
            match media::prepare(&self.episode, cast, &self.cancel) {
                Err(media::AGAIN) if start.elapsed() < PATIENCE => {
                    if tries == 0 {
                        (self.tell)(Event::Note("No connection: trying again"));
                    }
                    let delay = retry_after(tries);
                    tries += 1;
                    let since = Instant::now();
                    while since.elapsed() < delay && start.elapsed() < PATIENCE {
                        if self.cancel.is_cancelled() {
                            return Ok(());
                        }
                        std::thread::sleep(Duration::from_millis(100));
                    }
                }
                Err(media::AGAIN) => return Err(media::FETCH),
                result => break result?,
            }
        };
        if self.cancel.is_cancelled() {
            return Ok(());
        }
        while self.aside.is_cancelled() {
            // Something else is being asked for: this would only show for a moment.
            if self.cancel.is_cancelled() {
                return Ok(());
            }
            std::thread::sleep(Duration::from_millis(50));
        }
        (self.tell)(Event::Tracks(show.tracks.clone()));
        let after = take(&self.before).inspect(|b| b.replacing.cancel()).is_some();
        let _line: MutexGuard<()> = lock(line);
        // The one of before left without a word: stopping the TV is up to this one.
        if self.cancel.is_cancelled() && (!after || self.replacing.is_cancelled()) {
            return Ok(());
        }
        let result = if cast {
            cast::play(self, &show)
        } else if lock(&self.receiver).replaced {
            Err(REPLACED)
        } else {
            dlna::play(self, &show)
        };
        // The player may already ignore this attempt's events. Tell its successor
        // before releasing the line, including when a handover was cancelled.
        if result == Err(REPLACED) {
            *lock(&self.receiver) = Handover { replaced: true, ..Default::default() };
        }
        result
    }

    fn update(&self, device: Device) {
        if device != *self.device.borrow() {
            self.device.replace(device.clone());
            (self.tell)(Event::Device(device));
        }
    }

    /// The next thing asked. Of many places or volumes in a row, as from a slider, only the last counts.
    fn command(&self, wait: Duration) -> Option<Command> {
        if self.cancel.is_cancelled() {
            return Some(Command::Stop);
        }
        let mut c = match self.next.take() {
            Some(c) => c,
            None => match self.rx.recv_timeout(wait) {
                Ok(c) => c,
                Err(mpsc::RecvTimeoutError::Disconnected) => return Some(Command::Stop),
                Err(mpsc::RecvTimeoutError::Timeout) => return None,
            },
        };
        while matches!(c, Command::Seek(_) | Command::Volume(_)) {
            match self.rx.try_recv() {
                Ok(later) if discriminant(&later) == discriminant(&c) => c = later,
                Ok(other) => {
                    self.next.replace(Some(other));
                    break;
                }
                Err(_) => break,
            }
        }
        Some(c)
    }
}

fn start(device: Device, episode: Episode, before: Option<Remote>, tell: impl Fn(Event) + Send + Sync + 'static) -> Remote {
    let (tx, rx) = mpsc::sync_channel(1024);
    let cancel = Cancel::default();
    let (replacing, aside) = (Cancel::default(), Cancel::default());
    let receiver = before.as_ref().map(|b| b.receiver.clone()).unwrap_or_default();
    let before = Arc::new(Mutex::new(before));
    let remote = Remote { tx, cancel: cancel.clone(), replacing: replacing.clone(), aside: aside.clone(), before: before.clone(), receiver: receiver.clone() };
    OPEN.fetch_add(1, Ordering::SeqCst);
    let open = Open;
    #[cfg(test)]
    let line = LINE.with(Clone::clone);
    std::thread::spawn(move || {
        let _open = open;
        #[cfg(not(test))]
        let line = &LINE;
        #[cfg(test)]
        let line = &line;
        let session = Session { device: RefCell::new(device), episode, rx, replacing, aside, before, receiver, next: RefCell::new(None), cancel, tell: &tell };
        if let Err(e) = session.run(line)
            && !session.cancel.is_cancelled()
        {
            tell(Event::Error(e))
        }
        if let Some(b) = take(&session.before).filter(|_| session.replacing.is_cancelled()) {
            b.replacing.cancel();
        }
    });
    remote
}
