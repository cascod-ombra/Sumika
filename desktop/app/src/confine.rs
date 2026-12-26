//! Runs a program in a Windows AppContainer: the same fence Windows puts around browser tabs. Extensions
//! are code from strangers, so the process that runs them can read only the folders it is given, write
//! only in a few of them, use the internet but not the programs on this computer, and start nothing else.
//! On networks Windows calls public it could still reach the devices at home: `Sandbox.kt` refuses that.
//! If the fence cannot be put up, the program does not start.

use std::ffi::OsStr;
use std::fs::File;
use std::io::{Error, ErrorKind, Read, Result};
use std::os::windows::ffi::{OsStrExt, OsStringExt};
use std::os::windows::fs::OpenOptionsExt;
use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::time::Duration;
use windows::Win32::Foundation::*;
use windows::Win32::Security::Authorization::*;
use windows::Win32::Security::Isolation::*;
use windows::Win32::Security::*;
use windows::Win32::Storage::FileSystem::*;
use windows::Win32::System::JobObjects::*;
use windows::Win32::System::Pipes::CreatePipe;
use windows::Win32::System::StationsAndDesktops::*;
use windows::Win32::System::Threading::*;
use windows::core::{PCWSTR, PWSTR, w};

const NAME: PCWSTR = w!("Sumika.Extensions");
/// Memory the process may take in all, Java's own included.
const MAX_MEMORY: usize = 1 << 30;
/// Largest file taken from it. The program has a limit of its own, but is not trusted.
const MAX_FILE: u64 = 128 << 20;

pub struct Folder {
    path: PathBuf,
    write: bool,
}

impl Folder {
    pub fn read(path: &Path) -> Folder {
        Folder { path: path.into(), write: false }
    }
    pub fn write(path: &Path) -> Folder {
        Folder { path: path.into(), write: true }
    }
}

/// The running program. It ends when this is dropped, also if Sumika crashes.
pub struct Confined {
    process: OwnedHandle,
    _job: Option<OwnedHandle>,
}

impl Confined {
    pub fn kill(&self) {
        let _ = unsafe { TerminateProcess(HANDLE(self.process.as_raw_handle()), 1) };
    }
}

/// Held while starting any program: handles meant for one must not be inherited by another.
pub fn starting() -> MutexGuard<'static, ()> {
    static ONE: Mutex<()> = Mutex::new(());
    ONE.lock().unwrap_or_else(|e| e.into_inner())
}

fn wide(s: impl AsRef<OsStr>) -> Vec<u16> {
    s.as_ref().encode_wide().chain([0]).collect()
}

fn check(e: WIN32_ERROR) -> Result<()> {
    if e.is_ok() { Ok(()) } else { Err(Error::from_raw_os_error(e.0 as i32)) }
}

/// The identity of the container, the same at every start.
struct Sid(PSID);

impl Drop for Sid {
    fn drop(&mut self) {
        unsafe { FreeSid(self.0) };
    }
}

fn container() -> Result<Sid> {
    unsafe {
        let made = CreateAppContainerProfile(NAME, w!("Sumika extensions"), w!("Runs Sumika's extensions apart from the rest"), None);
        Ok(Sid(match made {
            Ok(s) => s,
            // It is there from the last time.
            Err(e) if e.code() == ERROR_ALREADY_EXISTS.to_hresult() => DeriveAppContainerSidFromAppContainerName(NAME)?,
            Err(e) => return Err(e.into()),
        }))
    }
}

/// A window station holds a clipboard and desktops. The container does not run on the one of the person, and may not open
/// it: where it is there is no clipboard of theirs and no window, also when the limits of `job` cannot be used.
/// This is its name, as Windows wants it, with the desktop.
///
/// Making it moves the whole program there for a moment, so `main` asks for it before there is any other thread.
/// It lasts as long as Sumika. Without it the container starts on the one of the person, held by the job and by
/// `Sandbox.kt`; it may not start at all when that one was closed to it before.
pub fn station() -> Option<&'static [u16]> {
    static ONE: OnceLock<Option<Vec<u16>>> = OnceLock::new();
    ONE.get_or_init(|| make_station().inspect_err(|e| eprintln!("No window station for the extensions: {e}")).ok()).as_deref()
}

fn make_station() -> Result<Vec<u16>> {
    unsafe {
        let sid = container()?;
        let mut text = PWSTR::null();
        ConvertSidToStringSidW(sid.0, &mut text)?;
        let who = text.to_string();
        LocalFree(Some(HLOCAL(text.0.cast())));
        // All to the person, and to the container what using a desktop takes, but not changing who may.
        let rights = wide(format!("D:(A;;GA;;;OW)(A;;GA;;;SY)(A;;0x201ff;;;{})", who.map_err(Error::other)?));
        let mut descriptor = PSECURITY_DESCRIPTOR::default();
        ConvertStringSecurityDescriptorToSecurityDescriptorW(PCWSTR(rights.as_ptr()), SDDL_REVISION_1, &mut descriptor, None)?;
        let with = |d: *mut std::ffi::c_void| SECURITY_ATTRIBUTES { nLength: size_of::<SECURITY_ATTRIBUTES>() as u32, lpSecurityDescriptor: d, bInheritHandle: false.into() };
        let made = (|| {
            let ours = GetProcessWindowStation()?;
            // Only an administrator may choose the name, and there is one without a name for each sign-in: browsers keep
            // their pages on it too. So it gets the same rights they give it, those of the one of the person.
            let mut size = 0;
            let _ = GetUserObjectSecurity(HANDLE(ours.0), &DACL_SECURITY_INFORMATION.0, None, 0, &mut size);
            let mut same = vec![0u64; size as usize / 8 + 1];
            GetUserObjectSecurity(HANDLE(ours.0), &DACL_SECURITY_INFORMATION.0, Some(PSECURITY_DESCRIPTOR(same.as_mut_ptr().cast())), size, &mut size)?;
            let station = CreateWindowStationW(PCWSTR::null(), 0, GENERIC_READ.0 | WRITE_DAC.0 | 0x8 /* WINSTA_CREATEDESKTOP */, Some(&with(same.as_mut_ptr().cast())))?;
            SetProcessWindowStation(station)?;
            let desktop = CreateDesktopW(w!("SumikaExtensions"), None, None, DESKTOP_CONTROL_FLAGS(0), GENERIC_ALL.0, Some(&with(descriptor.0)));
            SetProcessWindowStation(ours)?;
            // Never closed: they would go with the last program that uses them.
            desktop?;
            // Whoever made it copied the rights of the one of the person, which may have been closed to us before.
            rights_of(station, sid.0, true)?;
            let person = OpenWindowStationW(w!("WinSta0"), false, READ_CONTROL.0 | WRITE_DAC.0)?;
            let closed = rights_of(person, sid.0, false);
            let _ = CloseWindowStation(person);
            closed?;
            let mut name = [0u16; 256];
            GetUserObjectInformationW(HANDLE(station.0), UOI_NAME, Some(name.as_mut_ptr().cast()), size_of_val(&name) as u32, None)?;
            let end = name.iter().position(|c| *c == 0).unwrap_or(name.len());
            Ok(name[..end].iter().copied().chain("\\SumikaExtensions\0".encode_utf16()).collect())
        })();
        LocalFree(Some(HLOCAL(descriptor.0)));
        made
    }
}

/// Opens a window station to the container, or closes it. Windows opens the one of the person to every container,
/// clipboard included: this says no to ours only, and lasts until the person signs out.
fn rights_of(station: HWINSTA, sid: PSID, open: bool) -> Result<()> {
    const DENIED: u8 = 1; // ACCESS_DENIED_ACE_TYPE
    unsafe {
        let at = HANDLE(station.0);
        let (mut acl, mut descriptor) = (std::ptr::null_mut(), PSECURITY_DESCRIPTOR::default());
        check(GetSecurityInfo(at, SE_WINDOW_OBJECT, DACL_SECURITY_INFORMATION, None, None, Some(&mut acl), None, Some(&mut descriptor)))?;
        let result = (|| {
            // What was said before of the container goes: a no would win over the yes.
            for i in (0..acl.as_ref().map_or(0, |a: &ACL| a.AceCount as u32)).rev() {
                let mut ace = std::ptr::null_mut();
                GetAce(acl, i, &mut ace)?;
                let ace = ace.cast::<ACCESS_DENIED_ACE>();
                if (*ace).Header.AceType == DENIED && EqualSid(PSID((&raw mut (*ace).SidStart).cast()), sid).is_ok() {
                    DeleteAce(acl, i)?;
                }
            }
            if open {
                // The rights Windows gives to every container are there already.
                return check(SetSecurityInfo(at, SE_WINDOW_OBJECT, DACL_SECURITY_INFORMATION, None, None, Some(acl), None));
            }
            let entry = EXPLICIT_ACCESS_W {
                grfAccessPermissions: 0x37f /* WINSTA_ALL_ACCESS */ | STANDARD_RIGHTS_REQUIRED.0,
                grfAccessMode: DENY_ACCESS,
                grfInheritance: NO_INHERITANCE,
                Trustee: TRUSTEE_W { TrusteeForm: TRUSTEE_IS_SID, ptstrName: PWSTR(sid.0.cast()), ..Default::default() },
            };
            let mut new = std::ptr::null_mut();
            check(SetEntriesInAclW(Some(&[entry]), Some(acl), &mut new))?;
            let r = check(SetSecurityInfo(at, SE_WINDOW_OBJECT, DACL_SECURITY_INFORMATION, None, None, Some(new), None));
            LocalFree(Some(HLOCAL(new.cast())));
            r
        })();
        LocalFree(Some(HLOCAL(descriptor.0)));
        result
    }
}

/// Lets the container into a folder. Rights are added once and stay on the folder.
fn allow(folder: &Folder, sid: PSID) -> Result<()> {
    let path = wide(&folder.path);
    let trustee = TRUSTEE_W { TrusteeForm: TRUSTEE_IS_SID, ptstrName: PWSTR(sid.0.cast()), ..Default::default() };
    let read = (FILE_GENERIC_READ | FILE_GENERIC_EXECUTE).0;
    // In the folder itself: new files, but no deleting or renaming the folder.
    let here = if folder.write { read | (FILE_ADD_FILE | FILE_ADD_SUBDIRECTORY).0 } else { read };
    let below = if folder.write { read | (FILE_GENERIC_WRITE | DELETE).0 } else { read };
    unsafe {
        let (mut acl, mut descriptor) = (std::ptr::null_mut(), PSECURITY_DESCRIPTOR::default());
        check(GetNamedSecurityInfoW(PCWSTR(path.as_ptr()), SE_FILE_OBJECT, DACL_SECURITY_INFORMATION, None, None, Some(&mut acl), None, &mut descriptor))?;
        let mut has = 0;
        let known = GetEffectiveRightsFromAclW(acl, &trustee, &mut has).is_ok() && has == here;
        let mut result = Ok(());
        if !known {
            let entry = |rights, inheritance| EXPLICIT_ACCESS_W {
                grfAccessPermissions: rights,
                grfAccessMode: GRANT_ACCESS,
                grfInheritance: inheritance,
                Trustee: trustee,
            };
            let entries = [
                entry(here, NO_INHERITANCE),
                entry(below, SUB_CONTAINERS_AND_OBJECTS_INHERIT | INHERIT_ONLY_ACE),
            ];
            let mut new = std::ptr::null_mut();
            result = check(SetEntriesInAclW(Some(&entries), Some(acl), &mut new)).and_then(|_| {
                let r = check(SetNamedSecurityInfoW(PCWSTR(path.as_ptr()), SE_FILE_OBJECT, DACL_SECURITY_INFORMATION, None, None, Some(new), None));
                LocalFree(Some(HLOCAL(new.cast())));
                r
            });
        }
        LocalFree(Some(HLOCAL(descriptor.0)));
        // Installed for every user, the program's own folders cannot be changed, but Windows
        // already lets every container read them.
        if folder.write { result } else { Ok(()) }
    }
}

fn job(ui_limits: bool) -> Result<OwnedHandle> {
    unsafe {
        let job = OwnedHandle::from_raw_handle(CreateJobObjectW(None, PCWSTR::null())?.0);
        let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
        limits.BasicLimitInformation.LimitFlags =
            JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS | JOB_OBJECT_LIMIT_PROCESS_MEMORY | JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION;
        limits.BasicLimitInformation.ActiveProcessLimit = 1;
        limits.ProcessMemoryLimit = MAX_MEMORY;
        let h = HANDLE(job.as_raw_handle());
        SetInformationJobObject(h, JobObjectExtendedLimitInformation, (&raw const limits).cast(), size_of_val(&limits) as u32)?;
        if !ui_limits {
            return Ok(job);
        }
        // No clipboard, no reaching the windows of other programs, no shutting Windows down.
        let ui = JOBOBJECT_BASIC_UI_RESTRICTIONS {
            UIRestrictionsClass: JOB_OBJECT_UILIMIT_HANDLES
                | JOB_OBJECT_UILIMIT_READCLIPBOARD
                | JOB_OBJECT_UILIMIT_WRITECLIPBOARD
                | JOB_OBJECT_UILIMIT_SYSTEMPARAMETERS
                | JOB_OBJECT_UILIMIT_DISPLAYSETTINGS
                | JOB_OBJECT_UILIMIT_GLOBALATOMS
                | JOB_OBJECT_UILIMIT_DESKTOP
                | JOB_OBJECT_UILIMIT_EXITWINDOWS,
        };
        SetInformationJobObject(h, JobObjectBasicUIRestrictions, (&raw const ui).cast(), size_of_val(&ui) as u32)?;
        Ok(job)
    }
}

/// A pipe: (end for the program, end for us). Only the first can be inherited.
fn pipe(program_reads: bool) -> Result<(File, File)> {
    unsafe {
        let (mut r, mut w) = (HANDLE::default(), HANDLE::default());
        CreatePipe(&mut r, &mut w, None, 0)?;
        let (r, w) = (File::from_raw_handle(r.0), File::from_raw_handle(w.0));
        let (theirs, ours) = if program_reads { (r, w) } else { (w, r) };
        inherit(&theirs)?;
        Ok((theirs, ours))
    }
}

fn inherit(f: &File) -> Result<()> {
    unsafe { SetHandleInformation(HANDLE(f.as_raw_handle()), HANDLE_FLAG_INHERIT.0, HANDLE_FLAG_INHERIT) }.map_err(Into::into)
}

/// What the program finds in its environment: nothing about the person using the computer.
fn environment(temp: &Path) -> Vec<u16> {
    let root = std::env::var_os("SystemRoot").unwrap_or_else(|| r"C:\Windows".into());
    let mut path = root.clone();
    path.push(r"\System32");
    let mut vars = vec![("PATH", path), ("SystemRoot", root), ("TEMP", temp.into()), ("TMP", temp.into())];
    // Windows wants it to start a container, and replaces it with the container's own folder.
    vars.extend(std::env::var_os("LOCALAPPDATA").map(|v| ("LOCALAPPDATA", v)));
    if cfg!(feature = "testkit") {
        vars.extend(std::env::var_os("JAVA_TOOL_OPTIONS").map(|v| ("JAVA_TOOL_OPTIONS", v)));
    }
    let mut block = Vec::new();
    for (name, value) in vars {
        block.extend(name.encode_utf16().chain([b'=' as u16]).chain(value.encode_wide()).chain([0]));
    }
    block.push(0);
    block
}

struct Attributes(Vec<usize>);

impl Attributes {
    fn new(n: u32) -> Result<Attributes> {
        let mut size = 0;
        unsafe {
            let _ = InitializeProcThreadAttributeList(None, n, None, &mut size);
            let mut a = Attributes(vec![0; size.div_ceil(size_of::<usize>())]);
            InitializeProcThreadAttributeList(Some(a.list()), n, None, &mut size)?;
            Ok(a)
        }
    }
    fn list(&mut self) -> LPPROC_THREAD_ATTRIBUTE_LIST {
        LPPROC_THREAD_ATTRIBUTE_LIST(self.0.as_mut_ptr().cast())
    }
    /// `value` must live until the process is created.
    fn set<T>(&mut self, which: u32, value: &[T]) -> Result<()> {
        unsafe { UpdateProcThreadAttribute(self.list(), 0, which as usize, Some(value.as_ptr().cast()), size_of_val(value), None, None) }.map_err(Into::into)
    }
}

impl Drop for Attributes {
    fn drop(&mut self) {
        unsafe { DeleteProcThreadAttributeList(self.list()) };
    }
}

/// Starts `exe` in the container and returns it with its input and output. `log` gets its errors.
pub fn spawn(exe: &Path, args: &[PathBuf], temp: &Path, folders: &[Folder], log: File) -> Result<(Confined, File, File)> {
    // Windows cannot put a job with limits on the desktop inside another, and some launchers start
    // programs in a job of their own. The container is the same every time; only the extra limits go.
    let unsupported = |e: &Error| e.raw_os_error().is_some_and(|c| c == ERROR_NOT_SUPPORTED.0 as i32 || c == ERROR_NOT_SUPPORTED.to_hresult().0);
    let mut last = start(exe, args, temp, folders, &log, Some(job(true)?));
    if last.as_ref().is_err_and(unsupported) {
        last = start(exe, args, temp, folders, &log, Some(job(false)?));
    }
    if last.as_ref().is_err_and(unsupported) {
        last = start(exe, args, temp, folders, &log, None);
    }
    last
}

fn start(exe: &Path, args: &[PathBuf], temp: &Path, folders: &[Folder], log: &File, job: Option<OwnedHandle>) -> Result<(Confined, File, File)> {
    let sid = container()?;
    for f in folders {
        allow(f, sid.0)?;
    }
    // The internet, not the other programs on this computer.
    let mut internet = [0u64; SECURITY_MAX_SID_SIZE as usize / 8 + 1];
    let internet_sid = PSID(internet.as_mut_ptr().cast());
    let mut size = size_of_val(&internet) as u32;
    unsafe { CreateWellKnownSid(WinCapabilityInternetClientSid, None, Some(internet_sid), &mut size)? };
    let mut capabilities = [SID_AND_ATTRIBUTES { Sid: internet_sid, Attributes: 4 /* SE_GROUP_ENABLED */ }];
    let security = [SECURITY_CAPABILITIES {
        AppContainerSid: sid.0,
        Capabilities: capabilities.as_mut_ptr(),
        CapabilityCount: capabilities.len() as u32,
        Reserved: 0,
    }];

    let _alone = starting();
    let (stdin, to_stdin) = pipe(true)?;
    let (stdout, from_stdout) = pipe(false)?;
    inherit(log)?;
    let handles = [&stdin, &stdout, log].map(|f| HANDLE(f.as_raw_handle()));
    let jobs: Vec<HANDLE> = job.iter().map(|j| HANDLE(j.as_raw_handle())).collect();
    let no_programs = [1u32]; // PROCESS_CREATION_CHILD_PROCESS_RESTRICTED
    let mut attributes = Attributes::new(4)?;
    attributes.set(PROC_THREAD_ATTRIBUTE_CHILD_PROCESS_POLICY, &no_programs)?;
    attributes.set(PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES, &security)?;
    attributes.set(PROC_THREAD_ATTRIBUTE_HANDLE_LIST, &handles)?;
    if !jobs.is_empty() {
        attributes.set(PROC_THREAD_ATTRIBUTE_JOB_LIST, &jobs)?;
    }

    let mut line = Vec::new();
    for a in std::iter::once(exe).chain(args.iter().map(|a| a.as_path())) {
        // Windows forbids quotes in paths, and no argument ends with a backslash.
        line.push(b'"' as u16);
        line.extend(a.as_os_str().encode_wide());
        line.extend([b'"' as u16, b' ' as u16]);
    }
    line.push(0);
    let environment = environment(temp);
    let mut info = STARTUPINFOEXW { lpAttributeList: attributes.list(), ..Default::default() };
    info.StartupInfo.cb = size_of::<STARTUPINFOEXW>() as u32;
    info.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
    [info.StartupInfo.hStdInput, info.StartupInfo.hStdOutput, info.StartupInfo.hStdError] = handles;
    let mut desktop = station().map(<[u16]>::to_vec);
    info.StartupInfo.lpDesktop = desktop.as_mut().map_or(PWSTR::null(), |d| PWSTR(d.as_mut_ptr()));
    let mut p = PROCESS_INFORMATION::default();
    unsafe {
        CreateProcessW(
            PCWSTR(wide(exe).as_ptr()),
            Some(PWSTR(line.as_mut_ptr())),
            None,
            None,
            true,
            DETACHED_PROCESS | EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT,
            Some(environment.as_ptr().cast()),
            PCWSTR(wide(temp).as_ptr()),
            &info.StartupInfo,
            &mut p,
        )?;
        drop(OwnedHandle::from_raw_handle(p.hThread.0));
        Ok((Confined { process: OwnedHandle::from_raw_handle(p.hProcess.0), _job: job }, to_stdin, from_stdout))
    }
}

/// A copy of Sumika that shows nothing: it runs on a desktop of its own, which is never on screen, so whatever
/// it opens cannot be seen or take the keyboard. It is not in the container, but what it starts ends with it.
pub struct Hidden {
    job: OwnedHandle,
    desktop: HDESK,
}

// A handle to a desktop can be used and closed by any thread.
unsafe impl Send for Hidden {}

impl Drop for Hidden {
    fn drop(&mut self) {
        unsafe {
            let _ = TerminateJobObject(HANDLE(self.job.as_raw_handle()), 1);
            let _ = CloseDesktop(self.desktop);
        }
    }
}

/// Every hidden desktop has a name that begins like this: the copy refuses to work on another one.
pub const HIDDEN: &str = "SumikaPages";

/// `args` hold no quotes and do not end with a backslash. `memory` is for the program and all it starts.
pub fn hidden(args: &[&OsStr], processes: u32, memory: usize) -> Result<(Hidden, File, File)> {
    static NUMBER: AtomicU32 = AtomicU32::new(0);
    let exe = std::env::current_exe()?;
    let mut name = wide(format!("{HIDDEN}-{}-{}", std::process::id(), NUMBER.fetch_add(1, Ordering::Relaxed)));
    unsafe {
        let job = OwnedHandle::from_raw_handle(CreateJobObjectW(None, PCWSTR::null())?.0);
        let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
        limits.BasicLimitInformation.LimitFlags =
            JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS | JOB_OBJECT_LIMIT_JOB_MEMORY | JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION;
        limits.BasicLimitInformation.ActiveProcessLimit = processes;
        limits.JobMemoryLimit = memory;
        SetInformationJobObject(HANDLE(job.as_raw_handle()), JobObjectExtendedLimitInformation, (&raw const limits).cast(), size_of_val(&limits) as u32)?;
        let desktop = CreateDesktopW(PCWSTR(name.as_ptr()), None, None, DESKTOP_CONTROL_FLAGS(0), GENERIC_ALL.0, None)?;

        let started = (|| {
            let _alone = starting();
            let (stdin, to_stdin) = pipe(true)?;
            let (stdout, from_stdout) = pipe(false)?;
            let handles = [&stdin, &stdout].map(|f| HANDLE(f.as_raw_handle()));
            let jobs = [HANDLE(job.as_raw_handle())];
            let mut attributes = Attributes::new(2)?;
            attributes.set(PROC_THREAD_ATTRIBUTE_HANDLE_LIST, &handles)?;
            attributes.set(PROC_THREAD_ATTRIBUTE_JOB_LIST, &jobs)?;
            let mut line = Vec::new();
            for a in std::iter::once(exe.as_os_str()).chain(args.iter().copied()) {
                line.extend([b'"' as u16].into_iter().chain(a.encode_wide()).chain([b'"' as u16, b' ' as u16]));
            }
            line.push(0);
            let mut info = STARTUPINFOEXW { lpAttributeList: attributes.list(), ..Default::default() };
            info.StartupInfo.cb = size_of::<STARTUPINFOEXW>() as u32;
            info.StartupInfo.lpDesktop = PWSTR(name.as_mut_ptr());
            info.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
            [info.StartupInfo.hStdInput, info.StartupInfo.hStdOutput] = handles;
            let mut p = PROCESS_INFORMATION::default();
            CreateProcessW(
                PCWSTR(wide(&exe).as_ptr()),
                Some(PWSTR(line.as_mut_ptr())),
                None,
                None,
                true,
                // After what the person is doing.
                EXTENDED_STARTUPINFO_PRESENT | CREATE_NO_WINDOW | BELOW_NORMAL_PRIORITY_CLASS,
                None,
                None,
                &info.StartupInfo,
                &mut p,
            )?;
            drop(OwnedHandle::from_raw_handle(p.hThread.0));
            drop(OwnedHandle::from_raw_handle(p.hProcess.0));
            Ok((to_stdin, from_stdout))
        })();
        match started {
            Ok((i, o)) => Ok((Hidden { job, desktop }, i, o)),
            Err(e) => {
                let _ = CloseDesktop(desktop);
                Err(e)
            }
        }
    }
}

/// Whether this process is on a hidden desktop.
pub fn is_hidden() -> bool {
    let mut name = [0u16; 128];
    let named = unsafe {
        let Ok(d) = GetThreadDesktop(GetCurrentThreadId()) else { return false };
        GetUserObjectInformationW(HANDLE(d.0), UOI_NAME, Some(name.as_mut_ptr().cast()), size_of_val(&name) as u32, None).is_ok()
    };
    named && String::from_utf16_lossy(&name).starts_with(HIDDEN)
}

fn real_path(f: &File) -> Result<PathBuf> {
    let mut buffer = vec![0u16; 1024];
    loop {
        let n = unsafe { GetFinalPathNameByHandleW(HANDLE(f.as_raw_handle()), &mut buffer, GETFINALPATHNAMEBYHANDLE_FLAGS(0)) } as usize;
        match n {
            0 => return Err(Error::last_os_error()),
            n if n < buffer.len() => return Ok(std::ffi::OsString::from_wide(&buffer[..n]).into()),
            n => buffer.resize(n + 1, 0),
        }
    }
}

/// Takes a file the program left in `dir`. The program is not trusted: it could have put there a link
/// to one of the user's files, so what was really opened is checked, copied and deleted, never the name.
pub fn take(dir: &Path, file: &Path, to: &Path) -> Result<()> {
    let folder = File::options().access_mode(FILE_READ_ATTRIBUTES.0).custom_flags(FILE_FLAG_BACKUP_SEMANTICS.0).open(dir)?;
    let mut tries = 0;
    let from = loop {
        match File::options().access_mode((FILE_GENERIC_READ | DELETE).0).share_mode(0).open(file) {
            // An antivirus looks at every new file for a moment.
            Err(e) if e.raw_os_error() == Some(ERROR_SHARING_VIOLATION.0 as i32) && tries < 40 => {
                tries += 1;
                std::thread::sleep(Duration::from_millis(25));
            }
            f => break f?,
        }
    };
    let data = to.parent().and_then(|p| std::fs::create_dir_all(p).ok().map(|_| p)).ok_or(ErrorKind::NotFound)?;
    // `dir` too must be where it was: its parent is ours, the program cannot rename it.
    let expected = std::fs::canonicalize(dir.parent().unwrap_or(dir))?.join(dir.file_name().unwrap_or_default());
    if real_path(&folder)? != expected || real_path(&from)?.parent() != Some(&expected) {
        return Err(Error::other("unexpected link"));
    }
    let part = data.join(format!("{}.part", to.file_name().unwrap_or_default().to_string_lossy()));
    let copied = (|| {
        if from.metadata()?.len() > MAX_FILE {
            return Err(Error::other("too large"));
        }
        std::io::copy(&mut (&from).take(MAX_FILE), &mut File::create(&part)?)?;
        std::fs::rename(&part, to)
    })();
    if copied.is_err() {
        let _ = std::fs::remove_file(&part);
    }
    let gone = FILE_DISPOSITION_INFO { DeleteFile: true };
    let _ = unsafe { SetFileInformationByHandle(HANDLE(from.as_raw_handle()), FileDispositionInfo, (&raw const gone).cast(), size_of_val(&gone) as u32) };
    copied
}


#[cfg(test)]
mod tests {
    use super::*;
    use std::os::windows::process::CommandExt;

    /// Leaves a text on the clipboard of the container, or nothing. Never on the one of the person.
    fn put_on_its_clipboard(text: &'static str) {
        use windows::Win32::System::DataExchange::*;
        use windows::Win32::System::Memory::*;
        let name = String::from_utf16_lossy(station().expect("no station"));
        let name = wide(name.split('\\').next().unwrap());
        // A thread of its own: one belongs to a desktop for good.
        let done = std::thread::spawn(move || unsafe {
            let ours = GetProcessWindowStation().unwrap();
            let its = OpenWindowStationW(PCWSTR(name.as_ptr()), false, 0x37f).unwrap();
            let before = GetClipboardSequenceNumber();
            SetProcessWindowStation(its).unwrap();
            let desktop = OpenDesktopW(w!("SumikaExtensions"), DESKTOP_CONTROL_FLAGS(0), false, 0x1ff).unwrap();
            SetThreadDesktop(desktop).unwrap();
            OpenClipboard(None).unwrap();
            EmptyClipboard().unwrap();
            if !text.is_empty() {
                let text = wide(&text);
                let m = GlobalAlloc(GMEM_MOVEABLE, text.len() * 2).unwrap();
                std::ptr::copy_nonoverlapping(text.as_ptr(), GlobalLock(m).cast(), text.len());
                let _ = GlobalUnlock(m);
                SetClipboardData(13 /* CF_UNICODETEXT */, Some(HANDLE(m.0))).unwrap();
            }
            CloseClipboard().unwrap();
            SetProcessWindowStation(ours).unwrap();
            assert_eq!(GetClipboardSequenceNumber(), before, "the clipboard of the person was touched");
        });
        done.join().unwrap();
    }

    /// Runs inside the container, for the test below. On its own it only prints.
    #[test]
    #[ignore]
    fn looking_for_the_clipboard() {
        use windows::Win32::System::DataExchange::*;
        unsafe {
            let see = |what: &str| {
                let open = OpenClipboard(None).is_ok();
                println!("{what}: {}", if open { "open" } else { "closed" });
                if open {
                    let _ = CloseClipboard();
                }
            };
            see("MINE");
            for rights in [0x0200_0000, 0x4, 0x2, 0x37f] {
                match OpenWindowStationW(w!("WinSta0"), false, rights) {
                    Ok(s) => {
                        println!("REACHED the person's with {rights:x}, {:?}", SetProcessWindowStation(s));
                        see("PERSON");
                    }
                    Err(e) => println!("REFUSED {rights:x} {e}"),
                }
            }
        }
    }

    /// A program that is not Java, in the container with fewer and fewer limits: it does not get to the person's clipboard.
    /// Whether its rights say no to someone.
    fn closed(station: HWINSTA, sid: PSID) -> bool {
        unsafe {
            let (mut acl, mut descriptor) = (std::ptr::null_mut(), PSECURITY_DESCRIPTOR::default());
            check(GetSecurityInfo(HANDLE(station.0), SE_WINDOW_OBJECT, DACL_SECURITY_INFORMATION, None, None, Some(&mut acl), None, Some(&mut descriptor))).unwrap();
            let no = (0..(*acl).AceCount as u32).any(|i| {
                let mut ace = std::ptr::null_mut();
                GetAce(acl, i, &mut ace).unwrap();
                let ace = ace.cast::<ACCESS_DENIED_ACE>();
                (*ace).Header.AceType == 1 && EqualSid(PSID((&raw mut (*ace).SidStart).cast()), sid).is_ok()
            });
            LocalFree(Some(HLOCAL(descriptor.0)));
            no
        }
    }

    #[test]
    #[ignore]
    fn the_clipboard_of_the_person_is_closed() {
        let data = std::env::temp_dir().join(format!("sumika-station-{}", std::process::id()));
        std::fs::create_dir_all(data.join("out")).unwrap();
        let exe = data.join("look.exe");
        std::fs::hard_link(std::env::current_exe().unwrap(), &exe).unwrap();
        let folders = [Folder::read(&data), Folder::write(&data.join("out"))];
        let args = ["--exact", "confine::tests::looking_for_the_clipboard", "--ignored", "--nocapture"].map(PathBuf::from);
        let log = File::create(data.join("log")).unwrap();
        assert!(station().is_some());
        // As after a second start: the station was made again, with the rights of the person's one, now closed.
        let name = wide(String::from_utf16_lossy(station().unwrap()).split('\\').next().unwrap());
        let sid = container().unwrap();
        let its = unsafe { OpenWindowStationW(PCWSTR(name.as_ptr()), false, READ_CONTROL.0 | WRITE_DAC.0).unwrap() };
        let person = unsafe { OpenWindowStationW(w!("WinSta0"), false, READ_CONTROL.0).unwrap() };
        rights_of(its, sid.0, false).unwrap();
        assert!(closed(its, sid.0));
        make_station().unwrap();
        assert!(!closed(its, sid.0) && closed(person, sid.0));
        for limits in [Some(true), Some(false), None] {
            let (_program, _in, mut out) = start(&exe, &args, &data.join("out"), &folders, &log, limits.map(|l| job(l).unwrap())).unwrap();
            let mut said = String::new();
            out.read_to_string(&mut said).unwrap();
            println!("{limits:?}\n{said}");
            assert!(said.matches("REFUSED").count() == 4 && !said.contains("REACHED"), "{limits:?}: {said}");
        }
        std::fs::remove_dir_all(&data).unwrap();
    }

    /// The hostile test class, alone in the container: Java's own sandbox is off, so what is refused
    /// here is refused by Windows. Needs SUMIKA_JAVA and SUMIKA_EVIL (the jar of `host/evil`).
    #[test]
    #[ignore]
    fn a_hostile_program_gets_nothing() {
        let env = |k: &str| PathBuf::from(std::env::var_os(k).unwrap_or_else(|| panic!("{k} is not set")));
        let (java, evil) = (env("SUMIKA_JAVA"), env("SUMIKA_EVIL"));
        let data = std::env::temp_dir().join(format!("sumika-confine-{}", std::process::id()));
        for d in ["lib", "host/out"] {
            std::fs::create_dir_all(data.join(d)).unwrap();
        }
        std::fs::copy(evil, data.join("lib/evil.jar")).unwrap();
        std::fs::write(data.join("library.db"), "private").unwrap();
        let out = data.join("host/out");
        let folders = [
            Folder::read(java.ancestors().nth(2).unwrap()),
            Folder::read(&data.join("lib")),
            Folder::read(&data.join("host")),
            Folder::write(&out),
        ];
        // Something listening on this computer, as other programs do.
        let server = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = server.local_addr().unwrap().port().to_string();
        let args = ["-cp".into(), data.join("lib/evil.jar"), "evil.Evil".into(), data.clone(), port.into()];
        let log = File::create(data.join("log")).unwrap();
        // What it finds on the clipboard changes with the one of the container: it does not see that of the person.
        let run = |text| {
            put_on_its_clipboard(text);
            let (_program, _stdin, mut stdout) = spawn(&java, &args, &out, &folders, log.try_clone().unwrap()).unwrap();
            let mut report = Vec::new();
            stdout.read_to_end(&mut report).unwrap();
            String::from_utf8_lossy(&report).into_owned()
        };
        assert!(run("only for the container").contains("ALLOWED  read the clipboard"));
        let report = run("");
        println!("{report}{}", String::from_utf8_lossy(&std::fs::read(data.join("log")).unwrap()));
        let allowed: Vec<_> = report.lines().filter(|l| l.starts_with("ALLOWED")).collect();
        assert!(report.lines().filter(|l| l.starts_with("BLOCKED")).count() >= 12);
        // TEMP is a folder of the container's own, not the user's.
        let expected = ["write where it may", "write a file in TEMP", "write from a new thread", "open a network connection (example.com:443)"];
        assert_eq!(allowed, expected.map(|e| format!("ALLOWED  {e}")));
        assert!(!std::env::temp_dir().join("sumika-sandbox-marker.txt").exists());

        // It cannot make the app pick up a file of the user through a link.
        assert!(out.join("good").exists());
        take(&out, &out.join("good"), &data.join("taken")).unwrap();
        assert!(data.join("taken").exists() && !out.join("good").exists());
        let link = |name: &str, target: &Path| {
            let c = format!("/c mklink /J \"{}\" \"{}\"", out.join(name).display(), target.display());
            assert!(std::process::Command::new("cmd").raw_arg(c).status().unwrap().success());
        };
        link("away", &data);
        assert!(take(&out, &out.join("away/library.db"), &data.join("stolen")).is_err());
        assert!(data.join("library.db").exists() && !data.join("stolen").exists());
        std::fs::remove_dir_all(&data).unwrap();
    }
}
