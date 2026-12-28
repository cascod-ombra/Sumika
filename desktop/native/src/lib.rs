//! What Java lacks and extensions expect: WebP pictures, PDF pages and a small JavaScript engine (QuickJS).
//! Loaded by the extension host, inside its container, the first time an extension asks for it.
//!
//! Java talks to it with three functions of `sumika.Native` and passes only arrays: values travel as
//! bytes (see `Coded`). Engines are known by number, so a made-up one is refused and not followed.

mod js;
mod pdf;
mod webp;

use jni_sys::{JNIEnv, jbyteArray, jclass, jint, jintArray, jobjectArray, jsize};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

/// A value on its way between Java and JavaScript.
#[derive(Clone, Debug, PartialEq)]
pub enum Coded {
    Null,
    Bool(bool),
    Int(i32),
    Double(f64),
    Text(String),
    List(Vec<Coded>),
    /// Something went wrong: what to say.
    Error(String),
}

impl Coded {
    pub fn write(&self, to: &mut Vec<u8>) {
        let text = |tag: u8, s: &str, to: &mut Vec<u8>| {
            to.push(tag);
            to.extend((s.len() as u32).to_be_bytes());
            to.extend(s.as_bytes());
        };
        match self {
            Coded::Null => to.push(b'n'),
            Coded::Bool(b) => to.push(if *b { b't' } else { b'f' }),
            Coded::Int(i) => {
                to.push(b'i');
                to.extend(i.to_be_bytes());
            }
            Coded::Double(d) => {
                to.push(b'd');
                to.extend(d.to_be_bytes());
            }
            Coded::Text(s) => text(b's', s, to),
            Coded::Error(s) => text(b'e', s, to),
            Coded::List(l) => {
                to.push(b'a');
                to.extend((l.len() as u32).to_be_bytes());
                l.iter().for_each(|v| v.write(to));
            }
        }
    }

    pub fn read(from: &mut &[u8]) -> Option<Coded> {
        Self::read_in(from, 0)
    }

    fn read_in(from: &mut &[u8], depth: u32) -> Option<Coded> {
        fn take<'a>(from: &mut &'a [u8], n: usize) -> Option<&'a [u8]> {
            let (a, b) = from.split_at_checked(n)?;
            *from = b;
            Some(a)
        }
        let size = |from: &mut &[u8]| Some(u32::from_be_bytes(take(from, 4)?.try_into().ok()?) as usize);
        Some(match take(from, 1)?[0] {
            b'n' => Coded::Null,
            b't' => Coded::Bool(true),
            b'f' => Coded::Bool(false),
            b'i' => Coded::Int(i32::from_be_bytes(take(from, 4)?.try_into().ok()?)),
            b'd' => Coded::Double(f64::from_be_bytes(take(from, 8)?.try_into().ok()?)),
            t @ (b's' | b'e') => {
                let n = size(from)?;
                let s = String::from_utf8_lossy(take(from, n)?).into_owned();
                if t == b's' { Coded::Text(s) } else { Coded::Error(s) }
            }
            b'a' if depth < 64 => {
                let n = size(from)?;
                (0..n).map(|_| Self::read_in(from, depth + 1)).collect::<Option<_>>().map(Coded::List)?
            }
            _ => return None,
        })
    }

    pub fn text(&self) -> &str {
        if let Coded::Text(s) = self { s } else { "" }
    }
}

/// The Java side of a call, valid until the call returns.
#[derive(Clone, Copy)]
pub struct Java {
    env: *mut JNIEnv,
    class: jclass,
}

impl Java {
    unsafe fn bytes(&self, a: jbyteArray) -> Vec<u8> {
        if a.is_null() {
            return Vec::new();
        }
        unsafe {
            let f = &**self.env;
            let mut v = vec![0u8; (f.v1_1.GetArrayLength)(self.env, a) as usize];
            (f.v1_1.GetByteArrayRegion)(self.env, a, 0, v.len() as jsize, v.as_mut_ptr().cast());
            v
        }
    }

    /// Null, with an OutOfMemoryError waiting in Java, when there is no room.
    unsafe fn array(&self, v: &[u8]) -> jbyteArray {
        unsafe {
            let f = &**self.env;
            let Ok(n) = jsize::try_from(v.len()) else { return null_mut() };
            let a = (f.v1_1.NewByteArray)(self.env, n);
            if !a.is_null() {
                (f.v1_1.SetByteArrayRegion)(self.env, a, 0, n, v.as_ptr().cast());
            }
            a
        }
    }

    unsafe fn ints(&self, v: &[i32]) -> jintArray {
        unsafe {
            let f = &**self.env;
            let Ok(n) = jsize::try_from(v.len()) else { return null_mut() };
            let a = (f.v1_1.NewIntArray)(self.env, n);
            if !a.is_null() {
                (f.v1_1.SetIntArrayRegion)(self.env, a, 0, n, v.as_ptr());
            }
            a
        }
    }

    /// JavaScript calls a Java object: `Native.called(engine, object, method, arguments)`.
    pub fn call(&self, engine: i32, object: i32, method: i32, args: &Coded) -> Coded {
        let failed = || Coded::Error("Java did not answer".into());
        let mut b = Vec::new();
        args.write(&mut b);
        unsafe {
            let f = &**self.env;
            let id = (f.v1_1.GetStaticMethodID)(self.env, self.class, c"called".as_ptr(), c"(III[B)[B".as_ptr());
            if id.is_null() {
                (f.v1_1.ExceptionClear)(self.env);
                return failed();
            }
            let a = self.array(&b);
            if a.is_null() {
                (f.v1_1.ExceptionClear)(self.env);
                return failed();
            }
            let given = [jni_sys::jvalue { i: engine }, jni_sys::jvalue { i: object }, jni_sys::jvalue { i: method }, jni_sys::jvalue { l: a }];
            let r = (f.v1_1.CallStaticObjectMethodA)(self.env, self.class, id, given.as_ptr());
            let threw = (f.v1_1.ExceptionOccurred)(self.env);
            if !threw.is_null() {
                (f.v1_1.ExceptionClear)(self.env);
                (f.v1_1.DeleteLocalRef)(self.env, threw);
                return failed();
            }
            let answer = self.bytes(r);
            // A script can call thousands of times before Java frees these by itself.
            (f.v1_1.DeleteLocalRef)(self.env, a);
            (f.v1_1.DeleteLocalRef)(self.env, r);
            Coded::read(&mut answer.as_slice()).unwrap_or_else(failed)
        }
    }
}

/// `static native byte[] js(int what, int engine, byte[] given)`
#[unsafe(no_mangle)]
pub extern "system" fn Java_sumika_Native_js(env: *mut JNIEnv, class: jclass, what: jint, engine: jint, given: jbyteArray) -> jbyteArray {
    let java = Java { env, class };
    let done = catch_unwind(AssertUnwindSafe(|| {
        let given = unsafe { java.bytes(given) };
        let Some(Coded::List(given)) = Coded::read(&mut given.as_slice()) else { return Coded::Error("unreadable request".into()) };
        js::run(java, what, engine, &given)
    }))
    .unwrap_or_else(|_| Coded::Error("the JavaScript engine failed".into()));
    let mut b = Vec::new();
    done.write(&mut b);
    unsafe { java.array(&b) }
}

/// `static native int[] webp(byte[] file)`: width, height, then every pixel as ARGB. Null if it is broken.
#[unsafe(no_mangle)]
pub extern "system" fn Java_sumika_Native_webp(env: *mut JNIEnv, class: jclass, file: jbyteArray) -> jintArray {
    let java = Java { env, class };
    let Ok(Some(pixels)) = catch_unwind(AssertUnwindSafe(|| webp::decode(&unsafe { java.bytes(file) }))) else { return null_mut() };
    unsafe { java.ints(&pixels) }
}

/// `static native int[] pdf(int what, int document, int page, int width, int height, byte[] some, String[] failed)`:
/// see `pdf::step`. Null, with the reason in `failed`, if it did not work.
#[unsafe(no_mangle)]
pub extern "system" fn Java_sumika_Native_pdf(
    env: *mut JNIEnv, class: jclass, what: jint, document: jint, page: jint, width: jint, height: jint, some: jbyteArray, failed: jobjectArray,
) -> jintArray {
    let java = Java { env, class };
    let done = catch_unwind(AssertUnwindSafe(|| pdf::step(what, document, page, (width, height), || unsafe { java.bytes(some) })));
    match done.unwrap_or_else(|_| Err("The PDF reader failed.".into())) {
        Ok(v) => unsafe { java.ints(&v) },
        Err(e) => unsafe {
            let f = &**env;
            let e: Vec<u16> = e.encode_utf16().collect();
            let text = (f.v1_1.NewString)(env, e.as_ptr(), e.len() as jsize);
            if !text.is_null() && !failed.is_null() {
                (f.v1_1.SetObjectArrayElement)(env, failed, 0, text);
            }
            null_mut()
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn values_come_back_the_same_and_rubbish_is_refused() {
        let v = Coded::List(vec![Coded::Null, Coded::Bool(true), Coded::Int(-7), Coded::Double(0.1), Coded::Text("日本 é".into()), Coded::List(vec![])]);
        let mut b = Vec::new();
        v.write(&mut b);
        assert_eq!(Coded::read(&mut b.as_slice()), Some(v));
        for n in 0..b.len() {
            assert_eq!(Coded::read(&mut &b[..n]), None);
        }
        assert_eq!(Coded::read(&mut [b'a', 255, 255, 255, 255].as_slice()), None);
        assert_eq!(Coded::read(&mut [b'a', 0, 0, 0, 1].repeat(100_000).as_slice()), None);
    }
}
