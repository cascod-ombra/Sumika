//! The picture behind the Glass theme: a cover, blurred until only its colours are left and never too light for the
//! words written on it, and the colour of what is lit. One picture as large as the window, made again only when the
//! cover or the size changes; nothing at all with the other themes.

use crate::app::{App, post, with};
use crate::{Theme, pictures};
use slint::{ComponentHandle, Image, Rgb8Pixel, SharedPixelBuffer, Timer, TimerMode};
use std::path::{Path, PathBuf};
use std::time::{Duration, SystemTime};

/// It is worked on this small.
const W: usize = 96;
const H: usize = 52;
/// The most light it may have: white words on a pane over it stay above 4.5:1.
const LIGHT: f32 = 0.064;
/// Covers with less colour than this are passed over.
const VIVID: f32 = 0.07;
/// Larger windows get it enlarged: nobody can tell, and it is much less memory.
const LARGEST: (u32, u32) = (2560, 1600);
const GLOW: [f32; 3] = [0.725, 0.753, 1.0];

type Rgb = [f32; 3];

#[derive(Default)]
pub struct Glass {
    /// Covers it may come from, the best first.
    pub covers: Vec<String>,
    made_of: Option<(Vec<(PathBuf, Option<SystemTime>)>, (u32, u32))>,
    timer: Timer,
}

struct Made {
    picture: SharedPixelBuffer<Rgb8Pixel>,
    glow: slint::Color,
}

fn linear(c: f32) -> f32 {
    if c <= 0.04045 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) }
}

fn shown(c: f32) -> f32 {
    if c <= 0.0031308 { c * 12.92 } else { 1.055 * c.powf(1.0 / 2.4) - 0.055 }
}

fn light(c: Rgb) -> f32 {
    0.2126 * linear(c[0]) + 0.7152 * linear(c[1]) + 0.0722 * linear(c[2])
}

fn spread(c: &Rgb) -> f32 {
    c[0].max(c[1]).max(c[2]) - c[0].min(c[1]).min(c[2])
}

fn colours(p: &pictures::Pixels) -> Vec<Rgb> {
    p.as_slice().iter().map(|c| [c.r, c.g, c.b].map(|v| v as f32 / 255.0)).collect()
}

/// The part of a cover that fills the window, and the whole of it, both tiny.
fn read(path: &Path) -> Result<(Vec<Rgb>, Vec<Rgb>), String> {
    pictures::with_page(path, |src| {
        let (sw, sh) = (src.width() as f64, src.height() as f64);
        let k = (sw / W as f64).min(sh / H as f64);
        let (cw, ch) = (W as f64 * k, H as f64 * k);
        let part = pictures::resize(src, ((sw - cw) / 2.0, (sh - ch) * 0.3, cw, ch), (W as u32, H as u32))?;
        let whole = pictures::resize(src, (0.0, 0.0, sw, sh), (40, 60))?;
        Ok((colours(&part), colours(&whole)))
    })
}

fn blur(from: &[Rgb], sigma: f32) -> Vec<Rgb> {
    let reach = (sigma * 2.5).ceil() as isize;
    let weights: Vec<f32> = (-reach..=reach).map(|i| (-((i * i) as f32) / (2.0 * sigma * sigma)).exp()).collect();
    let all: f32 = weights.iter().sum();
    let pass = |from: &[Rgb], across: bool| -> Vec<Rgb> {
        (0..W * H)
            .map(|n| {
                let (x, y) = ((n % W) as isize, (n / W) as isize);
                let mut sum = [0.0; 3];
                for (w, i) in weights.iter().zip(-reach..=reach) {
                    let (x, y) = if across { ((x + i).clamp(0, W as isize - 1), y) } else { (x, (y + i).clamp(0, H as isize - 1)) };
                    let c = from[y as usize * W + x as usize];
                    (0..3).for_each(|k| sum[k] += c[k] * w / all);
                }
                sum
            })
            .collect()
    };
    pass(&pass(from, true), false)
}

/// Richer in colour, and darker as a whole until its lightest part is within the limit: light and shade stay.
fn soften(cover: &[Rgb]) -> Vec<Rgb> {
    let mut p = blur(cover, 10.0);
    for c in &mut p {
        let grey = (c[0] + c[1] + c[2]) / 3.0;
        *c = c.map(|v| (grey + (v - grey) * 1.5).clamp(0.0, 1.0));
    }
    let mut lights: Vec<f32> = p.iter().map(|c| light(*c)).collect();
    lights.sort_by(f32::total_cmp);
    let whole = (LIGHT / lights[lights.len() * 97 / 100].max(1e-6)).min(1.0);
    for (n, c) in p.iter_mut().enumerate() {
        let one = (LIGHT / (light(*c) * whole).max(1e-6)).min(1.0);
        // It fades towards the foot, where the rows of covers are.
        let down = (n / W) as f32 / (H - 1) as f32;
        let fade = if down < 0.42 { 1.0 - 0.2 * down / 0.42 } else { 0.8 - 0.46 * (down - 0.42) / 0.58 };
        *c = c.map(|v| shown(linear(v) * whole * one * fade));
    }
    p
}

/// For each pixel, the four nearest of the tiny picture and their weights (a cubic B-spline: no edges at all).
fn taps(from: usize, to: usize) -> Vec<([usize; 4], [f32; 4])> {
    (0..to)
        .map(|n| {
            let at = (n as f32 + 0.5) * from as f32 / to as f32 - 0.5;
            let (i, t) = (at.floor(), at - at.floor());
            let place = |k: f32| (i + k).clamp(0.0, from as f32 - 1.0) as usize;
            let u = 1.0 - t;
            ([place(-1.0), place(0.0), place(1.0), place(2.0)], [u * u * u, 3.0 * t * t * t - 6.0 * t * t + 4.0, 3.0 * u * u * u - 6.0 * u * u + 4.0, t * t * t].map(|w| w / 6.0))
        })
        .collect()
}

fn enlarge(p: &[Rgb], (w, h): (u32, u32)) -> SharedPixelBuffer<Rgb8Pixel> {
    let mut out = SharedPixelBuffer::<Rgb8Pixel>::new(w, h);
    let across = taps(W, w as usize);
    let mut noise = 0x9e37_79b9u32;
    for ((ys, yw), row) in taps(H, h as usize).iter().zip(out.make_mut_slice().chunks_mut(w as usize)) {
        let line: Vec<Rgb> = (0..W).map(|x| [0, 1, 2].map(|k| (0..4).map(|i| p[ys[i] * W + x][k] * yw[i]).sum())).collect();
        for ((xs, xw), px) in across.iter().zip(row) {
            // A grain nobody sees, or the shades would show as steps.
            noise ^= noise << 13;
            noise ^= noise >> 17;
            noise ^= noise << 5;
            let grain = (noise >> 8) as f32 / (1 << 24) as f32;
            let [r, g, b] = [0, 1, 2].map(|k| ((0..4).map(|i| line[xs[i]][k] * xw[i]).sum::<f32>() * 255.0 + grain) as u8);
            *px = Rgb8Pixel { r, g, b };
        }
    }
    out
}

fn of_hue(turn: f32, much: f32) -> Rgb {
    [5.0, 3.0, 1.0].map(|n| {
        let k = (n + turn * 6.0) % 6.0;
        1.0 - much * k.min(4.0 - k).clamp(0.0, 1.0)
    })
}

/// The hue that takes most room in a cover, as a light tint black words can be read on.
fn glow(whole: &[Rgb]) -> Rgb {
    let mut room = [0f32; 24];
    for c in whole {
        let (much, high) = (spread(c), c[0].max(c[1]).max(c[2]));
        if much > 0.05 {
            let turn = if high == c[0] { (c[1] - c[2]) / much } else if high == c[1] { 2.0 + (c[2] - c[0]) / much } else { 4.0 + (c[0] - c[1]) / much };
            // A few bright spots do not win over the rest.
            room[((turn / 6.0).rem_euclid(1.0) * 24.0) as usize % 24] += much.min(0.14);
        }
    }
    let Some(best) = (0..24).max_by(|a, b| room[*a].total_cmp(&room[*b])).filter(|i| room[*i] > 0.0) else { return GLOW };
    let turn = (best as f32 + 0.5) / 24.0;
    (0..12).map(|i| of_hue(turn, 0.42 - 0.03 * i as f32)).find(|c| light(*c) > 0.5).unwrap_or(GLOW)
}

/// From the first cover with some colour; from none, a quiet one of ours.
fn make(files: &[PathBuf], to: (u32, u32)) -> Made {
    let found = files.iter().filter_map(|f| read(f).ok()).find(|(_, whole)| whole.iter().map(spread).sum::<f32>() / whole.len() as f32 > VIVID);
    let (part, tint) = match found {
        Some((part, whole)) => (part, glow(&whole)),
        None => {
            let mix = |n: usize| ((n % W) as f32 / W as f32 + (n / W) as f32 / H as f32) / 2.0;
            ((0..W * H).map(|n| [0.23 + 0.25 * mix(n), 0.25, 0.56 - 0.09 * mix(n)]).collect(), GLOW)
        }
    };
    let [r, g, b] = tint.map(|v| (v * 255.0).round() as u8);
    Made { picture: enlarge(&soften(&part), to), glow: slint::Color::from_rgb_u8(r, g, b) }
}

impl App {
    /// The window has another size: the picture follows when it stops changing.
    pub fn glass_sized(&mut self) {
        if self.ui.global::<Theme>().get_glass() {
            self.glass.timer.start(TimerMode::SingleShot, Duration::from_millis(200), || with(|a| a.show_glass()));
        }
    }

    pub fn show_glass(&mut self) {
        let theme = self.ui.global::<Theme>();
        if !theme.get_glass() {
            if self.glass.made_of.take().is_some() {
                theme.set_has_backdrop(false);
                theme.set_backdrop(Image::default());
            }
            return;
        }
        let size = self.ui.window().size();
        if size.width == 0 || size.height == 0 {
            return;
        }
        let k = (LARGEST.0 as f32 / size.width as f32).min(LARGEST.1 as f32 / size.height as f32).min(1.0);
        let to = (((size.width as f32 * k) as u32).max(1), ((size.height as f32 * k) as u32).max(1));
        let files: Vec<PathBuf> = self.series_cover().into_iter().chain(self.glass.covers.iter().cloned()).map(|u| self.paths.cover(&u)).filter(|f| f.is_file()).collect();
        // With its date: a broken cover may be fetched again in the same place.
        let dated = files.iter().map(|f| (f.clone(), f.metadata().and_then(|m| m.modified()).ok())).collect();
        let what = Some((dated, to));
        if self.glass.made_of == what {
            return;
        }
        self.glass.made_of = what.clone();
        self.cpu.run(move || {
            let made = make(&files, to);
            post(move |a| {
                // Another one may have been asked for since, or another theme.
                if a.glass.made_of == what {
                    let theme = a.ui.global::<Theme>();
                    theme.set_backdrop(Image::from_rgb8(made.picture));
                    theme.set_glow(made.glow);
                    theme.set_has_backdrop(true);
                }
            });
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn over(under: Rgb, veil: f32) -> Rgb {
        under.map(|v| v * (1.0 - veil) + veil)
    }

    fn contrast(a: Rgb, b: Rgb) -> f32 {
        let (a, b) = (light(a), light(b));
        (a.max(b) + 0.05) / (a.min(b) + 0.05)
    }

    #[test]
    fn words_can_be_read_on_any_cover() {
        let plain = |c: Rgb| vec![c; W * H];
        let half = (0..W * H).map(|n| if n % W < 48 { [1.0; 3] } else { [0.0; 3] }).collect();
        let covers = [plain([1.0; 3]), plain([1.0, 1.0, 0.0]), plain([0.0, 1.0, 1.0]), plain([1.0, 0.6, 0.7]), plain([0.0; 3]), half];
        for (i, cover) in covers.iter().enumerate() {
            let made = enlarge(&soften(cover), (300, 170));
            for c in made.as_slice().iter().map(|c| [c.r, c.g, c.b].map(|v| v as f32 / 255.0)) {
                // The clearest edge of a pane, with the quiet words (white at 85%), and what is chosen in it with white ones.
                let pane = over(c, 0x22 as f32 / 255.0);
                assert!(contrast(over(pane, 0.85), pane) >= 4.5, "cover {i}: {:.2}", contrast(over(pane, 0.85), pane));
                let lit = over(over(c, 0x18 as f32 / 255.0), 0x2b as f32 / 255.0);
                assert!(contrast([1.0; 3], lit) >= 4.5, "cover {i}, lit: {:.2}", contrast([1.0; 3], lit));
            }
        }
    }

    #[test]
    fn the_glow_is_the_hue_with_most_room() {
        // Dull violet nearly everywhere, and a few acid flowers.
        let cover: Vec<Rgb> = (0..2400).map(|i| if i % 12 == 0 { [0.8, 1.0, 0.1] } else { [0.30, 0.26, 0.42] }).collect();
        let c = glow(&cover);
        assert!(c[2] > c[1] && c[2] > c[0], "{c:?}");
        for hue in 0..24 {
            let c = glow(&vec![of_hue(hue as f32 / 24.0, 0.8); 100]);
            assert!(contrast(c, [0.09, 0.08, 0.06]) > 7.0, "{hue}: {c:?}");
        }
        assert_eq!(glow(&[[0.5; 3]; 10]), GLOW);
        assert_eq!((of_hue(0.0, 1.0), of_hue(1.0 / 3.0, 1.0), of_hue(2.0 / 3.0, 1.0)), ([1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]));
    }

    #[test]
    fn grey_missing_and_broken_covers_are_passed_over() {
        let dir = tempfile::tempdir().unwrap();
        let save = |name: &str, c: [u8; 4]| {
            let p = dir.path().join(name);
            image::RgbaImage::from_pixel(20, 30, image::Rgba(c)).save_with_format(&p, image::ImageFormat::Png).unwrap();
            p
        };
        let (grey, red, blue) = (save("grey", [150, 150, 150, 255]), save("red", [220, 30, 30, 255]), save("blue", [30, 30, 220, 255]));
        let broken = dir.path().join("broken");
        std::fs::write(&broken, b"<html>").unwrap();
        let made = make(&[grey.clone(), dir.path().join("none"), broken, red, blue], (64, 36));
        assert_eq!((made.picture.width(), made.picture.height()), (64, 36));
        assert!(made.glow.red() > made.glow.blue());
        let ours = make(&[grey], (1, 1)).glow;
        assert_eq!(ours, make(&[], (64, 36)).glow);
    }
}
