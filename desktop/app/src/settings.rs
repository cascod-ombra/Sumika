//! The settings of a source: a list the extension describes and the app draws.

use crate::SettingItem;
use serde_json::{Value, json};
use slint::{ModelRc, VecModel};

fn strings(v: &Value) -> Vec<&str> {
    v.as_array().into_iter().flatten().map(|s| s.as_str().unwrap_or_default()).collect()
}

/// Which entries are chosen, for lists.
fn chosen(v: &Value) -> Vec<bool> {
    let values = strings(&v["values"]);
    let on = if v["value"].is_array() { strings(&v["value"]) } else { v["value"].as_str().into_iter().collect() };
    values.iter().map(|s| on.contains(s)).collect()
}

/// The entries of a list are shown by name; one without a name shows its value.
fn names(v: &Value) -> Vec<String> {
    let (names, values) = (strings(&v["entries"]), strings(&v["values"]));
    values.iter().enumerate().map(|(i, s)| names.get(i).filter(|n| !n.trim().is_empty()).unwrap_or(s).trim().to_string()).collect()
}

/// What is chosen now, for the line of the setting. Never a password.
fn now(v: &Value) -> String {
    match v["kind"].as_str().unwrap_or_default() {
        "text" if v["secret"] == true => if v["value"].as_str().unwrap_or_default().is_empty() { "" } else { "••••••" }.into(),
        "text" => v["value"].as_str().unwrap_or_default().trim().into(),
        "one" => names(v).into_iter().zip(chosen(v)).find(|(_, on)| *on).map(|(n, _)| n).unwrap_or_default(),
        "many" => match chosen(v).iter().filter(|c| **c).count() {
            0 => "None".into(),
            n => format!("{n} chosen"),
        },
        _ => String::new(),
    }
}

pub fn item(v: &Value) -> SettingItem {
    let s = |k: &str| v[k].as_str().unwrap_or_default().trim().to_string();
    let (title, mut summary, now) = (s("title"), s("summary"), now(v));
    // Many extensions repeat the value in the description.
    if summary == now || v["secret"] == true && summary == s("value") {
        summary.clear();
    }
    let entries: Vec<slint::SharedString> = names(v).into_iter().map(Into::into).collect();
    SettingItem {
        index: v["index"].as_i64().unwrap_or(-1) as i32,
        kind: s("kind").into(),
        title: if title.is_empty() { "Setting".into() } else { title.into() },
        summary: summary.into(),
        now: now.into(),
        text: v["value"].as_str().unwrap_or_default().into(),
        on: v["value"] == true,
        enabled: v["enabled"] != false,
        secret: v["secret"] == true,
        hint: s("hint").into(),
        message: s("message").into(),
        entries: ModelRc::new(VecModel::from(entries)),
        chosen: ModelRc::new(VecModel::from(chosen(v))),
    }
}

/// What the extension said. Many ask to restart the app; here closing the sheet is enough.
pub fn note(said: &str) -> &str {
    if said.to_lowercase().contains("restart") { "Applied when you close this." } else { said.trim() }
}

/// The new value after a click on entry `i` of a list.
pub fn pick(v: &Value, i: usize) -> Option<Value> {
    let values = strings(&v["values"]);
    let clicked = *values.get(i)?;
    if v["kind"] == "one" {
        return Some(json!(clicked));
    }
    let on = chosen(v);
    Some(values.iter().zip(on).filter(|(s, on)| *on != (**s == clicked)).map(|(s, _)| *s).collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lists_show_names_and_toggle_values() {
        let one = json!({"kind": "one", "index": 3, "title": "Quality", "entries": ["Low", ""], "values": ["l", "h"], "value": "h", "summary": "h"});
        assert_eq!(item(&one).now, "h");
        assert_eq!(item(&one).summary, "");
        assert_eq!(pick(&one, 0), Some(json!("l")));
        assert_eq!(pick(&one, 2), None);
        let many = json!({"kind": "many", "entries": ["A", "B", "C"], "values": ["a", "b", "c"], "value": ["c", "a", "gone"]});
        assert_eq!(item(&many).now, "2 chosen");
        assert_eq!(pick(&many, 0), Some(json!(["c"])));
        assert_eq!(pick(&many, 1), Some(json!(["a", "b", "c"])));
    }

    #[test]
    fn a_password_is_never_in_the_line() {
        let v = json!({"kind": "text", "secret": true, "title": "Password", "value": "hunter2", "summary": "hunter2"});
        let i = item(&v);
        assert_eq!((i.now.as_str(), i.summary.as_str()), ("••••••", ""));
        assert_eq!(item(&json!({"kind": "text", "secret": true, "value": ""})).now, "");
    }

    #[test]
    fn rubbish_does_not_break_the_list() {
        for v in [json!({}), json!({"kind": 5, "values": "x"}), json!({"kind": "one", "entries": null, "values": [1, null], "value": 7})] {
            item(&v);
            pick(&v, 0);
        }
    }
}
