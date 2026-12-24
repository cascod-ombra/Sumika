use std::path::PathBuf;
use std::process::Command;

fn main() {
    let config = slint_build::CompilerConfiguration::new().with_style("fluent-dark".into());
    slint_build::compile_with_config("ui/app.slint", config).expect("the interface does not compile");

    // Icon and version of the EXE. Needs windres (it comes with the MinGW tools the linker needs).
    println!("cargo:rerun-if-changed=assets/icon.ico");
    println!("cargo:rerun-if-changed=assets/sumika.rc");
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap()).join("sumika-res.o");
    match Command::new("windres").args(["assets/sumika.rc", "-O", "coff", "-o"]).arg(&out).status() {
        Ok(s) if s.success() => println!("cargo:rustc-link-arg-bins={}", out.display()),
        r => println!("cargo:warning=the EXE will have no icon: windres {r:?}"),
    }
}
