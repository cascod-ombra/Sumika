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
use std::sync::{Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};
use url::Url;
use windows::Win32::System::Power::{ES_CONTINUOUS, ES_SYSTEM_REQUIRED, SetThreadExecutionState};

/// This PC and the TV, on the network of the house.
#[derive(Clone, Copy, Debug)]
struct Home {
    local: Ipv4Addr,
    peer: Ipv4Addr,
}

#[derive(Clone)]
enum Protocol {
    Cast(u16),
    Dlna { transport: Url, rendering: Option<Url> },
}

#[derive(Clone)]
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
const STOPPED: &str = "Playback stopped on the TV.";
const REPLACED: &str = "Something else took over on the TV.";

/// Made-up TVs and sites on this PC, for the tests: never in what is released.
pub(crate) const LOCAL: bool = cfg!(all(debug_assertions, any(test, feature = "testkit")));

/// How long the TV may take to ask for the video, and to say anything at all.
const CONTACT: Duration = Duration::from_secs(if cfg!(test) { 3 } else { 15 });
const SILENCE: Duration = Duration::from_secs(if cfg!(test) { 4 } else { 18 });

/// Televisions say "stopped" both at the end and when someone stops them.
fn near_end(at: f64, length: f64) -> bool {
    length > 0.0 && at >= length - (length / 50.0).max(10.0)
}

/// What the player holds: letting go of it stops the TV.
struct Remote {
    tx: SyncSender<Command>,
    cancel: Cancel,
}

impl Drop for Remote {
    fn drop(&mut self) {
        self.cancel.cancel();
        let _ = self.tx.try_send(Command::Stop);
    }
}

/// One session at a time, also across episodes: the "stop" of one must not land on the next.
static LINE: Mutex<()> = Mutex::new(());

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
    device: Device,
    episode: Episode,
    rx: Receiver<Command>,
    /// A command read too early.
    next: RefCell<Option<Command>>,
    cancel: Cancel,
    tell: &'a (dyn Fn(Event) + Sync),
}

impl Session<'_> {
    fn run(&self) -> Result<()> {
        let show = media::prepare(&self.episode, self.device.cast(), &self.cancel)?;
        if self.cancel.is_cancelled() {
            return Ok(());
        }
        (self.tell)(Event::Tracks(show.tracks.clone()));
        let _line: MutexGuard<()> = LINE.lock().unwrap_or_else(PoisonError::into_inner);
        if self.cancel.is_cancelled() {
            return Ok(());
        }
        // SAFETY: a flag of this thread, gone when it ends. The PC must not sleep while the TV takes the video from it.
        unsafe { SetThreadExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED) };
        match &self.device.protocol {
            Protocol::Cast(port) => cast::play(self, &show, *port),
            Protocol::Dlna { transport, rendering } => dlna::play(self, &show, transport, rendering.as_ref()),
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

fn start(device: Device, episode: Episode, tell: impl Fn(Event) + Send + Sync + 'static) -> Remote {
    let (tx, rx) = mpsc::sync_channel(1024);
    let cancel = Cancel::default();
    let remote = Remote { tx, cancel: cancel.clone() };
    OPEN.fetch_add(1, Ordering::SeqCst);
    let open = Open;
    std::thread::spawn(move || {
        let _open = open;
        let session = Session { device, episode, rx, next: RefCell::new(None), cancel, tell: &tell };
        if let Err(e) = session.run()
            && !session.cancel.is_cancelled()
        {
            tell(Event::Error(e))
        }
    });
    remote
}
