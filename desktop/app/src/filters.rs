//! The filters a source offers for its searches: kinds, tags, order. Shown as they come from it.

use crate::app::{App, post, with};
use crate::host::friendly;
use crate::{Backend, FilterCell, FilterRow};
use serde_json::{Value, json};
use slint::{ComponentHandle, Model, ModelRc, VecModel};
use std::collections::HashSet;
use std::rc::Rc;

/// Choices side by side.
const ACROSS: usize = 3;
/// Longer lists start closed.
const LONG: usize = 9;

#[derive(Default)]
pub struct Filters {
    /// As the source sent them, and as they are now.
    usual: Vec<Value>,
    now: Vec<Value>,
    open: HashSet<Vec<usize>>,
    /// What each choice on screen changes: a place, and the value it gives.
    cells: Vec<(Vec<usize>, i64)>,
    rows: Rc<VecModel<FilterRow>>,
}

fn at<'a>(all: &'a [Value], place: &[usize]) -> Option<&'a Value> {
    let (first, rest) = place.split_first()?;
    let v = all.get(*first)?;
    if rest.is_empty() { Some(v) } else { at(v["inside"].as_array()?, rest) }
}

fn at_mut<'a>(all: &'a mut [Value], place: &[usize]) -> Option<&'a mut Value> {
    let (first, rest) = place.split_first()?;
    let v = all.get_mut(*first)?;
    if rest.is_empty() { Some(v) } else { at_mut(v["inside"].as_array_mut()?, rest) }
}

/// What is not as the source had it, the way it wants it back.
fn changed(usual: &[Value], now: &[Value], above: &[usize]) -> Vec<Value> {
    let mut out = Vec::new();
    for (i, (u, n)) in usual.iter().zip(now).enumerate() {
        let place = [above, &[i]].concat();
        if let (Some(a), Some(b)) = (u["inside"].as_array(), n["inside"].as_array()) {
            out.extend(changed(a, b, &place));
        } else if u["state"] != n["state"] {
            out.push(json!({ "at": place, "name": n["name"], "value": n["state"] }));
        }
    }
    out
}

impl Filters {
    pub fn chosen(&self) -> Vec<Value> {
        changed(&self.usual, &self.now, &[])
    }

    fn lay(&mut self) {
        let mut rows = Vec::new();
        self.cells.clear();
        let now = std::mem::take(&mut self.now);
        self.list(&now, &[], &mut rows);
        self.now = now;
        // In place, so the list does not move under the mouse.
        let same = rows.len() == self.rows.row_count() && rows.iter().zip(self.rows.iter()).all(|(a, b)| a.kind == b.kind && a.name == b.name);
        if same {
            rows.into_iter().enumerate().for_each(|(i, r)| self.rows.set_row_data(i, r));
        } else {
            self.rows.set_vec(rows);
        }
    }

    fn title(&mut self, place: &[usize], name: &str, note: String, long: bool, rows: &mut Vec<FilterRow>) -> bool {
        let open = !long || self.open.contains(place);
        self.cells.push((place.to_vec(), -1));
        rows.push(FilterRow { kind: if long { 2 } else { 1 }, id: self.cells.len() as i32 - 1, name: name.into(), note: note.into(), open, ..Default::default() });
        open
    }

    fn chips(&mut self, chips: Vec<(Vec<usize>, i64, String, i32)>, rows: &mut Vec<FilterRow>) {
        for some in chips.chunks(ACROSS) {
            let mut cells = Vec::new();
            for (place, value, name, look) in some {
                self.cells.push((place.clone(), *value));
                cells.push(FilterCell { id: self.cells.len() as i32 - 1, name: name.as_str().into(), look: *look });
            }
            rows.push(FilterRow { kind: 4, cells: ModelRc::new(VecModel::from(cells)), ..Default::default() });
        }
    }

    fn list(&mut self, all: &[Value], above: &[usize], rows: &mut Vec<FilterRow>) {
        let mut loose = Vec::new();
        for (i, f) in all.iter().enumerate() {
            let place = [above, &[i]].concat();
            let (kind, name) = (f["kind"].as_str().unwrap_or_default(), f["name"].as_str().unwrap_or_default());
            let state = f["state"].as_i64().unwrap_or(-1);
            if let "check" | "three" = kind {
                loose.push((place, (state + 1) % if kind == "check" { 2 } else { 3 }, name.to_string(), state as i32));
                continue;
            }
            // Boxes one after the other share their lines.
            self.chips(std::mem::take(&mut loose), rows);
            let values: Vec<&str> = f["values"].as_array().into_iter().flatten().map(|v| v.as_str().unwrap_or_default()).collect();
            match kind {
                "header" => rows.push(FilterRow { kind: 0, name: name.into(), ..Default::default() }),
                "text" => {
                    self.cells.push((place, 0));
                    rows.push(FilterRow { kind: 3, id: self.cells.len() as i32 - 1, name: name.into(), note: f["state"].as_str().unwrap_or_default().into(), ..Default::default() });
                }
                "select" => {
                    let note = values.get(state as usize).unwrap_or(&"").to_string();
                    if self.title(&place, name, note, values.len() > LONG, rows) {
                        let chips = values.iter().enumerate().map(|(v, n)| (place.clone(), v as i64, n.to_string(), i32::from(v as i64 == state))).collect();
                        self.chips(chips, rows);
                    }
                }
                "sort" => {
                    if self.title(&place, name, String::new(), false, rows) {
                        let chips = values.iter().enumerate().map(|(v, n)| {
                            let v = v as i64;
                            // Chosen again, it goes the other way.
                            let (next, look) = if state >= 0 && state / 2 == v { (state ^ 1, 3 + (state % 2) as i32) } else { (v * 2, 0) };
                            (place.clone(), next, n.to_string(), look)
                        });
                        self.chips(chips.collect(), rows);
                    }
                }
                "group" => {
                    let inside = f["inside"].as_array().cloned().unwrap_or_default();
                    let on = at(&self.usual, &place).and_then(|u| u["inside"].as_array()).map_or(0, |u| changed(u, &inside, &[]).len());
                    if self.title(&place, name, if on > 0 { format!("{on} chosen") } else { String::new() }, true, rows) {
                        self.list(&inside, &place, rows);
                    }
                }
                _ => {}
            }
        }
        self.chips(loose, rows);
    }
}

impl App {
    pub fn begin_filters(&mut self) {
        let b = self.ui.global::<Backend>();
        b.set_filter_rows(ModelRc::from(self.filters.rows.clone()));
        b.on_open_filters(|| with(|a| a.open_filters()));
        b.on_filter_pick(|id| {
            with(move |a| {
                let f = &mut a.filters;
                let Some((place, value)) = f.cells.get(id as usize).cloned() else { return };
                if value < 0 {
                    if !f.open.remove(&place) {
                        f.open.insert(place);
                    }
                } else if let Some(v) = at_mut(&mut f.now, &place) {
                    v["state"] = json!(value);
                }
                f.lay();
            })
        });
        b.on_filter_text(|id, text| {
            with(move |a| {
                let f = &mut a.filters;
                let place = f.cells.get(id as usize).map(|c| c.0.clone()).unwrap_or_default();
                if let Some(v) = at_mut(&mut f.now, &place).filter(|v| v["kind"] == "text") {
                    v["state"] = json!(text.as_str());
                    // The line is made again when it scrolls back in.
                    if let Some((i, mut r)) = f.rows.iter().enumerate().find(|(_, r)| r.kind == 3 && r.id == id) {
                        r.note = text;
                        f.rows.set_row_data(i, r);
                    }
                }
            })
        });
        b.on_filter_reset(|| {
            with(|a| {
                a.filters.now = a.filters.usual.clone();
                // Fields hold what was typed: made again, they take the old text.
                a.filters.rows.set_vec(Vec::new());
                a.filters.lay();
            })
        });
        b.on_filter_apply(|| {
            with(|a| {
                a.ui.global::<Backend>().set_filter_sheet(false);
                let words = a.ui.global::<Backend>().get_catalog_query().trim().to_string();
                a.new_list(if words.is_empty() && a.filters.chosen().is_empty() { 0 } else { 2 }, words);
            })
        });
    }

    /// Another source, or its plain lists: nothing chosen.
    pub fn drop_filters(&mut self) {
        self.filters.usual.clear();
        self.filters.now.clear();
        self.filters.open.clear();
        self.filters.lay();
        self.ui.global::<Backend>().set_filter_count(0);
        self.ui.global::<Backend>().set_filter_busy(false);
    }

    fn open_filters(&mut self) {
        let b = self.ui.global::<Backend>();
        b.set_filter_sheet(true);
        b.set_filter_error("".into());
        if !self.filters.usual.is_empty() || b.get_filter_busy() {
            return self.filters.lay();
        }
        let Some((ext, source)) = self.catalog_source() else { return };
        b.set_filter_busy(true);
        let host = self.host.clone();
        self.net.run(move || {
            #[cfg(feature = "testkit")]
            let pretended = crate::testkit::pretend("filters", &Value::Null, None);
            #[cfg(not(feature = "testkit"))]
            let pretended = None;
            let got = pretended.unwrap_or_else(|| host.ask(&ext, &source, "filters", json!({}), &Default::default()));
            post(move |a| {
                let b = a.ui.global::<Backend>();
                // Another source by now.
                if a.catalog_source().is_none_or(|c| c.1 != source) {
                    return;
                }
                b.set_filter_busy(false);
                match got {
                    Ok(v) => {
                        a.filters.usual = v.as_array().cloned().unwrap_or_default();
                        a.filters.now = a.filters.usual.clone();
                        a.filters.lay();
                        if a.filters.rows.row_count() == 0 {
                            b.set_filter_error("This source has no filters.".into());
                        }
                    }
                    Err(e) => b.set_filter_error(friendly(&e).into()),
                }
            });
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_what_changed_goes_back() {
        let usual = json!([
            {"kind": "header", "name": "H", "state": null},
            {"kind": "select", "name": "Type", "values": ["All", "One"], "state": 0},
            {"kind": "sort", "name": "Order", "values": ["Name", "Date"], "state": -1},
            {"kind": "group", "name": "Tags", "state": null, "inside": [{"kind": "three", "name": "A", "state": 0}, {"kind": "three", "name": "B", "state": 0}]},
            {"kind": "odd"},
        ]);
        let usual = usual.as_array().unwrap().clone();
        let mut f = Filters { now: usual.clone(), usual, ..Default::default() };
        f.lay();
        assert!(f.chosen().is_empty());
        assert_eq!(f.rows.iter().map(|r| r.kind).collect::<Vec<_>>(), [0, 1, 4, 1, 4, 2]);
        at_mut(&mut f.now, &[3, 1]).unwrap()["state"] = json!(2);
        at_mut(&mut f.now, &[1]).unwrap()["state"] = json!(1);
        f.open.insert(vec![3]);
        f.lay();
        assert_eq!(f.chosen(), [json!({"at": [1], "name": "Type", "value": 1}), json!({"at": [3, 1], "name": "B", "value": 2})]);
        assert_eq!(f.rows.row_data(5).unwrap().note, "1 chosen");
        assert_eq!(f.rows.row_data(6).unwrap().cells.iter().map(|c| c.look).collect::<Vec<_>>(), [0, 2]);
        assert!(at_mut(&mut f.now, &[9]).is_none() && at_mut(&mut f.now, &[]).is_none() && at_mut(&mut f.now, &[1, 1]).is_none());
        assert!(changed(&[], &f.now, &[]).is_empty());
    }
}
