//! Characters missing from Segoe UI.

use slint::fontique_012::{fontique, shared_collection};

/// Only one font is used for each script, and the one for ideographs is Japanese: without this, the
/// characters only Chinese has are left blank. In order; a font Windows does not have is skipped.
const IDEOGRAPHS: [&str; 6] =
    ["Yu Gothic UI", "Yu Gothic", "Microsoft YaHei UI", "Microsoft JhengHei UI", "Malgun Gothic", "SimSun-ExtB"];

/// After the window is made.
pub fn complete() {
    let mut fonts = shared_collection();
    let ids: Vec<_> = IDEOGRAPHS.iter().filter_map(|n| fonts.family_id(n)).collect();
    if !ids.is_empty() {
        fonts.set_fallbacks(fontique::FallbackKey::new(fontique::Script::from_bytes(*b"Hani"), None), ids.into_iter());
    }
}
