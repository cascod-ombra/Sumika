//! The logos of the extensions: asked for when a row comes on screen, kept on disk, and made once at
//! the size they have here. One that cannot be had leaves the drawing of a puzzle in its place.

use crate::app::{App, post, with};
use crate::pictures;
use crate::Backend;
use slint::{ComponentHandle, Image, Model};
use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};

/// Side and corners in the lists, as in `ExtIcon` of parts.slint.
const SIDE: f32 = 40.0;
const RADIUS: f32 = 10.0;
/// A list scrolled in a hurry: what was asked before this many others is no longer on screen.
const STILL_SEEN: u64 = 80;

#[derive(Default)]
pub struct Icons {
    /// By package, with the name of the file each comes from.
    ready: HashMap<String, (String, Image)>,
    busy: HashSet<String>,
    /// By package, with the name of the file: another repository may have the same package with another logo.
    failed: HashMap<String, String>,
    /// Being asked for, and wanted also by a row that will not ask again.
    sure: HashSet<String>,
    /// The extension changed while its logo was on its way: what arrives may be the old one.
    stale: HashSet<String>,
    /// Asked for before a repository said where they are.
    unknown: HashSet<String>,
    /// No repository says where they are: not asked for again until the lists change.
    lost: HashSet<String>,
    asked: Arc<AtomicU64>,
}

enum Got {
    Icon(pictures::Pixels),
    /// Nobody said yet where it is.
    Unknown,
    /// Scrolled away before its turn.
    Late,
    Failed,
}

impl App {
    pub fn begin_icons(&self) {
        self.ui.global::<Backend>().on_want_icon(|pkg| with(move |a| a.want_icon(pkg.into(), false)));
    }

    /// The logo as far as it is ready, for a row that is being made.
    pub fn icon(&self, pkg: &str) -> (Image, bool) {
        self.ready_icon(pkg).map_or_else(Default::default, |i| (i.clone(), true))
    }

    fn ready_icon(&self, pkg: &str) -> Option<&Image> {
        self.icons.ready.get(pkg).filter(|(of, _)| self.icon_of(pkg).is_some_and(|i| i.0 == *of)).map(|i| &i.1)
    }

    /// Name of its file, and its address if a repository gave one. Two repositories may use the same
    /// package name with different keys: each has its own logo.
    fn icon_of(&self, pkg: &str) -> Option<(String, Option<String>)> {
        let mine = self.exts.get(pkg).map(|e| e.key.as_str());
        let offer = self.available.iter().find(|a| a.pkg == pkg && mine.is_none_or(|k| k == a.key));
        let key = mine.or(offer.map(|a| a.key.as_str()))?;
        // Both become part of a file name.
        let safe = crate::repo::valid_pkg(pkg) && key.len() >= 16 && key.bytes().all(|b| b.is_ascii_hexdigit());
        safe.then(|| (format!("{pkg}-{}", &key[..16]), offer.map(|a| a.icon.clone())))
    }

    /// `kept`: a row asked for it before and will not ask again, so it is never too late.
    fn want_icon(&mut self, pkg: String, kept: bool) {
        if let Some(i) = self.ready_icon(&pkg).cloned() {
            return self.place_icon(&pkg, &i);
        }
        if self.icons.busy.contains(&pkg) {
            if kept {
                self.icons.sure.insert(pkg);
            }
            return;
        }
        if self.icons.lost.contains(&pkg) {
            return;
        }
        let Some((name, url)) = self.icon_of(&pkg) else { return };
        if self.icons.failed.get(&pkg) == Some(&name) {
            return;
        }
        self.icons.busy.insert(pkg.clone());
        let k = self.ui.window().scale_factor();
        let side = (SIDE * k).round().max(1.0) as u32;
        let (dir, net) = (self.paths.dir("icons"), self.cover_net.clone());
        let asked = self.icons.asked.clone();
        let turn = if kept { u64::MAX } else { asked.fetch_add(1, Ordering::Relaxed) };
        self.cpu.run(move || {
            let of = name.clone();
            let file = dir.join(&name);
            let make = move |f: &Path| pictures::cover(f, &[(side, side)], RADIUS * k).ok().and_then(|p| p.into_iter().next());
            if let Some(p) = make(&file) {
                return post(move |a| a.got_icon(pkg, of, Got::Icon(p)));
            }
            let Some(url) = url else { return post(move |a| a.got_icon(pkg, of, Got::Unknown)) };
            net.run(move || {
                if asked.load(Ordering::Relaxed).saturating_sub(turn) > STILL_SEEN {
                    return post(move |a| a.got_icon(pkg, of, Got::Late));
                }
                // Added to the whole name: what follows its last dot is the extension itself.
                let new = dir.join(format!("{name}.new"));
                let got = crate::repo::icon(&url).ok().filter(|b| std::fs::create_dir_all(&dir).and_then(|()| std::fs::write(&new, b)).is_ok()).and_then(|_| make(&new));
                match got {
                    Some(_) => drop(std::fs::rename(&new, &file)),
                    None => drop(std::fs::remove_file(&new)),
                }
                post(move |a| a.got_icon(pkg, of, got.map_or(Got::Failed, Got::Icon)));
            });
        });
    }

    fn got_icon(&mut self, pkg: String, of: String, got: Got) {
        self.icons.busy.remove(&pkg);
        let sure = self.icons.sure.remove(&pkg);
        if self.icons.stale.remove(&pkg) {
            let _ = std::fs::remove_file(self.paths.dir("icons").join(&of));
            return self.want_icon(pkg, true);
        }
        // The repositories changed meanwhile, and with them whose logo it is.
        if self.icon_of(&pkg).is_none_or(|i| i.0 != of) {
            return self.want_icon(pkg, true);
        }
        match got {
            Got::Icon(p) => {
                let i = Image::from_rgba8(p);
                self.place_icon(&pkg, &i);
                self.icons.ready.insert(pkg, (of, i));
            }
            // The lists came in the meantime.
            Got::Unknown if self.icon_of(&pkg).is_some_and(|i| i.1.is_some()) => self.want_icon(pkg, true),
            Got::Unknown => {
                self.icons.unknown.insert(pkg);
                self.refresh_available();
            }
            Got::Failed => drop(self.icons.failed.insert(pkg, of)),
            Got::Late if sure => self.want_icon(pkg, true),
            Got::Late => {}
        }
    }

    /// The lists of the repositories are here, or could not be had. One that is still without an address
    /// waits for Explore to open again: asking now would start all over.
    pub fn icons_known(&mut self) {
        let ready = std::mem::take(&mut self.icons.ready);
        let (same, other): (HashMap<_, _>, _) = ready.into_iter().partition(|(pkg, (of, _))| self.icon_of(pkg).is_some_and(|i| i.0 == *of));
        self.icons.ready = same;
        let failed = std::mem::take(&mut self.icons.failed);
        let (same, elsewhere): (HashMap<_, _>, _) = failed.into_iter().partition(|(pkg, of)| self.icon_of(pkg).is_none_or(|i| i.0 == *of));
        self.icons.failed = same;
        let (unknown, lost) = (std::mem::take(&mut self.icons.unknown), std::mem::take(&mut self.icons.lost));
        for pkg in unknown.into_iter().chain(lost).chain(other.into_keys()).chain(elsewhere.into_keys()) {
            if self.icon_of(&pkg).is_some_and(|i| i.1.is_some()) {
                self.want_icon(pkg, true);
            } else {
                self.icons.lost.insert(pkg);
            }
        }
    }

    /// Explore is opening again: what failed may work now.
    pub fn icons_again(&mut self) {
        self.icons.failed.clear();
        // Rows that stay on screen do not ask again: a new list may say where these are.
        self.icons.unknown.extend(self.icons.lost.drain());
    }

    /// The new version of an extension may have a new logo.
    pub fn icon_changed(&mut self, pkg: &str) {
        if let Some((name, Some(_))) = self.icon_of(pkg) {
            let _ = std::fs::remove_file(self.paths.dir("icons").join(name));
            self.icons.ready.remove(pkg);
            self.icons.failed.remove(pkg);
            self.icons.lost.remove(pkg);
            if self.icons.busy.contains(pkg) {
                self.icons.stale.insert(pkg.into());
            }
            self.want_icon(pkg.into(), true);
        }
    }

    fn place_icon(&self, pkg: &str, icon: &Image) {
        let b = self.ui.global::<Backend>();
        macro_rules! place {
            ($rows:expr) => {{
                let rows = $rows;
                for i in 0..rows.row_count() {
                    if let Some(mut r) = rows.row_data(i).filter(|r| r.pkg == pkg && (!r.has_icon || r.icon != *icon)) {
                        (r.icon, r.has_icon) = (icon.clone(), true);
                        rows.set_row_data(i, r);
                    }
                }
            }};
        }
        place!(b.get_sources());
        place!(b.get_extensions());
        place!(b.get_find_rows());
        place!(self.ui.global::<crate::MigrateUi>().get_found());
        place!(self.ui.global::<crate::MigrateUi>().get_sources());
    }
}
