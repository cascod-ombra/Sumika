//! Where the pages of a chapter go on screen. Pure arithmetic in logical pixels, no window needed.

/// Shape of a page whose size is not known yet.
const GUESS: f32 = 1.45;
/// Width of the long strip at 100%: wider lines are tiring to read on a monitor.
const STRIP: f32 = 800.0;
const END: f32 = 260.0;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Mode {
    RightToLeft,
    LeftToRight,
    Strip,
}

impl Mode {
    /// Stored with the numbers of the Android app (2, one page above the other, is not here yet).
    pub fn from_stored(n: i64) -> Mode {
        match n {
            0 => Mode::RightToLeft,
            1 => Mode::LeftToRight,
            _ => Mode::Strip,
        }
    }
    pub fn stored(self) -> i64 {
        match self {
            Mode::RightToLeft => 0,
            Mode::LeftToRight => 1,
            Mode::Strip => 3,
        }
    }
    pub fn index(self) -> i32 {
        self as i32
    }
}

#[derive(Clone, Copy, PartialEq, Debug, Default)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

/// Position of every page plus, last, the card that ends the chapter.
#[derive(Clone, Debug, Default)]
pub struct Layout {
    pub rects: Vec<Rect>,
    pub width: f32,
    pub height: f32,
}

/// `sizes` has the pixels of each page, when known. `view` is the window, `scale` its pixel density.
pub fn strip(sizes: &[Option<(u32, u32)>], view: (f32, f32), zoom: f32, scale: f32) -> Layout {
    // Whole physical pixels everywhere, or thin lines would show between the pieces of a page.
    let snap = |v: f32| (v * scale).round() / scale;
    let w = snap((STRIP * zoom).min(view.0.max(100.0) * zoom.max(1.0)));
    let x = snap(((view.0 - w) / 2.0).max(0.0));
    let mut y = 0.0;
    let mut rects = Vec::with_capacity(sizes.len() + 1);
    for s in sizes {
        let shape = s.map_or(GUESS, |(pw, ph)| ph as f32 / pw as f32);
        let h = snap((w * shape).max(1.0));
        rects.push(Rect { x, y, w, h });
        y = snap(y + h);
    }
    rects.push(Rect { x: 0.0, y, w: view.0, h: END });
    Layout { rects, width: w.max(view.0), height: y + END }
}

/// One page at a time, as large as it fits.
pub fn single(size: Option<(u32, u32)>, view: (f32, f32), zoom: f32, scale: f32) -> Layout {
    let snap = |v: f32| (v * scale).round() / scale;
    let (pw, ph) = size.map_or((1.0, GUESS), |(w, h)| (w as f32, h as f32));
    let k = (view.0 / pw).min(view.1 / ph) * zoom;
    let (w, h) = (snap((pw * k).max(1.0)), snap((ph * k).max(1.0)));
    let r = Rect { x: snap(((view.0 - w) / 2.0).max(0.0)), y: snap(((view.1 - h) / 2.0).max(0.0)), w, h };
    Layout { rects: vec![r], width: w.max(view.0), height: h.max(view.1) }
}

impl Layout {
    pub fn max_scroll(&self, view: (f32, f32)) -> (f32, f32) {
        ((self.width - view.0).max(0.0), (self.height - view.1).max(0.0))
    }

    /// Pages (not the end card) that touch the band from `top` to `bottom`.
    pub fn between(&self, top: f32, bottom: f32) -> std::ops::Range<usize> {
        let pages = &self.rects[..self.rects.len().saturating_sub(1)];
        let first = pages.partition_point(|r| r.y + r.h <= top);
        let last = pages.partition_point(|r| r.y < bottom);
        first..last.max(first)
    }

    /// Scroll that opens a page: its top, or for a short one the place where `current` finds it.
    pub fn scroll_to(&self, page: usize, view_h: f32) -> f32 {
        let r = self.rects[page];
        (r.y - (view_h * 0.4 - r.h / 2.0).max(0.0)).max(0.0)
    }

    /// The page being read in a strip: the one at 40% of the window, and the last one once its end
    /// can be seen.
    pub fn current(&self, scroll: f32, view_h: f32) -> (usize, bool) {
        let pages = self.rects.len().saturating_sub(1);
        if pages == 0 {
            return (0, false);
        }
        let end = self.rects[pages].y;
        if scroll + view_h >= end - 2.0 {
            return (pages - 1, true);
        }
        let at = scroll + view_h * 0.4;
        (self.rects[..pages].partition_point(|r| r.y + r.h <= at).min(pages - 1), false)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const V: (f32, f32) = (1200.0, 800.0);

    #[test]
    fn strip_pages_touch_each_other_on_whole_pixels() {
        for scale in [1.0, 1.25, 1.5, 1.75] {
            let l = strip(&[Some((784, 1145)), None, Some((800, 12001))], V, 1.0, scale);
            for p in l.rects.windows(2) {
                assert!((p[0].y + p[0].h - p[1].y).abs() < 0.01, "gap at scale {scale}");
                let px = p[1].y * scale;
                assert!((px - px.round()).abs() < 0.02, "half a pixel at scale {scale}");
            }
            assert_eq!(l.rects.len(), 4);
        }
    }

    #[test]
    fn a_narrow_window_never_cuts_the_strip_at_100() {
        let l = strip(&[Some((800, 1200))], (500.0, 400.0), 1.0, 1.0);
        assert_eq!(l.rects[0].w, 500.0);
        assert_eq!(l.max_scroll((500.0, 400.0)).0, 0.0);
        assert!(strip(&[Some((800, 1200))], (500.0, 400.0), 2.0, 1.0).max_scroll((500.0, 400.0)).0 > 0.0);
    }

    #[test]
    fn finds_the_pages_on_screen() {
        let l = strip(&[Some((800, 1000)); 5], V, 1.0, 1.0);
        assert_eq!(l.between(0.0, 800.0), 0..1);
        assert_eq!(l.between(999.0, 1001.0), 0..2);
        assert_eq!(l.between(1000.0, 2000.0), 1..2);
        assert_eq!(l.current(0.0, 800.0), (0, false));
        assert_eq!(l.current(900.0, 800.0), (1, false));
        assert_eq!(l.current(4200.0, 800.0), (4, true));
    }

    #[test]
    fn opening_a_page_again_never_moves_forward() {
        for h in [100, 300, 700, 3000] {
            let l = strip(&[Some((800, h)); 30], V, 1.0, 1.0);
            for p in 8..20 {
                assert_eq!(l.current(l.scroll_to(p, 800.0), 800.0).0, p, "pages {h} tall");
            }
        }
    }

    #[test]
    fn empty_chapters_and_tiny_windows_do_not_break() {
        let l = strip(&[], (0.0, 0.0), 1.0, 1.0);
        assert_eq!(l.between(0.0, 100.0), 0..0);
        assert_eq!(l.current(0.0, 0.0), (0, false));
        assert!(single(Some((1, 60000)), (1.0, 1.0), 1.0, 1.0).rects[0].h >= 1.0);
    }

    #[test]
    fn single_page_fits_and_zooms() {
        let l = single(Some((1000, 2000)), V, 1.0, 1.0);
        assert_eq!((l.rects[0].w, l.rects[0].h, l.rects[0].x), (400.0, 800.0, 400.0));
        assert_eq!(l.max_scroll(V), (0.0, 0.0));
        assert_eq!(single(Some((1000, 2000)), V, 2.0, 1.0).max_scroll(V), (0.0, 800.0));
    }
}
