//! Export a page from its file, at full resolution and without display filters.
use crate::{
    app::{App, post},
    pictures,
};
use image::RgbaImage;
use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use slint::ComponentHandle;
use std::os::windows::ffi::OsStringExt;
use std::path::{Path, PathBuf};
use windows::Win32::{
    Foundation::{ERROR_CANCELLED, GlobalFree, HANDLE, HWND},
    System::{Com::*, DataExchange::*, Memory::*},
    UI::Shell::{Common::COMDLG_FILTERSPEC, *},
};
use windows::core::{HSTRING, w};

fn choose(owner: isize, page: usize) -> windows::core::Result<Option<PathBuf>> {
    unsafe {
        let d: IFileDialog = CoCreateInstance(&FileSaveDialog, None, CLSCTX_INPROC_SERVER)?;
        d.SetOptions(d.GetOptions()? | FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR | FOS_DONTADDTORECENT | FOS_OVERWRITEPROMPT)?;
        d.SetFileTypes(&[COMDLG_FILTERSPEC { pszName: w!("PNG image"), pszSpec: w!("*.png") }])?;
        d.SetDefaultExtension(w!("png"))?;
        d.SetFileName(&HSTRING::from(format!("Page {}.png", page + 1)))?;
        if let Err(e) = d.Show(Some(HWND(owner as _))) {
            if e.code() == ERROR_CANCELLED.to_hresult() {
                return Ok(None);
            }
            return Err(e);
        }
        let p = d.GetResult()?.GetDisplayName(SIGDN_FILESYSPATH)?;
        let path = std::ffi::OsString::from_wide(p.as_wide());
        CoTaskMemFree(Some(p.0.cast()));
        Ok(Some(path.into()))
    }
}

fn save(src: &RgbaImage, path: &Path) -> Result<(), String> {
    if !path.extension().is_some_and(|s| s.eq_ignore_ascii_case("png")) {
        return Err("Use a .png file name.".into());
    }
    let error = "Could not save this page.";
    let mut file = tempfile::NamedTempFile::new_in(path.parent().ok_or(error)?).map_err(|_| error)?;
    src.write_to(file.as_file_mut(), image::ImageFormat::Png).map_err(|_| error)?;
    file.persist(path).map_err(|_| error)?;
    Ok(())
}

const HEADER: usize = 40;

/// BITMAPINFOHEADER followed by top-down BGRX pixels. Flatten transparency onto white.
fn dib(src: &RgbaImage, bytes: &mut [u8]) {
    let (header, data) = bytes.split_at_mut(HEADER);
    header.fill(0);
    header[0..4].copy_from_slice(&(HEADER as u32).to_le_bytes());
    header[4..8].copy_from_slice(&src.width().to_le_bytes());
    header[8..12].copy_from_slice(&(-(src.height() as i32)).to_le_bytes());
    header[12] = 1;
    header[14] = 32;
    for (p, out) in src.pixels().zip(data.chunks_exact_mut(4)) {
        let [r, g, b, a] = p.0;
        let white = |v: u8| 255 - ((255 - v) as u16 * a as u16 / 255) as u8;
        out.copy_from_slice(&[white(b), white(g), white(r), 0]);
    }
}

fn copy(src: &RgbaImage, owner: isize) -> windows::core::Result<()> {
    const CF_DIB: u32 = 8;
    let len = HEADER + src.as_raw().len();
    unsafe {
        let block = GlobalAlloc(GMEM_MOVEABLE, len)?;
        let data = GlobalLock(block);
        if data.is_null() {
            let error = windows::core::Error::from_thread();
            let _ = GlobalFree(Some(block));
            return Err(error);
        }
        dib(src, std::slice::from_raw_parts_mut(data.cast(), len));
        let _ = GlobalUnlock(block);
        let sent = OpenClipboard(Some(HWND(owner as _))).and_then(|_| {
            let result = EmptyClipboard().and_then(|_| SetClipboardData(CF_DIB, Some(HANDLE(block.0))));
            let _ = CloseClipboard();
            result
        });
        // Windows owns the block only on success.
        if sent.is_err() {
            let _ = GlobalFree(Some(block));
        }
        sent.map(|_| ())
    }
}

impl App {
    pub(super) fn export_page(&mut self, page: usize, clipboard: bool) {
        let Some(r) = &self.reader else { return };
        if !r.pages.get(page).is_some_and(|p| p.size().is_some()) {
            return self.toast("Wait for the page to load.");
        }
        let handle = self.ui.window().window_handle();
        let Some(RawWindowHandle::Win32(w)) = handle.window_handle().ok().map(|h| h.as_raw()) else {
            return self.toast("Could not access the window.");
        };
        let owner = w.hwnd.get();
        let file = r.file(page);
        self.net.run(move || {
            let result = if clipboard {
                pictures::with_page(&file, |src| copy(src, owner).map_err(|_| "Could not copy this page.".into()))
            } else {
                let picked = unsafe {
                    if CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_err() {
                        return post(|a| a.toast("Could not open the file dialog."));
                    }
                    let path = choose(owner, page);
                    CoUninitialize();
                    path
                };
                match picked {
                    Ok(None) => return,
                    Err(_) => Err("Could not open the file dialog.".into()),
                    Ok(Some(path)) => pictures::with_page(&file, |src| save(src, &path)),
                }
            };
            post(move |a| {
                a.toast(match &result {
                    Ok(()) if clipboard => "Page copied",
                    Ok(()) => "Page saved",
                    Err(e) => e,
                })
            });
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn png_and_clipboard_keep_rows_and_colours() {
        let src = RgbaImage::from_raw(1, 2, vec![10, 20, 30, 255, 1, 2, 3, 0]).unwrap();
        let mut bytes = vec![0; HEADER + 8];
        dib(&src, &mut bytes);
        assert_eq!(&bytes[8..12], &(-2i32).to_le_bytes());
        assert_eq!(&bytes[HEADER..], &[30, 20, 10, 0, 255, 255, 255, 0]);
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("page.PNG");
        save(&src, &file).unwrap();
        assert_eq!(image::open(file).unwrap().to_rgba8(), src);
        assert!(save(&src, &dir.path().join("bad.jpg")).is_err());
    }
}
