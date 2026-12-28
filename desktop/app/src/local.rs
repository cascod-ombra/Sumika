//! Some extensions give their videos through a small server of their own, which on a phone listens on the phone
//! itself. Here the process that runs them can be reached by nobody, and must not be: the app listens in its place
//! and passes the requests through the pipe the two already share (`LocalServers.kt`). Only this very program is
//! let in: not the browser, not other programs, not the network.

use serde_json::{Value, json};
use std::collections::HashMap;
use std::io::{Error, ErrorKind, Read, Result, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::mpsc::{RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Mutex, MutexGuard, Weak};
use std::time::Duration;
use windows::Win32::Foundation::ERROR_INSUFFICIENT_BUFFER;
use windows::Win32::NetworkManagement::IpHelper::{GetExtendedTcpTable, TCP_TABLE_OWNER_PID_CONNECTIONS};
use windows::Win32::Networking::WinSock::{AF_INET, AF_INET6};

/// What an extension writes where the port will go.
const PLACE: &str = "http://localhost:1";
const MAX_HEAD: usize = 64 << 10;
/// Connections of one server at the same time.
const MOST: usize = 32;
/// The host stops by itself at half of this, until told that it was taken.
const MAX_WAITING: usize = 1 << 20;
/// How much is taken before saying so.
const TOLD: usize = 128 << 10;

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// To the process: whether it could be sent.
type Tell = Arc<dyn Fn(Value) -> bool + Send + Sync>;

/// A line to the server of an extension.
struct Line {
    /// Nothing when the answer is over.
    tx: Sender<Option<Vec<u8>>>,
    waiting: Arc<AtomicUsize>,
}

/// The servers of one process of extensions.
pub struct Locals {
    send: Tell,
    gates: Mutex<HashMap<(String, String), Arc<Gate>>>,
    lines: Mutex<HashMap<u64, Line>>,
    next: AtomicU64,
    closed: AtomicBool,
}

/// An open port. Who plays its videos keeps it, and with it the process behind.
pub struct Gate {
    pub port: u16,
    room: Arc<Room>,
}

struct Room {
    port: u16,
    source: String,
    locals: Weak<Locals>,
    closed: AtomicBool,
    clients: Mutex<HashMap<u64, Arc<TcpStream>>>,
}

static GATES: Mutex<Vec<Weak<Gate>>> = Mutex::new(Vec::new());

/// The gate a video goes through, if it does: kept open for as long as the answer lives.
pub fn hold(video: &Value) -> Option<Arc<Gate>> {
    let port = video["local"].as_u64()?;
    lock(&GATES).iter().filter_map(Weak::upgrade).find(|g| u64::from(g.port) == port && !g.room.closed.load(Ordering::SeqCst))
}

/// Whether an address of this computer is one of these gates.
pub fn ours(a: &SocketAddr) -> bool {
    a.ip().is_loopback() && lock(&GATES).iter().filter_map(Weak::upgrade).any(|g| g.port == a.port() && !g.room.closed.load(Ordering::SeqCst))
}

/// Puts the port in the addresses of a video that lack it.
pub fn place(video: &mut Value, port: u16) {
    let put = |v: &mut Value| {
        let Some(s) = v.as_str() else { return };
        let mut out = String::with_capacity(s.len() + 4);
        let mut rest = s;
        while let Some(i) = rest.find(PLACE) {
            let (before, after) = rest.split_at(i);
            let after = &after[PLACE.len()..];
            out += before;
            // A real port that begins with 1 stays.
            if after.starts_with(|c: char| c.is_ascii_digit()) { out += PLACE } else { out += &format!("http://localhost:{port}") }
            rest = after;
        }
        *v = json!(out + rest);
    };
    put(&mut video["url"]);
    for list in ["subtitles", "audio"] {
        video[list].as_array_mut().into_iter().flatten().for_each(|t| put(&mut t["url"]));
    }
    video["local"] = json!(port);
}

impl Locals {
    pub fn new(send: impl Fn(Value) -> bool + Send + Sync + 'static) -> Arc<Locals> {
        Arc::new(Locals { send: Arc::new(send), gates: Mutex::default(), lines: Mutex::default(), next: AtomicU64::new(1), closed: AtomicBool::new(false) })
    }

    /// The gate to the server of a source, opened the first time.
    pub fn gate(self: &Arc<Self>, pkg: &str, source: &str) -> Result<Arc<Gate>> {
        let mut gates = lock(&self.gates);
        if self.closed.load(Ordering::SeqCst) {
            return Err(ErrorKind::NotConnected.into());
        }
        if let Some(g) = gates.get(&(pkg.into(), source.into())) {
            return Ok(g.clone());
        }
        let doors = open()?;
        let port = doors[0].local_addr()?.port();
        let room = Arc::new(Room { port, source: source.into(), locals: Arc::downgrade(self), closed: AtomicBool::new(false), clients: Mutex::default() });
        for door in doors {
            let room = room.clone();
            std::thread::Builder::new().stack_size(128 << 10).spawn(move || room.listen(door))?;
        }
        let gate = Arc::new(Gate { port, room });
        gates.insert((pkg.into(), source.into()), gate.clone());
        let mut all = lock(&GATES);
        all.retain(|g| g.strong_count() > 0);
        all.push(Arc::downgrade(&gate));
        Ok(gate)
    }

    /// Something from the server of an extension. Never waits.
    pub fn heard(&self, v: &Value) {
        let Some(number) = v["line"].as_u64() else { return };
        let mut lines = lock(&self.lines);
        let Some(line) = lines.get(&number) else { return };
        let data = v["data"].as_str().map(crate::pages::unbase64);
        // More than it may have on its way: not our host any more, and nobody waits for it.
        let flood = data.as_ref().is_some_and(|d| line.waiting.fetch_add(d.len(), Ordering::SeqCst) > MAX_WAITING);
        let over = data.is_none() || flood;
        let _ = line.tx.send(data.filter(|_| !flood));
        if over {
            lines.remove(&number);
        }
    }

    /// Whether somebody is using one: then the process must stay.
    pub fn busy(&self) -> bool {
        lock(&self.gates).values().any(|g| Arc::strong_count(g) > 1 || !lock(&g.room.clients).is_empty())
    }

    /// The extension was let go of.
    pub fn forget(&self, pkg: &str) {
        lock(&self.gates).retain(|k, g| {
            if k.0 == pkg {
                g.room.close();
            }
            k.0 != pkg
        });
    }

    /// The process is no more.
    pub fn close(&self) {
        let mut gates = lock(&self.gates);
        self.closed.store(true, Ordering::SeqCst);
        gates.drain().for_each(|(_, g)| g.room.close());
        drop(gates);
        lock(&self.lines).clear();
    }
}

impl Drop for Gate {
    fn drop(&mut self) {
        self.room.close();
    }
}

/// "localhost" has two addresses, and each player tries them in its own order: the same port on both.
fn open() -> Result<Vec<TcpListener>> {
    let six = TcpListener::bind((Ipv6Addr::LOCALHOST, 0)).is_ok();
    let mut last = Error::from(ErrorKind::AddrInUse);
    for _ in 0..20 {
        let four = TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?;
        if !six {
            return Ok(vec![four]);
        }
        match TcpListener::bind((Ipv6Addr::LOCALHOST, four.local_addr()?.port())) {
            Ok(six) => return Ok(vec![four, six]),
            Err(e) => last = e,
        }
    }
    Err(last)
}

impl Room {
    fn close(&self) {
        if self.closed.swap(true, Ordering::SeqCst) {
            return;
        }
        for c in lock(&self.clients).values() {
            let _ = c.shutdown(Shutdown::Both);
        }
        // Wakes who waits at the doors; never on the thread of the window.
        let port = self.port;
        std::thread::spawn(move || {
            for ip in [IpAddr::from(Ipv4Addr::LOCALHOST), IpAddr::from(Ipv6Addr::LOCALHOST)] {
                let _ = TcpStream::connect_timeout(&SocketAddr::from((ip, port)), Duration::from_secs(1));
            }
        });
    }

    fn listen(self: Arc<Self>, door: TcpListener) {
        loop {
            let got = door.accept();
            if self.closed.load(Ordering::SeqCst) {
                return;
            }
            let Ok((client, _)) = got else {
                std::thread::sleep(Duration::from_millis(100));
                continue;
            };
            let Some(locals) = self.locals.upgrade() else { return };
            let number = locals.next.fetch_add(1, Ordering::Relaxed);
            let client = Arc::new(client);
            {
                let mut all = lock(&self.clients);
                if all.len() >= MOST {
                    continue;
                }
                all.insert(number, client.clone());
            }
            let room = self.clone();
            let started = std::thread::Builder::new().stack_size(256 << 10).spawn(move || {
                let _ = room.serve(&locals, number, &client);
                lock(&locals.lines).remove(&number);
                lock(&room.clients).remove(&number);
                let _ = client.shutdown(Shutdown::Both);
            });
            if started.is_err() {
                lock(&self.clients).remove(&number);
            }
        }
    }

    fn serve(&self, locals: &Locals, number: u64, mut client: &TcpStream) -> Result<()> {
        if !own(client)? || self.closed.load(Ordering::SeqCst) {
            return Ok(());
        }
        let _ = client.set_nodelay(true);
        client.set_read_timeout(Some(Duration::from_secs(10)))?;
        let refuse = |mut c: &TcpStream, status: &str| c.write_all(format!("HTTP/1.1 {status}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").as_bytes());
        let Some(head) = head(&read_head(client)?, self.port) else { return refuse(client, "405 Method Not Allowed") };
        let (tx, rx) = channel();
        let waiting = Arc::new(AtomicUsize::new(0));
        lock(&locals.lines).insert(number, Line { tx, waiting: waiting.clone() });
        let say = |mut v: Value| {
            (v["id"], v["cmd"], v["line"]) = (json!(0), json!("line"), json!(number));
            (locals.send)(v)
        };
        if locals.closed.load(Ordering::SeqCst) || !say(json!({ "source": self.source, "head": base64(head.as_bytes()) })) {
            return refuse(client, "502 Bad Gateway");
        }
        client.set_read_timeout(Some(Duration::from_millis(1)))?;
        let (mut taken, mut some) = (0, false);
        loop {
            match rx.recv_timeout(Duration::from_millis(100)) {
                Ok(Some(d)) => {
                    some = true;
                    if let Err(e) = client.write_all(&d) {
                        say(json!({ "end": true }));
                        return Err(e);
                    }
                    waiting.fetch_sub(d.len(), Ordering::SeqCst);
                    taken += d.len();
                    if taken >= TOLD {
                        say(json!({ "taken": taken }));
                        taken = 0;
                    }
                }
                Ok(None) | Err(RecvTimeoutError::Disconnected) => {
                    return if some { Ok(()) } else { refuse(client, "502 Bad Gateway") };
                }
                // Nothing for a while: perhaps who asked has left, and the site should not go on for nobody.
                Err(RecvTimeoutError::Timeout) => {
                    let gone = match client.peek(&mut [0]) {
                        Ok(n) => n == 0,
                        Err(e) => !matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut),
                    };
                    if gone {
                        say(json!({ "end": true }));
                        return Ok(());
                    }
                }
            }
        }
    }
}

/// Whether the other end is this same program. Windows knows who has each connection.
pub(crate) fn own(client: &TcpStream) -> Result<bool> {
    let (here, there) = (client.local_addr()?, client.peer_addr()?);
    let family = if there.is_ipv6() { AF_INET6 } else { AF_INET };
    // Their connection seen from their side. Ports are the other way round in memory, one double word each.
    let port = |p: u16| u32::from(p.to_be());
    // The address too: another program could take the same port on 127.0.0.2.
    let address = |a: IpAddr| match a {
        IpAddr::V4(a) => vec![u32::from_ne_bytes(a.octets())],
        IpAddr::V6(a) => a.octets().chunks_exact(4).map(|b| u32::from_ne_bytes([b[0], b[1], b[2], b[3]])).collect(),
    };
    let (theirs, ours) = ((address(there.ip()), port(there.port())), (address(here.ip()), port(here.port())));
    // The rows of the two tables: how many double words, and where the two addresses, the two ports and the program are.
    let (long, [from, to], [a, b, who]) = if family == AF_INET6 { (14, [0, 6], [5, 11, 13]) } else { (6, [1, 3], [2, 4, 5]) };
    let end = |r: &[u32], at: usize, port: usize, e: &(Vec<u32>, u32)| r[at..at + e.0.len()] == e.0[..] && r[port] & 0xffff == e.1;
    let mut size = 32 << 10;
    for _ in 0..5 {
        let mut table = vec![0u32; size as usize / 4 + 1];
        let mut room = (table.len() * 4) as u32;
        // SAFETY: the table is as large as said.
        let r = unsafe { GetExtendedTcpTable(Some(table.as_mut_ptr().cast()), &mut room, false, family.0.into(), TCP_TABLE_OWNER_PID_CONNECTIONS, 0) };
        if r == ERROR_INSUFFICIENT_BUFFER.0 {
            // Others open connections meanwhile.
            size = room + (4 << 10);
            continue;
        }
        if r != 0 {
            return Err(Error::from_raw_os_error(r as i32));
        }
        let rows = table[1..].chunks_exact(long).take(table[0] as usize);
        return Ok(rows.into_iter().any(|r| end(r, from, a, &theirs) && end(r, to, b, &ours) && r[who] == std::process::id()));
    }
    Ok(false)
}

fn read_head(mut client: &TcpStream) -> Result<String> {
    let mut all = Vec::new();
    let mut buffer = [0; 4 << 10];
    loop {
        let n = client.read(&mut buffer)?;
        if n == 0 || all.len() > MAX_HEAD {
            return Err(ErrorKind::InvalidData.into());
        }
        let from = all.len().saturating_sub(3);
        all.extend(&buffer[..n]);
        if let Some(i) = all[from..].windows(4).position(|w| w == b"\r\n\r\n") {
            all.truncate(from + i + 4);
            return String::from_utf8(all).map_err(Error::other);
        }
    }
}

/// The request as the server of the extension gets it: only to read, and one for each connection.
fn head(all: &str, port: u16) -> Option<String> {
    let (first, rest) = all.split_once("\r\n")?;
    let [method @ ("GET" | "HEAD"), path, "HTTP/1.1" | "HTTP/1.0"] = first.split(' ').collect::<Vec<_>>()[..] else { return None };
    if !path.starts_with('/') {
        return None;
    }
    let mut out = format!("{method} {path} HTTP/1.1\r\nHost: localhost:{port}\r\nConnection: close\r\n");
    for l in rest.split("\r\n").filter(|l| !l.is_empty()) {
        let name = l.split_once(':')?.0.trim().to_ascii_lowercase();
        if !["host", "connection", "keep-alive", "content-length", "transfer-encoding", "expect", "upgrade", "remote-addr", "http-client-ip"].contains(&name.as_str()) {
            out += l;
            out += "\r\n";
        }
    }
    Some(out + "\r\n")
}

fn base64(d: &[u8]) -> String {
    const LETTERS: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(d.len().div_ceil(3) * 4);
    for c in d.chunks(3) {
        let n = c.iter().fold(0u32, |n, b| n << 8 | u32::from(*b)) << (8 * (3 - c.len()));
        for i in 0..4 {
            out.push(if i <= c.len() { LETTERS[(n >> (18 - 6 * i)) as usize & 63] as char } else { '=' });
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    /// A process of extensions that answers with `answer`, given the request and how to send.
    fn process(answer: impl Fn(String, &dyn Fn(Value)) + Send + Sync + 'static) -> (Arc<Locals>, Arc<Mutex<Vec<Value>>>) {
        let (tx, rx) = channel::<Value>();
        let tx = Mutex::new(tx);
        let locals = Locals::new(move |v| lock(&tx).send(v).is_ok());
        let said = Arc::new(Mutex::new(Vec::new()));
        let (weak, log) = (Arc::downgrade(&locals), said.clone());
        std::thread::spawn(move || {
            for v in rx {
                lock(&log).push(v.clone());
                let Some(head) = v["head"].as_str() else { continue };
                let head = String::from_utf8(crate::pages::unbase64(head)).unwrap();
                let line = v["line"].clone();
                answer(head, &|mut part| {
                    part["line"] = line.clone();
                    if let Some(l) = weak.upgrade() {
                        l.heard(&part);
                    }
                });
            }
        });
        (locals, said)
    }

    fn get(ip: IpAddr, port: u16, request: &str) -> Vec<u8> {
        let mut s = TcpStream::connect((ip, port)).unwrap();
        s.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        s.write_all(request.as_bytes()).unwrap();
        let mut out = Vec::new();
        let _ = s.read_to_end(&mut out);
        out
    }

    const HERE: IpAddr = IpAddr::V4(Ipv4Addr::LOCALHOST);

    fn wait(what: &str, f: impl Fn() -> bool) {
        let start = Instant::now();
        while !f() {
            assert!(start.elapsed() < Duration::from_secs(5), "{what}");
            std::thread::sleep(Duration::from_millis(10));
        }
    }

    #[test]
    fn the_port_goes_only_where_it_is_missing() {
        let mut v = json!({
            "url": "http://localhost:1/a?u=http://localhost:1/b&v=http://localhost:1234/c", "local": true,
            "subtitles": [{ "url": "http://localhost:1", "lang": "it" }, { "url": "https://a.com/s.vtt" }],
            "audio": [{ "url": "http://localhost:12/x" }],
        });
        place(&mut v, 5000);
        assert_eq!(v["url"], "http://localhost:5000/a?u=http://localhost:5000/b&v=http://localhost:1234/c");
        assert_eq!((&v["subtitles"][0]["url"], &v["subtitles"][1]["url"]), (&json!("http://localhost:5000"), &json!("https://a.com/s.vtt")));
        assert_eq!((&v["audio"][0]["url"], &v["local"]), (&json!("http://localhost:12/x"), &json!(5000)));
        let mut empty = json!({ "url": null });
        place(&mut empty, 1);
        assert!(hold(&empty).is_none() && hold(&json!({ "local": true })).is_none());
    }

    #[test]
    fn only_simple_requests_pass() {
        let h = head("GET /a?b HTTP/1.1\r\nHost: evil\r\nRange: bytes=5-\r\nconnection: keep-alive\r\n\r\n", 80).unwrap();
        assert_eq!(h, "GET /a?b HTTP/1.1\r\nHost: localhost:80\r\nConnection: close\r\nRange: bytes=5-\r\n\r\n");
        for bad in ["POST /a HTTP/1.1\r\n\r\n", "GET http://a.com/ HTTP/1.1\r\n\r\n", "GET /a b HTTP/1.1\r\n\r\n", "GET /a\r\n\r\n", "CONNECT a:1 HTTP/1.1\r\n\r\n", "GET / HTTP/1.1\r\nno colon\r\n\r\n", ""] {
            assert!(head(bad, 80).is_none(), "{bad}");
        }
    }

    #[test]
    fn letters_and_back() {
        for n in 0..70usize {
            let d: Vec<u8> = (0..n).map(|i| (i * 37 + n) as u8).collect();
            assert_eq!(crate::pages::unbase64(&base64(&d)), d);
        }
        assert_eq!(base64(b"Hello"), "SGVsbG8=");
    }

    #[test]
    fn a_long_answer_passes_whole_and_a_little_at_a_time() {
        let size = 5_000_000usize;
        let (locals, said) = process(move |head, say| {
            assert!(head.starts_with("GET /v HTTP/1.1\r\nHost: localhost:"), "{head}");
            say(json!({ "data": base64(b"HTTP/1.1 200 OK\r\n\r\n") }));
            let all: Vec<u8> = (0..size).map(|i| (i % 251) as u8).collect();
            for (i, d) in all.chunks(48 << 10).enumerate() {
                // As the host does: never more than its window. Here a pause is enough.
                if i % 8 == 0 { std::thread::sleep(Duration::from_millis(15)) }
                say(json!({ "data": base64(d) }));
            }
            say(json!({ "end": true }));
        });
        let gate = locals.gate("p", "12").unwrap();
        assert_eq!(locals.gate("p", "12").unwrap().port, gate.port);
        for ip in [HERE, Ipv6Addr::LOCALHOST.into()] {
            let got = get(ip, gate.port, "GET /v HTTP/1.1\r\nHost: x\r\n\r\n");
            let body = got.strip_prefix(b"HTTP/1.1 200 OK\r\n\r\n").unwrap();
            assert!(body.len() == size && body.iter().enumerate().all(|(i, b)| *b == (i % 251) as u8));
        }
        let taken: u64 = lock(&said).iter().filter_map(|v| v["taken"].as_u64()).sum();
        assert!(taken > 2 * size as u64 - 2 * TOLD as u64 && taken <= 2 * size as u64 + 100, "{taken}");
        assert!(get(HERE, gate.port, "POST /v HTTP/1.1\r\n\r\n").starts_with(b"HTTP/1.1 405"));
    }

    #[test]
    fn a_server_that_says_nothing_is_an_error_and_who_leaves_is_told() {
        let (locals, said) = process(|head, say| if head.contains("/none") { say(json!({ "end": true })) });
        let gate = locals.gate("p", "1").unwrap();
        assert!(get(HERE, gate.port, "GET /none HTTP/1.1\r\n\r\n").starts_with(b"HTTP/1.1 502"));
        drop(gate);
        wait("quiet", || !locals.busy());
        let port = locals.gate("p", "1").unwrap().port;
        let mut s = TcpStream::connect((HERE, port)).unwrap();
        s.write_all(b"GET /slow HTTP/1.1\r\n\r\n").unwrap();
        wait("asked", || lock(&said).iter().filter(|v| v["head"].is_string()).count() == 2);
        assert!(locals.busy());
        drop(s);
        wait("told", || lock(&said).iter().any(|v| v["end"] == true));
        wait("free", || !locals.busy());
    }

    #[test]
    fn a_flood_is_cut() {
        let sent = Arc::new(AtomicBool::new(false));
        let all = sent.clone();
        let (locals, _) = process(move |_, say| {
            (0..200).for_each(|_| say(json!({ "data": base64(&[7; 48 << 10]) })));
            all.store(true, Ordering::SeqCst);
        });
        let port = locals.gate("p", "1").unwrap().port;
        let mut s = TcpStream::connect((HERE, port)).unwrap();
        s.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        s.write_all(b"GET /v HTTP/1.1\r\n\r\n").unwrap();
        wait("sent", || sent.load(Ordering::SeqCst));
        assert!(lock(&locals.lines).is_empty(), "not cut");
        std::thread::sleep(Duration::from_millis(200));
        let mut out = Vec::new();
        let _ = s.read_to_end(&mut out);
        assert!(out.len() < 9 << 20, "{}", out.len());
    }

    #[test]
    fn it_closes_with_its_process_and_with_its_extension() {
        let (locals, _) = process(|_, _| {});
        let gate = locals.gate("p", "1").unwrap();
        let (port, video) = (gate.port, json!({ "local": gate.port }));
        let here = SocketAddr::from((HERE, port));
        assert!(hold(&video).is_some() && ours(&here) && !ours(&"8.8.8.8:1".parse().unwrap()));
        let mut s = TcpStream::connect(here).unwrap();
        s.write_all(b"GET /v HTTP/1.1\r\n\r\n").unwrap();
        wait("in use", || !lock(&gate.room.clients).is_empty());
        locals.forget("p");
        let _ = s.read_to_end(&mut Vec::new());
        wait("closed", || TcpStream::connect_timeout(&here, Duration::from_millis(100)).is_err());
        assert!(hold(&video).is_none() && !ours(&here));
        let again = locals.gate("p", "1").unwrap();
        locals.close();
        assert!(hold(&json!({ "local": again.port })).is_none() && locals.gate("p", "1").is_err() && !locals.busy());
    }

    /// The same port as the player, on another address of this computer.
    #[test]
    fn who_copies_the_port_of_the_player_is_not_let_in() {
        let (locals, said) = process(|_, say| say(json!({ "data": base64(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi"), "end": true })));
        let port = locals.gate("p", "1").unwrap().port;
        let player = TcpStream::connect((HERE, port)).unwrap();
        let same = player.local_addr().unwrap().port().to_string();
        let curl = std::process::Command::new(r"C:\Windows\System32\curl.exe")
            .args(["-s", "-m", "5", "-w", "%{local_ip}:%{local_port}", "--interface", "127.0.0.2", "--local-port", &same, &format!("http://127.0.0.1:{port}/")])
            .output()
            .unwrap();
        assert_eq!(String::from_utf8_lossy(&curl.stdout), format!("127.0.0.2:{same}"), "curl did not connect from there");
        assert!(!curl.status.success() && lock(&said).is_empty());
    }

    /// The gate is for the player of this program, not for a page in a browser.
    #[test]
    fn other_programs_are_not_let_in() {
        let (locals, said) = process(|_, say| {
            say(json!({ "data": base64(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi") }));
            say(json!({ "end": true }));
        });
        let port = locals.gate("p", "1").unwrap().port;
        assert!(get(HERE, port, "GET / HTTP/1.1\r\n\r\n").ends_with(b"hi"));
        for ip in ["127.0.0.1", "[::1]"] {
            let curl = std::process::Command::new(r"C:\Windows\System32\curl.exe").args(["-s", "-m", "5", &format!("http://{ip}:{port}/")]).output().unwrap();
            assert!(!curl.status.success() && curl.stdout.is_empty(), "{curl:?}");
        }
        assert_eq!(lock(&said).iter().filter(|v| v["head"].is_string()).count(), 1);
    }
}
