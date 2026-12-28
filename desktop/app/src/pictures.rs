//! Decoding and resizing. Pictures are resized to the exact pixels they take on screen: sharper than
//! letting the graphics card shrink them, and far less memory.

use fast_image_resize::{FilterType, ResizeAlg, ResizeOptions, Resizer, images::{Image as Raw, ImageRef}};
use image::ImageReader;
use slint::{Rgba8Pixel, SharedPixelBuffer};
use std::collections::VecDeque;
use std::path::Path;
use std::sync::{Arc, Condvar, Mutex};

pub type Pixels = SharedPixelBuffer<Rgba8Pixel>;

/// Pictures larger than this are refused (a small file can declare a huge size).
const MAX_PIXELS: u64 = 64_000_000;
/// Pages are not enlarged beyond this.
const MAX_SHOWN: u64 = 24_000_000;
/// Above this, one at a time: several together would take a lot of memory.
const LARGE: u64 = 12_000_000;
static ONE_LARGE: Mutex<()> = Mutex::new(());

fn open(path: &Path) -> Result<image::RgbaImage, String> {
    let mut r = ImageReader::open(path).and_then(|r| r.with_guessed_format()).map_err(|e| e.to_string())?;
    let mut limits = image::Limits::default();
    limits.max_alloc = Some(MAX_PIXELS * 4);
    r.limits(limits);
    Ok(r.decode().map_err(|e| format!("This picture cannot be shown ({e})"))?.into_rgba8())
}

fn turn(path: &Path) -> Option<std::sync::MutexGuard<'static, ()>> {
    let large = size_of(path).is_some_and(|(w, h)| w as u64 * h as u64 > LARGE);
    large.then(|| ONE_LARGE.lock().unwrap_or_else(|e| e.into_inner()))
}

/// Size of a downloaded picture, from its first bytes.
pub fn size_of(path: &Path) -> Option<(u32, u32)> {
    let s = imagesize::size(path).ok()?;
    let ok = s.width > 0 && s.height > 0 && (s.width as u64) * (s.height as u64) <= MAX_PIXELS;
    ok.then_some((s.width as u32, s.height as u32))
}

/// Decodes a whole picture to be sure it is one, and says which kind.
pub fn kind(path: &Path) -> Result<&'static str, String> {
    let kind = ImageReader::open(path).and_then(|r| r.with_guessed_format()).map_err(|e| e.to_string())?.format();
    let _turn = turn(path);
    if size_of(path).is_none() {
        return Err("The site did not send a picture that can be shown.".into());
    }
    open(path)?;
    match kind {
        Some(image::ImageFormat::Jpeg) => Ok("jpg"),
        Some(image::ImageFormat::Png) => Ok("png"),
        Some(image::ImageFormat::WebP) => Ok("webp"),
        Some(image::ImageFormat::Gif) => Ok("gif"),
        _ => Err("The site did not send a picture that can be shown.".into()),
    }
}

/// Resizes the part (x, y, w, h) of `src` to `to`.
pub fn resize(src: &image::RgbaImage, part: (f64, f64, f64, f64), to: (u32, u32)) -> Result<Pixels, String> {
    let err = |e: &dyn std::fmt::Display| format!("This picture cannot be shown ({e})");
    let (sw, sh) = src.dimensions();
    if (sw, sh) == to && part == (0.0, 0.0, sw as f64, sh as f64) {
        return Ok(Pixels::clone_from_slice(src.as_raw(), sw, sh));
    }
    let shrinking = part.2 >= to.0 as f64;
    let src = ImageRef::new(sw, sh, src.as_raw(), fast_image_resize::PixelType::U8x4).map_err(|e| err(&e))?;
    let mut out = Pixels::new(to.0, to.1);
    let mut dst = Raw::from_slice_u8(to.0, to.1, out.make_mut_bytes(), fast_image_resize::PixelType::U8x4).map_err(|e| err(&e))?;
    let filter = if shrinking { FilterType::Lanczos3 } else { FilterType::CatmullRom };
    let options = ResizeOptions::new().resize_alg(ResizeAlg::Convolution(filter)).crop(part.0, part.1, part.2, part.3);
    Resizer::new().resize(&src, &mut dst, &options).map_err(|e| err(&e))?;
    drop(dst);
    Ok(out)
}

/// Keep the large image lock until the caller has finished with the source.
pub fn with_page<T>(path: &Path, f: impl FnOnce(&image::RgbaImage) -> Result<T, String>) -> Result<T, String> {
    let _turn = turn(path);
    f(&open(path)?)
}

/// Resize the page and split it into pieces short enough for the renderer.
pub fn pieces(src: &image::RgbaImage, area: (u32,u32,u32,u32), to: (u32, u32), piece: u32) -> Result<Vec<Pixels>, String> {
    let (x, y, sw, sh) = area;
    // Small pages are enlarged here too, up to a sane size: resizing while drawing is coarse.
    let to = if to.0 as u64 * to.1 as u64 > MAX_SHOWN.max(sw as u64 * sh as u64) { (sw, sh) } else { (to.0.max(1), to.1.max(1)) };
    let whole = resize(src, (x as f64, y as f64, sw as f64, sh as f64), to)?;
    if piece == 0 || to.1 <= piece {
        return Ok(vec![whole]);
    }
    let row = to.0 as usize * 4;
    Ok(whole.as_bytes().chunks(row * piece as usize).map(|c| Pixels::clone_from_slice(c, to.0, (c.len() / row) as u32)).collect())
}

/// A cover cut to fill each size asked for, with rounded corners.
pub fn cover(path: &Path, sizes: &[(u32, u32)], radius: f32) -> Result<Vec<Pixels>, String> {
    let _turn = turn(path);
    let src = open(path)?;
    sizes.iter().map(|&(w, h)| cut(&src, w, h, radius)).collect()
}

fn cut(src: &image::RgbaImage, w: u32, h: u32, radius: f32) -> Result<Pixels, String> {
    let (sw, sh) = (src.width() as f64, src.height() as f64);
    let (w, h) = (w.max(1), h.max(1));
    let k = (sw / w as f64).min(sh / h as f64);
    let (cw, ch) = (w as f64 * k, h as f64 * k);
    let mut p = resize(src, ((sw - cw) / 2.0, (sh - ch) / 2.0, cw, ch), (w, h))?;
    round_corners(&mut p, radius);
    Ok(p)
}

fn round_corners(p: &mut Pixels, r: f32) {
    let (w, h) = (p.width() as usize, p.height() as usize);
    let n = (r.ceil() as usize).min(w / 2).min(h / 2);
    let px = p.make_mut_slice();
    for y in 0..n {
        for x in 0..n {
            let (dx, dy) = (r - x as f32 - 0.5, r - y as f32 - 0.5);
            let a = (r - (dx * dx + dy * dy).sqrt() + 0.5).clamp(0.0, 1.0);
            for i in [y * w + x, y * w + w - 1 - x, (h - 1 - y) * w + x, (h - 1 - y) * w + w - 1 - x] {
                px[i].a = (px[i].a as f32 * a) as u8;
            }
        }
    }
}

/// The soft picture behind a series: blurred while tiny, then enlarged.
pub fn backdrop(path: &Path, to: (u32, u32)) -> Result<Pixels, String> {
    let src = open(path)?;
    let (sw, sh) = (src.width() as f64, src.height() as f64);
    let ch = (sw * 0.6).min(sh);
    let small = resize(&src, (0.0, (sh - ch) * 0.3, sw, ch), (96, 58))?;
    let img = image::RgbaImage::from_raw(96, 58, small.as_bytes().to_vec()).ok_or("size")?;
    let soft = image::imageops::blur(&img, 5.0);
    resize(&soft, (0.0, 0.0, 96.0, 58.0), (to.0.clamp(1, 8000), to.1.clamp(1, 2000)))
}

type Job = Box<dyn FnOnce() + Send>;

/// Worker threads. The last request goes first: it is the one for what is on screen now.
#[derive(Clone)]
pub struct Pool(Arc<(Mutex<VecDeque<Job>>, Condvar)>);

impl Pool {
    pub fn new(threads: usize) -> Pool {
        let pool = Pool(Arc::new((Mutex::new(VecDeque::new()), Condvar::new())));
        for _ in 0..threads {
            let q = pool.0.clone();
            std::thread::spawn(move || {
                loop {
                    let job = {
                        let mut jobs = q.0.lock().unwrap_or_else(|e| e.into_inner());
                        loop {
                            match jobs.pop_back() {
                                Some(j) => break j,
                                None => jobs = q.1.wait(jobs).unwrap_or_else(|e| e.into_inner()),
                            }
                        }
                    };
                    // A picture that breaks its decoder must not take the thread with it.
                    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(job));
                }
            });
        }
        pool
    }

    pub fn run(&self, job: impl FnOnce() + Send + 'static) {
        self.0.0.lock().unwrap_or_else(|e| e.into_inner()).push_back(Box::new(job));
        self.0.1.notify_one();
    }

    /// After everything else. With one thread and only this, jobs run in the order they came.
    pub fn queue(&self, job: impl FnOnce() + Send + 'static) {
        self.0.0.lock().unwrap_or_else(|e| e.into_inner()).push_front(Box::new(job));
        self.0.1.notify_one();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn page(path: &Path, to: (u32,u32), piece: u32) -> Result<Vec<Pixels>, String> {
        with_page(path, |src| pieces(src, (0,0,src.width(),src.height()), to, piece))
    }

    fn png(name: &str, w: u32, h: u32) -> std::path::PathBuf {
        let p = std::env::temp_dir().join(format!("sumika-{}-{name}.png", std::process::id()));
        image::RgbaImage::from_fn(w, h, |x, y| image::Rgba([x as u8, y as u8, 9, 255])).save(&p).unwrap();
        p
    }

    #[test]
    fn long_pages_are_cut_without_losing_rows() {
        let p = png("long", 40, 1000);
        let parts = page(&p, (20, 500), 128).unwrap();
        assert_eq!(parts.iter().map(|p| p.height()).collect::<Vec<_>>(), [128, 128, 128, 116]);
        // Enlarged when the window asks for it, but not without limit.
        let size = |to| page(&p, to, 0).map(|p| (p[0].width(), p[0].height())).unwrap();
        assert_eq!(size((80, 2000)), (80, 2000));
        assert_eq!(size((4000, 100_000)), (40, 1000));
        assert_eq!(size_of(&p), Some((40, 1000)));
        std::fs::remove_file(p).unwrap();
    }

    #[test]
    fn covers_fill_their_box_with_round_corners() {
        let p = png("cover", 300, 300);
        let c = cover(&p, &[(20, 30), (4, 6)], 6.0).unwrap();
        assert_eq!((c[1].width(), c[1].height()), (4, 6));
        let c = &c[0];
        assert_eq!((c.width(), c.height()), (20, 30));
        let px = c.as_slice();
        assert_eq!((px[0].a, px[10].a, px[29 * 20 + 19].a), (0, 255, 0));
        assert_eq!(backdrop(&p, (700, 90)).unwrap().width(), 700);
        std::fs::remove_file(p).unwrap();
    }

    #[test]
    fn a_broken_file_is_an_error() {
        let p = std::env::temp_dir().join(format!("sumika-{}-broken", std::process::id()));
        std::fs::write(&p, b"<html>not found</html>").unwrap();
        assert!(page(&p, (10, 10), 0).is_err());
        assert!(size_of(&p).is_none());
        std::fs::remove_file(p).unwrap();
    }
}
