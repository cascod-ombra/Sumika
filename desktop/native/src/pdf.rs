//! PDF pages, drawn by the reader Windows has (Windows.Data.Pdf). It works here, inside the container: a file made
//! to break it can only break this process.

use std::collections::HashMap;
use std::sync::Mutex;
use std::sync::atomic::{AtomicI32, Ordering};
use windows::Data::Pdf::{PdfDocument, PdfPageRenderOptions};
use windows::Graphics::Imaging::BitmapEncoder;
use windows::Storage::Streams::{Buffer, DataReader, DataWriter, IRandomAccessStream, InMemoryRandomAccessStream, InputStreamOptions};
use windows::UI::Color;
use windows::Win32::System::WinRT::{RO_INIT_MULTITHREADED, RoInitialize};
use windows::core::HRESULT;

const MAX_OPEN: usize = 4;
const MAX_BYTES: u64 = 256 << 20;
/// 4 bytes each, more than once while drawing.
const MAX_PIXELS: i64 = 40_000_000;
const WRONG_PASSWORD: HRESULT = HRESULT(0x8007052Bu32 as i32);

#[derive(Clone)]
enum State {
    Filling(InMemoryRandomAccessStream),
    Ready(PdfDocument),
}

static OPEN: Mutex<Option<HashMap<i32, State>>> = Mutex::new(None);
static NEXT: AtomicI32 = AtomicI32::new(1);

type R<T> = Result<T, String>;

fn open<T>(f: impl FnOnce(&mut HashMap<i32, State>) -> T) -> T {
    f(OPEN.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default())
}

/// One step: 0 a new document -> its number, 1 adds a piece of the file, 2 reads it -> how many pages,
/// 3 the size of a page in points -> width, height, 4 draws it -> its pixels as ARGB, 5 closes the document.
pub fn step(what: i32, document: i32, page: i32, size: (i32, i32), some: impl FnOnce() -> Vec<u8>) -> R<Vec<i32>> {
    // Fails if this thread already works in another way, which is as good.
    let _ = unsafe { RoInitialize(RO_INIT_MULTITHREADED) };
    let known = || open(|o| o.get(&document).cloned()).ok_or("The PDF file is closed.".to_string());
    match what {
        0 => {
            let stream = InMemoryRandomAccessStream::new().map_err(broken)?;
            open(|o| {
                if o.len() >= MAX_OPEN {
                    return Err("Too many PDF files are open.".into());
                }
                let n = NEXT.fetch_add(1, Ordering::Relaxed);
                o.insert(n, State::Filling(stream));
                Ok(vec![n])
            })
        }
        1 | 2 => {
            let State::Filling(stream) = known()? else { return Err("The PDF file is already open.".into()) };
            if what == 1 { add(&stream, &some()).map_err(broken)? } else { return read(document, stream) }
            if stream.Size().map_err(broken)? > MAX_BYTES { Err("The PDF file is too large.".into()) } else { Ok(vec![]) }
        }
        3 | 4 => {
            let State::Ready(d) = known()? else { return Err("The PDF file is not read yet.".into()) };
            let page = u32::try_from(page).map_err(|_| "There is no such page.")?;
            if what == 3 { measure(&d, page).map_err(broken) } else { draw(&d, page, size) }
        }
        5 => {
            open(|o| o.remove(&document));
            Ok(vec![])
        }
        _ => Err("unknown step".into()),
    }
}

fn broken(e: windows::core::Error) -> String {
    if e.code() == WRONG_PASSWORD { "The PDF file has a password.".into() } else { format!("The PDF file could not be read ({:#x}).", e.code().0) }
}

fn add(stream: &InMemoryRandomAccessStream, some: &[u8]) -> windows::core::Result<()> {
    let to = DataWriter::CreateDataWriter(stream)?;
    to.WriteBytes(some)?;
    to.StoreAsync()?.join()?;
    to.DetachStream()?;
    Ok(())
}

fn read(document: i32, stream: InMemoryRandomAccessStream) -> R<Vec<i32>> {
    let d = stream.Seek(0).and_then(|_| PdfDocument::LoadFromStreamAsync(&stream)?.join()).map_err(broken)?;
    let pages = d.PageCount().map_err(broken)? as i32;
    // Closed in the meantime: stays closed.
    open(|o| o.get_mut(&document).map(|s| *s = State::Ready(d))).ok_or("The PDF file is closed.")?;
    Ok(vec![pages])
}

fn measure(d: &PdfDocument, page: u32) -> windows::core::Result<Vec<i32>> {
    let size = d.GetPage(page)?.Size()?;
    // Windows counts 96 for an inch, Android 72.
    Ok([size.Width, size.Height].iter().map(|v| (v * 0.75).round().max(1.0) as i32).collect())
}

fn draw(d: &PdfDocument, page: u32, (width, height): (i32, i32)) -> R<Vec<i32>> {
    if width <= 0 || height <= 0 || i64::from(width) * i64::from(height) > MAX_PIXELS {
        return Err("The PDF page is too large.".into());
    }
    let file = (|| {
        let how = PdfPageRenderOptions::new()?;
        how.SetDestinationWidth(width as u32)?;
        how.SetDestinationHeight(height as u32)?;
        how.SetBackgroundColor(Color { A: 255, R: 255, G: 255, B: 255 })?;
        how.SetIsIgnoringHighContrast(true)?;
        how.SetBitmapEncoderId(BitmapEncoder::BmpEncoderId()?)?;
        let to: IRandomAccessStream = windows::core::Interface::cast(&InMemoryRandomAccessStream::new()?)?;
        d.GetPage(page)?.RenderWithOptionsToStreamAsync(&to, &how)?.join()?;
        let size = to.Size()? as u32;
        let all = to.GetInputStreamAt(0)?.ReadAsync(&Buffer::Create(size)?, size, InputStreamOptions::None)?.join()?;
        let mut file = vec![0; all.Length()? as usize];
        DataReader::FromBuffer(&all)?.ReadBytes(&mut file)?;
        Ok(file)
    })()
    .map_err(broken)?;
    pixels(&file, width as usize, height as usize).ok_or("The PDF page could not be drawn.".into())
}

/// The pixels of a BMP file of 24 or 32 bits, as ARGB from the top. None if it is not of this size.
fn pixels(file: &[u8], width: usize, height: usize) -> Option<Vec<i32>> {
    let int = |at: usize| Some(i32::from_le_bytes(file.get(at..at + 4)?.try_into().ok()?));
    let bits = usize::from(u16::from_le_bytes(file.get(28..30)?.try_into().ok()?));
    let (start, w, h) = (int(10)? as usize, int(18)?, int(22)?);
    if w as usize != width || h.unsigned_abs() as usize != height || !matches!(bits, 24 | 32) {
        return None;
    }
    let row = (width * bits / 8).next_multiple_of(4);
    let mut out = Vec::with_capacity(width * height);
    for y in 0..height {
        let from = start + row * if h > 0 { height - 1 - y } else { y };
        for p in file.get(from..from + width * bits / 8)?.chunks_exact(bits / 8) {
            out.push(i32::from_le_bytes([p[0], p[1], p[2], 255]));
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A page of 200x100 points: red above, blue below.
    fn sample() -> Vec<u8> {
        let draw = "1 0 0 rg 0 50 200 50 re f 0 0 1 rg 0 0 200 50 re f";
        let parts = [
            "<< /Type /Catalog /Pages 2 0 R >>".to_string(),
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 100] /Contents 4 0 R >>".into(),
            format!("<< /Length {} >>\nstream\n{draw}\nendstream", draw.len()),
        ];
        let mut f = "%PDF-1.4\n".to_string();
        let mut at = Vec::new();
        for (i, p) in parts.iter().enumerate() {
            at.push(f.len());
            f += &format!("{} 0 obj\n{p}\nendobj\n", i + 1);
        }
        let table = f.len();
        f += "xref\n0 5\n0000000000 65535 f \n";
        at.iter().for_each(|a| f += &format!("{a:010} 00000 n \n"));
        (f + &format!("trailer << /Size 5 /Root 1 0 R >>\nstartxref\n{table}\n%%EOF")).into_bytes()
    }

    fn go(what: i32, d: i32, page: i32, size: (i32, i32), some: &[u8]) -> R<Vec<i32>> {
        step(what, d, page, size, || some.to_vec())
    }

    // One test: the documents open at the same time are counted for the whole program.
    #[test]
    fn pages_are_measured_and_drawn_and_rubbish_is_refused() {
        let d = go(0, 0, 0, (0, 0), &[]).unwrap()[0];
        for piece in sample().chunks(100) {
            go(1, d, 0, (0, 0), piece).unwrap();
        }
        assert!(go(3, d, 0, (0, 0), &[]).is_err());
        assert_eq!(go(2, d, 0, (0, 0), &[]).unwrap(), [1]);
        assert_eq!(go(3, d, 0, (0, 0), &[]).unwrap(), [200, 100]);
        let p = go(4, d, 0, (401, 200), &[]).unwrap();
        assert_eq!(p.len(), 401 * 200);
        assert_eq!((p[401 * 20 + 200] as u32, p[401 * 180 + 200] as u32), (0xffff0000, 0xff0000ff));
        for bad in [go(3, d, 1, (0, 0), &[]), go(3, d, -1, (0, 0), &[]), go(4, d, 0, (0, 9), &[]), go(4, d, 0, (100_000, 100_000), &[]), go(1, d, 0, (0, 0), &[1]), go(9, d, 0, (0, 0), &[])] {
            assert!(bad.is_err());
        }
        go(5, d, 0, (0, 0), &[]).unwrap();
        assert!(go(4, d, 0, (10, 10), &[]).is_err() && go(3, 12345, 0, (0, 0), &[]).is_err());

        let broken = go(0, 0, 0, (0, 0), &[]).unwrap()[0];
        go(1, broken, 0, (0, 0), &[b'x'; 5000]).unwrap();
        assert!(go(2, broken, 0, (0, 0), &[]).is_err());
        go(5, broken, 0, (0, 0), &[]).unwrap();

        let many: Vec<_> = (0..MAX_OPEN).map(|_| go(0, 0, 0, (0, 0), &[]).unwrap()[0]).collect();
        assert!(go(0, 0, 0, (0, 0), &[]).is_err());
        many.iter().for_each(|d| drop(go(5, *d, 0, (0, 0), &[])));
        assert_eq!(pixels(b"BM", 1, 1), None);
    }
}
