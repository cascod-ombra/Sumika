//! What Windows keeps for us: secrets only this person's account can open, on this computer.

use windows::Win32::Foundation::{HLOCAL, LocalFree};
use windows::Win32::Security::Cryptography::*;
use windows::core::w;

fn blob(b: &[u8]) -> CRYPT_INTEGER_BLOB {
    CRYPT_INTEGER_BLOB { cbData: b.len() as u32, pbData: b.as_ptr() as *mut u8 }
}

fn turn(from: &[u8], f: impl FnOnce(&CRYPT_INTEGER_BLOB, &mut CRYPT_INTEGER_BLOB) -> windows::core::Result<()>) -> Option<Vec<u8>> {
    let mut out = CRYPT_INTEGER_BLOB::default();
    f(&blob(from), &mut out).ok()?;
    unsafe {
        let got = std::slice::from_raw_parts_mut(out.pbData, out.cbData as usize);
        let copy = got.to_vec();
        got.fill(0);
        LocalFree(Some(HLOCAL(out.pbData as _)));
        Some(copy)
    }
}

// UI_FORBIDDEN: it fails rather than show a window.

pub fn seal(open: &[u8]) -> Option<Vec<u8>> {
    turn(open, |from, to| unsafe { CryptProtectData(from, w!("Sumika"), None, None, None, CRYPTPROTECT_UI_FORBIDDEN, to) })
}

pub fn unseal(sealed: &[u8]) -> Option<Vec<u8>> {
    turn(sealed, |from, to| unsafe { CryptUnprotectData(from, None, None, None, None, CRYPTPROTECT_UI_FORBIDDEN, to) })
}

/// 64 random letters safe in an address: as many bits as on Android.
pub fn nonce() -> Option<String> {
    const LETTERS: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    // One byte a letter: 256 is a multiple of 64, so all are as likely.
    let mut b = [0u8; 64];
    unsafe { BCryptGenRandom(None, &mut b, BCRYPT_USE_SYSTEM_PREFERRED_RNG) }.ok().ok()?;
    Some(b.iter().map(|b| LETTERS[(b & 63) as usize] as char).collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sealed_is_unreadable_and_comes_back() {
        let s = seal(b"the token").unwrap();
        assert!(!s.windows(9).any(|w| w == b"the token"));
        assert_eq!(unseal(&s).unwrap(), b"the token");
        let mut bad = s.clone();
        *bad.last_mut().unwrap() ^= 1;
        assert!(unseal(&bad).is_none() && unseal(b"").is_none() && unseal(b"plain").is_none());
    }

    #[test]
    fn nonces_differ_and_fit_an_address() {
        let (a, b) = (nonce().unwrap(), nonce().unwrap());
        assert!(a != b && a.len() == 64 && a.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_'));
    }
}
