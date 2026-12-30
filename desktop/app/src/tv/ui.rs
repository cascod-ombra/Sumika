//! The player with its picture on a TV: which one, what it says of itself, and what the controls send it.
use super::super::{Pick, Player, text};
use super::{Command, Device, Episode, Event, Remote, Time, media::FETCH, near_end, network, start};
use crate::PlayerRow;
use crate::app::{App, post};
use crate::host::Cancel;
use serde_json::Value;
use std::time::{Duration, Instant};
use windows::Win32::Foundation::{CloseHandle, HANDLE};
use windows::Win32::System::Power::{PowerClearRequest, PowerCreateRequest, PowerRequestSystemRequired, PowerSetRequest};
use windows::Win32::System::Threading::{POWER_REQUEST_CONTEXT_SIMPLE_STRING, REASON_CONTEXT, REASON_CONTEXT_0};

/// Owned by the player: an episode can end before the next one is ready.
struct Power(HANDLE);

impl Power {
    fn new() -> Option<Self> {
        let mut reason: Vec<u16> = "Playing on a TV".encode_utf16().chain([0]).collect();
        let context = REASON_CONTEXT {
            Flags: POWER_REQUEST_CONTEXT_SIMPLE_STRING,
            Reason: REASON_CONTEXT_0 { SimpleReasonString: windows::core::PWSTR(reason.as_mut_ptr()) },
            ..Default::default()
        };
        // SAFETY: the string lives through the call. Only this owner closes the handle.
        unsafe {
            let request = Self(PowerCreateRequest(&context).ok()?);
            PowerSetRequest(request.0, PowerRequestSystemRequired).ok()?;
            Some(request)
        }
    }
}

impl Drop for Power {
    fn drop(&mut self) {
        unsafe {
            let _ = PowerClearRequest(self.0, PowerRequestSystemRequired);
            let _ = CloseHandle(self.0);
        }
    }
}

/// How long what the TV says may still be about before the last order.
const ECHO: Duration = Duration::from_millis(1200);

/// The TV of the player: it stays from one episode to the next.
#[derive(Default)]
pub(crate) struct Link {
    device: Option<Device>,
    power: Option<Power>,
    paused: Option<Instant>,
    timer: slint::Timer,
    retry: Option<(Instant, usize)>,
    remote: Option<Remote>,
    /// The session of before, until another takes its place: if none does, letting go of it stops the TV.
    aside: Option<Remote>,
    found: Vec<Device>,
    search: Option<Cancel>,
    /// Grows with every search: what older ones find is not for us.
    round: u64,
    searching: bool,
    pick: [Option<usize>; 2],
    /// Another video: its length is not the one known so far.
    fresh: bool,
    /// To start paused, when only a track changes.
    hold: bool,
    /// The place to go on from: kept until the TV gets there, as some cannot.
    keep: f64,
    /// Where it was last told to go, and whether it has said where it is since.
    aim: f64,
    sure: bool,
    moved: Option<Instant>,
    sounded: Option<Instant>,
    /// Its volume is known: before, one step from the volume of this PC could be very loud there.
    pub heard: bool,
}

impl Drop for Link {
    fn drop(&mut self) {
        self.quiet();
    }
}

fn recent(t: Option<Instant>, limit: Duration) -> bool {
    t.is_some_and(|t| t.elapsed() < limit)
}

impl Link {
    pub fn next(before: Option<&mut Player>, follow: bool) -> Link {
        let mut link = Link::default();
        if let Some(p) = before {
            link.device = p.tv.device.clone();
            link.power = p.tv.power.take();
            link.aside = p.tv.handover(follow);
        }
        link.awake(false);
        link
    }

    fn handover(&mut self, follow: bool) -> Option<Remote> {
        self.set_aside();
        // A new episode chosen after a takeover starts a fresh session.
        self.aside.take().filter(|r| follow || !super::lock(&r.receiver).replaced)
    }

    pub fn sleep(&mut self) {
        self.power = None;
        self.paused = None;
        self.timer.stop();
    }

    pub fn awake(&mut self, paused: bool) {
        if !self.on() {
            return;
        }
        if paused && self.paused.is_some() {
            return;
        }
        if self.power.is_none() {
            self.power = Power::new();
        }
        if paused {
            self.paused = Some(Instant::now());
            self.timer.start(slint::TimerMode::SingleShot, Duration::from_secs(600), || crate::app::with(|a| {
                if let Some(p) = a.player.as_mut().filter(|p| p.tv.paused.is_some()) {
                    p.tv.power = None;
                }
            }));
        } else if self.paused.take().is_some() {
            self.timer.stop();
        }
    }

    pub fn retry(&mut self) -> Option<Duration> {
        let (since, n) = self.retry.get_or_insert_with(|| (Instant::now(), 0));
        let delay = super::retry_after(*n);
        *n += 1;
        Some(delay.min(super::PATIENCE.checked_sub(since.elapsed())?))
    }

    pub fn expired(&self) -> bool {
        self.retry.is_some_and(|(since, _)| since.elapsed() >= super::PATIENCE)
    }

    /// Something else is about to be asked for: what is on the TV stays there until it comes.
    pub fn set_aside(&mut self) {
        self.retry = None;
        if let Some(r) = self.remote.take() {
            r.aside.cancel();
            self.aside = Some(r);
        }
    }

    #[cfg(feature = "testkit")]
    pub fn pretend(port: u16) -> Option<Device> {
        let at = std::net::Ipv4Addr::LOCALHOST;
        let url = url::Url::parse(&format!("http://{at}:{port}/control")).ok()?;
        let protocol = super::Protocol::Dlna { transport: url.clone(), rendering: Some(url) };
        (port > 0).then(|| Device { home: super::Home { local: at, peer: at }, name: "Living room".into(), id: port.to_string(), protocol })
    }

    pub fn name(&self) -> &str {
        self.device.as_ref().map_or("", |d| &d.name)
    }

    /// Whether episodes go to a TV, also when nothing is playing there right now.
    pub fn on(&self) -> bool {
        self.device.is_some()
    }

    pub fn stop(&mut self) {
        (self.remote, self.aside) = (None, None);
    }

    fn pause(&mut self, asking: bool, paused: bool) -> bool {
        if !asking {
            return self.send(Command::Pause(paused));
        }
        // The episode before still plays; the one asked for starts in the same way.
        let sent = self.aside.as_ref().is_some_and(|r| r.send(Command::Pause(paused)));
        if sent {
            self.hold = paused;
        }
        sent
    }

    pub fn send(&mut self, c: Command) -> bool {
        let sent = self.remote.as_ref().is_some_and(|r| r.send(c));
        match c {
            Command::Volume(_) | Command::Mute(_) => self.sounded = Some(Instant::now()),
            Command::Seek(to) => {
                (self.aim, self.sure) = (to, false);
                self.moved = Some(Instant::now());
            }
            _ => self.moved = Some(Instant::now()),
        }
        sent
    }

    /// A new start from here.
    fn begin(&mut self, at: f64) {
        (self.keep, self.aim, self.sure) = (at, at, false);
        (self.moved, self.sounded) = (None, None);
    }

    /// The TV says where it is. Once it got where it was told to go, the place kept is of no use.
    fn placed(&mut self, at: f64) {
        self.sure = true;
        if at >= self.keep || (at - self.aim).abs() < 15.0 {
            self.keep = 0.0;
        }
    }

    /// Whether this is a place really reached, to remember: not one only asked for, nor the beginning
    /// on a TV that could not go on from where we were.
    pub fn real(&self, at: f64) -> bool {
        !self.on() || self.sure && at >= self.keep - 5.0
    }

    /// Where to start again when it is here.
    pub fn resume(&self, at: f64) -> f64 {
        if self.on() && self.sure && !self.real(at) { self.keep } else { at }
    }

    pub fn reset_tracks(&mut self) {
        self.pick = [None; 2];
        self.fresh = true;
    }

    fn quiet(&mut self) {
        if let Some(c) = self.search.take() {
            c.cancel();
        }
        self.searching = false;
    }

    /// One row for each TV: one that speaks both ways is better reached as Cast.
    fn add(&mut self, tv: Device) {
        match self.found.iter_mut().find(|d| d.same(&tv)) {
            Some(d) if tv.cast() || !d.cast() => *d = tv,
            Some(_) => {}
            None => self.found.push(tv),
        }
    }

    pub fn rows(&self, rows: &mut Vec<(PlayerRow, Pick)>) {
        let mut row = |text: &str, note: &str, on: bool, heading: bool, pick: Pick| rows.push((PlayerRow { text: text.into(), note: note.into(), on, heading }, pick));
        row(if self.searching { "Looking for TVs…" } else { "Play on" }, "", false, true, Pick::Nothing);
        if self.on() {
            row("This PC", "", false, false, Pick::Tv(None));
        }
        let ours = |d: &Device| self.device.as_ref().is_some_and(|o| o.same(d));
        for d in self.device.iter().chain(self.found.iter().filter(|d| !ours(d))) {
            row(&d.name, if d.cast() { "Google Cast" } else { "DLNA" }, ours(d), false, Pick::Tv(Some(d.clone())));
        }
        if !self.searching && !self.on() && self.found.is_empty() {
            row("No TV found", "It must be on, and on the same network as this PC", false, false, Pick::Nothing);
        }
    }
}

impl App {
    /// Looks for TVs only while their list is open.
    pub(in super::super) fn search_tv(&mut self, on: bool) {
        let Some(p) = &mut self.player else { return };
        p.tv.quiet();
        if !on {
            return;
        }
        let cancel = Cancel::default();
        p.tv.search = Some(cancel.clone());
        p.tv.found.clear();
        p.tv.searching = true;
        p.tv.round += 1;
        let (turn, round) = (p.turn, p.tv.round);
        let tell = move |tv: Option<Device>| {
            post(move |a| {
                let Some(p) = a.player.as_mut().filter(|p| p.turn == turn && p.tv.round == round && p.tv.searching) else { return };
                match tv {
                    Some(tv) => p.tv.add(tv),
                    None => p.tv.quiet(),
                }
                if a.p().get_menu() == "tv" {
                    a.fill_menu();
                }
            })
        };
        std::thread::spawn(move || {
            network::search(cancel, |tv| tell(Some(tv)));
            tell(None);
        });
    }

    /// A TV, or this PC again: from where it is now.
    pub(in super::super) fn choose_tv(&mut self, tv: Option<Device>) {
        self.open_menu("");
        self.save_place(true);
        let remembered = self.db.get("volume").and_then(|v| v.parse::<f64>().ok()).unwrap_or(100.0).clamp(0.0, 100.0);
        let muted = self.db.get("muted").as_deref() == Some("yes");
        let languages = self.languages();
        let Some(p) = &mut self.player else { return };
        let same = match (&p.tv.device, &tv) {
            (Some(a), Some(b)) => a.same(b) && p.tv.remote.is_some(),
            (None, None) => true,
            _ => false,
        };
        if same {
            return;
        }
        let retrying = p.tv.retry.is_some();
        p.tv.stop();
        p.tv.sleep();
        p.position = p.tv.resume(p.position);
        p.tv.device = tv;
        p.tv.awake(false);
        p.tv.pick = [None; 2];
        (p.tv.heard, p.tv.hold) = (false, false);
        // A place kept for the TV of before is of no use to this one.
        p.tv.begin(p.position);
        p.paused = false;
        let (name, waiting, dead) = (p.tv.name().to_string(), !p.active, p.dead);
        if !p.tv.on() {
            // The TV has its own volume: here it is the one from before.
            (p.volume, p.muted) = (remembered, muted);
            // They may have been changed meanwhile.
            languages.iter().for_each(|(k, v)| p.mpv.set(k, v));
            let u = self.p();
            u.set_volume(remembered as f32 / 100.0);
            u.set_muted(muted);
        }
        let u = self.p();
        u.set_tv(name.as_str().into());
        u.set_paused(false);
        let failed = !u.get_error().is_empty();
        u.set_error("".into());
        let on = !name.is_empty();
        let empty = self.player.as_ref().is_none_or(|p| p.videos.is_empty());
        if dead && !on || failed && empty || retrying {
            self.retry_video();
        } else if failed || !waiting {
            self.play();
        } // else the video is still being asked for, and goes there when it comes.
        self.wake_bars();
    }

    /// True when the video goes to a TV and not to the engine here.
    pub(in super::super) fn play_on_tv(&mut self) -> bool {
        let (audio, sub) = (self.db.get("audio-language").unwrap_or_default(), self.db.get("subtitle-language").unwrap_or_default());
        let Some(p) = &mut self.player else { return false };
        let Some(device) = p.tv.device.clone() else { return false };
        let Some(video) = p.videos.get(p.video).cloned() else { return true };
        if p.ended {
            (p.position, p.paused) = (0.0, false);
        }
        if std::mem::take(&mut p.tv.fresh) {
            p.duration = 0.0;
        }
        p.paused = std::mem::take(&mut p.tv.hold);
        p.tv.awake(p.paused);
        (p.active, p.ended, p.seeking, p.waiting) = (true, false, false, false);
        (p.cached, p.watched, p.touched) = (0.0, 0.0, false);
        // Those of the engine here have other numbers.
        p.tracks = Value::Null;
        p.tv.begin(p.position);
        let episode = Episode {
            video,
            own: p.own.clone(),
            title: format!("{} – {}", p.manga.title, p.chapter.name),
            position: p.position,
            duration: p.duration,
            paused: p.paused,
            audio,
            sub,
            pick: p.tv.pick,
        };
        let (turn, attempt, paused) = (p.turn, p.attempt, p.paused);
        p.tv.set_aside();
        p.tv.remote = Some(start(device, episode, p.tv.aside.take(), move |e| post(move |a| a.tv_event(turn, attempt, e))));
        let u = self.p();
        u.set_busy(true);
        u.set_paused(paused);
        u.set_error("".into());
        self.show_time();
        true
    }

    fn tv_event(&mut self, turn: u64, attempt: u64, e: Event) {
        let Some(p) = self.player.as_mut().filter(|p| p.turn == turn && p.attempt == attempt && p.tv.remote.is_some()) else { return };
        match e {
            Event::Device(d) => p.tv.device = Some(d),
            Event::Tracks(t) => {
                p.tracks = t;
                if self.p().get_menu() == "tracks" {
                    self.fill_menu();
                }
            }
            Event::Time(..) if recent(p.tv.moved, ECHO) => {}
            Event::Time(Time { at, length, paused, busy, sure }) => {
                if !busy {
                    (p.shown, p.live) = (true, true);
                }
                // If not, the place asked for stays.
                let sure = sure && !busy;
                let at = if sure { at } else { p.position };
                p.tv.awake(paused);
                if sure && !paused && p.tv.sure && p.live && (0.0..=5.0).contains(&(at - p.position)) {
                    p.watched += at - p.position;
                }
                // It works: later failures start from scratch.
                if p.watched >= 60.0 {
                    p.refreshed = false;
                    p.failed.clear();
                }
                (p.position, p.paused) = (at, paused);
                if length > 0.0 {
                    p.duration = length;
                }
                if sure {
                    p.tv.placed(at);
                } else {
                    p.tv.sure = false;
                }
                // Not before it is where it was told to start.
                let there = sure && !busy && p.tv.real(at);
                let u = self.p();
                u.set_busy(busy);
                u.set_paused(paused);
                self.show_time();
                self.save_place(false);
                if there {
                    self.skip_alone();
                }
            }
            Event::Volume(v, muted) => {
                if recent(p.tv.sounded, Duration::from_millis(2500)) {
                    return;
                }
                (p.volume, p.muted, p.tv.heard) = (v.round(), muted, true);
                let u = self.p();
                u.set_volume(v as f32 / 100.0);
                u.set_muted(muted);
            }
            Event::Note(t) => self.note(t),
            Event::Finished => {
                p.tv.stop();
                // The last thing a TV says of the time can be some seconds old.
                if p.duration <= 0.0 {
                    p.duration = p.position;
                }
                if near_end(p.position, p.duration) {
                    p.position = p.duration;
                    p.tv.placed(p.duration);
                }
                self.ended();
                // Nothing after it: the button plays it again.
                if let Some(p) = self.player.as_mut().filter(|p| p.turn == turn && p.ended) {
                    p.paused = true;
                    let u = self.p();
                    u.set_paused(true);
                    u.set_busy(false);
                }
            }
            Event::Error(e) => {
                p.tv.hold = p.paused;
                p.tv.pick = [None; 2];
                // Addresses expire, and servers fail, there as here.
                if e == FETCH && p.own.is_none() { self.broken(e) } else { self.video_error(e.into()) }
            }
        }
    }

    pub(in super::super) fn pause_tv(&mut self) {
        let Some(p) = &mut self.player else { return };
        let (asking, idle) = (!p.active, p.ended || p.tv.remote.is_none());
        if !self.p().get_error().is_empty() {
            return self.retry_video();
        }
        if !asking && idle {
            return self.play();
        }
        let Some(p) = &mut self.player else { return };
        let paused = !p.paused;
        if p.tv.pause(asking, paused) {
            p.paused = paused;
            p.tv.awake(paused);
            self.p().set_paused(paused);
        }
        self.wake_bars();
    }

    /// The volume of the TV is its own: nothing is remembered for this PC.
    pub(in super::super) fn sound_tv(&mut self, c: Command) {
        let Some(p) = &mut self.player else { return };
        p.tv.send(c);
        let (v, muted) = (p.volume, p.muted);
        let u = self.p();
        u.set_volume(v as f32 / 100.0);
        u.set_muted(muted);
        self.note(&match c {
            Command::Mute(true) => "Sound off".into(),
            Command::Mute(false) => "Sound on".into(),
            _ => format!("Volume {v}%"),
        });
    }

    /// Another voice or other subtitles: the TV gets the video again, from here.
    pub(in super::super) fn track_tv(&mut self, prop: &'static str, id: String, lang: String) {
        let _ = self.db.set(if prop == "sid" { "subtitle-language" } else { "audio-language" }, &lang);
        let Some(p) = &mut self.player else { return };
        let (kind, i) = if prop == "sid" { ("sub", 1) } else { ("audio", 0) };
        let pick = id.parse().ok();
        let known = chosen(&p.tracks, kind) == pick;
        p.tv.pick[i] = pick;
        let again = !known && p.active;
        if again {
            p.tv.hold = p.paused && !p.ended;
        }
        self.open_menu("");
        if again {
            self.save_place(true);
            self.play();
        }
    }
}

/// The track of a kind in use, by its number.
fn chosen(tracks: &Value, kind: &str) -> Option<usize> {
    let one = tracks.as_array()?.iter().find(|t| text(&t["type"]) == kind && t["selected"] == true)?;
    one["id"].as_u64().map(|n| n as usize)
}

/// The rows of the list when these are found, in this order.
#[cfg(all(test, debug_assertions))]
pub(super) fn rows_of(found: Vec<Device>) -> Vec<String> {
    let mut link = Link::default();
    found.into_iter().for_each(|d| link.add(d));
    let mut rows = vec![];
    link.rows(&mut rows);
    let tv = |p: &Pick| matches!(p, Pick::Tv(_));
    rows.iter().map(|(r, p)| if tv(p) { format!("{} {}", r.text, r.note) } else { r.text.to_string() }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn link(at: f64) -> Link {
        let home = super::super::Home { local: [127, 0, 0, 1].into(), peer: [127, 0, 0, 1].into() };
        let mut l = Link::default();
        l.device = Some(Device { home, name: "TV".into(), id: "1".into(), protocol: super::super::Protocol::Cast(1) });
        l.begin(at);
        l
    }

    #[test]
    fn second_review_explicit_episode_after_takeover() {
        for follow in [true, false] {
            let mut l = link(0.);
            let (tx, _rx) = std::sync::mpsc::sync_channel(8);
            let r = Remote { replacing: Cancel::default(), aside: Cancel::default(), tx, cancel: Cancel::default(), before: Default::default(), receiver: Default::default() };
            super::super::lock(&r.receiver).replaced = true;
            l.aside = Some(r);
            assert_eq!(l.handover(follow).is_some(), follow);
        }
    }

    #[test]
    fn review_pause_controls_the_previous_episode_while_asking() {
        let (tx, rx) = std::sync::mpsc::sync_channel(8);
        let mut l = link(0.);
        l.remote = Some(Remote { replacing: Cancel::default(), aside: Cancel::default(), tx, cancel: Cancel::default(), before: Default::default(), receiver: Default::default() });
        l.set_aside();
        for paused in [true, false, true] {
            assert!(l.pause(true, paused));
            assert_eq!(rx.try_recv().unwrap(), Command::Pause(paused));
            assert_eq!(l.hold, paused);
        }
        l.stop();
        assert_eq!(rx.try_recv().unwrap(), Command::Stop);
    }

    #[test]
    fn letting_go_stops_the_tv_only_when_nothing_follows() {
        let remote = || {
            let (tx, rx) = std::sync::mpsc::sync_channel(8);
            (Remote { replacing: Cancel::default(), aside: Cancel::default(), tx, cancel: Cancel::default(), before: Default::default(), receiver: Default::default() }, rx)
        };
        // Set aside twice, as when the servers and then the videos are asked for: it is still there, and says nothing.
        let mut l = link(0.0);
        let (r, rx) = remote();
        l.remote = Some(r);
        l.set_aside();
        l.set_aside();
        assert!(l.remote.is_none() && l.aside.as_ref().is_some_and(|r| r.aside.is_cancelled()) && rx.try_recv().is_err());
        assert!(!l.send(Command::Pause(true)));
        l.stop();
        assert_eq!(rx.try_recv(), Ok(Command::Stop));
        // The whole player goes.
        let (r, rx) = remote();
        l.remote = Some(r);
        l.set_aside();
        drop(l);
        assert_eq!(rx.try_recv(), Ok(Command::Stop));
    }

    #[test]
    fn only_a_place_reached_is_remembered() {
        // Not there yet, then there.
        let mut l = link(300.0);
        assert!(!l.real(300.0) && l.resume(300.0) == 300.0);
        l.placed(0.0);
        assert!(!l.real(0.0) && l.resume(0.0) == 300.0);
        l.placed(301.0);
        assert!(l.real(301.0) && l.resume(301.0) == 301.0);
        // A TV that does not move: neither the place it was sent to nor the one it is in take the place of the first.
        let mut l = link(300.0);
        l.placed(3.0);
        l.send(Command::Seek(1100.0));
        assert!(!l.real(1100.0));
        l.placed(8.0);
        assert!(!l.real(8.0) && l.resume(8.0) == 300.0);
        // Going back on purpose counts, once it is there.
        let mut l = link(300.0);
        l.placed(300.0);
        l.send(Command::Seek(20.0));
        assert!(!l.real(20.0) && l.resume(20.0) == 20.0);
        l.placed(21.0);
        assert!(l.real(21.0));
        // Here nothing of this matters.
        l.device = None;
        assert!(l.real(0.0) && l.resume(0.0) == 0.0);
    }
}
