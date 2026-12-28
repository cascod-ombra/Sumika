//! What could be read or watched next, chosen here from public AniList lists. AniList is asked for its lists
//! and for titles close to series already linked to an account, by their number: no title and no account is sent.

use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::io::Read;
use std::time::Duration;

const PAGE: &str = "https://graphql.anilist.co";
const MAX_ANSWER: u64 = 8 * 1024 * 1024;
const TOPICS: &str = "genres tags { name rank isMediaSpoiler }";

/// Something of the user's, as far as it says what they like. A score of zero means none was given.
#[derive(Clone, Debug, Default)]
pub struct Interest {
    pub anilist: Option<i64>,
    pub mal: Option<i64>,
    pub title: String,
    pub genres: Vec<String>,
    pub finished: bool,
    pub recent: i64,
    pub score: f64,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Title {
    pub id: i64,
    pub mal: Option<i64>,
    pub name: String,
    pub cover: String,
    topics: Vec<String>,
    names: Vec<String>,
}

#[derive(Clone, Debug, Default)]
pub struct Lists {
    pub trending: Vec<Title>,
    pub popular: Vec<Title>,
}

/// What readers of one series liked too.
#[derive(Clone, Debug, Default)]
pub struct Near {
    topics: Vec<String>,
    titles: Vec<Title>,
}

#[derive(Debug, Default)]
pub struct Ideas {
    /// The series "Because you read" is about.
    pub of: String,
    pub because: Vec<Title>,
    pub recommended: Vec<Title>,
    pub trending: Vec<Title>,
}

fn plain(s: &str) -> String {
    s.chars().filter(|c| c.is_alphanumeric()).flat_map(char::to_lowercase).collect()
}

fn topics(v: &Value) -> Vec<String> {
    let genres = v["genres"].as_array().into_iter().flatten().filter_map(Value::as_str);
    let tags = v["tags"].as_array().into_iter().flatten().filter(|t| t["rank"].as_i64().unwrap_or(0) >= 60 && t["isMediaSpoiler"] != true).filter_map(|t| t["name"].as_str());
    let mut all: Vec<String> = genres.chain(tags).map(plain).filter(|t| !t.is_empty()).collect();
    all.sort();
    all.dedup();
    all
}

fn title(v: &Value, kind: &str) -> Option<Title> {
    if v["type"] != kind || v["isAdult"] == true {
        return None;
    }
    let names: Vec<&str> = ["english", "romaji", "native"].iter().filter_map(|k| v["title"][*k].as_str()).filter(|n| !n.trim().is_empty()).collect();
    Some(Title {
        id: v["id"].as_i64()?,
        mal: v["idMal"].as_i64(),
        name: names.first()?.to_string(),
        cover: v["coverImage"]["large"].as_str().unwrap_or_default().into(),
        topics: topics(v),
        names: names.into_iter().map(plain).collect(),
    })
}

fn kind(anime: bool) -> &'static str {
    if anime { "ANIME" } else { "MANGA" }
}

fn card() -> String {
    format!("id idMal type isAdult title {{ english romaji native }} coverImage {{ large }} {TOPICS}")
}

fn ask(fields: &str) -> Result<Value, String> {
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(30)))
        .timeout_connect(Some(Duration::from_secs(15)))
        .https_only(true)
        .max_redirects(0)
        .tls_config(ureq::tls::TlsConfig::builder().provider(ureq::tls::TlsProvider::NativeTls).root_certs(ureq::tls::RootCerts::PlatformVerifier).build())
        .build()
        .into();
    let mut answer = agent
        .post(PAGE)
        .header("User-Agent", "Sumika")
        .header("Content-Type", "application/json")
        .send(json!({ "query": format!("query {{ {fields} }}") }).to_string())
        .map_err(|e| format!("NETWORK {e}"))?;
    let mut bytes = Vec::new();
    answer.body_mut().as_reader().take(MAX_ANSWER).read_to_end(&mut bytes).map_err(|e| format!("NETWORK {e}"))?;
    let v: Value = serde_json::from_slice(&bytes).map_err(|e| e.to_string())?;
    if v["data"].is_object() { Ok(v["data"].clone()) } else { Err("AniList gave no list".into()) }
}

pub fn lists(anime: bool) -> Result<Lists, String> {
    let page = |order: &str| format!("Page(perPage:30){{media(type:{},sort:{order},isAdult:false){{{}}}}}", kind(anime), card());
    ask(&format!("hot:{} picks:{}", page("TRENDING_DESC"), page("POPULARITY_DESC"))).map(|v| read_lists(&v, anime))
}

fn read_lists(v: &Value, anime: bool) -> Lists {
    let all = |k: &str| v[k]["media"].as_array().into_iter().flatten().filter_map(|m| title(m, kind(anime))).collect();
    Lists { trending: all("hot"), popular: all("picks") }
}

pub fn near(anime: bool, seeds: &[Interest]) -> Result<Vec<Near>, String> {
    let fields: Vec<String> = seeds
        .iter()
        .enumerate()
        .filter_map(|(i, s)| {
            let which = s.anilist.map(|n| format!("id:{n}")).or(s.mal.map(|n| format!("idMal:{n}")))?;
            Some(format!("m{i}:Media(type:{},{which}){{{TOPICS} recommendations(sort:RATING_DESC,perPage:12){{nodes{{mediaRecommendation{{{}}}}}}}}}", kind(anime), card()))
        })
        .collect();
    if fields.is_empty() {
        return Ok(Vec::new());
    }
    ask(&fields.join(" ")).map(|v| read_near(&v, seeds.len(), anime))
}

fn read_near(v: &Value, seeds: usize, anime: bool) -> Vec<Near> {
    (0..seeds)
        .map(|i| {
            let m = &v[format!("m{i}")];
            let titles = m["recommendations"]["nodes"].as_array().into_iter().flatten().filter_map(|n| title(&n["mediaRecommendation"], kind(anime))).collect();
            Near { topics: topics(m), titles }
        })
        .collect()
}

/// The series to start from: the last ones opened, then the best scored. Only those AniList can recognise.
pub fn seeds(profile: &[Interest]) -> Vec<Interest> {
    let known: Vec<&Interest> = profile.iter().filter(|i| i.anilist.is_some() || i.mal.is_some()).collect();
    let mut recent: Vec<&Interest> = known.iter().copied().filter(|i| i.recent > 0).collect();
    recent.sort_by_key(|i| -i.recent);
    let mut best: Vec<&Interest> = known.iter().copied().filter(|i| i.score >= 70.0).collect();
    best.sort_by(|a, b| b.score.total_cmp(&a.score));
    let mut seen = HashSet::new();
    recent.iter().take(2).chain(best.iter().take(4)).chain(&recent).chain(&known).filter(|i| seen.insert((i.anilist, i.mal.filter(|_| i.anilist.is_none())))).take(6).map(|i| (*i).clone()).collect()
}

pub fn ideas(profile: &[Interest], seeds: &[Interest], near: &[Near], lists: &Lists) -> Ideas {
    let done: Vec<&Interest> = profile.iter().filter(|i| i.finished).collect();
    let ids: HashSet<i64> = done.iter().filter_map(|i| i.anilist).collect();
    let mal: HashSet<i64> = done.iter().filter_map(|i| i.mal).collect();
    let names: HashSet<String> = done.iter().filter(|i| i.anilist.is_none() && i.mal.is_none()).map(|i| plain(&i.title)).filter(|n| !n.is_empty()).collect();
    let fits = |t: &Title| !ids.contains(&t.id) && t.mal.is_none_or(|m| !mal.contains(&m)) && !t.names.iter().any(|n| names.contains(n));

    let weight = |i: &Interest| if i.score > 0.0 { (i.score - 50.0) / 20.0 } else if i.recent > 0 { 1.0 } else { 0.4 };
    let mut liked: HashMap<String, f64> = HashMap::new();
    for i in profile {
        for g in i.genres.iter().map(|g| plain(g)).filter(|g| !g.is_empty()) {
            *liked.entry(g).or_default() += weight(i);
        }
    }
    let mut votes: HashMap<i64, f64> = HashMap::new();
    for (i, n) in seeds.iter().zip(near) {
        for t in &n.topics {
            *liked.entry(t.clone()).or_default() += weight(i);
        }
        for (place, t) in n.titles.iter().enumerate() {
            *votes.entry(t.id).or_default() += weight(i) * (12.0 - place as f64);
        }
    }
    let scale = liked.values().fold(1.0f64, |a, v| a.max(v.abs()));
    let mut seen = HashSet::new();
    let mut pool: Vec<(f64, &Title)> = near
        .iter()
        .flat_map(|n| &n.titles)
        .chain(&lists.popular)
        .chain(&lists.trending)
        .filter(|t| seen.insert(t.id) && fits(t))
        .map(|t| (votes.get(&t.id).unwrap_or(&0.0) + t.topics.iter().filter_map(|g| liked.get(g)).sum::<f64>() / scale * 4.0, t))
        .collect();
    pool.sort_by(|a, b| b.0.total_cmp(&a.0));
    let because: Vec<Title> = near.first().into_iter().flat_map(|n| &n.titles).filter(|t| fits(t)).take(8).cloned().collect();
    // Different titles in the two rows, as long as there are enough.
    let shown: HashSet<i64> = because.iter().map(|t| t.id).collect();
    pool.sort_by_key(|(_, t)| shown.contains(&t.id));
    Ideas {
        of: seeds.first().map(|s| s.title.clone()).unwrap_or_default(),
        because,
        recommended: pool.into_iter().take(20).map(|(_, t)| t.clone()).collect(),
        trending: lists.trending.iter().filter(|t| fits(t)).take(20).cloned().collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn media(id: i64, name: &str, genre: &str) -> Value {
        json!({"id": id, "idMal": id * 10, "type": "ANIME", "isAdult": false, "title": {"english": null, "romaji": name, "native": ""}, "coverImage": {"large": "https://s4.anilist.co/x.jpg"},
            "genres": [genre], "tags": [{"name": "Hidden", "rank": 90, "isMediaSpoiler": true}, {"name": "Weak", "rank": 10}, {"name": "Time Travel", "rank": 80, "isMediaSpoiler": false}]})
    }

    #[test]
    fn reads_only_what_can_be_shown() {
        let mut adult = media(3, "C", "x");
        adult["isAdult"] = json!(true);
        let v = json!({"hot": {"media": [media(1, "A", "Drama"), adult, {"id": 4}, null]}, "picks": null});
        let l = read_lists(&v, true);
        assert_eq!((l.trending.len(), l.popular.len()), (1, 0));
        assert_eq!((l.trending[0].name.as_str(), l.trending[0].topics.clone()), ("A", vec!["drama".to_string(), "timetravel".into()]));
        assert!(read_lists(&v, false).trending.is_empty(), "no anime among manga");
        assert_eq!(read_near(&json!({"m1": {"recommendations": {"nodes": [{"mediaRecommendation": null}, {"mediaRecommendation": media(5, "E", "x")}]}}}), 2, true).iter().map(|n| n.titles.len()).collect::<Vec<_>>(), [0, 1]);
    }

    #[test]
    fn suggestions_follow_the_taste_and_leave_out_what_is_finished() {
        let l = read_lists(&json!({"hot": {"media": [media(1, "Seen It", "Horror"), media(2, "B", "Horror")]}, "picks": {"media": [media(3, "C", "Horror"), media(4, "D", "Romance"), media(5, "E", "Romance")]}}), true);
        let mine = |title: &str, genre: &str, recent, finished, anilist| Interest { title: title.into(), genres: vec![genre.into()], recent, finished, anilist, ..Default::default() };
        let taste = [mine("X", "Romance", 9, false, None), mine("seen it!", "Horror", 0, true, None)];
        let i = ideas(&taste, &[], &[], &l);
        assert_eq!(i.recommended.iter().map(|t| t.id).collect::<Vec<_>>(), [4, 5, 3, 2]);
        assert_eq!((i.trending.len(), i.because.len(), i.of.as_str()), (1, 0, ""));

        let linked = [mine("Older", "Drama", 5, false, Some(8)), mine("Last", "Drama", 7, false, Some(9)), mine("Unknown", "Drama", 99, false, None)];
        let s = seeds(&linked);
        assert_eq!(s.iter().map(|i| i.title.as_str()).collect::<Vec<_>>(), ["Last", "Older"]);
        let near = read_near(&json!({"m0": {"recommendations": {"nodes": [{"mediaRecommendation": media(5, "E", "x")}]}}}), 2, true);
        let i = ideas(&linked, &s, &near, &l);
        assert_eq!((i.of.as_str(), i.because.iter().map(|t| t.id).collect::<Vec<_>>()), ("Last", vec![5]));
        assert_eq!(i.recommended.last().map(|t| t.id), Some(5), "not twice, when there is something else");
    }
}
