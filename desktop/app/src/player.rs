//! The video player: which server and video to open, what the controls do, and how small pictures are
//! enlarged. The engine draws in its own window over ours, so the controls are drawn by the interface
//! underneath and handed to the engine as a picture to put on top.

#[path = "tv/mod.rs"]
mod tv;
pub(crate) use tv::{LOCAL, settle};

use crate::watch::{HIDE, JUMP, QUICK, SEEN};
use crate::app::{App, post, with};
use crate::db::{Chapter, Manga};
use crate::host::{Cancel, ExtFile, friendly, is_cancelled};
use crate::mpv::{self, Event, Mpv};
use crate::reader::around;
use crate::save::Own;
use crate::{Player as Ui, PlayerRow};
use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use serde_json::{Value, json};
use slint::{ComponentHandle, ModelRc, Timer, TimerMode, VecModel};
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};
use windows::Win32::Foundation::{HWND, POINT};
use windows::Win32::UI::WindowsAndMessaging::GetCursorPos;

/// From here on it is the end.
const CREDITS: f64 = 0.95;
const SPEEDS: [f64; 7] = [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0];
/// Seconds of video that make an episode really watched, and how many may go by without them.
const WATCHED: f64 = 10.0;
const UNWATCHED: u32 = 2;
/// Failed servers left behind before giving up.
const SWITCHES: usize = 8;
/// Pictures lost by the card in so little time are too many; not counted while a new upscaling settles.
const LOST: f64 = 20.0;
const LOST_IN: Duration = Duration::from_secs(5);
const SETTLE: Duration = Duration::from_secs(3);
/// Subtitles turned off by choice; "no" is Norwegian.
const OFF: &str = "off";

/// For an episode saved here: it is one plain file, so nothing in it may lead to another one.
const OWN: [(&str, &str); 3] = [("access-references", "no"), ("ordered-chapters", "no"), ("demuxer-lavf-o", "protocol_whitelist=none")];

/// How to enlarge, as chosen in the settings.
pub const AUTO: i32 = 0;
pub const CARD: i32 = 1;
pub const SHADERS: i32 = 2;

#[derive(Clone)]
enum Pick {
    Nothing,
    Tv(Option<tv::Device>),
    Server(usize),
    Video(usize),
    /// Kind of track, its number in the engine and its language; "no" turns it off.
    Track(&'static str, String, String),
    Speed(f64),
    Upscaling(i32),
    /// One of `TARGETS`.
    Target(i32),
}

pub struct Player {
    turn: u64,
    pub incognito: Option<u64>,
    pub manga: Manga,
    chapter: Chapter,
    pub ext: ExtFile,
    /// The episode, when it is saved on this PC: nothing is asked to the source.
    own: Option<Own>,
    /// Ended, and the next one is on its way by itself.
    following: bool,
    next: Option<Chapter>,
    previous: Option<Chapter>,
    mpv: Mpv,
    tv: tv::Link,
    cancel: Cancel,
    servers: Vec<String>,
    server: usize,
    videos: Vec<Value>,
    /// The way to the extension, for the videos it serves by itself.
    gate: Option<std::sync::Arc<crate::local::Gate>>,
    video: usize,
    failed: HashSet<usize>,
    /// Asked once more for fresh addresses: they often expire.
    refreshed: bool,
    /// The host was started again and had to be asked for the servers.
    asked_again: bool,
    /// Grows with every new request: answers to older ones are not for us.
    attempt: u64,
    /// The engine was given a video; its pictures have come; it could not start at all.
    active: bool,
    live: bool,
    dead: bool,
    /// Seconds really watched of this video, and whether the person moved in it.
    watched: f64,
    touched: bool,
    /// Something of this episode was on screen.
    shown: bool,
    position: f64,
    duration: f64,
    cached: f64,
    paused: bool,
    waiting: bool,
    ended: bool,
    seeking: bool,
    volume: f64,
    muted: bool,
    speed: f64,
    size: (f64, f64),
    decoder: String,
    tracks: Value,
    /// What the engine was last told about enlarging.
    tuned: String,
    pub method: String,
    /// Pictures the card lost in the last few seconds: since when, and how many before them.
    lost: (Instant, f64),
    slow: bool,
    picks: Vec<Pick>,
    saved: (i64, bool),
    held: bool,
    bars_until: Instant,
    cursor: POINT,
    watch: Timer,
    draw: Timer,
    tune: Timer,
    note: Timer,
    hold: Timer,
    drawn: [bool; 2],
    /// Ends of the openings and endings already jumped by themselves: going back to one is on purpose.
    jumped: Vec<f64>,
}

impl Drop for Player {
    fn drop(&mut self) {
        self.cancel.cancel();
    }
}

/// Whether an episode goes on when its screen is closed.
fn goes_on(tv: bool, over: bool, error: bool) -> bool {
    tv && !over && !error
}

/// What goes on by itself stays where it began, in the library or in a private session, also when incognito
/// changed meanwhile. What the person opens belongs to now.
fn episode_session(follow: bool, previous: Option<u64>, current: Option<u64>) -> Option<u64> {
    if follow { previous } else { current }
}

fn connection_error(e: &str) -> bool {
    let message = friendly(e);
    message.starts_with("No connection") || message.starts_with("The site took too long") || e.to_ascii_lowercase().contains("timeout")
}

fn clock(s: f64) -> String {
    let s = if s.is_finite() { s.max(0.0) as i64 } else { 0 };
    if s >= 3600 { format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60) } else { format!("{}:{:02}", s / 60, s % 60) }
}

/// Where to start: not in the closing credits, nor for a few seconds.
fn start_at(c: &Chapter) -> i64 {
    if c.page > 5 && (c.pages == 0 || (c.page as f64) < c.pages as f64 * CREDITS || !c.read) { c.page } else { 0 }
}

/// Only the web: an extension must not make the engine open files of this computer.
pub fn on_the_web(url: &str) -> bool {
    let u = url.to_ascii_lowercase();
    // Exactly so: with a space in front the engine would take it for the name of a file.
    (u.starts_with("https://") || u.starts_with("http://")) && !url.chars().any(char::is_control)
}

/// Cookies as the engine reads them, each tied to the site of the video. It is a text and not a file:
/// nothing is written.
fn cookie_file(url: &str, header: &str) -> String {
    let Some(host) = url::Url::parse(url).ok().and_then(|u| u.host_str().map(String::from)) else { return String::new() };
    let pairs = header.split(';').filter_map(|c| c.trim().split_once('=')).filter(|(k, v)| !k.is_empty() && !k.contains('\t') && !v.contains('\t'));
    pairs.fold(String::from("memory://# Netscape HTTP Cookie File\n"), |f, (k, v)| f + &format!("{host}\tFALSE\t/\tFALSE\t0\t{k}\t{v}\n"))
}

fn text(v: &Value) -> &str {
    v.as_str().unwrap_or_default()
}

/// How large the picture is made: as the window, or always the same. One larger than the screen is
/// made all the same, then shrunk to fit.
pub const TARGETS: [(&str, Option<(f64, f64)>); 4] = [("Screen", None), ("1080p", Some((1920.0, 1080.0))), ("1440p", Some((2560.0, 1440.0))), ("4K", Some((3840.0, 2160.0)))];

/// What a size chosen gives on this screen, and what it costs.
fn target_note(target: usize, screen: (f64, f64)) -> String {
    let Some(to) = TARGETS.get(target).and_then(|t| t.1) else { return "As large as the window: the lightest that fills it.".into() };
    let here = format!("{}×{} screen", screen.0, screen.1);
    if screen.0 < 1.0 || (to.0 - screen.0).abs() < 1.0 {
        "The size of your screen, also when the window is smaller.".into()
    } else if to.0 > screen.0 {
        format!("More than your {here}: edges a little cleaner, more work for the graphics card.")
    } else {
        format!("Less than your {here}: a little softer, less work for the graphics card.")
    }
}

/// What to ask the engine for a picture of `size` to fill `room`: a filter or shaders.
#[derive(Debug, PartialEq)]
pub enum Enlarge {
    Plain,
    Card(String),
    /// How many times to double the picture; 0 is once, only if the window needs it.
    Shaders(u32),
}

/// `target` is one of `TARGETS`, `window` the size of ours.
pub fn enlarge(choice: i32, vendor: u32, works: Option<bool>, decoder: &str, size: (f64, f64), target: usize, window: (f64, f64)) -> Enlarge {
    let fixed = TARGETS.get(target).and_then(|t| t.1);
    let room = fixed.unwrap_or(window);
    if size.0 < 1.0 || size.1 < 1.0 || room.0 < 1.0 || room.1 < 1.0 {
        return Enlarge::Plain;
    }
    let ratio = (room.0 / size.0).min(room.1 / size.1);
    if ratio < 1.05 || !(AUTO..=SHADERS).contains(&choice) {
        return Enlarge::Plain;
    }
    // The card enlarges only what it decoded itself.
    let mode = card_mode(vendor).filter(|_| decoder == "d3d11va" && choice != SHADERS && (choice == CARD || works != Some(false)));
    match mode {
        // Even sizes: some cards refuse the others.
        Some(m) => {
            let even = |v: f64| ((v * ratio / 2.0).round() * 2.0).max(2.0);
            Enlarge::Card(format!("d3d11vpp=scale={:.4}:scaling-mode={m}", even(size.0) / size.0))
        }
        None if fixed.is_some() => Enlarge::Shaders(if ratio > 2.1 { 2 } else { 1 }),
        None => Enlarge::Shaders(0),
    }
}

/// The upscaler of a brand of graphics cards.
pub fn card_mode(vendor: u32) -> Option<&'static str> {
    match vendor {
        0x10DE => Some("nvidia"),
        0x8086 => Some("intel"),
        _ => None,
    }
}

/// mpv can resume in place, without going through let_go() and starting another file.
fn resume_here(ended: &mut bool, following: &mut bool, attempt: &mut u64) {
    if std::mem::take(following) {
        *attempt += 1;
    }
    *ended = false;
}

impl App {
    pub(crate) fn playback_request(&self) -> Option<(u64, u64)> {
        self.player.as_ref().map(|p| (p.turn, p.attempt))
    }

    pub fn p(&self) -> Ui<'_> {
        self.ui.global::<Ui>()
    }

    pub fn connect_player(&self) {
        let p = self.p();
        p.on_moved(|| with(|a| a.wake_bars()));
        p.on_resized(|| with(|a| a.player_resized()));
        p.on_toggle(|| with(|a| a.toggle_pause()));
        p.on_seek(|part| {
            with(move |a| {
                if let Some(to) = a.player.as_ref().map(|p| part as f64 * p.duration) {
                    a.seek_to(to);
                }
            })
        });
        p.on_jump(|s| with(move |a| a.jump(s as f64)));
        p.on_step(|s| with(move |a| a.step_episode(s)));
        p.on_set_volume(|v| with(move |a| a.set_volume(v as f64 * 100.0)));
        p.on_mute(|| with(|a| a.mute()));
        p.on_open_menu(|m| with(move |a| a.open_menu(&m)));
        p.on_pick(|i| with(move |a| a.pick_row(i as usize)));
        p.on_skip(|| with(|a| a.skip()));
        p.on_retry(|| with(|a| a.retry_video()));
        p.on_show(|| with(|a| a.show_player()));
        p.on_stop(|| with(|a| a.close_player()));
        p.on_pressing(|on| with(move |a| a.press_video(on)));
        p.on_key(|k| player_key(&k));
        p.on_pick_watch(|k, v| with(move |a| a.pick_watch(&k, v)));
    }

    pub fn window_id(&self) -> Option<isize> {
        let slint = self.ui.window().window_handle();
        match slint.window_handle().ok()?.as_raw() {
            RawWindowHandle::Win32(h) => Some(h.hwnd.get()),
            _ => None,
        }
    }

    /// Whether the person sees the player: with the picture on a TV it can go on without its screen.
    pub fn on_screen(&self) -> bool {
        self.player.is_some() && self.p().get_open()
    }

    /// `follow`: it comes by itself after the one that ended, and then a player closed stays closed.
    pub fn watch(&mut self, m: Manga, c: Chapter, all: &[Chapter], own: Option<Own>, follow: bool) {
        let Some(ext) = self.ext_of(&m.source).or_else(|| own.is_some().then(ExtFile::default)) else {
            if self.saved(c.id).is_none() {
                self.toast(&friendly("NO_SOURCE"));
            }
            if follow {
                self.nothing_follows();
            }
            return;
        };
        let Some(parent) = self.window_id() else { return self.toast("The video cannot be shown in this window.") };
        let (shown, quiet) = (self.on_screen(), follow && self.player.is_some() && !self.on_screen());
        self.save_place(true);
        let (next, previous) = around(all, c.id);
        self.player_turn += 1;
        let turn = self.player_turn;
        let remembered = |k: &str, d: f64| self.db.get(k).and_then(|v| v.parse::<f64>().ok()).unwrap_or(d);
        let (volume, speed) = (remembered("volume", 100.0).clamp(0.0, 100.0), remembered("speed", 1.0).clamp(0.25, 4.0));
        let muted = self.db.get("muted").as_deref() == Some("yes");
        #[allow(unused_mut)]
        let mut options = vec![
            ("volume".to_string(), volume.to_string()),
            ("speed".into(), speed.to_string()),
            ("mute".into(), if muted { "yes" } else { "no" }.into()),
        ];
        options.extend(self.languages().map(|(k, v)| (k.into(), v)));
        if own.is_some() {
            options.extend(OWN.map(|(k, v)| (k.into(), v.into())));
        }
        #[cfg(feature = "testkit")]
        options.push(("ao".into(), "null".into()));
        // The old engine goes before the new one comes: one sound, one window.
        let incognito = episode_session(follow && self.player.is_some(), self.player.as_ref().and_then(|p| p.incognito), self.db.session());
        let tv = tv::Link::next(self.player.as_mut(), follow);
        self.left_video(Some(c.id));
        let made = Mpv::new(&self.paths.video.join("libmpv-2.dll"), parent, options, move |e| post(move |a| a.video_event(turn, e)));
        let mpv = match made {
            Ok(m) => m,
            Err(e) => {
                self.shut_player(shown);
                return self.toast(&e);
            }
        };
        let p = self.p();
        p.set_tv(tv.name().into());
        p.set_title(m.title.as_str().into());
        p.set_episode(c.name.as_str().into());
        p.set_has_next(next.is_some());
        p.set_has_previous(previous.is_some());
        p.set_error("".into());
        p.set_busy(true);
        p.set_paused(false);
        p.set_video(false);
        p.set_volume(volume as f32 / 100.0);
        p.set_muted(muted);
        p.set_menu("".into());
        p.set_skip_label("".into());
        p.set_note("".into());
        p.set_bars(false);
        p.set_held(false);
        p.set_open(!quiet);
        p.set_mini(quiet);
        let start = start_at(&c) as f64;
        self.player = Some(Player {
            turn,
            incognito,
            manga: m,
            chapter: c,
            ext,
            own,
            following: false,
            next,
            previous,
            mpv,
            tv,
            cancel: Cancel::default(),
            servers: Vec::new(),
            server: 0,
            videos: Vec::new(),
            gate: None,
            video: 0,
            failed: HashSet::new(),
            refreshed: false,
            asked_again: false,
            attempt: 0,
            active: false,
            live: false,
            dead: false,
            watched: 0.0,
            touched: false,
            shown: false,
            position: start,
            duration: 0.0,
            cached: 0.0,
            paused: false,
            waiting: false,
            ended: false,
            seeking: false,
            volume,
            muted,
            speed,
            size: (0.0, 0.0),
            decoder: String::new(),
            tracks: Value::Null,
            tuned: String::new(),
            method: String::new(),
            lost: (Instant::now(), 0.0),
            slow: false,
            picks: Vec::new(),
            saved: (-1, false),
            held: false,
            bars_until: Instant::now() + Duration::from_secs(HIDE[self.watch.hide]),
            cursor: POINT::default(),
            watch: Timer::default(),
            draw: Timer::default(),
            tune: Timer::default(),
            note: Timer::default(),
            hold: Timer::default(),
            drawn: [false; 2],
            jumped: Vec::new(),
        });
        if quiet {
            // The pages are in front: they show the one just seen.
            self.after_reading();
        } else {
            self.bring_player();
            self.check_card(false);
        }
        self.ask_servers(None);
    }

    fn bring_player(&mut self) {
        self.show_time();
        self.player_resized();
        self.wake_bars();
        self.ui.invoke_take_focus();
    }

    /// Back, or Escape: an episode on a TV goes on without its screen.
    pub fn leave_player(&mut self) {
        let error = !self.p().get_error().is_empty();
        if self.player.as_ref().is_some_and(|p| goes_on(p.tv.on(), p.ended && !p.following, error)) { self.hide_player() } else { self.close_player() }
    }

    /// Only the screen goes. The engine here has nothing to do meanwhile: nothing of it moves or draws.
    fn hide_player(&mut self) {
        self.opening += 1;
        self.save_place(true);
        self.search_tv(false);
        let Some(p) = &mut self.player else { return };
        p.mpv.command(&["stop"]);
        p.mpv.show(false);
        [&p.watch, &p.draw, &p.tune, &p.note, &p.hold].iter().for_each(|t| t.stop());
        p.held = false;
        let p = self.p();
        p.set_note("".into());
        p.set_bars(false);
        p.set_mini(true);
        self.put_away(true);
    }

    /// The screen again, as it was: from the bar, or opening the same episode.
    pub fn show_player(&mut self) {
        if self.player.is_none() || self.on_screen() {
            return;
        }
        self.opening += 1;
        let p = self.p();
        p.set_mini(false);
        p.set_open(true);
        self.bring_player();
    }

    /// True when this episode is the one on the TV: there is nothing to load. Not if incognito changed since: opened
    /// now it is another way of watching, to remember or not.
    pub fn same_episode(&mut self, chapter: i64) -> bool {
        let same = !self.on_screen() && self.player.as_ref().is_some_and(|p| p.chapter.id == chapter && !p.ended && p.incognito == self.db.session());
        if same {
            self.show_player();
        }
        same
    }

    /// The episode saved on this PC that a TV is reading now.
    pub fn saved_playing(&self) -> Option<i64> {
        self.player.as_ref().filter(|p| p.tv.on() && p.own.is_some()).map(|p| p.chapter.id)
    }

    /// The next episode was to come by itself, and cannot.
    pub fn nothing_follows(&mut self) {
        let Some(p) = &mut self.player else { return };
        p.following = false;
        p.tv.sleep();
        if !self.on_screen() {
            self.close_player();
        }
    }

    /// The end of it, also on a TV.
    pub fn close_player(&mut self) {
        let shown = self.on_screen();
        // Behind the pages, what the person is opening there has nothing to do with it.
        if shown || self.player.is_none() {
            self.opening += 1;
        }
        if self.player.is_none() {
            return;
        }
        self.save_place(true);
        self.left_video(None);
        self.shut_player(shown);
    }

    fn shut_player(&mut self, shown: bool) {
        self.p().set_mini(false);
        self.put_away(shown);
    }

    fn put_away(&mut self, shown: bool) {
        let p = self.p();
        p.set_open(false);
        p.set_held(false);
        p.set_video(false);
        p.set_menu("".into());
        p.set_rows(ModelRc::default());
        // Behind the pages the whole screen may be of the reader.
        if shown {
            self.set_fullscreen(false);
        }
        self.after_reading();
    }

    /// Lets go of the engine; a saved episode seen to its end may go too, also when the credits are cut
    /// short for the next one.
    fn left_video(&mut self, next: Option<i64>) {
        let on = |p: &Player| p.tv.real(p.position) && p.duration > 0.0 && p.position >= p.duration * CREDITS && next.is_some() && next == p.next.as_ref().map(|c| c.id);
        if let Some(p) = self.player.take().filter(|p| p.own.is_some() && (p.ended || on(p)) && next != Some(p.chapter.id)) {
            self.after_saved(p.manga.id, p.chapter.id, p.incognito);
        }
    }

    /// The voice and the subtitles chosen before, as the engine wants them.
    fn languages(&self) -> [(&'static str, String); 3] {
        let sub = self.db.get("subtitle-language").unwrap_or_default();
        let (sid, sub) = if sub == OFF { ("no", String::new()) } else { ("auto", sub) };
        [("alang", self.db.get("audio-language").unwrap_or_default()), ("slang", sub), ("sid", sid.into())]
    }

    /// Whether the volume can be changed: not that of a TV before it says how loud it is.
    fn can_sound(&mut self) -> bool {
        let Some(p) = &self.player else { return false };
        let can = !p.tv.on() || p.tv.heard;
        if !can {
            let now = p.volume as f32 / 100.0;
            self.p().set_volume(now);
            self.note("The volume of the TV is not known yet.");
        }
        can
    }

    // Servers and videos

    /// Leaves what is playing or being asked, before something else.
    fn let_go(&mut self) {
        let Some(p) = &mut self.player else { return };
        p.tv.set_aside();
        p.position = p.tv.resume(p.position);
        p.attempt += 1;
        p.following = false;
        p.cancel.cancel();
        p.cancel = Cancel::default();
        if p.active {
            p.mpv.command(&["stop"]);
        }
        (p.active, p.live) = (false, false);
        p.mpv.show(false);
        self.p().set_video(false);
    }

    fn ask_player(&mut self, cmd: &'static str, params: Value, done: impl FnOnce(&mut App, Result<Value, String>) + Send + 'static) {
        let Some(p) = &mut self.player else { return };
        p.tv.awake(p.paused);
        let (host, ext, source, cancel, turn, attempt) = (self.host.clone(), p.ext.clone(), p.manga.source.clone(), p.cancel.clone(), p.turn, p.attempt);
        self.net.run(move || {
            let got = host.ask(&ext, &source, cmd, params.clone(), &cancel);
            post(move |a| {
                let Some(p) = a.player.as_mut().filter(|p| p.turn == turn && p.attempt == attempt) else { return };
                if let Err(e) = &got {
                    if is_cancelled(e) {
                        return;
                    }
                    if p.tv.on() && connection_error(e) {
                        let Some(delay) = p.tv.retry() else { return a.video_error(friendly(e)) };
                        a.p().set_busy(true);
                        a.note("No connection: trying again");
                        Timer::single_shot(delay, move || with(move |a| {
                            if let Some(p) = a.player.as_ref().filter(|p| p.turn == turn && p.attempt == attempt && p.tv.on()) {
                                if p.tv.expired() {
                                    return a.video_error("No connection. Try again.".into());
                                }
                                a.ask_player(cmd, params, done);
                            }
                        }));
                        return;
                    }
                }
                done(a, got);
            });
        });
    }

    fn ask_servers(&mut self, like: Option<String>) {
        self.let_go();
        let Some(p) = &mut self.player else { return };
        if let Some(own) = &p.own {
            (p.videos, p.video) = (vec![json!({ "title": "Saved on this PC", "marks": own.marks })], 0);
            return self.play();
        }
        let c = &p.chapter;
        let memo: Value = serde_json::from_str(&c.memo).unwrap_or(json!({}));
        let ask = json!({ "chapter": c.url, "name": c.name, "scanlator": c.scanlator, "memo": memo });
        self.p().set_busy(true);
        self.ask_player("servers", ask, move |a, got| {
            let Some(p) = &mut a.player else { return };
            match got.map(|v| v.as_array().into_iter().flatten().map(|s| text(s).to_string()).collect::<Vec<_>>()) {
                Ok(s) if s.is_empty() => a.video_error("This source has no videos for this episode.".into()),
                Ok(s) => {
                    // The same list as before, with new addresses: go on where we were.
                    p.server = if p.servers == s { p.server.min(s.len() - 1) } else { 0 };
                    p.servers = s;
                    a.ask_videos(like);
                }
                Err(e) => a.video_error(friendly(&e)),
            }
        });
    }

    /// The videos of the server in use; `like` is the title of the one to choose again.
    fn ask_videos(&mut self, like: Option<String>) {
        self.let_go();
        let Some(p) = &self.player else { return };
        let (ask, server) = (json!({ "chapter": p.chapter.url, "server": p.server }), p.server);
        self.p().set_busy(true);
        self.redraw();
        self.ask_player("videos", ask, move |a, got| {
            let Some(p) = a.player.as_mut().filter(|p| p.server == server) else { return };
            match got {
                Ok(v) => {
                    let all: Vec<Value> = v.as_array().cloned().unwrap_or_default().into_iter().filter(|v| on_the_web(text(&v["url"]))).collect();
                    if all.is_empty() {
                        return a.next_server("This server has no video.");
                    }
                    let same = like.and_then(|l| all.iter().position(|v| text(&v["title"]) == l));
                    p.video = same.or_else(|| all.iter().position(|v| v["preferred"] == true)).unwrap_or(0);
                    p.gate = all.iter().find_map(crate::local::hold);
                    p.videos = all;
                    p.asked_again = false;
                    a.play();
                }
                // The extension host was started again and forgot them.
                Err(e) if e.contains("NO_SERVERS") && !p.asked_again => {
                    p.asked_again = true;
                    a.ask_servers(None);
                }
                Err(e) => a.next_server(&friendly(&e)),
            }
        });
    }

    fn play(&mut self) {
        if self.player.as_ref().is_none_or(|p| p.dead && !p.tv.on()) {
            return;
        }
        self.let_go();
        if self.play_on_tv() { return }
        if self.look_around() {
            return;
        }
        let Some(p) = &mut self.player else { return };
        if p.ended {
            p.position = 0.0;
        }
        let start = p.position;
        (p.active, p.duration, p.watched, p.touched) = (true, 0.0, 0.0, false);
        let Some(v) = p.videos.get(p.video) else { return };
        let m = &p.mpv;
        m.set("vf", "");
        m.set("glsl-shaders", "");
        (p.tuned, p.size, p.decoder, p.ended, p.tracks) = (String::new(), (0.0, 0.0), String::new(), false, Value::Null);
        m.command(&["change-list", "http-header-fields", "clr", ""]);
        let (mut agent, mut from, mut cookies) = ("", "", String::new());
        let video = v;
        for (k, v) in v["headers"].as_object().into_iter().flatten() {
            let v = text(v);
            if v.contains(['\r', '\n']) || k.contains(['\r', '\n', ':']) {
                continue;
            }
            match k.to_ascii_lowercase().as_str() {
                "user-agent" => agent = v,
                // As a header it would go to every site the video names; so, only to its own.
                "cookie" => cookies = cookie_file(text(&video["url"]), v),
                "referer" => from = v,
                // These belong to the connection, which the engine makes in its own way.
                "accept-encoding" | "host" | "range" | "connection" | "content-length" => {}
                _ => m.command(&["change-list", "http-header-fields", "append", &format!("{k}: {v}")]),
            }
        }
        m.set("cookies", if cookies.is_empty() { "no" } else { "yes" });
        m.set("cookies-file", &cookies);
        m.set("user-agent", agent);
        m.set("referrer", from);
        m.set("start", &if start > 0.0 { start.to_string() } else { "none".into() });
        m.set("pause", "no");
        match &p.own {
            Some(own) => m.command(&["loadfile", &own.video.to_string_lossy()]),
            None => m.command(&["loadfile", text(&v["url"])]),
        }
        let p = self.p();
        p.set_busy(true);
        p.set_error("".into());
        self.redraw();
    }

    /// The engine sends a password to every site a list names. Before that, a look at where the list
    /// leads: if elsewhere, the password stays here. True while looking.
    fn look_around(&mut self) -> bool {
        let Some(p) = &mut self.player else { return false };
        let at = p.video;
        let Some(v) = p.videos.get(at) else { return false };
        let secret = |k: &str| k.eq_ignore_ascii_case("authorization");
        if v["alone"] == true || !v["headers"].as_object().is_some_and(|h| h.keys().any(|k| secret(k))) {
            return false;
        }
        let (video, cancel, turn, attempt) = (v.clone(), p.cancel.clone(), p.turn, p.attempt);
        self.net.run(move || {
            let alone = crate::save::stays_home(&video["headers"], text(&video["url"]), &cancel);
            post(move |a| {
                let Some(p) = a.player.as_mut().filter(|p| p.turn == turn && p.attempt == attempt) else { return };
                p.videos[at]["alone"] = json!(true);
                if let Some(h) = p.videos[at]["headers"].as_object_mut().filter(|_| !alone) {
                    h.retain(|k, _| !secret(k));
                }
                a.play();
            });
        });
        self.p().set_busy(true);
        true
    }

    /// The video in use did not work: fresh addresses once, then the other servers.
    fn broken(&mut self, why: &str) {
        let Some(p) = &mut self.player else { return };
        if p.own.is_some() {
            return self.video_error("The saved video cannot be played. Delete it and download it again, or watch it from the source.".into());
        }
        if p.refreshed {
            return self.next_server(why);
        }
        p.refreshed = true;
        let like = p.videos.get(p.video).map(|v| text(&v["title"]).to_string());
        self.ask_servers(like);
    }

    fn next_server(&mut self, why: &str) {
        let Some(p) = &mut self.player else { return };
        p.failed.insert(p.server);
        let next = (0..p.servers.len()).find(|i| !p.failed.contains(i)).filter(|_| p.failed.len() <= SWITCHES);
        match next {
            Some(i) => {
                p.server = i;
                p.tv.reset_tracks();
                self.note("That server did not work: trying another");
                self.ask_videos(None);
            }
            None => self.video_error(why.to_string()),
        }
    }

    fn video_error(&mut self, e: String) {
        self.save_place(true);
        if let Some(p) = &mut self.player {
            p.tv.stop();
            p.tv.sleep();
        }
        self.let_go();
        let p = self.p();
        p.set_busy(false);
        p.set_video(false);
        p.set_error(e.as_str().into());
        if self.on_screen() {
            return self.wake_bars();
        }
        // Nobody sees it there. A question for the person stays in the bar, with its button.
        let check = crate::sitecheck::is_check(&e);
        let title = self.player.as_ref().map_or(String::new(), |p| p.manga.title.clone());
        if !check {
            self.close_player();
        }
        // Who stopped it with the remote knows; and the bar is not there over the reader.
        if if check { self.reader.is_some() } else { e != tv::STOPPED } {
            self.toast(&format!("{title}: {e}"));
        }
    }

    pub fn retry_video(&mut self) {
        let Some(p) = &mut self.player else { return };
        // A TV does without the engine here.
        if p.dead && !p.tv.on() {
            let (m, c) = (p.manga.id, p.chapter.id);
            return self.read_next(m, c); // the same one, with a new engine
        }
        p.failed.clear();
        p.tv.reset_tracks();
        (p.refreshed, p.asked_again, p.server) = (false, false, 0);
        self.p().set_error("".into());
        self.ask_servers(None);
    }

    // What the engine says

    fn video_event(&mut self, turn: u64, e: Event) {
        let Some(p) = self.player.as_mut().filter(|p| p.turn == turn) else { return };
        if p.tv.on() {
            p.dead |= matches!(e, Event::Dead(_));
            return;
        }
        match e {
            Event::Loaded if p.active => self.add_tracks(),
            Event::Shown if p.active => {
                (p.shown, p.live) = (true, true);
                p.seeking = false;
                p.mpv.show(true);
                let b = self.p();
                b.set_video(true);
                b.set_busy(false);
                b.set_error("".into());
                self.player_resized();
                self.save_place(false);
            }
            Event::Loaded | Event::Shown => {}
            Event::Dead(e) => {
                p.dead = true;
                self.video_error(e);
            }
            Event::Failed(e) if p.active => self.broken(&format!("The video could not be played: {e}.")),
            Event::Failed(_) => {}
            Event::Number(n, v) => {
                // Unknown while a video opens or closes: what was known stays.
                let Some(v) = v.filter(|_| p.active) else { return };
                match n {
                    "time-pos" => {
                        // Nothing playing yet: the place to start from stays.
                        if !p.live || p.duration <= 0.0 || (v == 0.0 && p.seeking) {
                            return;
                        }
                        if (0.0..5.0).contains(&(v - p.position)) {
                            p.watched += v - p.position;
                        }
                        // It works: later failures start from scratch.
                        if p.watched > 60.0 {
                            p.refreshed = false;
                            p.failed.clear();
                        }
                        p.position = v;
                        self.skip_alone();
                        self.show_time();
                        self.save_place(false);
                    }
                    "duration" => {
                        if v > 0.0 {
                            p.duration = v;
                        }
                        self.show_time();
                    }
                    "demuxer-cache-time" => p.cached = v,
                    "frame-drop-count" => self.lost_pictures(v),
                    "width" | "height" => {
                        if n == "width" { p.size.0 = v } else { p.size.1 = v }
                        self.tune_soon();
                    }
                    _ => {}
                }
            }
            Event::Text(n, v) => {
                let yes = v == "yes";
                match n {
                    "pause" => {
                        p.paused = yes;
                        self.p().set_paused(yes);
                        self.redraw();
                    }
                    "paused-for-cache" | "seeking" => {
                        if n == "seeking" { p.seeking = yes } else { p.waiting = yes }
                        let busy = p.shown && (p.waiting || p.seeking);
                        if p.shown && !p.videos.is_empty() {
                            self.p().set_busy(busy);
                            self.redraw();
                        }
                    }
                    "hwdec-current" => {
                        p.decoder = v;
                        self.tune_soon();
                    }
                    "track-list" => p.tracks = serde_json::from_str(&v).unwrap_or_default(),
                    "eof-reached" if yes && p.active && !p.ended => self.ended(),
                    _ => {}
                }
            }
        }
    }

    /// Subtitles and voices that come as separate files.
    fn add_tracks(&mut self) {
        let (sub, voice) = (self.db.get("subtitle-language"), self.db.get("audio-language"));
        let Some(p) = &self.player else { return };
        let Some(v) = p.videos.get(p.video) else { return };
        for (kind, cmd, wanted) in [("subtitles", "sub-add", sub.as_deref()), ("audio", "audio-add", voice.as_deref())] {
            let list: Vec<(String, String)> = match &p.own {
                Some(own) => if kind == "audio" { &own.audio } else { &own.subtitles }.iter().map(|(f, l)| (f.to_string_lossy().into_owned(), l.clone())).collect(),
                None => v[kind].as_array().into_iter().flatten().map(|t| (text(&t["url"]).to_string(), text(&t["lang"]).to_string())).filter(|t| on_the_web(&t.0)).collect(),
            };
            let same = list.iter().position(|t| wanted.is_some_and(|w| !w.is_empty() && t.1 == w));
            // Subtitles are there to be read, unless turned off; a second voice only if it was chosen before.
            let chosen = if wanted == Some(OFF) { None } else { same.or(((kind == "subtitles" || p.own.as_ref().is_some_and(|o| o.silent)) && !list.is_empty()).then_some(0)) };
            for (i, (url, name)) in list.iter().enumerate() {
                p.mpv.command(&[cmd, url, if chosen == Some(i) { "select" } else { "auto" }, name, name]);
            }
        }
    }

    fn ended(&mut self) {
        let Some(p) = &mut self.player else { return };
        // The connection can end long before the video does. The time comes once a second, more at double speed.
        if p.duration <= 0.0 || p.position < p.duration - (p.duration * 0.02).max(5.0) {
            return self.broken("The video stopped before its end.");
        }
        if p.watched < 0.5 && !p.touched && p.jumped.is_empty() && !p.tv.on() {
            // Shorter than the place remembered: from the beginning.
            (p.position, p.touched) = (0.0, true);
            p.mpv.command(&["seek", "0", "absolute"]);
            p.mpv.set("pause", "no");
            return;
        }
        p.ended = true;
        p.position = p.duration;
        let really = p.watched >= WATCHED || p.touched;
        self.save_place(true);
        self.unwatched = if really { 0 } else { self.unwatched + 1 };
        if self.watch.next && self.unwatched <= UNWATCHED && self.player.as_ref().is_some_and(|p| p.next.is_some()) {
            let Some(p) = &mut self.player else { return };
            p.following = true;
            let (m, c) = (p.manga.id, p.next.as_ref().map_or(0, |c| c.id));
            self.read_next(m, c);
        } else {
            self.show_time();
            self.wake_bars();
            self.nothing_follows();
        }
    }

    /// Remembers the place: every few seconds, or at once when leaving.
    fn save_place(&mut self, now: bool) {
        let Some(p) = &mut self.player else { return };
        if !p.live || p.duration <= 0.0 || !p.tv.real(p.position) {
            return;
        }
        let (at, seen) = (p.position as i64, p.position >= p.duration * SEEN[self.watch.seen] - 0.5);
        if (at, seen) == p.saved || (!now && seen == p.saved.1 && p.saved.0 >= 0 && (at - p.saved.0).abs() < 5) {
            return;
        }
        p.saved = (at, seen);
        let r = self.db.progress(p.manga.id, p.chapter.id, at.max(0), p.duration as i64, seen, p.incognito);
        let news = (seen && !p.chapter.read).then_some(p.manga.id);
        p.chapter.read |= seen && matches!(r, Ok(true));
        if self.check(r) == Some(true) && let Some(manga) = news {
            self.track_finished(manga);
            if !self.on_screen() {
                self.show_series();
                self.load_library();
            }
        }
    }

    // Controls

    fn show_time(&mut self) {
        let Some(p) = &self.player else { return };
        let mark = p.videos.get(p.video).and_then(|v| skip_mark(&v["marks"], p.position));
        let u = self.p();
        let part = |v: f64| if p.duration > 0.0 { (v / p.duration).clamp(0.0, 1.0) as f32 } else { 0.0 };
        u.set_position(clock(p.position).into());
        u.set_length(if p.duration > 0.0 { clock(p.duration) } else { String::new() }.into());
        u.set_part(part(p.position));
        u.set_cached(part(p.cached.max(p.position)));
        u.set_skip_label(mark.filter(|_| self.watch.button).map_or("", |m| m.0).into());
        self.redraw();
    }

    fn toggle_pause(&mut self) {
        let Some(p) = &mut self.player else { return };
        if p.tv.on() { return self.pause_tv() }
        if p.ended {
            resume_here(&mut p.ended, &mut p.following, &mut p.attempt);
            p.position = 0.0;
            p.mpv.command(&["seek", "0", "absolute"]);
            p.mpv.set("pause", "no");
        } else {
            p.mpv.set("pause", if p.paused { "no" } else { "yes" });
        }
        self.wake_bars();
    }

    fn seek_to(&mut self, to: f64) {
        let Some(p) = &mut self.player else { return };
        if !p.live || p.duration <= 0.0 {
            return;
        }
        p.touched = true;
        // Not the very end: it would start the next episode by mistake.
        p.position = to.clamp(0.0, (p.duration - 1.0).max(0.0));
        resume_here(&mut p.ended, &mut p.following, &mut p.attempt);
        if p.tv.on() {
            if !p.tv.send(tv::Command::Seek(p.position)) { return self.play() }
        } else {
            p.mpv.command(&["seek", &format!("{:.2}", p.position), "absolute"]);
        }
        self.show_time();
    }

    fn jump(&mut self, by: f64) {
        let Some(to) = self.player.as_ref().map(|p| p.position + by) else { return };
        self.seek_to(to);
        self.note(&format!("{}{} s", if by < 0.0 { "−" } else { "+" }, by.abs()));
    }

    /// Openings, endings and recaps, when they are to be jumped without asking.
    fn skip_alone(&mut self) {
        let Some(p) = self.player.as_mut().filter(|p| self.watch.alone && p.shown) else { return };
        let Some((label, end)) = p.videos.get(p.video).and_then(|v| skip_mark(&v["marks"], p.position)) else { return };
        if p.jumped.contains(&end) {
            return;
        }
        p.jumped.push(end);
        // Nobody touched anything: episodes left running alone must still stop.
        let touched = p.touched;
        self.seek_to(end);
        if let Some(p) = &mut self.player {
            p.touched = touched;
        }
        self.note(&label.replace("Skip", "Skipped"));
    }

    fn skip(&mut self) {
        let Some(p) = &self.player else { return };
        match p.videos.get(p.video).and_then(|v| skip_mark(&v["marks"], p.position)) {
            Some((_, end)) => self.seek_to(end),
            None => self.jump(QUICK[self.watch.quick]),
        }
    }

    fn step_episode(&mut self, by: i32) {
        let Some(p) = &self.player else { return };
        let Some(c) = (if by > 0 { &p.next } else { &p.previous }).as_ref().map(|c| c.id) else { return };
        let m = p.manga.id;
        self.read(m, c);
    }

    fn set_volume(&mut self, v: f64) {
        let v = v.clamp(0.0, 100.0).round();
        if !self.can_sound() {
            return;
        }
        let Some(p) = &mut self.player else { return };
        (p.volume, p.muted) = (v, false);
        if p.tv.on() { return self.sound_tv(tv::Command::Volume(v)) }
        p.mpv.set("volume", &v.to_string());
        p.mpv.set("mute", "no");
        let u = self.p();
        u.set_volume(v as f32 / 100.0);
        u.set_muted(false);
        let _ = self.db.set("volume", &v.to_string());
        let _ = self.db.set("muted", "no");
        self.note(&format!("Volume {v}%"));
    }

    fn mute(&mut self) {
        if !self.can_sound() {
            return;
        }
        let Some(p) = &mut self.player else { return };
        p.muted = !p.muted;
        let (on, v) = (p.muted, if p.muted { "yes" } else { "no" });
        if p.tv.on() { return self.sound_tv(tv::Command::Mute(on)) }
        p.mpv.set("mute", v);
        self.p().set_muted(on);
        let _ = self.db.set("muted", v);
        self.note(if on { "Sound off" } else { "Sound on" });
    }

    /// The button held on the picture: twice as fast until it is let go.
    fn press_video(&mut self, on: bool) {
        let Some(p) = &mut self.player else { return };
        let turn = p.turn;
        if on {
            if !self.watch.hold {
                return;
            }
            p.hold.start(TimerMode::SingleShot, Duration::from_millis(450), move || {
                with(move |a| {
                    let Some(p) = a.player.as_mut().filter(|p| p.turn == turn && !p.tv.on() && !p.paused && p.shown) else { return };
                    p.held = true;
                    p.mpv.set("speed", "2");
                    a.note("2×");
                })
            });
            return;
        }
        p.hold.stop();
        if std::mem::take(&mut p.held) {
            p.mpv.set("speed", &p.speed.to_string());
            self.p().set_note("".into());
            self.redraw();
        } else if !self.p().get_menu().is_empty() {
            self.open_menu("");
        } else {
            self.toggle_pause();
        }
    }

    fn note(&mut self, t: &str) {
        if !self.on_screen() {
            return;
        }
        self.p().set_note(t.into());
        if let Some(p) = &self.player {
            p.note.start(TimerMode::SingleShot, Duration::from_millis(1200), || {
                with(|a| {
                    a.p().set_note("".into());
                    a.redraw();
                })
            });
        }
        self.redraw();
    }

    // Menus

    fn open_menu(&mut self, which: &str) {
        let same = self.p().get_menu() == which;
        self.search_tv(!same && which == "tv");
        self.p().set_menu(if same { "" } else { which }.into());
        self.fill_menu();
        self.wake_bars();
    }

    fn fill_menu(&mut self) {
        let menu = self.p().get_menu().to_string();
        let (choice, target) = (self.upscaling, self.target);
        let about = if menu == "more" { target_note(target, self.screen()) } else { String::new() };
        let Some(p) = &mut self.player else { return };
        let mut rows: Vec<(PlayerRow, Pick)> = Vec::new();
        let head = |t: &str| (PlayerRow { text: t.into(), heading: true, ..Default::default() }, Pick::Nothing);
        let row = |t: &str, note: &str, on: bool, pick: Pick| (PlayerRow { text: t.into(), note: note.into(), on, heading: false }, pick);
        match menu.as_str() {
            "tv" => p.tv.rows(&mut rows),
            "server" => {
                if p.servers.iter().any(|s| !s.is_empty()) {
                    rows.push(head("Server"));
                    for (i, s) in p.servers.iter().enumerate() {
                        let name = if s.is_empty() { format!("Server {}", i + 1) } else { s.clone() };
                        rows.push(row(&name, if p.failed.contains(&i) { "Not working" } else { "" }, i == p.server, Pick::Server(i)));
                    }
                }
                rows.push(head("Video"));
                for (i, v) in p.videos.iter().enumerate() {
                    let title = text(&v["title"]);
                    rows.push(row(if title.is_empty() { "Video" } else { title }, "", i == p.video, Pick::Video(i)));
                }
            }
            "tracks" => {
                let name = |t: &Value, i: usize| {
                    let (title, lang) = (text(&t["title"]), text(&t["lang"]));
                    match (title.is_empty(), lang.is_empty()) {
                        (true, true) => format!("Track {}", i + 1),
                        (true, false) => lang.to_string(),
                        (false, _) if lang.is_empty() || lang == title => title.to_string(),
                        _ => format!("{title} · {lang}"),
                    }
                };
                let id = |t: &Value| t["id"].to_string();
                let subs: Vec<&Value> = mpv::tracks(&p.tracks, "sub").collect();
                rows.push(head("Subtitles"));
                rows.push(row("Off", if subs.is_empty() { "This video has none of its own" } else { "" }, !subs.iter().any(|t| t["selected"] == true), Pick::Track("sid", "no".into(), OFF.into())));
                for (i, t) in subs.iter().enumerate() {
                    rows.push(row(&name(t, i), "", t["selected"] == true, Pick::Track("sid", id(t), text(&t["lang"]).into())));
                }
                rows.push(head("Audio"));
                for (i, t) in mpv::tracks(&p.tracks, "audio").enumerate() {
                    rows.push(row(&name(t, i), "", t["selected"] == true, Pick::Track("aid", id(t), text(&t["lang"]).into())));
                }
            }
            "more" => {
                rows.push(head("Speed"));
                for s in SPEEDS {
                    rows.push(row(&if s == 1.0 { "Normal".into() } else { format!("{s}×") }, "", (p.speed - s).abs() < 0.01, Pick::Speed(s)));
                }
                rows.push(head("Upscaling"));
                for (i, t) in ["Automatic", "Graphics card", "Anime4K", "Off"].into_iter().enumerate() {
                    let on = i as i32 == choice;
                    let note = if p.slow { format!("{}. Your graphics card cannot keep up: pictures are lost.", p.method) } else { p.method.clone() };
                    rows.push(row(t, if on { &note } else { "" }, on, Pick::Upscaling(i as i32)));
                }
                if choice <= SHADERS {
                    rows.push(head("Upscale to"));
                    for (i, (t, _)) in TARGETS.iter().enumerate() {
                        rows.push(row(t, if i == target { &about } else { "" }, i == target, Pick::Target(i as i32)));
                    }
                }
            }
            _ => {}
        }
        let (rows, picks): (Vec<_>, Vec<_>) = rows.into_iter().unzip();
        p.picks = picks;
        self.p().set_rows(ModelRc::new(VecModel::from(rows)));
        self.redraw();
    }

    fn pick_row(&mut self, i: usize) {
        let Some(p) = &mut self.player else { return };
        match p.picks.get(i).cloned().unwrap_or(Pick::Nothing) {
            Pick::Nothing => return,
            Pick::Tv(tv) => return self.choose_tv(tv),
            Pick::Server(i) => {
                p.failed.remove(&i);
                p.server = i;
                p.tv.reset_tracks();
                self.open_menu("");
                self.ask_videos(None);
            }
            Pick::Video(i) => {
                p.tv.reset_tracks();
                p.video = i;
                self.open_menu("");
                self.play();
            }
            Pick::Track(prop, id, lang) => {
                if p.tv.on() { return self.track_tv(prop, id, lang) }
                p.mpv.set(prop, &id);
                for t in p.tracks.as_array_mut().into_iter().flatten().filter(|t| t["type"] == if prop == "sid" { "sub" } else { "audio" }) {
                    t["selected"] = json!(t["id"].to_string() == id);
                }
                let _ = self.db.set(if prop == "sid" { "subtitle-language" } else { "audio-language" }, &lang);
            }
            Pick::Speed(s) => {
                p.speed = s;
                p.mpv.set("speed", &s.to_string());
                let _ = self.db.set("speed", &s.to_string());
            }
            Pick::Upscaling(i) => self.pick_upscaling(i),
            Pick::Target(i) => self.pick_target(i),
        }
        self.fill_menu();
    }

    // Bars, and the picture of the controls

    pub fn wake_bars(&mut self) {
        if !self.on_screen() {
            return;
        }
        let Some(p) = &mut self.player else { return };
        p.bars_until = Instant::now() + Duration::from_secs(HIDE[self.watch.hide]);
        let turn = p.turn;
        if !p.watch.running() {
            // The engine's window hides ours: while the bars are up, whatever moves is drawn again.
            p.watch.start(TimerMode::Repeated, Duration::from_millis(33), move || with(move |a| a.watch_bars(turn)));
        }
        self.lift_subtitles(true);
        self.p().set_bars(true);
        self.redraw();
    }

    /// Subtitles stay above the bar below.
    fn lift_subtitles(&self, up: bool) {
        let Some(p) = self.player.as_ref().filter(|_| self.p().get_bars() != up || !up) else { return };
        let window = self.ui.window();
        let part = 112.0 * window.scale_factor() / window.size().height.max(1) as f32;
        p.mpv.set("sub-pos", &if up { (100.0 - part * 100.0).clamp(50.0, 100.0).round().to_string() } else { "100".into() });
    }

    fn watch_bars(&mut self, turn: u64) {
        let u = self.p();
        let keep = u.get_held() || !u.get_menu().is_empty() || !u.get_error().is_empty() || !u.get_video();
        let Some(p) = self.player.as_mut().filter(|p| p.turn == turn) else { return };
        // With the picture on a TV nothing covers our window: it draws itself.
        if p.tv.on() {
            return p.watch.stop();
        }
        let mut at = POINT::default();
        // SAFETY: writes the place of the mouse in `at`.
        let _ = unsafe { GetCursorPos(&mut at) };
        if at != p.cursor {
            p.cursor = at;
            self.redraw();
        } else if !keep && !p.paused && Instant::now() > p.bars_until {
            p.watch.stop();
            self.lift_subtitles(false);
            self.p().set_bars(false);
            self.redraw();
        }
    }

    /// Draws the controls over the video, soon: many changes together make one picture.
    pub fn redraw(&mut self) {
        let Some(p) = self.player.as_ref().filter(|_| self.on_screen()) else { return };
        if !p.draw.running() {
            p.draw.start(TimerMode::SingleShot, Duration::from_millis(16), || with(|a| a.draw_controls()));
        }
    }

    fn draw_controls(&mut self) {
        let u = self.p();
        let busy = u.get_busy();
        let needed = u.get_bars() || busy || !u.get_note().is_empty() || !u.get_skip_label().is_empty() || self.showing_more();
        if !u.get_video() {
            return;
        }
        let picture = if needed { self.ui.window().take_snapshot().ok() } else { None };
        let Some(p) = &mut self.player else { return };
        let Some(s) = picture else {
            for i in 0..2 {
                if std::mem::take(&mut p.drawn[i]) {
                    p.mpv.overlay_off(i);
                }
            }
            return;
        };
        // Two pieces, above and below: the bars are far apart and the middle is mostly empty.
        let (w, h) = (s.width(), s.height());
        for (i, (from, to)) in [(0, h / 2), (h / 2, h)].into_iter().enumerate() {
            match cut(s.as_bytes(), w, from, to) {
                Some((x, y, w, h, pixels)) => {
                    p.mpv.overlay(i, x, y, w, h, pixels);
                    p.drawn[i] = true;
                }
                None if std::mem::take(&mut p.drawn[i]) => p.mpv.overlay_off(i),
                None => {}
            }
        }
    }

    fn player_resized(&mut self) {
        let s = self.ui.window().size();
        let Some(p) = self.player.as_ref().filter(|_| self.on_screen()) else { return };
        p.mpv.place(s.width, s.height);
        self.redraw();
        self.tune_soon();
    }

    // Enlarging

    fn tune_soon(&mut self) {
        if let Some(p) = self.player.as_ref().filter(|_| self.on_screen()) {
            p.tune.start(TimerMode::SingleShot, Duration::from_millis(200), || with(|a| a.tune()));
        }
    }

    pub fn tune(&mut self) {
        let s = self.ui.window().size();
        let (choice, works, target) = (self.upscaling, self.card_works, self.target);
        let made = self.paths.dir("shaders");
        let (name, vendor, memory) = self.card.get_or_insert_with(mpv::card).clone();
        let dir = self.paths.video.join("shaders");
        let Some(p) = &mut self.player else { return };
        if p.tv.on() || p.decoder.is_empty() || p.size.0 < 1.0 {
            return;
        }
        let how = enlarge(choice, vendor, works, &p.decoder, p.size, target, (s.width as f64, s.height as f64));
        let to = TARGETS[target].1.map_or(String::new(), |r| {
            let k = (r.0 / p.size.0).min(r.1 / p.size.1);
            // The shaders only double.
            let k = if let Enlarge::Shaders(n) = how { 2f64.powi(n as i32) } else { k };
            format!(" to {}×{}", (p.size.0 * k).round(), (p.size.1 * k).round())
        });
        let from = format!("{}×{}", p.size.0, p.size.1);
        p.method = match &how {
            Enlarge::Plain if choice > SHADERS => String::new(),
            Enlarge::Plain => format!("Not needed: the video is already {from}"),
            Enlarge::Card(_) => format!("{} · from {from}{to}", card_label(&name, vendor)),
            Enlarge::Shaders(_) => format!("Anime4K · from {from}{to}"),
        };
        let key = format!("{how:?}");
        if key != p.tuned {
            p.tuned = key;
            // A moment to settle, then the count starts again.
            (p.slow, p.lost) = (false, (Instant::now() + SETTLE, -1.0));
            p.mpv.set("glsl-shaders", "");
            // The engine's own curve for enlarging, after these shaders, darkens the picture and leaves
            // squares in flat colours when a video is made more than twice as large.
            p.mpv.set("sigmoid-upscaling", if matches!(how, Enlarge::Shaders(_)) { "no" } else { "yes" });
            match how {
                Enlarge::Plain => p.mpv.set("vf", ""),
                Enlarge::Card(filter) => p.mpv.set("vf", &filter),
                Enlarge::Shaders(times) => {
                    p.mpv.set("vf", "");
                    // Graphics inside the processor get the light version.
                    let k = if memory >= 2048 { "M" } else { "S" };
                    let mut files: Vec<PathBuf> = ["Clamp_Highlights", &format!("Restore_CNN_{k}")].map(|f| dir.join(format!("Anime4K_{f}.glsl"))).into();
                    let double = |k: &str| dir.join(format!("Anime4K_Upscale_CNN_x2_{k}.glsl"));
                    match times {
                        0 => files.push(double(k)),
                        // The second time there is four times as much to do: the light version is enough.
                        n => files.extend([k, "S"].into_iter().take(n as usize).map(|k| always(&double(k), &made).unwrap_or_else(|_| double(k)))),
                    }
                    for f in files {
                        p.mpv.command(&["change-list", "glsl-shaders", "append", &f.to_string_lossy()]);
                    }
                }
            }
        }
        if self.p().get_menu() == "more" {
            self.fill_menu();
        }
    }

    /// Too much for this card: said once, and the choice stays with the person.
    fn lost_pictures(&mut self, count: f64) {
        // Windows slows down what is covered or behind: not the card's fault.
        let window = self.window_id().unwrap_or_default();
        let behind = unsafe { windows::Win32::UI::WindowsAndMessaging::GetForegroundWindow() }.0 as isize != window;
        let Some(p) = &mut self.player else { return };
        let (since, before) = p.lost;
        if behind {
            p.lost.1 = -1.0;
            return;
        }
        if p.slow || p.tuned == "Plain" || p.tuned.is_empty() || Instant::now() < since {
            return;
        }
        if before < 0.0 || p.paused || p.seeking || p.waiting || since.elapsed() > LOST_IN {
            p.lost = (Instant::now(), count);
        } else if count - before >= LOST {
            p.slow = true;
            self.toast("Your graphics card cannot keep up with this upscaling. Pick a lower resolution in the settings of the player.");
            self.fill_menu();
        }
    }

    pub fn pick_target(&mut self, i: i32) {
        self.target = (i.max(0) as usize).min(TARGETS.len() - 1);
        let _ = self.db.set("upscaling-to", &self.target.to_string());
        self.show_upscaling();
        self.tune();
    }

    /// The whole screen the window is on.
    fn screen(&self) -> (f64, f64) {
        use windows::Win32::Graphics::Gdi::{GetMonitorInfoW, MONITOR_DEFAULTTONEAREST, MONITORINFO, MonitorFromWindow};
        let mut i = MONITORINFO { cbSize: size_of::<MONITORINFO>() as u32, ..Default::default() };
        let window = HWND(self.window_id().unwrap_or_default() as _);
        // SAFETY: the structure says its own size.
        let ok = unsafe { GetMonitorInfoW(MonitorFromWindow(window, MONITOR_DEFAULTTONEAREST), &mut i) }.as_bool();
        if ok { ((i.rcMonitor.right - i.rcMonitor.left) as f64, (i.rcMonitor.bottom - i.rcMonitor.top) as f64) } else { (0.0, 0.0) }
    }

    pub fn pick_upscaling(&mut self, i: i32) {
        self.upscaling = i.clamp(0, 3);
        let _ = self.db.set("upscaling", &self.upscaling.to_string());
        self.show_upscaling();
        self.check_card(false);
        self.tune();
    }

    /// The settings: the choice, and whether the card does its part.
    pub fn show_upscaling(&mut self) {
        let (name, vendor, _) = self.card.get_or_insert_with(mpv::card).clone();
        let label = card_label(&name, vendor);
        let state = match (card_mode(vendor), self.card_checking, self.card_works) {
            (None, ..) => format!("{name} has no upscaling of its own for videos: Anime4K is used."),
            (_, true, _) => "Checking…".into(),
            (_, _, Some(true)) => format!("{label} is working on {name}."),
            (Some("nvidia"), _, Some(false)) => format!("{label} is not working on {name}: Anime4K is used. {GUIDE}"),
            (_, _, Some(false)) => format!("{label} makes no difference on {name}: Anime4K is used."),
            (_, _, None) => format!("Not checked yet on {name}."),
        };
        let u = self.p();
        u.set_upscaling(self.upscaling);
        u.set_target(self.target as i32);
        u.set_target_note(target_note(self.target, self.screen()).into());
        u.set_card_state(state.into());
        u.set_card_checking(self.card_checking);
        u.set_card_known(card_mode(vendor).is_some());
        u.set_card_nvidia(vendor == 0x10DE);
    }

    /// Asks the card itself, with a picture made for it. Once per start, or when the person wants.
    pub fn check_card(&mut self, again: bool) {
        let vendor = self.card.get_or_insert_with(mpv::card).1;
        let Some(mode) = card_mode(vendor) else { return };
        let wanted = again || (self.card_works.is_none() && self.upscaling < SHADERS);
        if self.card_checking || !wanted {
            return;
        }
        let Some(window) = self.window_id().and_then(|w| mpv::Hidden::new(w).ok()) else { return };
        self.card_checking = true;
        self.card_window = Some(window);
        self.show_upscaling();
        let id = self.card_window.as_ref().map_or(0, |w| w.id());
        let (file, dir) = (self.paths.video.join("libmpv-2.dll"), self.paths.dir("check"));
        std::thread::spawn(move || {
            let got = mpv::card_works(&file, &dir, id, mode);
            post(move |a| {
                a.card_checking = false;
                a.card_window = None;
                match got {
                    Ok(v) => a.card_works = Some(v),
                    Err(e) if again => a.toast(&format!("The check could not be done: {e}")),
                    Err(_) => {}
                }
                a.show_upscaling();
                a.tune();
            });
        });
    }
}

#[cfg(feature = "testkit")]
impl App {
    /// What the engine puts on screen, controls included.
    pub fn film(&self, file: &str) {
        if let Some(p) = &self.player {
            p.mpv.command(&["screenshot-to-file", file, "window"]);
        }
    }

    /// Other videos in place of the site's: one per server.
    pub fn fake_videos(&mut self, videos: Vec<Value>, start: f64) {
        if let Some(p) = &mut self.player {
            (p.videos, p.video, p.position) = (videos, 0, start);
            self.play();
        }
    }

    /// A TV on this PC, by its port, in place of the ones at home; 0 is this PC again.
    pub fn fake_tv(&mut self, port: u16) {
        self.choose_tv(tv::Link::pretend(port));
    }

    pub fn engine(&self) -> Option<impl Fn(&str) -> String + Send + use<>> {
        self.player.as_ref().map(|p| p.mpv.asker())
    }

    pub fn inside(&self) -> String {
        self.player.as_ref().map_or(String::new(), |p| format!("{} | {} | {} {:?} | at {:.1}/{:.1} | server {} of {:?} | failed {}", p.tuned, p.method, p.decoder, p.size, p.position, p.duration, p.server, p.servers, p.failed.len()))
    }
}

const GUIDE: &str = "To turn it on: NVIDIA app › System › Video › Super Resolution, then check again. It needs an RTX card.";

fn card_label(name: &str, vendor: u32) -> &'static str {
    match vendor {
        0x10DE if name.contains("RTX") => "RTX Video Super Resolution",
        0x10DE => "NVIDIA upscaling",
        _ => "Intel upscaling",
    }
}

/// A copy of a shader that works at any size of the window: Anime4K has it stop when the window is not
/// larger than the video.
fn always(shader: &Path, dir: &Path) -> std::io::Result<PathBuf> {
    let to = dir.join(shader.file_name().unwrap_or_default());
    let text: String = std::fs::read_to_string(shader)?.split_inclusive('\n').filter(|l| !l.starts_with("//!WHEN")).collect();
    if std::fs::read_to_string(&to).is_ok_and(|t| t == text) {
        return Ok(to);
    }
    std::fs::create_dir_all(dir)?;
    std::fs::write(&to, text)?;
    Ok(to)
}

/// The part to skip at this moment, if the site told where it is: what to call it and where it ends.
fn skip_mark(marks: &Value, at: f64) -> Option<(&'static str, f64)> {
    marks.as_array()?.iter().find_map(|m| {
        let label = match text(&m["kind"]).to_ascii_lowercase().as_str() {
            "opening" | "mixedop" => "Skip opening",
            "ending" => "Skip ending",
            "recap" => "Skip recap",
            _ => return None,
        };
        let (from, to) = (m["start"].as_f64()?, m["end"].as_f64()?);
        (at >= from && at < to - 1.0).then_some((label, to))
    })
}

/// The smallest piece with something in it between two heights, as the engine wants it.
fn cut(rgba: &[u8], w: u32, from: u32, to: u32) -> Option<(u32, u32, u32, u32, Vec<u8>)> {
    let row = |y: u32| &rgba[(y * w * 4) as usize..((y + 1) * w * 4) as usize];
    let (mut x0, mut x1, mut y0, mut y1) = (w, 0, to, 0);
    for y in from..to {
        let r = row(y).chunks_exact(4);
        let Some(first) = r.clone().position(|p| p[3] != 0) else { continue };
        let last = w as usize - 1 - r.rev().position(|p| p[3] != 0).unwrap_or(0);
        (x0, x1) = (x0.min(first as u32), x1.max(last as u32 + 1));
        (y0, y1) = (y0.min(y), y + 1);
    }
    if y1 == 0 {
        return None;
    }
    let mut out = Vec::with_capacity(((x1 - x0) * (y1 - y0) * 4) as usize);
    for y in y0..y1 {
        for p in row(y)[(x0 * 4) as usize..(x1 * 4) as usize].chunks_exact(4) {
            let a = p[3] as u32;
            let m = |c: u8| ((c as u32 * a + 127) / 255) as u8;
            out.extend([m(p[2]), m(p[1]), m(p[0]), p[3]]);
        }
    }
    Some((x0, y0, x1 - x0, y1 - y0, out))
}

/// Keys while watching; true when the key means something here.
fn player_key(k: &str) -> bool {
    let k = k.to_lowercase();
    let known = ["left", "right", "up", "down", " ", "k", "j", "l", "m", "f", "n", "p", "s", "home"].contains(&k.as_str());
    if known {
        with(move |a| {
            let volume = a.player.as_ref().map_or(0.0, |p| p.volume);
            match k.as_str() {
                "left" | "j" => a.jump(-JUMP[a.watch.jump]),
                "right" | "l" => a.jump(JUMP[a.watch.jump]),
                "up" => a.set_volume(volume + 5.0),
                "down" => a.set_volume(volume - 5.0),
                " " | "k" => a.toggle_pause(),
                "m" => a.mute(),
                "f" => a.toggle_fullscreen(),
                "n" => a.step_episode(1),
                "p" => a.step_episode(-1),
                "s" => a.skip(),
                _ => a.seek_to(0.0),
            }
        });
    }
    known
}

#[cfg(test)]
mod tests {
    use super::*;

    const NVIDIA: u32 = 0x10DE;

    #[test]
    fn second_review_local_replay_or_seek_cancels_next() {
        let (mut ended, mut following, mut attempt) = (true, true, 3);
        resume_here(&mut ended, &mut following, &mut attempt);
        assert_eq!((ended, following, attempt), (false, false, 4));
        resume_here(&mut ended, &mut following, &mut attempt);
        assert_eq!(attempt, 4);
    }

    #[test]
    fn review_automatic_episodes_keep_the_original_session() {
        for (previous, current) in [(Some(1), None), (None, Some(2)), (Some(1), Some(2))] {
            assert_eq!(episode_session(false, previous, current), current);
            assert_eq!(episode_session(true, previous, current), previous);
        }
    }

    #[test]
    fn when_closing_leaves_the_tv_on() {
        assert!(goes_on(true, false, false));
        for (tv, over, error) in [(false, false, false), (true, true, false), (true, false, true)] {
            assert!(!goes_on(tv, over, error));
        }
    }

    #[test]
    fn failures_of_the_connection() {
        for e in ["NETWORK offline", "UnknownHostException", "SocketTimeoutException", "timed out", "No connection", "timeout"] {
            assert!(connection_error(e));
        }
        for e in ["NO_SERVERS", "HTTP 403", "CANCELLED", "SITE_CHECK"] {
            assert!(!connection_error(e));
        }
    }

    #[test]
    fn sizes_to_reach() {
        let (hd, window) = ((1280.0, 720.0), (1920.0, 1080.0));
        let with = |choice, size, target| enlarge(choice, NVIDIA, Some(true), "d3d11va", size, target, window);
        let card = |k: &str| Enlarge::Card(format!("d3d11vpp=scale={k}:scaling-mode=nvidia"));
        assert_eq!([0, 1, 2, 3].map(|t| with(AUTO, hd, t)), [card("1.5000"), card("1.5000"), card("2.0000"), card("3.0000")]);
        // Larger than the screen, and a video that already fills it.
        assert_eq!((with(AUTO, window, 0), with(AUTO, window, 3)), (Enlarge::Plain, card("2.0000")));
        assert_eq!(with(AUTO, (3840.0, 2160.0), 3), Enlarge::Plain);
        // A wide film stops at the width.
        assert_eq!(with(AUTO, (1280.0, 534.0), 3), card("3.0000"));
        assert_eq!([0, 1, 2, 3].map(|t| with(SHADERS, hd, t)), [0, 1, 1, 2].map(Enlarge::Shaders));
        assert_eq!((with(3, hd, 3), with(AUTO, hd, 9)), (Enlarge::Plain, card("1.5000")));
        assert!(target_note(3, window).starts_with("More than your 1920×1080 screen"));
        assert!(target_note(1, (3840.0, 2160.0)).starts_with("Less than"));
        assert!(target_note(1, window).starts_with("The size of your screen"));
    }

    #[test]
    fn shaders_at_any_size() {
        let (from, to) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let f = from.path().join("a.glsl");
        std::fs::write(&f, "//!HOOK MAIN\r\n//!WHEN OUTPUT.w MAIN.w >\r\nvec4 hook() {}\n").unwrap();
        let dir = to.path().join("new");
        for _ in 0..2 {
            assert_eq!(std::fs::read_to_string(always(&f, &dir).unwrap()).unwrap(), "//!HOOK MAIN\r\nvec4 hook() {}\n");
        }
        assert!(always(&from.path().join("none.glsl"), &dir).is_err());
    }

    #[test]
    fn how_to_enlarge() {
        let (hd, screen) = ((1280.0, 720.0), (2560.0, 1440.0));
        let enlarge = |c, v, w, d: &str, s, r| super::enlarge(c, v, w, d, s, 0, r);
        let card = |m: &str| Enlarge::Card(format!("d3d11vpp=scale=2.0000:scaling-mode={m}"));
        assert_eq!(enlarge(AUTO, NVIDIA, None, "d3d11va", hd, screen), card("nvidia"));
        assert_eq!(enlarge(AUTO, 0x8086, Some(true), "d3d11va", hd, screen), card("intel"));
        assert_eq!(enlarge(AUTO, NVIDIA, Some(false), "d3d11va", hd, screen), Enlarge::Shaders(0));
        assert_eq!(enlarge(CARD, NVIDIA, Some(false), "d3d11va", hd, screen), card("nvidia"));
        assert_eq!(enlarge(CARD, 0x1002, None, "d3d11va", hd, screen), Enlarge::Shaders(0));
        assert_eq!(enlarge(AUTO, NVIDIA, Some(true), "no", hd, screen), Enlarge::Shaders(0));
        assert_eq!(enlarge(SHADERS, NVIDIA, Some(true), "d3d11va", hd, screen), Enlarge::Shaders(0));
        assert_eq!(enlarge(3, NVIDIA, Some(true), "d3d11va", hd, screen), Enlarge::Plain);
        assert_eq!(enlarge(AUTO, NVIDIA, Some(true), "d3d11va", screen, hd), Enlarge::Plain);
        assert_eq!(enlarge(AUTO, NVIDIA, Some(true), "d3d11va", (0.0, 0.0), hd), Enlarge::Plain);
    }

    #[test]
    fn times_and_starts() {
        assert_eq!((clock(65.9), clock(3725.0), clock(f64::NAN)), ("1:05".into(), "1:02:05".into(), "0:00".into()));
        let at = |page, pages| start_at(&Chapter { page, pages, read: true, ..Default::default() });
        assert_eq!((at(700, 1440), at(3, 1440), at(1430, 1440), at(700, 0)), (700, 0, 0, 700));
        // Left near the end, but not marked as watched yet.
        assert_eq!(start_at(&Chapter { page: 1430, pages: 1440, ..Default::default() }), 1430);
    }

    #[test]
    fn only_web_addresses() {
        assert!(on_the_web("https://a/b") && on_the_web("HTTP://a"));
        for u in ["file:///c:/x", "C:\\x", "\\\\host\\x", "edl://", "smb://x", "", " http://../../x", "\u{a0}http://a", "http://a\nb", "av://lavfi:x"] {
            assert!(!on_the_web(u), "{u}");
        }
    }

    #[test]
    fn parts_to_skip() {
        let m = json!([{"start": 60.0, "end": 150.0, "kind": "Opening"}, {"start": 200.0, "end": 210.0, "kind": "Other"}]);
        assert_eq!(skip_mark(&m, 70.0), Some(("Skip opening", 150.0)));
        assert_eq!((skip_mark(&m, 10.0), skip_mark(&m, 205.0), skip_mark(&Value::Null, 0.0)), (None, None, None));
    }

    #[test]
    fn cutting_the_controls() {
        let mut p = vec![0u8; 8 * 8 * 4];
        assert!(cut(&p, 8, 0, 8).is_none());
        p[(5 * 8 + 3) * 4..][..4].copy_from_slice(&[255, 0, 0, 128]);
        assert_eq!(cut(&p, 8, 4, 8), Some((3, 5, 1, 1, vec![0, 0, 128, 128])));
        assert!(cut(&p, 8, 0, 4).is_none());
    }
}
