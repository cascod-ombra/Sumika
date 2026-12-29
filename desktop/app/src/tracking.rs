//! AniList and MyAnimeList: what is finished here is marked on the accounts of the person, for the series they linked,
//! and, if they want, the other way round. Progress only goes up. What cannot be sent waits in the library file.
//! Without an account, or with nothing to send, there is no thread, timer or request.

pub mod api;
pub mod secret;
pub mod signin;
pub mod store;
#[cfg(test)]
mod tests;

use crate::app::{App, post, with};
use crate::db::now;
use crate::{TrackAccount, TrackResult, TrackUi};
use api::{Api, Oops, There};
use slint::{ComponentHandle, ModelRc, Timer, TimerMode, VecModel};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use store::{ALL, Account, Link, Service};

/// Sumika's public name on MyAnimeList, the same as on Android.
const MAL_ID: &str = "dcc23320510808cbbd7f4053bb6a4d94";
const PULL_EVERY: i64 = 3_600_000;
const PULL_AGAIN: Duration = Duration::from_secs(5 * 60);
/// The clocks of this computer and of the site may differ.
const PULL_MARGIN: i64 = 24 * 3_600_000;
const ENDED: &str = "Your sign-in has ended. Sign in again.";

/// Whole chapters or episodes of a number: 4.9 is 4, less than one is nothing.
pub fn whole(n: f64) -> i64 {
    if (1.0..i32::MAX as f64).contains(&n) { n as i64 } else { 0 }
}

/// What to tell the account when a series was read up to `highest`. None: nothing new.
pub fn advance(l: &Link, highest: i64) -> Option<Link> {
    if highest <= 0 || l.status.eq_ignore_ascii_case("completed") {
        return None;
    }
    // The account was put back on purpose (started again) after Sumika had seen it further on: only going past that is news.
    if l.progress < l.pulled && highest <= l.pulled {
        return None;
    }
    let next = if l.total > 0 { highest.min(l.total) } else { highest };
    let done = l.total > 0 && next == l.total;
    if next < l.progress || (next == l.progress && !done) {
        return None;
    }
    let status = match (l.service, done) {
        (Service::AniList, true) => "COMPLETED",
        (Service::AniList, false) => "CURRENT",
        (Service::Mal, true) => "completed",
        (Service::Mal, false) if l.anime => "watching",
        (Service::Mal, false) => "reading",
    };
    Some(Link { progress: next, status: status.into(), ..l.clone() })
}

/// How long to wait after a failure, longer each time.
fn pause(tries: u32) -> Duration {
    #[cfg(feature = "testkit")]
    if let Some(ms) = std::env::var("SUMIKA_TRACK_WAIT").ok().and_then(|s| s.parse().ok()) {
        return Duration::from_millis(ms);
    }
    Duration::from_secs(30 * (1 << tries.min(5))).min(Duration::from_secs(15 * 60))
}

fn status(l: &Link) -> &'static str {
    let (now, again) = if l.anime { ("Watching", "Watching again") } else { ("Reading", "Reading again") };
    match l.status.to_ascii_lowercase().as_str() {
        "" => "Not on your list yet",
        "current" | "reading" | "watching" => now,
        "repeating" => again,
        "completed" => "Completed",
        "planning" | "plan_to_read" | "plan_to_watch" => "Planned",
        "paused" | "on_hold" => "On hold",
        "dropped" => "Dropped",
        _ => "Unknown",
    }
}

/// An error in words, for the sheet of a series.
fn words(s: Service, e: &Oops) -> String {
    let who = s.label();
    match e {
        Oops::Login | Oops::Left => format!("Sign in to {who} again under Settings > Tracking."),
        Oops::Slow(n) => format!("{who} is busy. Try again in {n} seconds."),
        Oops::Offline => format!("{who} could not be reached. Check your connection and try again."),
        Oops::Missing => format!("This series is no longer on {who}."),
        Oops::Broken => format!("{who} did not answer as expected. Try again later."),
    }
}

/// One of the two services at work.
#[derive(Default)]
struct Side {
    /// One exchange at a time, in either direction.
    busy: bool,
    pulling: bool,
    /// Not before: the service asked to wait, or it was not reached.
    until: Option<Instant>,
    offline: bool,
    tries: u32,
    /// The series it was not reached for: the others go first the next time.
    last: i64,
    /// Series that failed alone.
    later: HashMap<i64, (u32, Instant)>,
    /// To look at the account, when it is time.
    look: bool,
    looked: Option<Instant>,
    failed: bool,
    marked: usize,
}

struct Sheet {
    manga: i64,
    anime: bool,
    title: String,
    tabs: Vec<Service>,
    tab: usize,
    link: Option<Link>,
    results: Vec<Link>,
}

#[derive(Default)]
pub struct Tracking {
    sides: [Side; 2],
    cancel: crate::host::Cancel,
    timer: Timer,
    sheet: Option<Sheet>,
    /// Changes with every search and tab: an answer for an older one is dropped.
    turn: u64,
    signing: Option<(Service, signin::Window, PathBuf)>,
}

/// The browser data of a sign-in cut short by closing the app.
static LEFT: Mutex<Option<PathBuf>> = Mutex::new(None);

/// For when the app has closed and its window is gone. What cannot be deleted now is at the next start.
pub fn settle() {
    api::leave();
    if let Some(p) = LEFT.lock().unwrap_or_else(|e| e.into_inner()).take() {
        signin::forget(p, Duration::from_secs(4));
    }
}

/// Slow work, in a thread that lasts as long as it does.
fn job<T: Send + 'static>(work: impl FnOnce() -> T + Send + 'static, then: impl FnOnce(&mut App, T) + Send + 'static) {
    std::thread::spawn(move || {
        let r = work();
        post(move |a| then(a, r));
    });
}

impl App {
    fn t(&self) -> TrackUi<'_> {
        self.ui.global::<TrackUi>()
    }

    fn api(&self, s: Service) -> Api {
        Api::new(s, self.paths.dir("library.db"))
    }

    fn account(&self, s: Service) -> Option<Account> {
        store::account(self.db.raw(), s)
    }

    pub fn begin_tracking(&mut self) {
        let t = self.t();
        let at = |i: i32| ALL[(i as usize).min(1)];
        t.on_connect(move |i| with(move |a| a.track_connect(at(i))));
        t.on_cancel(|| with(|a| a.track_cancel()));
        t.on_disconnect(move |i| with(move |a| a.track_disconnect(at(i))));
        t.on_pull(move |i, on| with(move |a| a.track_pull(at(i), on)));
        t.on_show(|| with(|a| a.track_open()));
        t.on_close(|| with(|a| a.track_close()));
        t.on_pick_tab(|i| with(move |a| a.track_tab(i as usize)));
        t.on_search(|q| with(move |a| a.track_search(&q)));
        t.on_link(|i| with(move |a| a.track_link(i as usize)));
        t.on_unlink(|| with(|a| a.track_unlink()));
        // Left by a sign-in cut short with the app: only what is there now, not the one that may start meanwhile.
        for old in std::fs::read_dir(self.paths.dir("signin")).into_iter().flatten().flatten() {
            self.cpu.run(move || signin::forget(old.path(), signin::PATIENCE));
        }
        self.track_look();
    }

    pub fn end_tracking(&mut self) {
        if let Some((_, w, profile)) = self.track.signing.take() {
            w.close();
            *LEFT.lock().unwrap_or_else(|e| e.into_inner()) = Some(profile);
        }
    }

    /// Looks at the accounts, if the person wants it and it is time.
    pub fn track_look(&mut self) {
        self.track.sides.iter_mut().for_each(|s| s.look = true);
        self.track_work();
        self.show_accounts();
    }

    pub fn track_quiet(&mut self, on: bool) {
        self.track_close();
        if on {
            std::mem::take(&mut self.track.cancel).cancel();
            self.track.timer.stop();
        } else {
            self.track_look();
        }
    }

    // Accounts

    pub fn show_accounts(&self) {
        let signing = self.track.signing.as_ref().map(|s| s.0);
        let rows: Vec<TrackAccount> = ALL
            .iter()
            .map(|&s| {
                let (a, side) = (self.account(s), &self.track.sides[s as usize]);
                let label = s.label();
                let mut row = TrackAccount { service: s as i32, label: label.into(), busy: signing == Some(s), ..Default::default() };
                row.state = if row.busy { "Finish in the window that opened" } else { "Not connected" }.into();
                let Some(a) = a else { return row };
                if !row.busy {
                    let waiting = store::links(self.db.raw(), &a, true).map_or(0, |l| l.len());
                    let wait = match waiting {
                        0 => String::new(),
                        1 => " · 1 series to send".into(),
                        n => format!(" · {n} series to send"),
                    };
                    row.state = format!("{} {}{wait}", if a.ready { "Connected as" } else { "Signed out:" }, a.name).into();
                }
                row.connected = true;
                row.ready = a.ready;
                row.error = if a.ready { a.error.as_str() } else { ENDED }.into();
                row.pull = a.pull;
                row.note = if !a.pull || !a.ready {
                    String::new()
                } else if side.pulling {
                    "Checking…".into()
                } else if side.failed {
                    format!("{label} could not be checked. Sumika tries again later.")
                } else if store::links(self.db.raw(), &a, false).is_ok_and(|l| l.is_empty()) {
                    "No series linked yet: use the tracking button on a series page.".into()
                } else if side.marked > 0 {
                    format!("{} marked at the last check.", side.marked)
                } else if a.pulled_at > 0 {
                    "Up to date.".into()
                } else {
                    String::new()
                }
                .into();
                row
            })
            .collect();
        self.t().set_accounts(ModelRc::new(VecModel::from(rows)));
    }

    fn track_connect(&mut self, s: Service) {
        self.track_cancel();
        self.t().set_failed("".into());
        let Some(id) = secret::nonce() else { return };
        let profile = self.paths.dir("signin").join(crate::paths::short_hash(&id));
        let window = signin::Window::default();
        self.track.signing = Some((s, window.clone(), profile.clone()));
        self.show_accounts();
        let api = self.api(s);
        std::thread::spawn(move || {
            let got = signin::run(&api, &window, &profile);
            let w = window.clone();
            post(move |a| a.track_signed(s, w, got));
            signin::forget(profile, signin::PATIENCE);
        });
    }

    fn track_cancel(&mut self) {
        if let Some((_, w, _)) = self.track.signing.take() {
            w.close();
            self.show_accounts();
        }
    }

    fn track_signed(&mut self, s: Service, window: signin::Window, got: Result<Option<signin::Signed>, String>) {
        // Cancelled, or another one was started.
        if window.closed() {
            return;
        }
        self.track.signing = None;
        match got {
            Ok(None) => {}
            Err(e) => self.t().set_failed(e.into()),
            Ok(Some(n)) => {
                let saved = n.session.seal().ok_or_else(|| "Windows could not protect the sign-in, so it was not kept.".to_string());
                let saved = saved.and_then(|sealed| {
                    store::connect(self.db.raw(), s, n.owner, &n.name, &sealed).map_err(|e| format!("Your library could not be saved: {e}"))
                });
                match saved {
                    Err(e) => self.t().set_failed(e.into()),
                    Ok(()) => {
                        self.track.sides[s as usize] = Side { look: true, busy: self.track.sides[s as usize].busy, ..Default::default() };
                        self.toast(&format!("{} is connected.", s.label()));
                        self.track_work();
                    }
                }
            }
        }
        self.show_accounts();
    }

    fn track_disconnect(&mut self, s: Service) {
        if self.track.signing.as_ref().is_some_and(|x| x.0 == s) {
            self.track_cancel();
        }
        let r = store::disconnect(self.db.raw(), s);
        self.check(r);
        self.track.sides[s as usize] = Side { busy: self.track.sides[s as usize].busy, ..Default::default() };
        self.track_work();
        self.show_accounts();
    }

    fn track_pull(&mut self, s: Service, on: bool) {
        let Some(account) = self.account(s) else { return };
        let r = store::set_pull(self.db.raw(), s, on).and_then(|_| store::set_pulled_at(self.db.raw(), s, account.owner, 0));
        self.check(r);
        let side = &mut self.track.sides[s as usize];
        (side.look, side.looked, side.failed, side.marked) = (on, None, false, 0);
        self.track_work();
        self.show_accounts();
    }

    // Sending, and looking

    /// Something of this series was just read to its end.
    pub fn track_finished(&mut self, manga: i64) {
        if self.db.session().is_some() || !store::finished(self.db.raw(), manga).unwrap_or(false) {
            return;
        }
        // The network may be back: worth a try now. When the service asked to wait, it is not.
        for s in &mut self.track.sides {
            if s.offline {
                s.until = None;
            }
        }
        self.track_work();
        self.show_accounts();
    }

    /// The person marked something in the series on screen.
    pub fn track_series(&mut self, read: bool) {
        if let Some(id) = self.series_id().filter(|_| read) {
            self.track_finished(id);
        }
    }

    /// Starts what there is to do, or sets when to look again. Nothing to do: no thread and no timer.
    fn track_work(&mut self) {
        self.track.timer.stop();
        if self.db.session().is_some() {
            return;
        }
        if let Some(at) = ALL.iter().filter_map(|s| self.track_side(*s)).min() {
            let wait = at.saturating_duration_since(Instant::now()) + Duration::from_millis(20);
            self.track.timer.start(TimerMode::SingleShot, wait, || with(|a| a.track_work()));
        }
    }

    fn track_side(&mut self, s: Service) -> Option<Instant> {
        if self.track.sides[s as usize].busy {
            return None;
        }
        let account = self.account(s).filter(|a| a.ready)?;
        let c = self.db.raw();
        let now_at = Instant::now();
        let api = Api { cancel: self.track.cancel.clone(), ..self.api(s) };
        let side = &mut self.track.sides[s as usize];
        let mut waiting = store::links(c, &account, true).unwrap_or_default();
        waiting.sort_by_key(|l| l.manga == side.last);
        if let Some(until) = side.until.filter(|u| *u > now_at) {
            return (!waiting.is_empty()).then_some(until);
        }
        let mut wake: Option<Instant> = None;
        for l in waiting {
            if let Some((_, at)) = side.later.get(&l.manga).filter(|(_, at)| *at > now_at) {
                wake = Some(wake.map_or(*at, |w| w.min(*at)));
                continue;
            }
            // Things may have changed since: chapters put back to unread, or the account further on.
            let highest = store::to_tell(c, &l);
            let highest = if advance(&l, highest).is_some() { highest } else { 0 };
            if store::set_waiting(c, &l, highest).is_err() || highest == 0 {
                continue;
            }
            side.busy = true;
            job(move || (api.sync(&l, highest), l), move |a, (r, l)| a.track_sent(l, highest, r));
            return None;
        }
        let due = side.look && account.pull && store::long_ago(account.pulled_at, PULL_EVERY) && side.looked.is_none_or(|t| t.elapsed() > PULL_AGAIN);
        side.look = false;
        if due {
            let links = store::links(c, &account, false).unwrap_or_default();
            (side.busy, side.pulling, side.looked) = (true, true, Some(now_at));
            let cancel = api.cancel.clone();
            job(move || look(&api, &account, links), move |a, r| {
                if cancel.is_cancelled() {
                    // Even a partial reply must not mark anything after the switch.
                    let side = &mut a.track.sides[s as usize];
                    (side.busy, side.pulling, side.looked, side.look) = (false, false, None, true);
                    a.track_work();
                    a.show_accounts();
                } else {
                    a.track_looked(s, r);
                }
            });
            return None;
        }
        wake
    }

    fn track_sent(&mut self, l: Link, sent: i64, r: Result<(Link, i64), Oops>) {
        let (s, c) = (l.service, self.db.raw());
        let side = &mut self.track.sides[s as usize];
        side.busy = false;
        let mut error = String::new();
        let mut saved = Ok(());
        let again = matches!(r, Err(Oops::Slow(_) | Oops::Offline | Oops::Broken));
        match r {
            Ok((new, before)) => {
                (side.tries, side.offline, side.last) = (0, false, 0);
                side.later.remove(&l.manga);
                saved = store::synced(c, &new, before, sent);
            }
            Err(Oops::Login) => error = ENDED.into(),
            Err(Oops::Left) => {}
            Err(Oops::Slow(n)) => {
                (side.until, side.offline) = (Some(Instant::now() + Duration::from_secs(n)), false);
                error = format!("{} asked to wait. Sumika goes on by itself.", s.label());
            }
            Err(Oops::Offline) => {
                (side.until, side.offline) = (Some(Instant::now() + pause(side.tries)), true);
                side.tries += 1;
                side.last = l.manga;
                error = format!("{} could not be reached. What is waiting will be sent later.", s.label());
            }
            Err(Oops::Broken) => {
                let n = side.later.get(&l.manga).map_or(0, |x| x.0);
                side.later.insert(l.manga, (n + 1, Instant::now() + pause(n)));
                error = format!("{} did not accept the progress of “{}”. Sumika tries again later.", s.label(), l.title);
            }
            Err(Oops::Missing) => {
                saved = store::set_waiting(c, &l, 0);
                error = format!("“{}” is no longer on {}.", l.title, s.label());
            }
        }
        if again && self.account(s).is_some_and(|a| store::links(c, &a, true).is_ok_and(|l| l.is_empty())) {
            // Unlinked while the service was answering: nothing is left to send.
            error.clear();
        }
        let saved = saved.and_then(|_| store::set_error(c, s, l.owner, &error));
        if error == ENDED {
            self.toast(&format!("Sign in to {} again under Settings > Tracking.", s.label()));
        }
        self.check(saved);
        self.show_link();
        self.track_work();
        self.show_accounts();
    }

    fn track_looked(&mut self, s: Service, (l, r): (Looked, Result<(), Oops>)) {
        let side = &mut self.track.sides[s as usize];
        (side.busy, side.pulling, side.failed) = (false, false, r.is_err());
        let c = self.db.raw();
        let mut marked = 0;
        // Turned off, or another account, while the site was answering.
        if store::account(c, s).is_some_and(|a| a.pull && a.owner == l.owner) {
            for (link, there, whole) in &l.links {
                match there {
                    Some(t) => marked += store::bring(c, link, t.progress, &t.status).unwrap_or(0),
                    None if *whole => drop(store::absent(c, link)),
                    None => {}
                }
            }
            if r.is_ok() {
                let _ = store::set_pulled_at(c, s, l.owner, l.at);
            }
        }
        side.marked = marked;
        if marked > 0 {
            self.show_series();
            self.load_library();
        }
        let side = &mut self.track.sides[s as usize];
        match r {
            Ok(()) => {}
            Err(Oops::Slow(n)) => side.until = Some(Instant::now() + Duration::from_secs(n)),
            Err(Oops::Login) => self.toast(&format!("Sign in to {} again under Settings > Tracking.", s.label())),
            Err(_) => {}
        }
        self.show_link();
        self.track_work();
        self.show_accounts();
    }

    // The sheet of a series

    fn track_open(&mut self) {
        let Some(manga) = self.series_id().and_then(|id| self.db.manga(id).ok().flatten()) else { return };
        let tabs: Vec<Service> = ALL.into_iter().filter(|s| self.account(*s).is_some()).collect();
        let t = self.t();
        t.set_tabs(ModelRc::new(VecModel::from(tabs.iter().map(|s| s.label().into()).collect::<Vec<slint::SharedString>>())));
        t.set_query(manga.title.as_str().into());
        self.track.sheet = Some(Sheet { manga: manga.id, anime: manga.anime, title: manga.title, tabs, tab: 0, link: None, results: Vec::new() });
        self.track_tab(0);
        self.t().set_open(true);
    }

    pub fn track_close(&mut self) {
        self.track.turn += 1;
        self.track.sheet = None;
        let t = self.t();
        t.set_open(false);
        t.set_results(ModelRc::default());
    }

    fn track_tab(&mut self, i: usize) {
        self.track.turn += 1;
        let turn = self.track.turn;
        let Some(sheet) = &mut self.track.sheet else { return };
        (sheet.tab, sheet.link) = (i, None);
        let (manga, title) = (sheet.manga, sheet.title.clone());
        let service = sheet.tabs.get(i).copied();
        self.set_results(Vec::new());
        self.tell("", false);
        self.t().set_tab(i as i32);
        self.t().set_query(title.as_str().into());
        self.t().set_linked(false);
        let Some(s) = service else {
            return self.tell("Connect an account under Settings > Tracking to link this series.", false);
        };
        self.show_link();
        let Some(l) = store_link(self, s, manga) else { return self.track_search(&title) };
        if self.db.session().is_some() {
            return;
        }
        // What is kept here is from the last exchange: the account may have changed since.
        self.tell("", true);
        let api = Api { cancel: self.track.cancel.clone(), ..self.api(s) };
        job(
            move || (api.read(&l), l),
            move |a, (r, l)| {
                if a.db.session().is_none() && let Ok(new) = &r {
                    let _ = store::seen(a.db.raw(), new);
                }
                if a.track.turn != turn {
                    return;
                }
                a.tell(&r.err().map(|e| words(l.service, &e)).unwrap_or_default(), false);
                a.show_link();
                a.show_accounts();
            },
        );
    }

    /// The linked series on the sheet, as the library has it.
    fn show_link(&mut self) {
        let Some((manga, s)) = self.track.sheet.as_ref().and_then(|s| Some((s.manga, *s.tabs.get(s.tab)?))) else { return };
        let link = store_link(self, s, manga);
        let t = self.t();
        t.set_linked(link.is_some());
        if let Some(l) = &link {
            t.set_title(l.title.as_str().into());
            if self.db.session().is_some() {
                t.set_status("".into());
                t.set_progress("".into());
                t.set_waiting("".into());
            } else {
                t.set_status(status(l).into());
                t.set_progress(format!("{} / {}", l.progress, if l.total > 0 { l.total.to_string() } else { "?".into() }).into());
                t.set_waiting(if l.waiting > 0 { format!("{} waits to be sent", l.waiting) } else { String::new() }.into());
            }
            t.set_score(if l.score > 0.0 { format!("{}", (l.score * 10.0).round() / 10.0) } else { "Not scored".into() }.into());
        }
        if let Some(sheet) = &mut self.track.sheet {
            sheet.link = link;
        }
    }

    fn tell(&self, message: &str, busy: bool) {
        self.t().set_message(message.into());
        self.t().set_busy(busy);
    }

    fn set_results(&mut self, results: Vec<Link>) {
        let rows: Vec<TrackResult> = results
            .iter()
            .map(|l| {
                let n = |n: i64| format!("{n} {}{}", if l.anime { "episode" } else { "chapter" }, if n == 1 { "" } else { "s" });
                let mut info = format!("{} #{}", l.service.label(), l.remote);
                if l.total > 0 {
                    info += &format!(" · {}", n(l.total));
                }
                if self.db.session().is_none() && !l.status.is_empty() {
                    info += &format!(" · {}, {}", status(l), l.progress);
                }
                TrackResult { title: l.title.as_str().into(), info: info.into() }
            })
            .collect();
        self.t().set_results(ModelRc::new(VecModel::from(rows)));
        if let Some(s) = &mut self.track.sheet {
            s.results = results;
        }
    }

    fn track_search(&mut self, query: &str) {
        let q = query.trim().to_string();
        let Some((manga, anime, s)) = self.track.sheet.as_ref().filter(|s| s.link.is_none()).and_then(|s| Some((s.manga, s.anime, *s.tabs.get(s.tab)?))) else { return };
        self.track.turn += 1;
        let turn = self.track.turn;
        self.set_results(Vec::new());
        if let Some(s) = self.track.sheet.as_mut().filter(|_| !q.is_empty()) {
            // The field keeps what was written: the other service looks for that too.
            s.title = q.clone();
        }
        if q.is_empty() {
            return self.tell("Write a title to search.", false);
        }
        if s == Service::Mal && q.chars().count() < 3 {
            return self.tell("MyAnimeList needs at least 3 letters.", false);
        }
        let Some(account) = self.account(s).filter(|a| a.ready) else { return self.tell(&words(s, &Oops::Login), false) };
        self.tell("Searching…", true);
        let api = self.api(s);
        job(
            move || api.search(manga, anime, account.owner, &q),
            move |a, r| {
                a.show_accounts();
                if a.track.turn != turn {
                    return;
                }
                match r {
                    Ok(l) => {
                        a.tell(if l.is_empty() { "No results. Try another title." } else { "Select a title to link" }, false);
                        a.set_results(l);
                    }
                    Err(e) => a.tell(&words(s, &e), false),
                }
            },
        );
    }

    fn track_link(&mut self, i: usize) {
        let Some(l) = self.track.sheet.as_ref().filter(|s| s.link.is_none()).and_then(|s| s.results.get(i).cloned()) else { return };
        // The account may have changed while the results were on screen.
        let Some(account) = self.account(l.service).filter(|a| a.owner == l.owner) else { return self.tell(&words(l.service, &Oops::Left), false) };
        self.track.turn += 1;
        let c = self.db.raw();
        let mut r = store::add(c, &l);
        if r.is_ok() && account.pull && self.db.session().is_none() {
            r = store::bring(c, &l, l.progress, &l.status).map(|_| ());
        }
        if self.check(r).is_none() {
            return;
        }
        self.set_results(Vec::new());
        self.tell("", false);
        self.show_link();
        self.show_accounts();
        if account.pull {
            self.show_series();
            self.load_library();
        }
    }

    fn track_unlink(&mut self) {
        let Some(l) = self.track.sheet.as_ref().and_then(|s| s.link.clone()) else { return };
        let c = self.db.raw();
        let r = store::remove(c, &l).and_then(|_| match self.account(l.service) {
            // It may have been the one that could not be sent.
            Some(a) if store::links(c, &a, true)?.is_empty() => store::set_error(c, l.service, a.owner, ""),
            _ => Ok(()),
        });
        self.check(r);
        self.track_work();
        self.show_accounts();
        let tab = self.track.sheet.as_ref().map_or(0, |s| s.tab);
        self.track_tab(tab);
    }

    /// For the UI tests. Nothing that opens an account is here.
    #[cfg(feature = "testkit")]
    pub fn track_state(&self) -> serde_json::Value {
        let c = self.db.raw();
        let links: Vec<_> = ALL
            .iter()
            .filter_map(|s| self.account(*s))
            .flat_map(|a| store::links(c, &a, false).unwrap_or_default())
            .map(|l| serde_json::json!([l.manga, l.service.key(), l.owner, l.remote, l.status, l.progress, l.score, l.total, l.pulled, l.waiting]))
            .collect();
        serde_json::json!({ "links": links, "timer": self.track.timer.running(), "work": self.track.sides.iter().any(|s| s.busy) })
    }
}

fn store_link(a: &App, s: Service, manga: i64) -> Option<Link> {
    store::link_of(a.db.raw(), manga, &a.account(s)?)
}

struct Looked {
    owner: i64,
    at: i64,
    /// Each series, where the account is, and whether the whole list was read: then what is missing is not there.
    links: Vec<(Link, Option<There>, bool)>,
}

/// Also what was found before something went wrong.
fn look(api: &Api, a: &Account, links: Vec<Link>) -> (Looked, Result<(), Oops>) {
    let mut all = Looked { owner: a.owner, at: now(), links: Vec::new() };
    let (anime, manga): (Vec<Link>, Vec<Link>) = links.into_iter().partition(|l| l.anime);
    for same in [manga, anime] {
        let Some(first) = same.first() else { continue };
        // A series linked after the last look may have been finished long ago: then the whole list counts.
        let since = if a.pulled_at == 0 || same.iter().any(|l| l.pulled < 0) { 0 } else { a.pulled_at - PULL_MARGIN };
        let ids: Vec<i64> = same.iter().map(|l| l.remote).collect();
        let there = match api.progress(first.anime, a.owner, &ids, since) {
            Ok(t) => t,
            Err(e) => return (all, Err(e)),
        };
        all.links.extend(same.into_iter().map(|l| {
            let t = there.get(&l.remote).cloned();
            (l, t, since == 0)
        }));
    }
    (all, Ok(()))
}
