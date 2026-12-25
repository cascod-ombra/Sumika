//! Find clean margins and apply the page colours on the decoder thread.
use crate::pictures::Pixels;
use image::RgbaImage;

pub type Area = (u32, u32, u32, u32);

/// How far from the corner's light a pixel still belongs to the margin.
const TOLERANCE: u32 = 40;

/// The same rule as on Android (CropBorders.kt): light or dark margins go, also with some noise or
/// dust (1 pixel in 100 of a line), never more than a third on each side. A blank page stays whole.
pub fn borders(src: &RgbaImage) -> Area {
    let (w, h) = src.dimensions();
    let full = (0, 0, w, h);
    if w < 16 || h < 16 {
        return full;
    }
    let light = |p: &image::Rgba<u8>| (p[0] as u32 * 299 + p[1] as u32 * 587 + p[2] as u32 * 114) / 1000;
    let corner = src.get_pixel(0, 0);
    let paper = light(corner);
    // On coloured or see-through corners nothing is cut.
    if corner[3] != 255 || (60..=195).contains(&paper) {
        return full;
    }
    let mark = |x, y| light(src.get_pixel(x, y)).abs_diff(paper) > TOLERANCE;
    let row = |y| (0..w).filter(|&x| mark(x, y)).count() as u64 * 100 <= w as u64;
    let col = |x| (0..h).filter(|&y| mark(x, y)).count() as u64 * 100 <= h as u64;
    if (0..h).all(row) {
        return full;
    }
    // Some room is left around the art.
    let pad = (w.min(h) / 100).max(2);
    let cut = |n: u32, blank: &dyn Fn(u32) -> bool| (0..n / 3).find(|&i| !blank(i)).unwrap_or(n / 3).saturating_sub(pad);
    let top = cut(h, &row);
    let bottom = cut(h, &|i| row(h - 1 - i));
    let left = cut(w, &col);
    let right = cut(w, &|i| col(w - 1 - i));
    (left, top, w - left - right, h - top - bottom)
}

/// A decoder or a resize that panics gives a failed page, not one for ever on its way.
pub fn guarded<T>(job: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(job)).unwrap_or_else(|_| Err("This picture cannot be shown.".into()))
}

pub fn colours(pieces: &mut [Pixels], grey: bool, invert: bool) {
    if !grey && !invert {
        return;
    }
    for p in pieces.iter_mut().flat_map(|piece| piece.make_mut_slice()) {
        if grey {
            let y = ((54 * p.r as u16 + 183 * p.g as u16 + 19 * p.b as u16 + 128) >> 8) as u8;
            (p.r, p.g, p.b) = (y, y, y);
        }
        if invert {
            (p.r, p.g, p.b) = (!p.r, !p.g, !p.b);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::Rgba;

    /// A 400 x 600 page: `paper` all around a grey and black checked drawing at x 60..340, y 80..520.
    fn page(paper: [u8; 3]) -> RgbaImage {
        RgbaImage::from_fn(400, 600, |x, y| {
            let art = (60..340).contains(&x) && (80..520).contains(&y);
            let [r, g, b] = if art { [if (x / 8 + y / 8) % 2 == 0 { 20 } else { 128 }; 3] } else { paper };
            Rgba([r, g, b, 255])
        })
    }

    /// The drawing with 4 pixels (1% of the shorter side) left around it.
    const CUT: Area = (56, 76, 288, 448);

    #[test]
    fn light_and_dark_margins_are_cut() {
        for paper in [[255, 255, 255], [247, 238, 214], [0, 0, 0], [24, 22, 26]] {
            assert_eq!(borders(&page(paper)), CUT, "{paper:?}");
        }
        // Neither light nor dark: left alone.
        assert_eq!(borders(&page([180, 160, 90])), (0, 0, 400, 600));
    }

    #[test]
    fn jpeg_noise_and_dust_do_not_stop_the_cut() {
        let mut noisy = page([236, 236, 236]);
        for (x, y, p) in noisy.enumerate_pixels_mut() {
            p[0] = p[0].saturating_add(((x * 7 + y * 13 + x * y) % 25) as u8).saturating_sub(12);
        }
        let mut jpeg = Vec::new();
        let rgb = image::DynamicImage::ImageRgba8(noisy).into_rgb8();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 35).encode_image(&rgb).unwrap();
        let back = image::load_from_memory(&jpeg).unwrap().into_rgba8();
        let (x, y, w, h) = borders(&back);
        // Compression smears the edge of the drawing by a few pixels at most.
        assert!((52..=57).contains(&x) && (72..=77).contains(&y), "{x} {y}");
        assert!((x + w).abs_diff(344) <= 4 && (y + h).abs_diff(524) <= 4, "{w} {h}");

        let mut dusty = page([255, 255, 255]);
        for (x, y) in [(20, 30), (200, 560), (380, 300)] {
            for (dx, dy) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
                dusty.put_pixel(x + dx, y + dy, Rgba([0, 0, 0, 255]));
            }
        }
        assert_eq!(borders(&dusty), CUT);
    }

    #[test]
    fn a_blank_page_is_not_cut() {
        for c in [0, 125, 255] {
            let blank = RgbaImage::from_pixel(400, 600, Rgba([c, c, c, 255]));
            assert_eq!(borders(&blank), (0, 0, 400, 600), "{c}");
        }
        let mut speck = RgbaImage::from_pixel(400, 600, Rgba([255, 255, 255, 255]));
        speck.put_pixel(200, 300, Rgba([0, 0, 0, 255]));
        assert_eq!(borders(&speck), (0, 0, 400, 600));
        assert_eq!(borders(&RgbaImage::new(5, 5)), (0, 0, 5, 5));
    }

    #[test]
    fn art_up_to_the_edge_stays() {
        let full = RgbaImage::from_fn(400, 600, |x, y| {
            let v = if (x / 8 + y / 8) % 2 == 0 { 255 } else { 0 };
            Rgba([v, v, v, 255])
        });
        assert_eq!(borders(&full), (0, 0, 400, 600));
        // A drawing that reaches the right and the bottom edge keeps them.
        let mut page = page([255, 255, 255]);
        for y in 300..600 {
            for x in 200..400 {
                page.put_pixel(x, y, Rgba([0, 0, 0, 255]));
            }
        }
        assert_eq!(borders(&page), (56, 76, 344, 524));
    }

    #[test]
    fn never_more_than_a_third_from_a_side() {
        let mut page = RgbaImage::from_pixel(300, 300, Rgba([255, 255, 255, 255]));
        for y in 270..280 {
            for x in 270..280 {
                page.put_pixel(x, y, Rgba([0, 0, 0, 255]));
            }
        }
        assert_eq!(borders(&page), (97, 97, 186, 186));
    }

    #[test]
    fn a_panic_is_a_failed_page() {
        assert_eq!(guarded(|| Ok(1)), Ok(1));
        assert!(guarded::<u8>(|| panic!("broken decoder")).is_err());
    }

    #[test]
    fn colours_preserve_alpha() {
        let mut p = Pixels::clone_from_slice(&[255u8, 0, 0, 120], 1, 1);
        colours(std::slice::from_mut(&mut p), true, true);
        assert_eq!(p.as_bytes(), [201, 201, 201, 120]);
    }
}
