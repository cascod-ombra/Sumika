//! JavaScript engines, one for every `QuickJs` an extension opens.

use crate::{Coded, Java};
use rquickjs::context::EvalOptions;
use rquickjs::function::{Args, Rest};
use rquickjs::{Array, CatchResultExt, Context, Ctx, Function, Object, Runtime, Value};
use std::cell::Cell;
use std::collections::HashMap;
use std::rc::Rc;
use std::sync::{Arc, LazyLock, Mutex, MutexGuard};
use std::thread::ThreadId;
use std::time::{Duration, Instant};

/// A script that never ends would hold a worker of the host for good.
const LIMIT: Duration = Duration::from_secs(30);
const MEMORY: usize = 128 << 20;
/// For functions inside functions: what the thread has left, up to this...
const MAX_STACK: usize = 8 << 20;
/// ...and without this, for what is called from there and for Java's own guard.
const SPARE_STACK: usize = 256 << 10;
const MAX_ENGINES: usize = 32;
const MAX_DEPTH: usize = 64;
/// Values and bytes of text in one answer: a short script can describe an endless one.
const MAX_ANSWER: usize = 32 << 20;

struct Engine {
    context: Context,
    until: Rc<Cell<Instant>>,
}

struct Slot {
    engine: Mutex<Option<Engine>>,
    /// The thread at work in it. A script that calls Java which calls the same engine would wait forever.
    owner: Mutex<Option<ThreadId>>,
}

// QuickJS is not tied to a thread: it only wants one at a time, which the Mutex gives. Nothing of an
// engine leaves `run`.
unsafe impl Send for Engine {}

#[derive(Default)]
struct Engines {
    last: i32,
    all: HashMap<i32, Arc<Slot>>,
}

static ENGINES: LazyLock<Mutex<Engines>> = LazyLock::new(Default::default);

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

thread_local! {
    /// The Java call this thread is serving.
    static JAVA: Cell<Option<Java>> = const { Cell::new(None) };
}

pub fn run(java: Java, what: i32, id: i32, given: &[Coded]) -> Coded {
    let before = JAVA.replace(Some(java));
    struct Back(Option<Java>);
    impl Drop for Back {
        fn drop(&mut self) {
            JAVA.set(self.0);
        }
    }
    let _back = Back(before);
    act(what, id, given).unwrap_or_else(Coded::Error)
}

fn act(what: i32, id: i32, given: &[Coded]) -> Result<Coded, String> {
    match what {
        0 => return open(),
        // Whoever is using it finishes first: the engine goes with the last holder.
        1 => {
            let gone = lock(&ENGINES).all.remove(&id);
            drop(gone);
            return Ok(Coded::Null);
        }
        _ => {}
    }
    let slot = lock(&ENGINES).all.get(&id).cloned().ok_or("this JavaScript engine is closed")?;
    let me = std::thread::current().id();
    if *lock(&slot.owner) == Some(me) {
        return Err("a script cannot use its own engine again while it runs".into());
    }
    let engine = lock(&slot.engine);
    *lock(&slot.owner) = Some(me);
    struct Free<'a>(&'a Slot);
    impl Drop for Free<'_> {
        fn drop(&mut self) {
            *lock(&self.0.owner) = None;
        }
    }
    let _free = Free(&slot);
    let e = engine.as_ref().ok_or("this JavaScript engine is closed")?;
    e.until.set(Instant::now() + LIMIT);
    let arg = |i: usize| given.get(i).map(Coded::text).unwrap_or_default();
    e.context.with(|ctx| {
        // Measured at every call: threads differ, and the engine may have been opened by another one.
        unsafe {
            let rt = rquickjs::qjs::JS_GetRuntime(ctx.as_raw().as_ptr());
            rquickjs::qjs::JS_SetMaxStackSize(rt, stack_left() as _);
            rquickjs::qjs::JS_UpdateStackTop(rt);
        }
        let done = match what {
            2 => evaluate(&ctx, arg(0), arg(1)),
            3 => bind(&ctx, id, given),
            4 => invoke(&ctx, arg(0), arg(1), given.get(2..).unwrap_or_default()),
            _ => return Err("unknown request".into()),
        };
        // Before the jobs: one that throws would take the place of this error.
        let done = done.catch(&ctx).map_err(|x| x.to_string().trim().to_string());
        // What `.then` left to do. A chain that never ends stops at the limit.
        while Instant::now() < e.until.get() && one_job(&ctx) {}
        coded(&done?).ok_or_else(|| TOO_LARGE.into())
    })
}

/// Never zero, which would mean no limit.
fn stack_left() -> usize {
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetCurrentThreadStackLimits(low: *mut usize, high: *mut usize);
    }
    let (mut low, mut high) = (0, 0);
    unsafe { GetCurrentThreadStackLimits(&mut low, &mut high) };
    let here = (&raw const low).addr();
    here.saturating_sub(low).saturating_sub(SPARE_STACK).clamp(1, MAX_STACK)
}

fn open() -> Result<Coded, String> {
    let bad = |e: rquickjs::Error| e.to_string();
    let runtime = Runtime::new().map_err(bad)?;
    runtime.set_memory_limit(MEMORY);
    let until = Rc::new(Cell::new(Instant::now() + LIMIT));
    let u = until.clone();
    runtime.set_interrupt_handler(Some(Box::new(move || Instant::now() > u.get())));
    let context = Context::full(&runtime).map_err(bad)?;
    // Its count is not made for several threads, and from the next lines on others can reach the engine.
    drop(runtime);
    let slot = Slot { engine: Mutex::new(Some(Engine { context, until })), owner: Mutex::new(None) };
    let mut all = lock(&ENGINES);
    if all.all.len() >= MAX_ENGINES {
        return Err("too many JavaScript engines are open".into());
    }
    all.last += 1;
    let id = all.last;
    all.all.insert(id, Arc::new(slot));
    Ok(Coded::Int(id))
}

fn evaluate<'js>(ctx: &Ctx<'js>, source: &str, file: &str) -> rquickjs::Result<Value<'js>> {
    let mut how = EvalOptions::default();
    how.strict = false;
    how.filename = Some(if file.is_empty() { "?" } else { file }.into());
    ctx.eval_with_options(source, how)
}

/// `name` becomes an object whose methods are those of a Java object: [name, object, method, method...].
fn bind<'js>(ctx: &Ctx<'js>, engine: i32, given: &[Coded]) -> rquickjs::Result<Value<'js>> {
    let object = Object::new(ctx.clone())?;
    let Some(Coded::Int(java)) = given.get(1) else { return Ok(Value::new_null(ctx.clone())) };
    for (i, m) in given.iter().skip(2).enumerate() {
        let java = *java;
        let f = Function::new(ctx.clone(), move |ctx: Ctx<'js>, args: Rest<Value<'js>>| -> rquickjs::Result<Value<'js>> {
            let mut left = MAX_ANSWER;
            let Some(args) = args.0.iter().map(|v| code(v, 0, &mut left)).collect::<Option<_>>().map(Coded::List) else {
                return Err(rquickjs::Exception::throw_message(&ctx, TOO_LARGE));
            };
            let Some(j) = JAVA.get() else { return Ok(Value::new_undefined(ctx)) };
            match j.call(engine, java, i as i32, &args) {
                Coded::Error(e) => Err(rquickjs::Exception::throw_message(&ctx, &e)),
                v => value(&ctx, &v),
            }
        })?;
        object.set(m.text(), f)?;
    }
    ctx.globals().set(given[0].text(), object)?;
    Ok(Value::new_null(ctx.clone()))
}

/// Calls `name.method(...)`; without a method, only says whether the object is there.
fn invoke<'js>(ctx: &Ctx<'js>, name: &str, method: &str, given: &[Coded]) -> rquickjs::Result<Value<'js>> {
    let object: Value = ctx.globals().get(name)?;
    let Some(object) = object.into_object() else {
        return Err(rquickjs::Exception::throw_type(ctx, &format!("there is no object called {name}")));
    };
    if method.is_empty() {
        return Ok(Value::new_bool(ctx.clone(), true));
    }
    let f: Value = object.get(method)?;
    let Some(f) = f.into_function() else {
        return Err(rquickjs::Exception::throw_type(ctx, &format!("{name}.{method} is not a function")));
    };
    let mut args = Args::new(ctx.clone(), given.len());
    args.this(object)?;
    for v in given {
        args.push_arg(value(ctx, v)?)?;
    }
    f.call_arg(args)
}

const TOO_LARGE: &str = "the script gave back too much";

/// To Java, or `None` if it is too much. What has no counterpart there (objects, functions) is null, as on Android.
fn coded(v: &Value) -> Option<Coded> {
    code(v, 0, &mut { MAX_ANSWER })
}

fn code(v: &Value, depth: usize, left: &mut usize) -> Option<Coded> {
    *left = left.checked_sub(size_of::<Coded>())?;
    Some(if let Some(b) = v.as_bool() {
        Coded::Bool(b)
    } else if let Some(i) = v.as_int() {
        Coded::Int(i)
    } else if let Some(d) = v.as_float() {
        Coded::Double(d)
    } else if let Some(s) = v.as_string() {
        let s = s.to_string_lossy().ok()?;
        *left = left.checked_sub(s.len())?;
        Coded::Text(s)
    } else if let Some(a) = v.as_array().filter(|_| depth < MAX_DEPTH) {
        if a.len() > *left / size_of::<Coded>() {
            return None;
        }
        let mut l = Vec::new();
        for i in 0..a.len() {
            l.push(match a.get::<Value>(i) {
                Ok(v) => code(&v, depth + 1, left)?,
                Err(_) => Coded::Null,
            });
        }
        Coded::List(l)
    } else {
        Coded::Null
    })
}

fn value<'js>(ctx: &Ctx<'js>, v: &Coded) -> rquickjs::Result<Value<'js>> {
    let ctx = ctx.clone();
    Ok(match v {
        Coded::Null | Coded::Error(_) => Value::new_null(ctx),
        Coded::Bool(b) => Value::new_bool(ctx, *b),
        Coded::Int(i) => Value::new_int(ctx, *i),
        Coded::Double(d) => Value::new_float(ctx, *d),
        Coded::Text(s) => rquickjs::String::from_str(ctx, s)?.into_value(),
        Coded::List(l) => {
            let a = Array::new(ctx.clone())?;
            for (i, v) in l.iter().enumerate() {
                a.set(i, value(&ctx, v)?)?;
            }
            a.into_value()
        }
    })
}

/// Runs one waiting job. False when none is left. One that throws has nobody to tell, and does not stop the others.
fn one_job(ctx: &Ctx) -> bool {
    use rquickjs::qjs;
    unsafe {
        let mut at = std::ptr::null_mut();
        let done = qjs::JS_ExecutePendingJob(qjs::JS_GetRuntime(ctx.as_raw().as_ptr()), &mut at);
        if done < 0 {
            ctx.catch();
        }
        done != 0
    }
}
