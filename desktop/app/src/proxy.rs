//! The only way out for the pages extensions open (`browser.rs`), inside the browser's process, and for the videos
//! they name (`mpv.rs`), inside the app: a small proxy. A page or a list of videos can hide where it goes behind a redirect, a script or a name that leads home, so nothing is judged by
//! its address: the proxy looks up every name itself and connects only to the internet, never to this computer
//! or to the devices on its network. Of this computer, videos may reach the gates of `local.rs`.

use std::io::{Error, ErrorKind, Read, Result, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream, ToSocketAddrs};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::time::Duration;

/// A name that does not exist: only a browser that really uses this proxy can open it.
pub const PROOF: &str = "sumika.invalid";
const CONNECT: Duration = Duration::from_secs(8);
const MAX_HEAD: usize = 256 << 10;
const MAX_CONNECTIONS: usize = 128;
/// Everything the pages of one process may move, both ways.
const MAX_TRAFFIC: u64 = 1 << 30;

/// Who goes out.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Who {
    /// A browser, in a process that is there for nothing else.
    Pages,
    /// The video engine, in this very program: no other may use the way.
    Videos,
}

struct Inner {
    who: Who,
    closed: AtomicBool,
    proved: AtomicBool,
    open: AtomicUsize,
    moved: AtomicU64,
}

pub struct Proxy {
    pub port: u16,
    inner: Arc<Inner>,
}

impl Proxy {
    pub fn start(who: Who) -> Result<Proxy> {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?;
        let port = listener.local_addr()?.port();
        let inner = Arc::new(Inner { who, closed: AtomicBool::new(false), proved: AtomicBool::new(false), open: AtomicUsize::new(0), moved: AtomicU64::new(0) });
        let mine = inner.clone();
        thread(move || {
            for client in listener.incoming() {
                if mine.closed.load(Ordering::SeqCst) {
                    return;
                }
                let Ok(client) = client else {
                    std::thread::sleep(Duration::from_millis(50));
                    continue;
                };
                let p = mine.clone();
                if p.open.fetch_add(1, Ordering::SeqCst) >= MAX_CONNECTIONS {
                    p.open.fetch_sub(1, Ordering::SeqCst);
                    continue;
                }
                let started = thread(move || {
                    // Refused or failed: closed without a word, which the browser reports as an error.
                    let _ = p.serve(client);
                    p.open.fetch_sub(1, Ordering::SeqCst);
                });
                if !started {
                    mine.open.fetch_sub(1, Ordering::SeqCst);
                }
            }
        });
        Ok(Proxy { port, inner })
    }

    /// Whether the browser has asked for `PROOF`: until then nothing says that it goes through here.
    pub fn proved(&self) -> bool {
        self.inner.proved.load(Ordering::SeqCst)
    }
}

impl Drop for Proxy {
    fn drop(&mut self) {
        self.inner.closed.store(true, Ordering::SeqCst);
        // Wakes who waits at the door.
        let at = SocketAddr::from((Ipv4Addr::LOCALHOST, self.port));
        thread(move || drop(TcpStream::connect_timeout(&at, Duration::from_secs(1))));
    }
}

fn thread(f: impl FnOnce() + Send + 'static) -> bool {
    std::thread::Builder::new().stack_size(128 << 10).spawn(f).is_ok()
}

impl Inner {
    fn serve(self: &Arc<Self>, mut client: TcpStream) -> Result<()> {
        if self.who == Who::Videos && !crate::local::own(&client)? {
            return Err(ErrorKind::PermissionDenied.into());
        }
        client.set_read_timeout(Some(Duration::from_secs(60)))?;
        let (head, rest) = read_head(&mut client)?;
        let request = Request::parse(&head).ok_or(ErrorKind::InvalidData)?;
        if request.host == PROOF {
            self.proved.store(true, Ordering::SeqCst);
            return client.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        }
        let mut server = connect(self.who, &request.host, request.port)?;
        client.set_read_timeout(None)?;
        match &request.head {
            None => client.write_all(b"HTTP/1.1 200 OK\r\n\r\n")?,
            Some(head) => server.write_all(head.as_bytes())?,
        }
        let (mut up_from, up_to) = (client.try_clone()?, server.try_clone()?);
        if self.who == Who::Videos && request.head.is_some() {
            // One request only: the next might be for another site, and would reach this one.
            if !rest.is_empty() {
                return Err(ErrorKind::InvalidData.into());
            }
            thread(move || {
                let _ = up_from.read(&mut [0]);
                let _ = up_from.shutdown(Shutdown::Both);
                let _ = up_to.shutdown(Shutdown::Both);
            });
        } else {
            server.write_all(&rest)?;
            let p = self.clone();
            thread(move || p.copy(up_from, up_to));
        }
        self.copy(server, client);
        Ok(())
    }

    fn copy(&self, mut from: TcpStream, mut to: TcpStream) {
        let mut buffer = vec![0; 32 << 10];
        while let Ok(n) = from.read(&mut buffer) {
            if self.who == Who::Pages && self.moved.fetch_add(n as u64, Ordering::Relaxed) > MAX_TRAFFIC {
                // The app tells the extensions, and starts another process when it is needed.
                std::process::exit(1);
            }
            if n == 0 || to.write_all(&buffer[..n]).is_err() {
                break;
            }
        }
        let _ = to.shutdown(Shutdown::Both);
        let _ = from.shutdown(Shutdown::Read);
    }
}

/// The lines of a request, up to the empty one, and what was read after it.
fn read_head(client: &mut TcpStream) -> Result<(String, Vec<u8>)> {
    let mut all = Vec::new();
    let mut buffer = [0; 8 << 10];
    loop {
        let n = client.read(&mut buffer)?;
        if n == 0 || all.len() > MAX_HEAD {
            return Err(ErrorKind::InvalidData.into());
        }
        let from = all.len().saturating_sub(3);
        all.extend(&buffer[..n]);
        if let Some(i) = all[from..].windows(4).position(|w| w == b"\r\n\r\n") {
            let rest = all.split_off(from + i + 4);
            return Ok((String::from_utf8(all).map_err(Error::other)?, rest));
        }
    }
}

#[derive(Debug, PartialEq)]
struct Request {
    host: String,
    port: u16,
    /// What the site gets; none for a tunnel, where the browser speaks to it directly.
    head: Option<String>,
}

impl Request {
    fn parse(head: &str) -> Option<Request> {
        let (first, headers) = head.split_once("\r\n")?;
        let mut words = first.split(' ');
        let (method, target) = (words.next()?, words.next()?);
        if method == "CONNECT" {
            let (host, port) = authority(target, 443)?;
            return Some(Request { host, port, head: None });
        }
        let rest = target.strip_prefix("http://")?;
        let end = rest.find(['/', '?']).unwrap_or(rest.len());
        let (host, port) = authority(&rest[..end], 80)?;
        let path = if rest[end..].starts_with('/') { rest[end..].to_string() } else { format!("/{}", &rest[end..]) };
        // One request for each connection: the next one may be for another site.
        let mut head = format!("{method} {path} HTTP/1.1\r\nConnection: close\r\n");
        for line in headers.split("\r\n").filter(|l| !l.is_empty()) {
            let name = line.split(':').next()?.to_ascii_lowercase();
            if !matches!(name.as_str(), "connection" | "proxy-connection" | "proxy-authorization" | "keep-alive") {
                head.push_str(line);
                head.push_str("\r\n");
            }
        }
        Some(Request { host, port, head: Some(head + "\r\n") })
    }
}

fn authority(s: &str, port: u16) -> Option<(String, u16)> {
    if s.contains('@') {
        return None;
    }
    let (host, port) = match s.rsplit_once(':') {
        Some((h, p)) if !p.contains(']') => (h, p.parse().ok()?),
        _ => (s, port),
    };
    let host = host.trim_start_matches('[').trim_end_matches(']');
    (!host.is_empty()).then(|| (host.to_ascii_lowercase(), port))
}

fn connect(who: Who, host: &str, port: u16) -> Result<TcpStream> {
    let mut found: Vec<SocketAddr> = (host, port).to_socket_addrs()?.filter(|a| if who == Who::Videos { reachable(a) } else { allowed(a) }).collect();
    // Where IPv6 is there but does not work, each try would cost seconds.
    found.sort_by_key(|a| a.is_ipv6());
    let mut last = Error::from(ErrorKind::PermissionDenied);
    for a in found.iter().take(4) {
        match TcpStream::connect_timeout(a, CONNECT) {
            Ok(s) => return Ok(s),
            Err(e) => last = e,
        }
    }
    Err(last)
}

fn allowed(a: &SocketAddr) -> bool {
    // The tests' own site, on the one port they name.
    #[cfg(feature = "testkit")]
    if a.ip().is_loopback() {
        return std::env::var("SUMIKA_LOCAL").is_ok_and(|p| p == a.port().to_string());
    }
    public(a.ip()) && !neighbour(a)
}

/// Where a video may come from: the internet, or an extension through the app. The tests have their sites on this PC.
pub(crate) fn reachable(a: &SocketAddr) -> bool {
    crate::local::ours(a) || crate::player::LOCAL && a.ip().is_loopback() || public(a.ip()) && !neighbour(a)
}

/// Addresses of the internet, and not of this computer or of a home network.
pub(crate) fn public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(a) => public4(a),
        IpAddr::V6(a) => {
            let s = a.segments();
            if let Some(v4) = v4(a) {
                return public4(v4);
            }
            match s {
                [0x2001, 0 | 0xdb8, ..] => false,
                _ => s[0] & 0xe000 == 0x2000,
            }
        }
    }
}

fn public4(a: Ipv4Addr) -> bool {
    let [x, y, z, _] = a.octets();
    !(matches!(x, 0 | 10 | 127 | 224..)
        || (x == 100 && y & 0xc0 == 64)
        || (x == 169 && y == 254)
        || (x == 172 && y & 0xf0 == 16)
        || (x == 192 && (y == 168 || (y == 0 && z == 0)))
        || (x == 198 && y & 0xfe == 18))
}

/// The IPv4 address there is in one of IPv6, in the ways there are to write it.
fn v4(a: Ipv6Addr) -> Option<Ipv4Addr> {
    match a.segments() {
        [0, 0, 0, 0, 0, 0xffff, hi, lo] | [0x64, 0xff9b, 0, 0, 0, 0, hi, lo] | [0x2002, hi, lo, ..] => {
            Some(Ipv4Addr::from(u32::from(hi) << 16 | u32::from(lo)))
        }
        _ => None,
    }
}

/// This computer and the devices around it may have addresses of the internet: at home with IPv6, and in the networks of
/// some schools and offices. They are those in the same networks as ours, whichever it is on now: asked every time, as it
/// may change. The one a router has outside, and other networks of the same office, are not known here.
pub(crate) fn neighbour(a: &SocketAddr) -> bool {
    match networks() {
        Some(all) => all.iter().any(|(ours, bits)| {
            near(*ours, *bits, a.ip()) || matches!(a.ip(), IpAddr::V6(to) if v4(to).is_some_and(|to| near(*ours, *bits, to.into())))
        }),
        // Whoever cannot tell lets nobody through.
        None => true,
    }
}

/// The addresses of this computer, each with how many bits its network has in common.
fn networks() -> Option<Vec<(IpAddr, u8)>> {
    use windows::Win32::NetworkManagement::IpHelper::{FreeMibTable, GetUnicastIpAddressTable, MIB_UNICASTIPADDRESS_ROW, MIB_UNICASTIPADDRESS_TABLE};
    use windows::Win32::Networking::WinSock::{AF_INET, AF_INET6, AF_UNSPEC};
    let mut table: *mut MIB_UNICASTIPADDRESS_TABLE = std::ptr::null_mut();
    unsafe {
        if GetUnicastIpAddressTable(AF_UNSPEC, &mut table).is_err() || table.is_null() {
            return None;
        }
        let first = (&raw const (*table).Table).cast::<MIB_UNICASTIPADDRESS_ROW>();
        let rows = std::slice::from_raw_parts(first, (*table).NumEntries as usize);
        let all = rows.iter().filter_map(|r| {
            let ip: IpAddr = match r.Address.si_family {
                AF_INET => Ipv4Addr::from(r.Address.Ipv4.sin_addr.S_un.S_addr.to_ne_bytes()).into(),
                AF_INET6 => Ipv6Addr::from(r.Address.Ipv6.sin6_addr.u.Byte).into(),
                _ => return None,
            };
            Some((ip, r.OnLinkPrefixLength))
        });
        let all = all.collect();
        FreeMibTable(table.cast());
        Some(all)
    }
}

/// Whether `to` is in the network of `ours`. A home often has 256 networks of IPv6, not one. A VPN may say that
/// everything is in its own: that is not a network of devices.
fn near(ours: IpAddr, bits: u8, to: IpAddr) -> bool {
    let same = |a: &[u8], b: &[u8], bits: usize| {
        let (whole, rest) = (bits / 8, bits % 8);
        a[..whole] == b[..whole] && (rest == 0 || (a[whole] ^ b[whole]) >> (8 - rest) == 0)
    };
    match (ours, to) {
        (IpAddr::V4(o), IpAddr::V4(t)) => same(&o.octets(), &t.octets(), if (8..=32).contains(&bits) { bits.into() } else { 32 }),
        (IpAddr::V6(o), IpAddr::V6(t)) => same(&o.octets(), &t.octets(), if (32..56).contains(&bits) { bits.into() } else { 56 }),
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_internet_is_public() {
        for bad in [
            "127.0.0.1", "127.9.9.9", "0.0.0.0", "10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "100.127.0.1",
            "198.18.0.1", "192.0.0.1", "224.0.0.1", "239.255.255.250", "255.255.255.255", "::1", "::", "fe80::1", "fc00::1", "fd12::1", "ff02::1",
            "::ffff:127.0.0.1", "::ffff:192.168.1.1", "::127.0.0.1", "64:ff9b::10.0.0.1", "2002:c0a8:0101::1", "2001:0:1::1", "2001:db8::1", "fec0::1",
        ] {
            assert!(!public(bad.parse().unwrap()), "{bad}");
        }
        for good in ["1.1.1.1", "172.15.0.1", "172.32.0.1", "100.63.0.1", "100.128.0.1", "192.169.0.1", "2606:4700::1111", "64:ff9b::1.1.1.1", "::ffff:1.1.1.1"] {
            assert!(public(good.parse().unwrap()), "{good}");
        }
    }

    #[test]
    fn requests_are_read_and_rewritten() {
        let get = Request::parse("GET http://A.com:81/x?y=1 HTTP/1.1\r\nHost: a.com:81\r\nProxy-Connection: keep-alive\r\nX: 1\r\n\r\n").unwrap();
        assert_eq!((get.host.as_str(), get.port), ("a.com", 81));
        assert_eq!(get.head.unwrap(), "GET /x?y=1 HTTP/1.1\r\nConnection: close\r\nHost: a.com:81\r\nX: 1\r\n\r\n");
        assert!(Request::parse("GET http://a.com?q HTTP/1.1\r\n\r\n").unwrap().head.unwrap().starts_with("GET /?q "));
        assert_eq!(Request::parse("CONNECT [::1]:443 HTTP/1.1\r\n\r\n"), Some(Request { host: "::1".into(), port: 443, head: None }));
        for bad in ["GET /x HTTP/1.1\r\n\r\n", "GET file:///c:/x HTTP/1.1\r\n\r\n", "GET http://a@b/ HTTP/1.1\r\n\r\n", "GET http:/// HTTP/1.1\r\n\r\n", "CONNECT a:99999 HTTP/1.1\r\n\r\n", "\r\n\r\n"] {
            assert_eq!(Request::parse(bad), None, "{bad}");
        }
    }

    #[test]
    fn this_computer_and_the_network_at_home_are_refused() {
        let home = TcpListener::bind("127.0.0.1:0").unwrap();
        home.set_nonblocking(true).unwrap();
        let port = home.local_addr().unwrap().port();
        let proxy = Proxy::start(Who::Pages).unwrap();
        let ask = |text: String| {
            let mut s = TcpStream::connect(("127.0.0.1", proxy.port)).unwrap();
            s.write_all(text.as_bytes()).unwrap();
            let mut answer = Vec::new();
            let _ = s.read_to_end(&mut answer);
            answer.len()
        };
        for host in ["127.0.0.1", "localhost", "[::1]", "0.0.0.0", "2130706433", "0x7f.1", "[::ffff:127.0.0.1]"] {
            assert_eq!(ask(format!("CONNECT {host}:{port} HTTP/1.1\r\n\r\n")), 0, "{host}");
            assert_eq!(ask(format!("GET http://{host}:{port}/ HTTP/1.1\r\n\r\n")), 0, "{host}");
        }
        assert!(home.accept().is_err(), "somebody arrived");
        assert!(!proxy.proved());
        assert!(ask(format!("GET http://{PROOF}/ HTTP/1.1\r\n\r\n")) > 0);
        assert!(proxy.proved());
    }

    #[test]
    fn this_computer_and_its_neighbours() {
        let near = |a: &str, bits, b: &str| near(a.parse().unwrap(), bits, b.parse().unwrap());
        assert!(near("8.8.4.4", 32, "8.8.4.4") && !near("8.8.4.4", 32, "8.8.4.5"));
        // The network of a school, where every device has an address of the internet.
        assert!(near("130.192.68.7", 22, "130.192.71.250") && !near("130.192.68.7", 22, "130.192.72.1"));
        assert!(near("130.192.68.7", 24, "130.192.68.1") && !near("130.192.68.7", 24, "8.8.8.8"));
        // A VPN with everything in it.
        assert!(!near("100.64.0.2", 0, "1.1.1.1") && !near("10.5.0.2", 1, "1.1.1.1") && near("5.5.5.5", 0, "5.5.5.5"));
        assert!(near("2a01:e11:1:ab01::1", 64, "2a01:e11:1:abff::9") && !near("2a01:e11:1:ab01::1", 64, "2a01:e11:1:ac01::1"));
        assert!(near("2a01:e11:1:ab01::1", 48, "2a01:e11:1:ac01::1") && !near("2a01:e11:1:ab01::1", 0, "2a01:e11:1:ac01::1"));
        assert!(!near("8.8.4.4", 32, "2a01:e11:1:ab01::1"));
        // Those of this computer now, and none of the internet.
        let all = networks().unwrap();
        println!("{all:?}");
        assert!(all.contains(&("127.0.0.1".parse().unwrap(), 8)));
        for (ip, bits) in all.iter().filter(|(ip, bits)| ip.is_ipv4() && (8..31).contains(bits)) {
            let IpAddr::V4(a) = ip else { continue };
            let next = SocketAddr::from((Ipv4Addr::from(u32::from(*a) ^ 1), 80));
            assert!(neighbour(&next), "{next} / {bits}");
            // The same one through a translator of the network.
            let IpAddr::V4(n) = next.ip() else { continue };
            let [w, x, y, z] = n.octets().map(u16::from);
            let through = Ipv6Addr::new(0x64, 0xff9b, 0, 0, 0, 0, w << 8 | x, y << 8 | z);
            assert!(neighbour(&SocketAddr::from((through, 80))), "{through} / {bits}");
        }
        for far in ["1.1.1.1:443", "8.8.8.8:443", "[2606:4700:4700::1111]:443"] {
            assert!(!neighbour(&far.parse().unwrap()), "{far}");
        }
    }

    #[test]
    fn videos_do_not_reach_the_network_at_home() {
        // This PC as the others at home see it. Without a network there is nothing to try.
        let here = std::net::UdpSocket::bind("0.0.0.0:0").and_then(|s| s.connect("192.0.2.1:9").and_then(|_| s.local_addr())).map(|a| a.ip());
        let Some(here) = here.ok().filter(|ip| !public(*ip) && !ip.is_loopback() && !ip.is_unspecified()) else { return };
        let home = TcpListener::bind((here, 0)).unwrap();
        home.set_nonblocking(true).unwrap();
        let port = home.local_addr().unwrap().port();
        let proxy = Proxy::start(Who::Videos).unwrap();
        let ask = |text: String| {
            let mut s = TcpStream::connect(("127.0.0.1", proxy.port)).unwrap();
            s.write_all(text.as_bytes()).unwrap();
            let mut answer = Vec::new();
            let _ = s.read_to_end(&mut answer);
            answer.len()
        };
        assert_eq!(ask(format!("CONNECT {here}:{port} HTTP/1.1\r\n\r\n")), 0);
        assert_eq!(ask(format!("GET http://{here}:{port}/ HTTP/1.1\r\n\r\n")), 0);
        assert!(home.accept().is_err(), "somebody arrived");
        // It is this program that asks, so it is heard.
        assert!(ask(format!("GET http://{PROOF}/ HTTP/1.1\r\n\r\n")) > 0);
        let at = SocketAddr::from((Ipv4Addr::LOCALHOST, proxy.port));
        drop(proxy);
        for _ in 0..50 {
            if TcpStream::connect_timeout(&at, Duration::from_millis(200)).is_err() {
                return;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        panic!("the door is still open");
    }
}
