//! What is asked to AniList (GraphQL) and MyAnimeList (REST). Tokens go only to their service, over https, and no
//! redirect is followed. Errors say what kind they are and nothing of what was sent.

use super::store::{self, Link, Service, Session};
use super::{MAL_ID, advance};
use crate::db::now;
use rusqlite::Connection;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::io::Read;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, MutexGuard};
use std::time::{Duration, Instant};
use url::form_urlencoded::Serializer;

#[derive(Clone, Debug, PartialEq)]
pub enum Oops {
    /// The account has to sign in again.
    Login,
    /// The service asks to wait, in seconds.
    Slow(u64),
    Offline,
    /// The service answered something else than expected.
    Broken,
    /// The series is not there any more.
    Missing,
    /// The account was disconnected or changed in the meantime.
    Left,
}

type R<T> = Result<T, Oops>;

/// Between two requests to the same service: under the 30 a minute AniList allows when it is under load.
const PAUSE: Duration = Duration::from_millis(2100);
const MAX_ANSWER: u64 = 8 * 1024 * 1024;

/// One request at a time for each service, and when the next may start.
static GATES: [Mutex<Option<Instant>>; 2] = [Mutex::new(None), Mutex::new(None)];

static LEAVING: AtomicBool = AtomicBool::new(false);

/// The app is closing: no more requests, and the one on its way may end, but not for long. A token just renewed has to
/// be written, because the one before may be good no more.
pub fn leave() {
    LEAVING.store(true, Ordering::SeqCst);
    let start = Instant::now();
    while GATES.iter().any(|g| matches!(g.try_lock(), Err(std::sync::TryLockError::WouldBlock))) && start.elapsed() < Duration::from_secs(5) {
        std::thread::sleep(Duration::from_millis(20));
    }
}

/// The gate of a service, held for one exchange with it.
struct Turn(MutexGuard<'static, Option<Instant>>);

impl Turn {
    fn of(s: Service) -> Turn {
        Turn(GATES[s as usize].lock().unwrap_or_else(|e| e.into_inner()))
    }

    /// Before every request: far enough from the last, and never while the service has asked to wait.
    fn wait(&mut self) -> R<()> {
        let until = self.0.unwrap_or_else(Instant::now);
        let left = until.saturating_duration_since(Instant::now());
        if left > PAUSE + Duration::from_millis(100) {
            return Err(Oops::Slow(left.as_secs() + 1));
        }
        loop {
            if LEAVING.load(Ordering::SeqCst) {
                return Err(Oops::Left);
            }
            let left = until.saturating_duration_since(Instant::now());
            if left.is_zero() {
                break;
            }
            std::thread::sleep(left.min(Duration::from_millis(50)));
        }
        *self.0 = Some(Instant::now() + PAUSE);
        Ok(())
    }

    /// Remembers that the service asked to wait.
    fn heed<T>(&mut self, r: R<T>) -> R<T> {
        if let Err(Oops::Slow(s)) = &r {
            *self.0 = Some(Instant::now() + Duration::from_secs(*s));
        }
        r
    }
}

/// Another address in place of both services, only for the tests.
pub fn other() -> Option<String> {
    #[cfg(feature = "testkit")]
    return std::env::var("SUMIKA_TRACK").ok();
    #[cfg(not(feature = "testkit"))]
    None
}

#[derive(Clone)]
pub struct Api {
    pub service: Service,
    pub cancel: crate::host::Cancel,
    /// The library file, where the accounts are.
    pub db: PathBuf,
    /// See `other`.
    pub at: Option<String>,
}

enum Body {
    None,
    Form(String),
    Json(String),
}

struct Ask {
    method: &'static str,
    url: String,
    body: Body,
}

/// Where an account stands on a series.
#[derive(Clone, Debug, PartialEq)]
pub struct There {
    pub progress: i64,
    pub status: String,
}

pub struct Page {
    pub entries: HashMap<i64, There>,
    pub oldest: i64,
    pub more: bool,
}

/// Seconds to wait from a Retry-After, which is a number or a date.
pub fn retry_after(value: Option<&str>, now_ms: i64) -> u64 {
    let v = value.unwrap_or_default().trim();
    let secs = v.parse::<i64>().ok().or_else(|| http_date(v).map(|at| at - now_ms.div_euclid(1000)));
    // Never for longer than a day, whatever it says.
    secs.filter(|s| *s > 0).map_or(60, |s| s.min(86_400) as u64)
}

/// "Thu, 01 Jan 1970 00:01:30 GMT" in seconds.
fn http_date(s: &str) -> Option<i64> {
    let p: Vec<&str> = s.split([' ', ':']).collect();
    let [_, day, month, year, h, m, sec, "GMT"] = p[..] else { return None };
    let month = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"].iter().position(|x| *x == month)? as i64 + 1;
    let n = |s: &str| s.parse::<i64>().ok().filter(|n| (0..10_000).contains(n));
    Some(days(n(year)?, month, n(day)?) * 86_400 + n(h)? * 3600 + n(m)? * 60 + n(sec)?)
}

/// Days from 1970 of a date.
fn days(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let year = 365 * y + y / 4 - y / 100 + y / 400;
    year + (153 * ((m + 9) % 12) + 2) / 5 + d - 1 - 719_468
}

/// "2026-12-20T10:00:00+00:00" in milliseconds.
fn iso_date(s: &str) -> Option<i64> {
    let n = |r: std::ops::Range<usize>| s.get(r)?.parse::<i64>().ok();
    let base = days(n(0..4)?, n(5..7)?, n(8..10)?) * 86_400 + n(11..13)? * 3600 + n(14..16)? * 60 + n(17..19)?;
    let zone = s.get(19..)?.trim_start_matches(|c: char| c == '.' || c.is_ascii_digit());
    let off = match zone.as_bytes() {
        b"Z" => 0,
        [sign @ (b'+' | b'-'), rest @ ..] => {
            let r: String = rest.iter().filter(|b| b.is_ascii_digit()).map(|b| *b as char).collect();
            let v = r.get(0..2)?.parse::<i64>().ok()? * 3600 + r.get(2..4)?.parse::<i64>().ok()? * 60;
            if *sign == b'-' { -v } else { v }
        }
        _ => return None,
    };
    Some((base - off) * 1000)
}

fn int(v: &Value) -> i64 {
    v.as_i64().unwrap_or(0).max(0)
}

fn text(v: &Value) -> String {
    v.as_str().unwrap_or_default().into()
}

fn kind(anime: bool) -> &'static str {
    if anime { "anime" } else { "manga" }
}

/// What the account says of a series, from the entry of either service.
fn entry(s: Service, anime: bool, l: &Link, media: &Value) -> R<Link> {
    let (e, field, count) = match (s, anime) {
        (Service::AniList, true) => (&media["mediaListEntry"], "progress", "episodes"),
        (Service::AniList, false) => (&media["mediaListEntry"], "progress", "chapters"),
        (Service::Mal, true) => (&media["my_list_status"], "num_episodes_watched", "num_episodes"),
        (Service::Mal, false) => (&media["my_list_status"], "num_chapters_read", "num_chapters"),
    };
    // AniList may leave out how far: it is in the answer, but empty.
    if !e.is_null() && !e[field].is_i64() && !(s == Service::AniList && e.get(field).is_some_and(Value::is_null)) {
        return Err(Oops::Broken);
    }
    Ok(Link { progress: int(&e[field]), status: text(&e["status"]), score: e["score"].as_f64().unwrap_or(0.0), total: int(&media[count]), ..l.clone() })
}

pub fn anilist_progress(v: &Value) -> R<HashMap<i64, There>> {
    let rows = v["Page"]["mediaList"].as_array().ok_or(Oops::Broken)?;
    Ok(rows.iter().filter_map(|r| Some((r["media"]["id"].as_i64()?, There { progress: int(&r["progress"]), status: text(&r["status"]) }))).collect())
}

pub fn mal_progress(v: &Value, anime: bool) -> R<Page> {
    let mut oldest = i64::MAX;
    let field = if anime { "num_episodes_watched" } else { "num_chapters_read" };
    let rows = v["data"].as_array().ok_or(Oops::Broken)?;
    let entries = rows
        .iter()
        .filter_map(|r| {
            let state = r["list_status"].as_object()?;
            let id = r["node"]["id"].as_i64()?;
            if let Some(at) = state.get("updated_at").and_then(Value::as_str).and_then(iso_date) {
                oldest = oldest.min(at);
            }
            Some((id, There { progress: int(&r["list_status"][field]), status: text(&r["list_status"]["status"]) }))
        })
        .collect();
    Ok(Page { entries, oldest, more: v["paging"]["next"].as_str().is_some_and(|n| !n.trim().is_empty()) })
}

struct Answer {
    status: u16,
    retry: Option<String>,
    body: Value,
}

impl Api {
    pub fn new(service: Service, db: PathBuf) -> Api {
        Api { service, db, at: other(), cancel: Default::default() }
    }

    fn address(&self, real: &str, fake: &str) -> String {
        self.at.as_ref().map_or_else(|| real.into(), |at| format!("{at}{fake}"))
    }

    pub fn sign_in(&self, state: &str, verifier: &str) -> String {
        match self.service {
            Service::AniList => format!("{}?client_id=60859&response_type=token&state={state}", self.address("https://anilist.co/api/v2/oauth/authorize", "/anilist/authorize")),
            Service::Mal => format!(
                "{}?response_type=code&client_id={MAL_ID}&code_challenge={verifier}&code_challenge_method=plain&state={state}",
                self.address("https://myanimelist.net/v1/oauth2/authorize", "/mal/authorize")
            ),
        }
    }

    fn mal(&self, path: &str) -> String {
        self.address("https://api.myanimelist.net/v2", "/mal/v2") + path
    }

    fn graph(&self, query: &str, variables: Value) -> Ask {
        Ask {
            method: "POST",
            url: self.address("https://graphql.anilist.co", "/anilist/graphql"),
            body: Body::Json(json!({ "query": query, "variables": variables }).to_string()),
        }
    }

    fn get(&self, path: &str) -> Ask {
        Ask { method: "GET", url: self.mal(path), body: Body::None }
    }

    fn send(&self, ask: &Ask, token: Option<&str>) -> R<Answer> {
        // Incognito can start while waiting for the service or between pages of a pull.
        if self.cancel.is_cancelled() {
            return Err(Oops::Left);
        }
        let agent: ureq::Agent = ureq::Agent::config_builder()
            .timeout_global(Some(Duration::from_secs(30)))
            .timeout_connect(Some(Duration::from_secs(15)))
            .https_only(self.at.is_none())
            .max_redirects(0)
            .max_redirects_will_error(false)
            .http_status_as_error(false)
            .user_agent("Sumika")
            .tls_config(ureq::tls::TlsConfig::builder().provider(ureq::tls::TlsProvider::NativeTls).root_certs(ureq::tls::RootCerts::PlatformVerifier).build())
            .build()
            .into();
        let sign = token.map(|t| format!("Bearer {t}"));
        let got = match (ask.method, &ask.body) {
            ("GET", _) => {
                let mut r = agent.get(&ask.url);
                if let Some(s) = &sign {
                    r = r.header("Authorization", s);
                }
                r.call()
            }
            (m, body) => {
                let mut r = if m == "PUT" { agent.put(&ask.url) } else { agent.post(&ask.url) };
                if let Some(s) = &sign {
                    r = r.header("Authorization", s);
                }
                match body {
                    Body::Json(b) => r.content_type("application/json").send(b),
                    Body::Form(b) => r.content_type("application/x-www-form-urlencoded").send(b),
                    Body::None => r.send_empty(),
                }
            }
        };
        let mut got = got.map_err(|_| Oops::Offline)?;
        let mut bytes = Vec::new();
        got.body_mut().as_reader().take(MAX_ANSWER).read_to_end(&mut bytes).map_err(|_| Oops::Offline)?;
        Ok(Answer {
            status: got.status().as_u16(),
            retry: got.headers().get("Retry-After").and_then(|v| v.to_str().ok()).map(Into::into),
            body: serde_json::from_slice(&bytes).unwrap_or_default(),
        })
    }

    /// Waits for its turn and asks. `token` gives the one to use, knowing the one just refused, and whether it had to
    /// ask for it.
    fn call(&self, ask: Ask, mut token: impl FnMut(Option<&str>) -> R<(String, bool)>) -> R<Value> {
        let mut turn = Turn::of(self.service);
        let mut refused: Option<String> = None;
        for _ in 0..2 {
            turn.wait()?;
            let (t, asked) = turn.heed(token(refused.as_deref()))?;
            if asked {
                turn.wait()?;
            }
            let a = self.send(&ask, Some(&t))?;
            if a.status == 429 {
                return turn.heed(Err(Oops::Slow(retry_after(a.retry.as_deref(), now()))));
            }
            // AniList says it with a 400 and a message.
            let says = |what: &str| a.body["errors"].as_array().into_iter().flatten().any(|e| e["message"].as_str().is_some_and(|m| m.eq_ignore_ascii_case(what)));
            if a.status == 401 || (self.service == Service::AniList && says("Invalid token")) {
                refused = Some(t);
                continue;
            }
            return match a.status {
                404 => Err(Oops::Missing),
                200..=299 if a.body.is_object() && a.body.get("errors").is_none() => {
                    let mut b = a.body;
                    Ok(if b["data"].is_object() { b["data"].take() } else { b })
                }
                _ => Err(Oops::Broken),
            };
        }
        // Refused twice: a new token did not help either.
        self.lose(&refused.unwrap_or_default());
        Err(Oops::Login)
    }

    pub(super) fn library(&self) -> R<Connection> {
        let c = Connection::open_with_flags(&self.db, rusqlite::OpenFlags::SQLITE_OPEN_READ_WRITE).map_err(|_| Oops::Broken)?;
        c.busy_timeout(Duration::from_secs(10)).map_err(|_| Oops::Broken)?;
        c.execute_batch("PRAGMA secure_delete=ON").map_err(|_| Oops::Broken)?;
        Ok(c)
    }

    /// The account in the library has this token and it is of no use: it has to sign in again.
    fn lose(&self, token: &str) {
        let Ok(c) = self.library() else { return };
        if let Ok(Some((_, Some(old)))) = store::secret_of(&c, self.service) {
            if Session::unseal(&old).is_none_or(|s| s.token == token) {
                let _ = store::swap(&c, self.service, &old, None);
            }
        }
    }

    /// The token of `owner`, renewed when it has ended or was refused, and whether it was. Called with the gate closed:
    /// one at a time.
    fn token(&self, owner: i64, refused: Option<&str>) -> R<(String, bool)> {
        let c = self.library()?;
        let (who, sealed) = store::secret_of(&c, self.service).map_err(|_| Oops::Broken)?.ok_or(Oops::Left)?;
        if who != owner {
            return Err(Oops::Left);
        }
        let sealed = sealed.ok_or(Oops::Login)?;
        let drop = || store::swap(&c, self.service, &sealed, None).map_or(Oops::Broken, |done| if done { Oops::Login } else { Oops::Left });
        // Another person of this computer, or a library brought from another one: Windows does not open it.
        let Some(old) = Session::unseal(&sealed) else { return Err(drop()) };
        if old.until > now() + 60_000 && refused != Some(&old.token) {
            return Ok((old.token, false));
        }
        if self.service == Service::AniList || old.refresh.is_empty() {
            return Err(drop());
        }
        let form = [("client_id", MAL_ID), ("grant_type", "refresh_token"), ("refresh_token", &old.refresh)];
        let mut new = match self.renew(&form) {
            Err(Oops::Login) => return Err(drop()),
            r => r?,
        };
        if new.refresh.is_empty() {
            new.refresh = old.refresh;
        }
        let fresh = new.seal().ok_or(Oops::Broken)?;
        match store::swap(&c, self.service, &sealed, Some(&fresh)) {
            Ok(true) => Ok((new.token, true)),
            Ok(false) => Err(Oops::Left),
            Err(_) => Err(Oops::Broken),
        }
    }

    fn renew(&self, form: &[(&str, &str)]) -> R<Session> {
        let body = Serializer::new(String::new()).extend_pairs(form).finish();
        let a = self.send(&Ask { method: "POST", url: self.address("https://myanimelist.net/v1/oauth2/token", "/mal/token"), body: Body::Form(body) }, None)?;
        match a.status {
            200..=299 => {}
            400 | 401 => return Err(Oops::Login),
            429 => return Err(Oops::Slow(retry_after(a.retry.as_deref(), now()))),
            _ => return Err(Oops::Broken),
        }
        session(&a.body).ok_or(Oops::Broken)
    }

    /// The end of a sign-in on MyAnimeList: the code becomes a session.
    pub fn exchange(&self, code: &str, verifier: &str) -> R<Session> {
        let mut turn = Turn::of(self.service);
        turn.wait()?;
        turn.heed(self.renew(&[("client_id", MAL_ID), ("grant_type", "authorization_code"), ("code", code), ("code_verifier", verifier)]))
    }

    /// Whose token it is: number and name.
    pub fn who(&self, token: &str) -> R<(i64, String)> {
        let ask = match self.service {
            Service::AniList => self.graph("{ Viewer { id name } }", json!({})),
            Service::Mal => self.get("/users/@me"),
        };
        let v = self.call(ask, |refused| if refused.is_some() { Err(Oops::Login) } else { Ok((token.into(), false)) })?;
        let v = if v["Viewer"].is_object() { &v["Viewer"] } else { &v };
        Ok((v["id"].as_i64().filter(|id| *id > 0).ok_or(Oops::Broken)?, text(&v["name"])))
    }

    fn ask(&self, ask: Ask, owner: i64) -> R<Value> {
        self.call(ask, |refused| self.token(owner, refused))
    }

    pub fn search(&self, manga: i64, anime: bool, owner: i64, words: &str) -> R<Vec<Link>> {
        let empty = |remote, title| Link {
            manga, anime, service: self.service, owner, remote, title, status: String::new(), progress: 0, score: 0.0, total: 0, pulled: -1, waiting: 0,
        };
        let v = match self.service {
            Service::AniList => {
                let q = format!(
                    "query($q:String!){{Page(perPage:15){{media(type:{},search:$q){{id title{{userPreferred}} {} mediaListEntry{{status progress score}}}}}}}}",
                    kind(anime).to_uppercase(),
                    if anime { "episodes" } else { "chapters" }
                );
                self.ask(self.graph(&q, json!({ "q": words })), owner)?
            }
            Service::Mal => {
                let short: String = words.chars().take(64).collect();
                let q = Serializer::new(String::new()).append_pair("q", &short).append_pair("limit", "15").append_pair("fields", &format!("my_list_status,{}", count(anime))).finish();
                self.ask(self.get(&format!("/{}?{q}", kind(anime))), owner)?
            }
        };
        let rows = if self.service == Service::AniList { &v["Page"]["media"] } else { &v["data"] };
        let rows = rows.as_array().ok_or(Oops::Broken)?;
        Ok(rows
            .iter()
            .filter_map(|r| {
                let (r, title) = if self.service == Service::AniList { (r, &r["title"]["userPreferred"]) } else { (&r["node"], &r["node"]["title"]) };
                entry(self.service, anime, &empty(r["id"].as_i64()?, text(title)), r).ok()
            })
            .collect())
    }

    /// A linked series as the account has it now.
    pub fn read(&self, l: &Link) -> R<Link> {
        let ask = match self.service {
            Service::AniList => {
                let n = if l.anime { "episodes" } else { "chapters" };
                self.graph(&format!("{{ Media(id:{}) {{ id {n} mediaListEntry {{ progress status score }} }} }}", l.remote), json!({}))
            }
            Service::Mal => self.get(&format!("/{}/{}?fields=my_list_status,{}", kind(l.anime), l.remote, count(l.anime))),
        };
        let v = self.ask(ask, l.owner)?;
        let media = if self.service == Service::AniList { &v["Media"] } else { &v };
        // An answer that is not about this series would look like progress zero, and the account would be put back.
        if media["id"].as_i64() != Some(l.remote) {
            return Err(Oops::Broken);
        }
        entry(self.service, l.anime, l, media)
    }

    /// Raises the account to `highest` if it is behind. Also what it said before.
    pub fn sync(&self, l: &Link, highest: i64) -> R<(Link, i64)> {
        let current = self.read(l)?;
        let before = current.progress;
        let Some(next) = advance(&current, highest) else { return Ok((current, before)) };
        let ask = match self.service {
            Service::AniList => self.graph(
                &format!("mutation {{ SaveMediaListEntry(mediaId:{},progress:{},status:{}) {{ progress status }} }}", next.remote, next.progress, next.status),
                json!({}),
            ),
            Service::Mal => {
                let field = if l.anime { "num_watched_episodes" } else { "num_chapters_read" };
                let body = Serializer::new(String::new()).append_pair("status", &next.status).append_pair(field, &next.progress.to_string()).finish();
                Ask { method: "PUT", url: self.mal(&format!("/{}/{}/my_list_status", kind(l.anime), l.remote)), body: Body::Form(body) }
            }
        };
        let v = self.ask(ask, l.owner)?;
        let (v, field) = match (self.service, l.anime) {
            (Service::AniList, _) => (&v["SaveMediaListEntry"], "progress"),
            (_, true) => (&v, "num_episodes_watched"),
            (_, false) => (&v, "num_chapters_read"),
        };
        let progress = v[field].as_i64().ok_or(Oops::Broken)?;
        Ok((Link { progress, status: text(&v["status"]), ..next }, before))
    }

    /// What the account says of these series. Those that did not change after `since` may be missing.
    pub fn progress(&self, anime: bool, owner: i64, ids: &[i64], since: i64) -> R<HashMap<i64, There>> {
        let mut found = HashMap::new();
        if self.service == Service::AniList {
            for some in ids.chunks(50) {
                let q = format!(
                    "{{ Page(perPage:50) {{ mediaList(userId:{owner},type:{},mediaId_in:{some:?}) {{ progress status media {{ id }} }} }} }}",
                    kind(anime).to_uppercase()
                );
                found.extend(anilist_progress(&self.ask(self.graph(&q, json!({})), owner)?)?);
            }
            return Ok(found);
        }
        let mut offset = 0;
        loop {
            let path = format!("/users/@me/{}list?limit=500&offset={offset}&sort=list_updated_at&fields=list_status&nsfw=true", kind(anime));
            let page = mal_progress(&self.ask(self.get(&path), owner)?, anime)?;
            let last = !page.more || page.entries.is_empty() || page.oldest < since;
            found.extend(page.entries.into_iter().filter(|(id, _)| ids.contains(id)));
            // Latest changes first: the rest of the list has nothing new to say.
            if last || ids.iter().all(|id| found.contains_key(id)) {
                return Ok(found);
            }
            offset += 500;
        }
    }
}

fn count(anime: bool) -> &'static str {
    if anime { "num_episodes" } else { "num_chapters" }
}

/// The answer of a token address. How long it lasts is kept within reason.
pub fn session(v: &Value) -> Option<Session> {
    let token = v["access_token"].as_str().filter(|t| !t.is_empty() && t.chars().all(|c| c.is_ascii_graphic()))?;
    let secs = v["expires_in"].as_i64().or_else(|| v["expires_in"].as_str()?.parse().ok()).unwrap_or(31_536_000).clamp(1, 315_360_000);
    Some(Session { token: token.into(), refresh: text(&v["refresh_token"]), until: now() + secs * 1000 })
}
