//! How episodes are watched, as chosen in Settings › Video player: the same choices as on Android.

use crate::app::App;
use crate::db::Db;

pub const SEEN: [f64; 6] = [0.70, 0.80, 0.85, 0.90, 0.95, 1.0];
pub const HIDE: [u64; 5] = [2, 3, 4, 6, 10];
pub const JUMP: [f64; 4] = [5.0, 10.0, 15.0, 30.0];
pub const QUICK: [f64; 5] = [60.0, 75.0, 85.0, 90.0, 120.0];

#[derive(Clone, Debug, PartialEq)]
pub struct Watch {
    /// The next episode starts by itself.
    pub next: bool,
    /// Places in the lists above.
    pub seen: usize,
    pub hide: usize,
    pub jump: usize,
    pub quick: usize,
    /// The mouse held on the picture plays twice as fast.
    pub hold: bool,
    /// The button over openings, endings and recaps.
    pub button: bool,
    /// They are jumped without asking.
    pub alone: bool,
}

impl Default for Watch {
    fn default() -> Watch {
        Watch { next: true, seen: 2, hide: 1, jump: 1, quick: 2, hold: true, button: true, alone: false }
    }
}

impl Watch {
    pub fn load(db: &Db) -> Watch {
        let mut w = Watch::default();
        for k in ["next", "seen", "hide", "jump", "quick", "hold", "button", "alone"] {
            if let Some(v) = db.get(&format!("watch-{k}")).and_then(|v| v.parse().ok()) {
                w.put(k, v);
            }
        }
        w
    }

    /// Whether it was one of ours, with a value it can have.
    fn put(&mut self, k: &str, v: usize) -> bool {
        let (list, len) = match k {
            "seen" => (&mut self.seen, SEEN.len()),
            "hide" => (&mut self.hide, HIDE.len()),
            "jump" => (&mut self.jump, JUMP.len()),
            "quick" => (&mut self.quick, QUICK.len()),
            _ => {
                let on = match k {
                    "next" => &mut self.next,
                    "hold" => &mut self.hold,
                    "button" => &mut self.button,
                    "alone" => &mut self.alone,
                    _ => return false,
                };
                if v < 2 {
                    *on = v == 1;
                }
                return v < 2;
            }
        };
        if v < len {
            *list = v;
        }
        v < len
    }
}

impl App {
    pub fn show_watch(&self) {
        let (p, w) = (self.p(), &self.watch);
        p.set_auto_next(w.next);
        p.set_seen_at(w.seen as i32);
        p.set_hide_after(w.hide as i32);
        p.set_jump_by(w.jump as i32);
        p.set_quick_by(w.quick as i32);
        p.set_quick_seconds(QUICK[w.quick] as i32);
        p.set_hold_fast(w.hold);
        p.set_skip_button(w.button);
        p.set_skip_alone(w.alone);
    }

    pub fn pick_watch(&mut self, k: &str, v: i32) {
        if usize::try_from(v).is_ok_and(|v| self.watch.put(k, v)) {
            let r = self.db.set(&format!("watch-{k}"), &v.to_string());
            self.check(r);
        }
        self.show_watch();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn values_that_cannot_be_leave_the_usual_ones() {
        let mut w = Watch::default();
        for (k, v) in [("seen", 6), ("hide", 99), ("jump", 4), ("quick", 5), ("next", 2), ("nothing", 0)] {
            assert!(!w.put(k, v), "{k}");
        }
        assert_eq!(w, Watch::default());
        assert!(w.put("next", 0) && w.put("seen", 5) && w.put("jump", 3));
        assert_eq!((w.next, SEEN[w.seen], JUMP[w.jump]), (false, 1.0, 30.0));
    }
}
