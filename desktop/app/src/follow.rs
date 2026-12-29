//! The library as a place to follow series: filters and order, new chapters, and what was read.

use crate::app::{App, post, with};
use crate::db::{Feed, Manga, now};
use crate::grid::{letter, want};
use crate::host::{Cancel, ExtFile};
use crate::{Backend, FeedRow};
use serde_json::Value;
use slint::{ComponentHandle, Image, Model, ModelRc, Timer, TimerMode, VecModel};
use std::collections::HashMap;
use std::rc::Rc;
use std::time::{Duration, Instant};

/// Hours between checks: 0 is never.
const HOURS: [i64; 6] = [0, 6, 12, 24, 48, 168];
/// Fast enough, and gentle with the sites.
const TOGETHER: usize = 3;
/// A source that fails this many times in a row is left alone until the next check.
const TIRED: u32 = 3;
const ROWS: i64 = 100;
const LOOK: Duration = Duration::from_secs(300);
/// After a check where nobody answered: maybe there is no network.
const AGAIN: Duration = Duration::from_secs(3600);

#[derive(Default)]
pub struct Follow {
    pub filter: i32,
    pub sort: i32,
    pub up: bool,
    queue: Vec<Manga>,
    running: usize,
    done: usize,
    total: usize,
    before: i64,
    failed: Vec<String>,
    failing: HashMap<String, u32>,
    by_hand: bool,
    cancel: Cancel,
    tried: Option<Instant>,
    timer: Timer,
    rows: Rc<VecModel<FeedRow>>,
    covers: Vec<String>,
}

/// The library as asked: which series, in which order.
pub fn arrange(mut all: Vec<Manga>, filter: i32, sort: i32, up: bool) -> Vec<Manga> {
    all.retain(|m| match filter {
        1 => m.last_read > 0 && m.unread > 0,
        2 => m.unread > 0,
        3 => m.saved,
        4 => m.status == 2 || m.status == 4,
        _ => true,
    });
    // They come sorted by title: whatever is equal stays so, also the other way round.
    let by = |m: &Manga| match sort {
        2 => m.unread,
        3 => m.latest,
        4 => m.added,
        _ => m.last_read,
    };
    match (sort, up) {
        (1, true) => {}
        (1, false) => all.reverse(),
        (_, true) => all.sort_by_key(by),
        (_, false) => all.sort_by_key(|m| std::cmp::Reverse(by(m))),
    }
    all
}

pub fn ago(ms: i64) -> String {
    let minutes = (now() - ms).max(0) / 60_000;
    let some = |n: i64, what: &str| format!("{n} {what}{} ago", if n == 1 { "" } else { "s" });
    match minutes {
        0 => "just now".into(),
        1..60 => some(minutes, "minute"),
        60..1440 => some(minutes / 60, "hour"),
        1440..43_200 => some(minutes / 1440, "day"),
        43_200..525_600 => some(minutes / 43_200, "month"),
        _ => some(minutes / 525_600, "year"),
    }
}

fn number(a: &App, k: &str, usual: i32, most: i32) -> i32 {
    a.db.get(k).and_then(|v| v.parse().ok()).filter(|v| (0..=most).contains(v)).unwrap_or(usual)
}

impl App {
    fn f(&self) -> Backend<'_> {
        self.ui.global::<Backend>()
    }

    pub fn begin_follow(&mut self) {
        self.follow.sort = number(self, "library-sort", 0, 4);
        self.follow.up = number(self, "library-up", 0, 1) == 1;
        let b = self.f();
        b.set_library_sort(self.follow.sort);
        b.set_library_up(self.follow.up);
        b.set_feed(ModelRc::from(self.follow.rows.clone()));
        b.set_check_every(number(self, "check-every", 3, 5));
        b.set_check_both(number(self, "check-both", 0, 1) == 1);
        b.set_check_completed(number(self, "check-completed", 0, 1) == 1);

        b.on_library_pick_filter(|i| {
            with(move |a| {
                a.follow.filter = i;
                a.f().set_library_filter(i);
                a.show_library();
            })
        });
        b.on_library_pick_sort(|i| {
            with(move |a| {
                // The one already chosen: the other way round. Names start from A, the rest from the newest.
                a.follow.up = if a.follow.sort == i { !a.follow.up } else { i == 1 };
                a.follow.sort = i;
                let _ = a.db.set("library-sort", &i.to_string());
                let _ = a.db.set("library-up", if a.follow.up { "1" } else { "0" });
                a.f().set_library_sort(i);
                a.f().set_library_up(a.follow.up);
                a.show_library();
            })
        });
        b.on_library_open_page(|i| with(move |a| a.open_library_page(i)));
        b.on_check_library(|| with(|a| a.check_library(true)));
        b.on_stop_check(|| with(|a| a.stop_check()));
        b.on_forget(|m, reset| {
            with(move |a| {
                let r = a.db.forget(m as i64, reset);
                if a.check(r).is_some() {
                    a.toast(if reset { "Removed from history and progress reset." } else { "Removed from history. Progress kept." });
                }
                a.load_library();
            })
        });
        b.on_pick_check(|k, v| {
            with(move |a| {
                let _ = a.db.set(&format!("check-{k}"), &v.to_string());
                a.f().set_check_every(number(a, "check-every", 3, 5));
                a.f().set_check_both(number(a, "check-both", 0, 1) == 1);
                a.f().set_check_completed(number(a, "check-completed", 0, 1) == 1);
                a.plan_checks();
            })
        });
        self.plan_checks();
    }

    pub fn end_follow(&mut self) {
        self.stop_check();
        self.follow.timer.stop();
    }

    /// Looks at the clock now and then, only while automatic checks are on.
    fn plan_checks(&mut self) {
        if number(self, "check-every", 3, 5) == 0 {
            return self.follow.timer.stop();
        }
        self.follow.timer.start(TimerMode::Repeated, LOOK, || with(|a| a.check_if_due()));
    }

    fn check_if_due(&mut self) {
        let every = HOURS[number(self, "check-every", 3, 5) as usize] * 3_600_000;
        let last = self.db.get("checked").and_then(|v| v.parse::<i64>().ok()).unwrap_or(0);
        // A clock set back must not stop the checks for good.
        let due = every > 0 && !(last..last + every).contains(&now());
        if due && self.follow.tried.is_none_or(|t| t.elapsed() >= AGAIN) && self.reader.is_none() && self.player.is_none() && !self.ui.global::<crate::BackupUi>().get_busy() {
            self.check_library(false);
        }
    }

    pub fn check_library(&mut self, by_hand: bool) {
        if self.follow.total > 0 {
            return;
        }
        let both = !by_hand && number(self, "check-both", 0, 1) == 1;
        let completed = number(self, "check-completed", 0, 1) == 1;
        let mut queue: Vec<Manga> =
            self.library.iter().filter(|m| (both || m.anime == self.anime) && (completed || m.status != 2)).cloned().collect();
        // Those with no extension could only fail, every time.
        queue.retain(|m| self.asks(&m.source).is_some());
        self.follow.tried = Some(Instant::now());
        if queue.is_empty() {
            if by_hand {
                self.toast("There is nothing to check: no series here has its extension installed.");
            }
            return;
        }
        // Taken from the end: the ones read last come first.
        queue.sort_by_key(|m| m.last_read);
        let f = &mut self.follow;
        (f.total, f.done, f.running, f.before, f.by_hand) = (queue.len(), 0, 0, now(), by_hand);
        (f.queue, f.cancel) = (queue, Cancel::default());
        f.failed.clear();
        f.failing.clear();
        self.go_on_checking();
    }

    pub fn asks(&self, source: &str) -> Option<ExtFile> {
        self.ext_of(source).or_else(crate::downloads::pretend)
    }

    pub fn stop_check(&mut self) {
        self.follow.cancel.cancel();
        self.follow.queue.clear();
        if self.follow.total > 0 && self.follow.running == 0 {
            self.checked();
        }
    }

    fn go_on_checking(&mut self) {
        while self.follow.running < TOGETHER {
            let Some(m) = self.follow.queue.pop() else { break };
            let tired = self.follow.failing.get(&m.source).is_some_and(|n| *n >= TIRED);
            let Some(ext) = self.asks(&m.source).filter(|_| !tired) else {
                self.follow.failed.push(m.title);
                self.follow.done += 1;
                continue;
            };
            self.follow.running += 1;
            let (host, cancel) = (self.host.clone(), self.follow.cancel.clone());
            self.net.run(move || {
                let memo: Value = serde_json::from_str(&m.memo).unwrap_or(serde_json::json!({}));
                let asked = serde_json::json!({ "url": m.url, "title": m.title, "thumbnail": m.cover, "memo": memo });
                #[cfg(feature = "testkit")]
                if let Some(got) = crate::testkit::pretend("manga", &asked, None) {
                    return post(move |a| a.got_check(m, got));
                }
                let got = host.ask(&ext, &m.source, "manga", asked, &cancel);
                post(move |a| a.got_check(m, got));
            });
        }
        if self.follow.running == 0 && self.follow.queue.is_empty() {
            return self.checked();
        }
        self.show_check();
    }

    fn got_check(&mut self, m: Manga, got: Result<Value, String>) {
        self.follow.running -= 1;
        self.follow.done += 1;
        let stopped = self.follow.cancel.is_cancelled();
        // Trouble with our own library is not the fault of the source.
        let answered = got.is_ok();
        match got.and_then(|v| self.store_series(m.id, &v)) {
            Ok(()) => {
                self.follow.failing.remove(&m.source);
                if self.series_id() == Some(m.id) {
                    self.show_series();
                }
            }
            Err(_) if stopped => {}
            Err(_) => {
                *self.follow.failing.entry(m.source).or_default() += u32::from(!answered);
                self.follow.failed.push(m.title);
            }
        }
        self.go_on_checking();
    }

    fn checked(&mut self) {
        let f = &mut self.follow;
        let answered = f.failed.len() < f.total;
        let (total, by_hand, stopped) = (std::mem::take(&mut f.total), f.by_hand, f.cancel.is_cancelled());
        if total > 0 && answered && !stopped {
            let _ = self.db.set("checked", &now().to_string());
        }
        let found = self.db.found_since(self.follow.before).unwrap_or(0);
        if found > 0 && !by_hand {
            self.toast(&format!("{found} new in your library"));
        }
        self.load_library();
        self.show_check();
    }

    fn show_check(&self) {
        let (f, b) = (&self.follow, self.f());
        b.set_checking(f.total > 0);
        b.set_check_part(if f.total > 0 { f.done as f32 / f.total as f32 } else { 0.0 });
        let last = self.db.get("checked").and_then(|v| v.parse::<i64>().ok()).unwrap_or(0);
        let text = if f.total > 0 {
            format!("Checking {} of {}…", (f.done + 1).min(f.total), f.total)
        } else if last > 0 {
            format!("Checked {}", ago(last))
        } else {
            "Not checked yet".into()
        };
        b.set_check_text(text.into());
        let shown: Vec<&str> = f.failed.iter().take(5).map(String::as_str).collect();
        let more = f.failed.len() - shown.len();
        let failed = if f.total > 0 || shown.is_empty() {
            String::new()
        } else {
            format!("Could not check: {}{}", shown.join(", "), if more > 0 { format!(" and {more} more") } else { String::new() })
        };
        b.set_check_failed(failed.into());
    }

    pub fn open_library_page(&mut self, page: i32) {
        self.f().set_library_page(page);
        self.show_feed();
        self.show_check();
    }

    /// The rows of the page open over the library, and how many new chapters nobody looked at.
    pub fn show_feed(&mut self) {
        // On screen: nothing there is news any more.
        if self.f().get_library_page() == 1 {
            let _ = self.db.set("updates-seen", &now().to_string());
        }
        let b = self.f();
        let seen = self.db.get("updates-seen").and_then(|v| v.parse::<i64>().ok()).unwrap_or(0);
        b.set_updates_new(self.db.news(self.anime, seen).unwrap_or(0) as i32);
        let page = b.get_library_page();
        let list = match page {
            1 => self.db.updates(self.anime, ROWS),
            2 => self.db.history(self.anime, ROWS),
            _ => {
                self.follow.covers.clear();
                return self.follow.rows.set_vec(Vec::new());
            }
        }
        .unwrap_or_default();
        self.follow.covers = list.iter().map(|f| f.manga.cover.clone()).collect();
        let covers = self.covers.clone();
        let rows: Vec<FeedRow> = list
            .into_iter()
            .map(|Feed { manga: m, chapter: c, at }| {
                let cover = covers.borrow().get(&m.cover).map(|c| c.small);
                if cover.is_none() {
                    want(&m.source, &m.cover);
                }
                let released = crate::app::day(c.date);
                let line = if page == 2 && !c.read && c.page > 0 && c.pages > 0 && !m.anime { format!("{} · page {} of {}", c.name, c.page + 1, c.pages) } else { c.name };
                FeedRow {
                    id: m.id as i32,
                    chapter: c.id as i32,
                    letter: letter(&m.title).into(),
                    title: m.title.into(),
                    line: line.into(),
                    note: match (page, released.is_empty()) {
                        (2, _) => format!("{} {}", if m.anime { "Watched" } else { "Read" }, ago(at)),
                        (_, true) => format!("Found {}", ago(at)),
                        _ => format!("Released {released} · found {}", ago(at)),
                    }
                    .into(),
                    fresh: page == 1 && !c.read,
                    ready: cover.is_some(),
                    cover: cover.unwrap_or_default(),
                }
            })
            .collect();
        // In place when nothing moved, so the list does not either.
        let same = self.follow.rows.row_count() == rows.len() && self.follow.rows.iter().zip(&rows).all(|(a, b)| a.chapter == b.chapter);
        if !same {
            return self.follow.rows.set_vec(rows);
        }
        for (i, r) in rows.into_iter().enumerate() {
            if self.follow.rows.row_data(i).as_ref() != Some(&r) {
                self.follow.rows.set_row_data(i, r);
            }
        }
    }

    pub fn feed_cover(&self, url: &str, cover: &Image) {
        for i in self.follow.covers.iter().enumerate().filter(|(_, c)| *c == url).map(|(i, _)| i) {
            if let Some(mut r) = self.follow.rows.row_data(i) {
                (r.cover, r.ready) = (cover.clone(), true);
                self.follow.rows.set_row_data(i, r);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filters_and_order() {
        let m = |title: &str, unread, last_read, added, latest, status, saved| Manga { title: title.into(), unread, last_read, added, latest, status, saved, ..Default::default() };
        let all = vec![m("A", 0, 5, 3, 10, 2, true), m("B", 7, 0, 2, 30, 1, false), m("C", 2, 9, 1, 0, 1, false), m("D", 0, 0, 4, 10, 4, false)];
        let names = |filter, sort, up| arrange(all.clone(), filter, sort, up).into_iter().map(|m| m.title).collect::<String>();
        assert_eq!([names(0, 1, true), names(0, 1, false)], ["ABCD", "DCBA"]);
        assert_eq!([names(0, 0, false), names(0, 0, true)], ["CABD", "BDAC"]);
        assert_eq!([names(0, 2, false), names(0, 3, false), names(0, 4, false)], ["BCAD", "BADC", "DABC"]);
        assert_eq!([names(1, 1, true), names(2, 1, true), names(3, 1, true), names(4, 1, true)], ["C", "BC", "A", "AD"]);
        assert!(arrange(Vec::new(), 1, 3, false).is_empty());
    }

    #[test]
    fn how_long_ago() {
        let at = |m: i64| ago(now() - m * 60_000 - 1000);
        assert_eq!([at(0), at(1), at(59), at(60), at(1440 * 3), at(43_200), at(1_100_000)], ["just now", "1 minute ago", "59 minutes ago", "1 hour ago", "3 days ago", "1 month ago", "2 years ago"]);
        assert_eq!(ago(now() + 9_999_999), "just now");
    }
}
