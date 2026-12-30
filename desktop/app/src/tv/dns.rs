//! Legacy unicast replies to one PTR question. Only a TV can name itself.
use super::{Device, Home, Protocol};
use std::net::Ipv4Addr;

const SERVICE: &str = "_googlecast._tcp.local";

pub(super) fn query() -> Vec<u8> {
    let mut q = vec![0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0];
    for label in SERVICE.split('.') {
        q.push(label.len() as u8);
        q.extend(label.as_bytes());
    }
    q.extend([0, 0, 12, 0, 1]);
    q
}

struct Reader<'a> {
    data: &'a [u8],
    at: usize,
}
impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let start = self.at;
        self.at += n;
        self.data.get(start..self.at)
    }
    fn word(&mut self) -> Option<usize> {
        Some(u16::from_be_bytes(self.take(2)?.try_into().ok()?) as usize)
    }
    fn name(&mut self) -> Option<String> {
        let mut name = String::new();
        let mut resume = None;
        for _ in 0..128 {
            let at = self.at;
            let n = self.take(1)?[0] as usize;
            if n == 0 {
                self.at = resume.unwrap_or(self.at);
                return Some(name.to_ascii_lowercase());
            }
            if n >= 192 {
                let offset = (n & 63) * 256 + self.take(1)?[0] as usize;
                if offset >= at {
                    return None;
                }
                resume.get_or_insert(self.at);
                self.at = offset;
            } else {
                if n > 63 || name.len() + n >= 255 {
                    return None;
                }
                if !name.is_empty() {
                    name.push('.')
                }
                name.push_str(std::str::from_utf8(self.take(n)?).ok()?);
            }
        }
        None
    }
}

pub(super) fn parse(data: &[u8], home: Home) -> Option<Device> {
    let mut r = Reader { data, at: 2 };
    if r.word()? & 0x820f != 0x8000 {
        return None;
    }
    let questions = r.word()?;
    let records = r.word()? + r.word()? + r.word()?;
    if questions > 16 || records > 256 {
        return None;
    }
    for _ in 0..questions {
        r.name()?;
        r.take(4)?;
    }
    let (mut ptr, mut srv, mut ips, mut txt) = (vec![], vec![], vec![], vec![]);
    for _ in 0..records {
        let owner = r.name()?;
        let kind = r.word()?;
        let class = r.word()? & 0x7fff;
        let ttl = r.take(4)?;
        let n = r.word()?;
        let end = r.at + n;
        if class != 1 || ttl == [0; 4] {
            r.take(n)?;
            continue;
        }
        match kind {
            12 if owner == SERVICE => ptr.push(r.name()?),
            33 => {
                r.take(4)?;
                let port = r.word()?;
                srv.push((owner, r.name()?, port));
            }
            1 if n == 4 => ips.push((owner, Ipv4Addr::from(<[u8; 4]>::try_from(r.take(4)?).ok()?))),
            16 => {
                let (mut name, mut model, mut id, mut screen) = (String::new(), String::new(), String::new(), true);
                while r.at < end {
                    let len = r.take(1)?[0] as usize;
                    if let Ok(s) = std::str::from_utf8(r.take(len)?)
                        && let Some((k, v)) = s.split_once('=')
                    {
                        let value = v.trim().chars().filter(|c| !c.is_control()).collect::<String>();
                        match k {
                            "fn" => name = value,
                            "md" => model = value,
                            "id" => id = value,
                            // What it can do: the first bit is showing pictures. Speakers cannot.
                            "ca" => screen = value.parse::<u64>().map_or(true, |n| n & 1 != 0),
                            _ => {}
                        }
                    }
                }
                if screen {
                    txt.push((owner, name, model, id));
                }
            }
            _ => {
                r.take(n)?;
            }
        }
        if r.at != end {
            return None;
        }
    }
    let (instance, _, port) = srv.iter().find(|(i, h, p)| *p != 0 && ptr.contains(i) && ips.iter().any(|(a, ip)| a == h && *ip == home.peer))?;
    let (_, name, model, id) = txt.into_iter().find(|t| t.0 == *instance)?;
    Some(Device {
        home,
        id,
        name: if !name.is_empty() {
            name
        } else if !model.is_empty() {
            model
        } else {
            home.peer.to_string()
        },
        protocol: Protocol::Cast(*port as u16),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn compressed_and_cut() {
        let home = Home { local: [192, 168, 0, 2].into(), peer: [192, 168, 0, 3].into() };
        let mut d = query();
        d[2] = 0x84;
        d[7] = 4;
        let mut record = |offset: u8, kind: u8, b: &[u8]| {
            let start = d.len() as u8 + 12;
            d.extend([192, offset, 0, kind, 0, 1, 0, 0, 0, 30, 0, b.len() as u8]);
            d.extend(b);
            start
        };
        let i = record(12, 12, b"\x01x\xc0\x0c");
        let host = record(i, 33, b"\0\0\0\0\x1f\x49\x02tv\x05local\0") + 6;
        record(host, 1, &home.peer.octets());
        record(i, 16, b"\x07fn=Room\x04md=M\x04id=Z");
        let tv = parse(&d, home).unwrap();
        assert_eq!((tv.name.as_str(), tv.id.as_str()), ("Room", "Z"));
        let mut speaker = d.clone();
        let n = speaker.len() - 18;
        speaker[n..].copy_from_slice(b"\x07fn=Room\x04ca=4\x04id=Z");
        assert!(parse(&speaker, home).is_none());
        for n in 0..d.len() {
            assert!(parse(&d[..n], home).is_none())
        }
        d[i as usize + 3] = i;
        assert!(parse(&d, home).is_none());
        assert!(Reader { data: &[192, 0], at: 0 }.name().is_none());
    }
}
