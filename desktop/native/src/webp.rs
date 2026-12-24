use image_webp::WebPDecoder;
use std::io::Cursor;

/// The longest page WebP allows is 16383 pixels: this is one 3000 wide.
const MAX_PIXELS: u64 = 50_000_000;

pub fn decode(file: &[u8]) -> Option<Vec<i32>> {
    let mut d = WebPDecoder::new(Cursor::new(file)).ok()?;
    let (w, h) = d.dimensions();
    if w == 0 || h == 0 || u64::from(w) * u64::from(h) > MAX_PIXELS {
        return None;
    }
    d.set_memory_limit(256 << 20);
    let mut bytes = vec![0; d.output_buffer_size()?];
    d.read_image(&mut bytes).ok()?;
    let mut out = Vec::with_capacity(2 + w as usize * h as usize);
    out.extend([w as i32, h as i32]);
    if d.has_alpha() {
        out.extend(bytes.as_chunks::<4>().0.iter().map(|&[r, g, b, a]| i32::from_be_bytes([a, r, g, b])));
    } else {
        out.extend(bytes.as_chunks::<3>().0.iter().map(|&[r, g, b]| i32::from_be_bytes([255, r, g, b])));
    }
    Some(out)
}
