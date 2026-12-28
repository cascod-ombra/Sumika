use std::path::PathBuf;
use std::process::Command;

fn main() {
    let config = slint_build::CompilerConfiguration::new().with_style("fluent-dark".into());
    slint_build::compile_with_config("ui/app.slint", config).expect("the interface does not compile");

    // Icon and version of the EXE. Needs windres (it comes with the MinGW tools the linker needs).
    println!("cargo:rerun-if-changed=assets/icon.ico");
    println!("cargo:rerun-if-changed=assets/sumika.rc");
    println!("cargo:rerun-if-changed=src/main.rs");
    let main = std::fs::read_to_string("src/main.rs").unwrap();
    let version = main.lines().find_map(|s| s.strip_prefix("pub(crate) const VERSION: &str = \"")?.strip_suffix("\";")).expect("VERSION in main.rs");
    let mut parts = version.split('(').next().unwrap().split('.').map(|s| s.parse::<u16>().unwrap());
    let numbers = format!("{},{},{},0", parts.next().unwrap(), parts.next().unwrap(), parts.next().unwrap_or(0));
    let dir = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    let rc = dir.join("sumika.rc");
    let out = dir.join("sumika-res.o");
    let source = std::fs::read_to_string("assets/sumika.rc").unwrap().replace("@VERSION@", version).replace("@NUMBERS@", &numbers);
    std::fs::write(&rc, source).unwrap();
    match Command::new("windres").arg(rc).args(["-O", "coff", "-o"]).arg(&out).status() {
        Ok(s) if s.success() => println!("cargo:rustc-link-arg-bins={}", out.display()),
        r => println!("cargo:warning=the EXE will have no icon: windres {r:?}"),
    }
}
