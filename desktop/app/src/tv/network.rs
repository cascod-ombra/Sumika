use super::{Device, Home, dlna, dns};
use crate::host::Cancel;
use std::collections::{HashSet, VecDeque};
use std::io::{self, Error, ErrorKind};
use std::net::{Ipv4Addr, SocketAddr, TcpStream, UdpSocket};
use std::os::windows::io::{AsRawSocket, FromRawSocket};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread::Scope;
use std::time::{Duration, Instant};
use url::Url;
use windows::Win32::NetworkManagement::{IpHelper::*, Ndis::IfOperStatusUp};
use windows::Win32::Networking::WinSock::*;

pub(super) fn private(ip: Ipv4Addr) -> bool {
    ip.is_private() || super::LOCAL && ip.is_loopback()
}

fn addresses() -> Vec<(Ipv4Addr, u8)> {
    let mut list = vec![];
    let mut bytes = 16 * 1024;
    for _ in 0..3 {
        let mut buf = vec![0u64; (bytes as usize).div_ceil(8)];
        let mut adapter = buf.as_mut_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
        // Windows links the adapters and their unicast addresses inside this aligned buffer.
        unsafe {
            match GetAdaptersAddresses(AF_INET.0 as u32, GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER, None, Some(adapter), &mut bytes) {
                111 if bytes <= 4 << 20 => continue,
                0 => {}
                _ => break,
            }
            while let Some(a) = adapter.as_ref() {
                adapter = a.Next;
                if a.OperStatus != IfOperStatusUp || !matches!(a.IfType, 6 | 71) {
                    continue;
                }
                let name = format!("{} {}", a.Description.to_string().unwrap_or_default(), a.FriendlyName.to_string().unwrap_or_default()).to_ascii_lowercase();
                if ["vpn", "wireguard", "nordlynx", "tunnel", "tap-", "virtual", "hyper-v", "tailscale", "zerotier", "wintun", "vmware", "vethernet"]
                    .iter()
                    .any(|s| name.contains(s))
                {
                    continue;
                }
                let mut addr = a.FirstUnicastAddress;
                while let Some(u) = addr.as_ref() {
                    addr = u.Next;
                    if let Some(v) = u.Address.lpSockaddr.cast::<SOCKADDR_IN>().as_ref() {
                        let ip = Ipv4Addr::from(v.sin_addr.S_un.S_addr.to_ne_bytes());
                        if ip.is_private() && (1..=31).contains(&u.OnLinkPrefixLength) && !list.contains(&(ip, u.OnLinkPrefixLength)) {
                            list.push((ip, u.OnLinkPrefixLength))
                        }
                    }
                }
            }
        }
        break;
    }
    list
}

impl Home {
    /// Prefer the interface that already carries the video.
    pub(super) fn now(self) -> Option<Self> {
        if super::LOCAL && self.peer.is_loopback() {
            return Some(Self { local: Ipv4Addr::LOCALHOST, ..self });
        }
        self.on(&addresses())
    }

    fn on(self, list: &[(Ipv4Addr, u8)]) -> Option<Self> {
        let local = list.iter().copied()
            .filter(|&(ip, prefix)| ip != self.peer && (u32::from(ip) ^ u32::from(self.peer)) >> (32 - prefix) == 0)
            .max_by_key(|&(ip, _)| ip == self.local)?.0;
        Some(Self { local, ..self })
    }

    pub(super) fn connect(self, port: u16, seconds: u64) -> io::Result<TcpStream> {
        if !private(self.peer) || !private(self.local) {
            return Err(ErrorKind::PermissionDenied.into());
        }
        // Initialize Winsock even when this is the first socket in the process.
        drop(UdpSocket::bind((self.local, 0))?);
        let address = |ip: Ipv4Addr, port: u16| {
            let mut addr = SOCKADDR_IN { sin_family: AF_INET, sin_port: port.to_be(), ..Default::default() };
            addr.sin_addr.S_un.S_addr = u32::from_ne_bytes(ip.octets());
            addr
        };
        // TcpStream owns the socket from here on, including all error paths.
        unsafe {
            let s = socket(AF_INET.0 as i32, SOCK_STREAM, IPPROTO_TCP.0).map_err(|_| Error::last_os_error())?;
            let stream = TcpStream::from_raw_socket(s.0 as _);
            let len = size_of::<SOCKADDR_IN>() as i32;
            if bind(s, std::ptr::from_ref(&address(self.local, 0)).cast(), len) != 0 {
                return Err(Error::last_os_error());
            }
            stream.set_nonblocking(true)?;
            if connect(s, std::ptr::from_ref(&address(self.peer, port)).cast(), len) != 0 {
                if WSAGetLastError() != WSAEWOULDBLOCK {
                    return Err(Error::last_os_error());
                }
                let mut write = FD_SET { fd_count: 1, ..Default::default() };
                write.fd_array[0] = s;
                let mut error = write;
                let timeout = TIMEVAL { tv_sec: seconds.min(3) as i32, tv_usec: 0 };
                if select(0, None, Some(&mut write), Some(&mut error), Some(&timeout)) <= 0 {
                    return Err(ErrorKind::TimedOut.into());
                }
                if let Some(e) = stream.take_error()? {
                    return Err(e);
                }
            }
            stream.set_nonblocking(false)?;
            stream.set_read_timeout(Some(Duration::from_secs(seconds)))?;
            stream.set_write_timeout(Some(Duration::from_secs(seconds.min(5))))?;
            Ok(stream)
        }
    }
}

pub(super) fn connected() -> bool {
    !addresses().is_empty()
}

pub(super) fn search(cancel: Cancel, found: impl Fn(Device) + Sync) {
    std::thread::scope(|scope| {
        for (ip, prefix) in addresses() {
            let (stop, send) = (&cancel, &found);
            scope.spawn(move || {
                let _ = scan(ip, prefix, stop, send);
            });
        }
    });
}

/// Asks a few devices at a time who they are: one that does not answer must not hide the others.
fn ask_some<'s, 'e, F: Fn(Device) + Sync>(asks: &mut VecDeque<(Home, Url)>, busy: &'e AtomicUsize, scope: &'s Scope<'s, 'e>, stop: &'e Cancel, found: &'e F) {
    while busy.load(Ordering::SeqCst) < 6
        && let Some((home, url)) = asks.pop_front()
    {
        busy.fetch_add(1, Ordering::SeqCst);
        scope.spawn(move || {
            let tv = if stop.is_cancelled() { None } else { dlna::describe(home, &url) };
            if let Some(tv) = tv
                && !stop.is_cancelled()
            {
                found(tv)
            }
            busy.fetch_sub(1, Ordering::SeqCst);
        });
    }
}

fn scan(local: Ipv4Addr, prefix: u8, stop: &Cancel, found: &(impl Fn(Device) + Sync)) -> io::Result<()> {
    let busy = AtomicUsize::new(0);
    std::thread::scope(|scope| listen(local, prefix, stop, found, &busy, scope))
}

fn listen<'s, 'e>(local: Ipv4Addr, prefix: u8, stop: &'e Cancel, found: &'e (impl Fn(Device) + Sync), busy: &'e AtomicUsize, scope: &'s Scope<'s, 'e>) -> io::Result<()> {
    let mut asks = VecDeque::new();
    let s = UdpSocket::bind((local, 0))?;
    s.set_read_timeout(Some(Duration::from_millis(200)))?;
    s.set_multicast_ttl_v4(1)?;
    // Binding alone does not choose the multicast interface on Windows.
    unsafe {
        if setsockopt(SOCKET(s.as_raw_socket() as _), IPPROTO_IP.0, IP_MULTICAST_IF, Some(&local.octets())) != 0 {
            return Err(Error::last_os_error());
        }
    }
    let mut seen = HashSet::new();
    let mut buf = [0; 16384];
    let mut next = Instant::now();
    let end = next + Duration::from_secs(5);
    // Those who answered still get their turn after the end, for a while.
    while !stop.is_cancelled() && (Instant::now() < end || !asks.is_empty() && Instant::now() < end + Duration::from_secs(6)) {
        ask_some(&mut asks, busy, scope, stop, found);
        if Instant::now() >= next && next < end {
            let _ = s.send_to(dlna::SEARCH.as_bytes(), (Ipv4Addr::new(239, 255, 255, 250), 1900));
            let _ = s.send_to(&dns::query(), (Ipv4Addr::new(224, 0, 0, 251), 5353));
            next = Instant::now() + Duration::from_millis(1200);
        }
        let Ok((n, SocketAddr::V4(from))) = s.recv_from(&mut buf) else { continue };
        let peer = *from.ip();
        if peer == local || !peer.is_private() || (u32::from(peer) ^ u32::from(local)) >> (32 - prefix) != 0 || stop.is_cancelled() {
            continue;
        }
        let home = Home { local, peer };
        let data = &buf[..n];
        let tv = if from.port() == 5353 {
            dns::parse(data, home)
        } else if let Some(url) = dlna::location(data, peer)
            && seen.len() < 32
            && seen.insert(url.clone())
        {
            asks.push_back((home, url));
            None
        } else {
            None
        };
        if let Some(tv) = tv
            && !stop.is_cancelled()
        {
            found(tv)
        }
    }
    Ok(())
}

#[cfg(all(test, debug_assertions))]
pub(super) fn ask_all(list: Vec<(Home, Url)>, found: impl Fn(Device) + Sync) {
    let (mut asks, busy, stop) = (VecDeque::from(list), AtomicUsize::new(0), Cancel::default());
    std::thread::scope(|scope| {
        while !asks.is_empty() {
            ask_some(&mut asks, &busy, scope, &stop, &found);
            std::thread::sleep(Duration::from_millis(10));
        }
    });
}

#[test]
fn the_interface_of_the_tv() {
    let a = Ipv4Addr::new(192, 168, 1, 2);
    let b = Ipv4Addr::new(192, 168, 1, 3);
    let h = Home { local: a, peer: Ipv4Addr::new(192, 168, 1, 4) };
    assert_eq!(h.on(&[(a, 24), (b, 24)]), Some(h));
    assert_eq!(h.on(&[(b, 24)]).unwrap().local, b);
    assert_eq!(h.on(&[(b, 30)]), None);
    assert_eq!(h.on(&[]), None);
}
