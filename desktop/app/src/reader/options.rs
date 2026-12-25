use crate::{
    Backend, ReaderOptions,
    app::{App, with},
};
use slint::ComponentHandle;

fn options(get: impl Fn(&str) -> Option<String>) -> ReaderOptions {
    let value = |key: &str, low, high, default| {
        get(key).and_then(|v| v.parse::<i32>().ok()).filter(|v| (low..=high).contains(v)).unwrap_or(default)
    };
    let flag = |key| value(key, 0, 1, 0) == 1;
    let speed = value("speed", 20, 400, 80);
    ReaderOptions {
        layout: value("layout", 0, 2, 0),
        cover: value("cover", 0, 1, 1) == 1,
        swap: flag("swap"),
        fit: value("fit", 0, 3, 0),
        crop: flag("crop"),
        background: value("background", 0, 3, 0),
        dim: value("dim", 0, 80, 0),
        grey: flag("grey"),
        invert: flag("invert"),
        gap: value("gap", 0, 32, 0),
        margin: value("margin", 0, 25, 0),
        speed: if speed % 10 == 0 { speed } else { 80 },
        seconds: value("seconds", 2, 60, 8),
    }
}

impl App {
    fn load_reader_options(&self) -> ReaderOptions {
        options(|key| self.db.get(&format!("reader.{key}")))
    }

    pub(crate) fn connect_reader_options(&self) {
        let b = self.ui.global::<Backend>();
        b.set_reader_options(self.load_reader_options());
        b.on_reader_option(|key, value| {
            with(move |a| {
                if a.db.set(&format!("reader.{key}"), &value.to_string()).is_err() {
                    return a.toast("Could not save this setting.");
                }
                let options = a.load_reader_options();
                a.ui.global::<Backend>().set_reader_options(options.clone());
                if let Some(r) = &mut a.reader {
                    r.resized(|r| r.options = options);
                    a.pump();
                }
            })
        });
        b.on_reader_advance(|on| with(move |a| a.advance(on)));
        b.on_reader_jump(|i| {
            with(move |a| {
                if let Some(r) = &a.reader
                    && let Some(&id) = r.chapters.get(i as usize)
                    && id != r.chapter.id
                {
                    a.read(r.manga.id, id);
                }
            })
        });
        b.on_reader_export(|page, copy| with(move |a| a.export_page(page as usize, copy)));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_invalid_and_extreme_settings() {
        let defaults = options(|_| None);
        assert!(defaults.cover && !defaults.crop && !defaults.swap && !defaults.grey && !defaults.invert);
        assert_eq!((defaults.speed, defaults.seconds, defaults.layout, defaults.fit, defaults.background), (80, 8, 0, 0, 0));
        for bad in ["-1", "401", "", "2.5", "true", "2147483648"] {
            assert_eq!(options(|_| Some(bad.into())), defaults);
        }
        let mixed = options(|k| {
            Some(
                match k {
                    "cover" => "0",
                    "crop" => "1",
                    "speed" => "21",
                    "seconds" => "1",
                    "margin" => "26",
                    "gap" => "32",
                    "fit" => "4",
                    "dim" => "80",
                    _ => "x",
                }
                .into(),
            )
        });
        assert!(!mixed.cover && mixed.crop);
        assert_eq!((mixed.speed, mixed.seconds, mixed.margin, mixed.gap, mixed.fit, mixed.dim), (80, 8, 0, 32, 0, 80));
    }
}
