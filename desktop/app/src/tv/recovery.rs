//! What a TV may have meant by "stopped", and how to get back to it.
use super::*;
use server::Server;

pub(super) const CONFIRM: Duration = Duration::from_millis(if cfg!(test) { 90 } else { 1000 });
pub(super) const RESUME: Duration = Duration::from_millis(if cfg!(test) { 600 } else { 6000 });
const RECENT: Duration = Duration::from_secs(45);
const FIND: Duration = Duration::from_millis(if cfg!(test) { 700 } else { 20000 });

#[derive(Clone, Copy, PartialEq, Debug)]
pub(super) enum Report {
    Empty,
    Stopped,
    Other,
    Error,
    Cancelled,
    Interrupted,
    Finished,
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub(super) enum Action {
    Finish,
    Leave(&'static str),
    Reload,
    Hold,
}

/// A TV switched off and on forgets our address. Leave it alone if our network was fine.
fn decide(report: Report, time: Time, sent: bool, trouble: bool, back: bool, played: bool) -> Action {
    use Action::*;
    use Report::*;
    match report {
        Cancelled => Leave(STOPPED),
        Interrupted => Leave(REPLACED),
        Finished => Finish,
        Other => Leave(REPLACED),
        _ if time.paused => Hold,
        Error if trouble || played => Reload,
        Error => Leave(REFUSED),
        _ if near_end(time.at, time.length) || time.length <= 0. && sent => Finish,
        Empty if back => Leave(STOPPED),
        _ if trouble => Reload,
        _ => Leave(STOPPED),
    }
}

struct Search {
    stop: Cancel,
    found: Receiver<Device>,
}
impl Drop for Search {
    fn drop(&mut self) {
        self.stop.cancel();
    }
}

impl Search {
    fn new(device: Device) -> Self {
        let stop = Cancel::default();
        let cancel = stop.clone();
        let (tx, found) = mpsc::channel();
        std::thread::spawn(move || {
            let take = |d: Device| {
                if !d.id.is_empty() && d.id == device.id && d.cast() == device.cast() && d != device {
                    let _ = tx.send(d);
                }
            };
            #[cfg(test)]
            if device.home.peer.is_loopback() {
                for d in PRETEND.lock().unwrap().iter().cloned() {
                    take(d);
                }
                return;
            }
            network::search(cancel, take);
        });
        Self { stop, found }
    }
}

#[cfg(test)]
pub(super) static PRETEND: Mutex<Vec<Device>> = Mutex::new(vec![]);

pub(super) struct Recovery {
    pub time: Time,
    pub resume: Option<Instant>,
    pub held: bool,
    pub reload: bool,
    pub expired: bool,
    /// The player is renewing the URL. Keep controlling buffered playback only.
    pub renewing: bool,
    pub seek: bool,
    pub pause: bool,
    /// The TV ran out of a stream that was cut under it.
    pub dry: bool,
    /// This PC was without its network.
    away: bool,
    heard: Instant,
    round: Instant,
    reason: Option<Instant>,
    changed: bool,
    back: bool,
    first: Option<(Report, Instant)>,
    search: Option<Search>,
    looked: Option<Instant>,
    tries: usize,
    misses: usize,
    progress: f64,
    played: f64,
    /// The last place the TV said it was in.
    pub reached: f64,
    telling: bool,
}

impl Recovery {
    pub fn new(s: &Session, length: f64) -> Self {
        let now = Instant::now();
        Self {
            time: Time { at: s.episode.position, length, paused: s.episode.paused, busy: true, sure: false },
            resume: None, held: false, reload: false, expired: false, renewing: false, seek: false, pause: false, dry: false, away: false,
            heard: now, round: now, reason: None, changed: false, back: false, first: None,
            search: None, looked: None, tries: 0, misses: 0, progress: 0., played: 0., reached: s.episode.position, telling: false,
        }
    }

    pub fn check(&mut self, s: &Session, server: &Server, since: Option<Instant>) -> Result<()> {
        if self.renewing {
            return Ok(());
        }
        match server.check(since) {
            Err(media::FETCH) if s.episode.own.is_none() => {
                // broken() advances the player's attempt and sets this remote aside.
                // It can still pause or stop the TV until a replacement is ready.
                self.renewing = true;
                (s.tell)(Event::Error(media::FETCH));
                Ok(())
            }
            result => result,
        }
    }

    pub fn tick(&mut self) -> Result<()> {
        let gap = self.round.elapsed();
        self.round = Instant::now();
        if gap > Duration::from_secs(600) {
            self.expired = true;
            return Err(LOST);
        }
        if gap > Duration::from_secs(15) {
            self.changed = true;
            self.reason = Some(self.round);
            self.heard = self.round;
            self.looked = None;
            self.misses = 0;
            self.tries = 0;
            self.first = None;
        }
        if self.heard.elapsed() > PATIENCE {
            #[cfg(test)]
            eprintln!("TV silent for {:?} after {} misses and {} reloads", self.heard.elapsed(), self.misses, self.tries);
            self.expired = true;
            return Err(LOST);
        }
        Ok(())
    }

    /// Check the route even if the old address no longer belongs to this PC.
    pub fn route(&mut self, s: &Session) -> bool {
        let mut d = s.device.borrow().clone();
        if let Some(tv) = self.search.as_ref().and_then(|q| q.found.try_recv().ok()) {
            d = tv;
            self.search = None;
        }
        let home = d.home.now();
        if home != Some(s.device.borrow().home) || d.protocol != s.device.borrow().protocol {
            self.changed = true;
            self.reason = Some(Instant::now());
        }
        if self.heard.elapsed() >= FIND && !d.id.is_empty() && self.looked.is_none_or(|t| t.elapsed() >= Duration::from_secs(60))
            && (home.is_some() || network::connected())
        {
            self.looked = Some(Instant::now());
            self.search = Some(Search::new(d.clone()));
        }
        let Some(home) = home else {
            self.away = true;
            return false;
        };
        self.home_again();
        d.home = home;
        s.update(d);
        true
    }

    /// The network is back: what failed without it says nothing of the next try.
    fn home_again(&mut self) {
        if std::mem::take(&mut self.away) {
            (self.tries, self.misses) = (0, 0);
        }
    }

    pub fn heard(&mut self) {
        // A slow but successful poll (or a busy PC) is not a disconnection.
        // Only a failed exchange followed by silence can explain a later Stop.
        if self.misses > 0 && self.heard.elapsed() > SILENCE {
            self.back = !self.changed;
            self.reason = Some(Instant::now());
        }
        self.heard = Instant::now();
        self.misses = 0;
        self.changed = false;
        self.search = None;
        self.looked = None;
    }

    pub fn playing(&mut self, at: f64) {
        self.clear();
        let step = at - self.time.at;
        if !self.time.paused && self.time.sure && (0.0..=5.0).contains(&step) {
            self.progress += step;
            self.played += step;
            if self.progress >= 60. {
                self.tries = 0;
            }
        }
        (self.time.at, self.reached) = (at, at);
        self.time.sure = true;
        self.telling = false;
    }

    pub fn clear(&mut self) {
        self.first = None;
        self.back = false;
    }

    pub fn takeover_pending(&self) -> bool {
        matches!(self.first, Some((Report::Other, _)))
    }

    pub fn report(&mut self, report: Report, server: &Server) -> Option<Action> {
        if !matches!(report, Report::Cancelled | Report::Interrupted | Report::Finished) {
            match self.first {
                Some((before, since)) if report == before => {
                    if since.elapsed() < CONFIRM {
                        return None;
                    }
                }
                _ => {
                    self.first = Some((report, Instant::now()));
                    return None;
                }
            }
        }
        // With the whole video there, it did not run out of it while nobody heard it: somebody stopped it.
        let by_hand = report == Report::Stopped && self.back && server.whole();
        let trouble = !by_hand && (self.reason.is_some_and(|t| t.elapsed() <= RECENT) || server.trouble(RECENT) || self.dry);
        // A place the TV has not been told yet is not where it stopped.
        let time = Time { at: if self.seek { self.reached } else { self.time.at }, ..self.time };
        Some(decide(report, time, server.sent(), trouble, self.back, self.played > 10.))
    }

    pub fn busy(&mut self, s: &Session) {
        if !self.telling {
            (s.tell)(Event::Note("Reconnecting to the TV…"));
            self.telling = true;
        }
        self.time.busy = true;
        self.time.sure = false;
        (s.tell)(Event::Time(self.time));
    }

    pub fn order(&mut self, c: Command) {
        match c {
            Command::Seek(at) => {
                self.time.at = at;
                self.time.sure = false;
                self.seek = true;
            }
            Command::Pause(p) => {
                self.time.paused = p;
                self.pause = true;
                self.resume = (!p).then(Instant::now);
                if self.held && !p {
                    self.reload = true;
                    self.held = false;
                }
            }
            _ => {}
        }
    }

    pub fn loaded(&mut self) {
        self.clear();
        self.resume = None;
        self.held = false;
        self.reload = false;
        self.seek = false;
        self.pause = false;
        self.time.sure = false;
    }

    /// Waiting for an answer costs time. Only sending the video again costs a try.
    pub fn wait(&mut self, s: &Session, load: bool) -> Result<bool> {
        self.tick()?;
        // Without the internet a try would be wasted.
        // The pretend TV and its video site both run on this PC.
        let online_source = s.episode.own.is_none() && !(cfg!(test) && s.device.borrow().home.peer.is_loopback());
        while load && online_source && crate::save::offline() {
            self.away = true;
            if !self.listen(s, Duration::from_secs(2))? {
                return Ok(false);
            }
        }
        if load {
            self.home_again();
        }
        if load && self.tries >= 8 {
            #[cfg(test)]
            eprintln!("TV failed to resume after {} reloads at {}s", self.tries, self.time.at);
            // Another connection would not help: the TV is there, and does not take the video.
            self.expired = true;
            return Err(LOST);
        }
        // Looking whether the network is back costs nothing.
        let n = if load { self.tries } else if self.away { 0 } else { self.misses };
        let delay = Duration::from_millis([1, 3, 8, 15, 30][n.min(4)] * if cfg!(test) { 15 } else { 1000 });
        if load {
            self.tries += 1;
            self.progress = 0.;
        } else {
            self.misses += 1;
        }
        self.listen(s, delay)
    }

    /// Commands are heard meanwhile; false when one says to stop.
    fn listen(&mut self, s: &Session, delay: Duration) -> Result<bool> {
        self.busy(s);
        let end = Instant::now() + delay;
        while Instant::now() < end {
            let left = end.saturating_duration_since(Instant::now());
            if let Some(c) = s.command(left.min(Duration::from_millis(500))) {
                if c == Command::Stop {
                    return Ok(false);
                }
                self.order(c);
                self.busy(s);
            }
            self.tick()?;
            if self.search.is_some() && self.route(s) && self.search.is_none() {
                break;
            }
        }
        Ok(true)
    }
}

#[cfg(all(test, debug_assertions))]
fn offline_session() -> (mpsc::Sender<Command>, Session<'static>) {
    let local = Ipv4Addr::LOCALHOST;
    // No discovery on the real network while the fake route is down.
    let device = Device { home: Home { local, peer: [192, 0, 2, 9].into() }, protocol: Protocol::Cast(1), id: String::new(), name: "TV".into() };
    let mut e = super::tests::film_episode();
    // Whether this PC is on the internet does not matter.
    e.own = Some(crate::save::Own { video: Default::default(), audio: vec![], subtitles: vec![], marks: Value::Null, silent: false });
    // Dropping the sender would tell the session to stop.
    let (remote, rx) = mpsc::channel();
    let s = Session {
        device: RefCell::new(device), episode: e, rx, replacing: Cancel::default(), aside: Cancel::default(), before: Before::default(), receiver: Receiving::default(),
        next: RefCell::default(), cancel: Cancel::default(), tell: &|_| {},
    };
    (remote, s)
}

#[test]
fn a_slow_answer_alone_is_not_a_lost_connection() {
    let (_remote, s) = offline_session();
    let mut r = Recovery::new(&s, 100.);
    r.heard -= SILENCE * 2;
    r.heard();
    assert!(r.reason.is_none() && !r.back);
    // The same delay after a missed poll is evidence of an interruption.
    assert!(r.wait(&s, false).unwrap());
    r.heard -= SILENCE * 2;
    r.heard();
    assert!(r.reason.is_some() && r.back);
}

#[test]
fn the_network_of_this_pc_comes_back() {
    let (_remote, s) = offline_session();
    let mut r = Recovery::new(&s, 100.);
    (r.tries, r.misses) = (5, 5);
    let long = |r: &mut Recovery, load| {
        let start = Instant::now();
        assert!(r.wait(&s, load).unwrap());
        start.elapsed() >= Duration::from_millis(400)
    };
    assert!(long(&mut r, true) && long(&mut r, false));
    // No network here: it is looked for often, and what failed before is forgotten when it is back.
    assert!(!r.route(&s) && !long(&mut r, false));
    assert_eq!(r.tries, 6);
    s.device.borrow_mut().home.peer = Ipv4Addr::LOCALHOST;
    assert!(r.route(&s));
    assert!(!long(&mut r, true));
    assert_eq!(r.tries, 1);
}

#[test]
fn what_a_stop_means() {
    use Action::*;
    use Report::*;
    let time = Time { at: 40., length: 120., paused: false, busy: false, sure: true };
    let end = Time { at: 118., ..time };
    let unknown = Time { length: 0., ..time };
    let paused = Time { paused: true, ..time };
    for (report, place, sent, trouble, back, played, action) in [
        (Stopped, end, false, true, false, true, Finish),
        (Stopped, unknown, true, false, false, true, Finish),
        (Stopped, unknown, false, false, false, true, Leave(STOPPED)),
        (Other, time, false, true, false, true, Leave(REPLACED)),
        (Stopped, time, false, true, false, false, Reload),
        (Stopped, time, true, false, false, true, Leave(STOPPED)),
        (Empty, time, false, true, true, true, Leave(STOPPED)),
        (Empty, time, false, true, false, true, Reload),
        (Stopped, paused, false, true, false, true, Hold),
        (Cancelled, end, true, true, true, true, Leave(STOPPED)),
        (Interrupted, time, false, true, false, true, Leave(REPLACED)),
        (Error, time, false, true, false, false, Reload),
        (Error, time, false, false, false, true, Reload),
        (Error, time, false, false, false, false, Leave(REFUSED)),
        (Finished, time, false, false, false, true, Finish),
    ] {
        assert_eq!(decide(report, place, sent, trouble, back, played), action, "{report:?}");
    }
}
